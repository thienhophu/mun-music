package com.munmusic.app.playback

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.R
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlayerState(
    val current: Track?,
    val isPlaying: Boolean,
    val durationMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
    /** Theo thứ tự sẽ phát, kể cả khi trộn bài. */
    val queue: List<QueueEntry>,
    val quality: String?,
    /** Thông báo chờ hiện; hiện xong thì gọi [PlayerConnection.messageShown]. */
    val message: String?,
    /** [QueueEntry.index] của bài hiện tại, -1 khi hàng chờ trống. Một bài có thể nằm trong hàng chờ hai lần. */
    val currentIndex: Int = C.INDEX_UNSET,
)

/** [index] là vị trí trong hàng chờ của trình phát, dùng cho [PlayerConnection.playAt] và [PlayerConnection.removeFromQueue]. */
data class QueueEntry(val index: Int, val track: Track)

private val NOTHING_PLAYING = PlayerState(
    current = null, isPlaying = false, durationMs = 0, shuffle = false, repeatMode = Player.REPEAT_MODE_OFF,
    queue = emptyList(), quality = null, message = null,
)

/**
 * Cầu nối từ giao diện tới [PlaybackService]. Mọi hàm gọi trên luồng chính.
 *
 * Giao diện gọi [connect] khi hiện ra và [disconnect] khi khuất, để service được tắt khi không còn phát.
 * Lệnh gọi trước khi nối xong được giữ lại rồi chạy đúng thứ tự.
 */
@OptIn(UnstableApi::class)
class PlayerConnection(
    private val context: Context,
    private val library: StateFlow<LibraryIndex>,
    mainScope: CoroutineScope,
    private val sessionToken: () -> SessionToken,
) {
    private val _state = MutableStateFlow(NOTHING_PLAYING)
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _jumps = MutableStateFlow(0)

    /** Đổi mỗi khi vị trí phát nhảy, ví dụ tua từ thông báo; giao diện đọc lại [positionMs]. */
    val jumps: StateFlow<Int> = _jumps.asStateFlow()

    private var connecting: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val waiting = mutableListOf<(MediaController) -> Unit>()
    private var lastMessageId = 0L

    /** Vị trí lúc ngắt nối, để thanh tua không nhảy về 0 trong khi nối lại. */
    private var lastPositionMs = 0L

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) _jumps.update { it + 1 }
            publish(
                queueChanged = events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                ),
            )
        }
    }

    private val sessionListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = readMessage(extras)

        override fun onDisconnected(controller: MediaController) {
            if (controller !== this@PlayerConnection.controller) return
            this@PlayerConnection.controller = null
            lastPositionMs = 0
            connecting = null
            _state.value = NOTHING_PLAYING.copy(message = _state.value.message)
        }
    }

    init {
        // Tên bài, nghệ sĩ có thể vừa được sửa.
        mainScope.launch { library.collect { publish(queueChanged = true) } }
    }

    fun connect() {
        if (connecting != null) return
        // Không có dòng này thì phím âm lượng không bao giờ tới được loa nối sau khi mở app: danh sách lệnh tới trước thông
        // tin thiết bị, nên Media3 bỏ các lệnh âm lượng vì tưởng còn phát trên máy, và không xét lại.
        val future = MediaController.Builder(context, sessionToken())
            .setAllowDeviceVolumeCommandsForLocalPlayback(true)
            .setListener(sessionListener)
            .buildAsync()
        connecting = future
        future.addListener({ if (future === connecting) onConnected(future) }, context.mainExecutor)
    }

    fun disconnect() {
        lastPositionMs = positionMs()
        val released = connecting
        // Xóa trước khi thả: thả sẽ gọi onDisconnected ngay, và lúc đó không được coi là session đã tắt.
        connecting = null
        controller = null
        waiting.clear()
        released?.let(MediaController::releaseFuture)
    }

    private fun onConnected(future: ListenableFuture<MediaController>) {
        val connected = try {
            future.get()
        } catch (e: Exception) {
            Log.w("PlayerConnection", "Could not connect to PlaybackService", e)
            disconnect()
            return
        }
        controller = connected
        connected.addListener(playerListener)
        readMessage(connected.sessionExtras)
        publish(queueChanged = true)
        _jumps.update { it + 1 }
        waiting.toList().also { waiting.clear() }.forEach { it(connected) }
    }

    private fun run(action: (MediaController) -> Unit) {
        val connected = controller
        if (connected != null) {
            action(connected)
        } else {
            waiting += action
            connect()
        }
    }

    private fun runWith(track: Track, action: (MediaController) -> Unit) {
        if (!allGone(listOf(track))) run(action)
    }

    /** Thay cả hàng chờ và phát từ [startIndex]. */
    fun play(tracks: List<Track>, startIndex: Int) {
        if (allGone(tracks, startIndex)) return
        run {
            it.setMediaItems(tracks.map(Track::toMediaItem), startIndex, 0)
            it.prepare()
            it.play()
        }
    }

    /**
     * Mọi bài vừa rời thư viện: báo không phát được và không gửi gì đi. Service sẽ từ chối các bài này, nhưng lệnh phát
     * gửi kèm vẫn chạy và mở lại hàng chờ cũ.
     */
    private fun allGone(tracks: List<Track>, startIndex: Int = 0): Boolean {
        val named = tracks.getOrNull(startIndex) ?: tracks.firstOrNull() ?: return false
        val index = library.value
        if (tracks.any { index.track(it.id) != null }) return false
        showMessage(context.getString(R.string.track_failed, named.title))
        return true
    }

    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    /** Phát [track] ngay sau bài hiện tại; hàng chờ trống thì phát luôn. */
    fun playNext(track: Track) = runWith(track) {
        if (it.mediaItemCount == 0) {
            play(listOf(track), 0)
        } else {
            it.addMediaItem(it.currentMediaItemIndex + 1, track.toMediaItem())
        }
    }

    /** Phát [track] sau cùng. Hàng chờ trống thì bài nằm sẵn đó, chưa phát. */
    fun addToQueue(track: Track) = runWith(track) {
        // Xóa hết hàng chờ lúc đang phát vẫn giữ ý định phát; không tắt thì bài vừa thêm tự phát.
        if (it.mediaItemCount == 0) it.pause()
        it.addMediaItem(track.toMediaItem())
        if (it.playbackState == Player.STATE_IDLE) it.prepare()
    }

    /** Phát bài ở vị trí [index] ([QueueEntry.index]); chọn bài hiện tại thì chỉ phát tiếp. */
    fun playAt(index: Int) = run {
        if (index in 0 until it.mediaItemCount) {
            if (index != it.currentMediaItemIndex) it.seekToDefaultPosition(index)
            Util.handlePlayButtonAction(it)
        }
    }

    fun removeFromQueue(index: Int) = run {
        if (index in 0 until it.mediaItemCount) it.removeMediaItem(index)
    }

    /** Phím âm lượng của máy chỉnh loa khi nhạc đang ở loa. false nghĩa là để Android chỉnh máy như thường. */
    fun changeSpeakerVolume(up: Boolean): Boolean {
        val player = controller ?: return false
        val isReady = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE &&
            player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
        if (!isReady) return false
        if (up) player.increaseDeviceVolume(C.VOLUME_FLAG_SHOW_UI) else player.decreaseDeviceVolume(C.VOLUME_FLAG_SHOW_UI)
        return true
    }

    fun togglePlay() = run {
        if (!Util.shouldShowPlayButton(it)) {
            it.pause()
        } else {
            // Hàng chờ đã hết rồi mới được thêm bài: đi tiếp, không phát lại bài cũ.
            if (it.playbackState == Player.STATE_ENDED && it.hasNextMediaItem()) it.seekToNextMediaItem()
            Util.handlePlayButtonAction(it)
        }
    }

    fun next() = run {
        it.seekToNextMediaItem()
        it.prepareIfStopped()
    }

    fun previous() = run {
        it.seekToPrevious()
        it.prepareIfStopped()
    }

    fun seekTo(ms: Long) = run { it.seekTo(ms) }

    fun positionMs(): Long = controller?.currentPosition ?: lastPositionMs

    fun toggleShuffle() = run { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    fun cycleRepeat() = run {
        it.repeatMode = nextRepeatMode(it.repeatMode)
    }

    /** Chỉ xóa đúng [message] đã hiện: thông báo mới hơn tới trong lúc đó vẫn chờ hiện. */
    fun messageShown(message: String) = _state.update { if (it.message == message) it.copy(message = null) else it }

    private fun readMessage(extras: Bundle) {
        val message = PlaybackMessage.from(extras) ?: return
        if (message.id <= lastMessageId) return
        lastMessageId = message.id
        _state.update { it.copy(message = message.text) }
    }

    private fun publish(queueChanged: Boolean) {
        val player = controller ?: return
        val index = library.value
        val current = player.currentMediaItem?.let { index.trackOf(it) }
        val queue = if (queueChanged) player.readQueue(index) else _state.value.queue
        _state.update {
            it.copy(
                current = current,
                isPlaying = !Util.shouldShowPlayButton(player),
                durationMs = player.duration.takeIf { ms -> ms != C.TIME_UNSET } ?: current?.durationMs ?: 0,
                shuffle = player.shuffleModeEnabled,
                repeatMode = player.repeatMode,
                queue = queue,
                quality = player.currentTracks.qualityLabel(),
                currentIndex = if (current == null) C.INDEX_UNSET else player.currentMediaItemIndex,
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun Player.readQueue(index: LibraryIndex): List<QueueEntry> =
    currentTimeline.playOrder(shuffleModeEnabled).map { QueueEntry(it, index.trackOf(getMediaItemAt(it))) }

/** Thứ tự khi bấm nút lặp lại, giống nhau trong app và trên xe. */
internal fun nextRepeatMode(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}

/** Thông tin mới nhất của bài; bài đã rời thư viện thì giữ thông tin lúc đưa vào hàng chờ. */
private fun LibraryIndex.trackOf(item: MediaItem): Track =
    item.mediaId.toLongOrNull()?.let(::track) ?: item.toTrack()
