package com.munmusic.app.cast

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.cast.CastPlayer
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.library.Track
import com.munmusic.app.playback.toTrack

/** Số bài gửi sang loa mỗi lần. Một lệnh Cast chứa tối đa 64 KB, nên không gửi được cả hàng chờ. */
internal const val SPEAKER_WINDOW = 20

/** Loa còn ít bài hơn mức này phía sau bài đang phát thì gửi thêm. */
private const val TOP_UP_BELOW = 10

/** Loa im lặng lâu hơn mức này thì coi như bài không phát được. */
internal const val SPEAKER_TIMEOUT_MS = 20_000L

/** Một bài hỏng thường được loa báo vài lần liền nhau; lần sau không được tính cho bài kế tiếp vừa gửi. */
private const val REPEATED_ERROR_MS = 500L

/** Bị báo hỏng sát bài trước, nên chưa rõ là lỗi của bài nào: chờ thêm chừng này. */
private const val DOUBT_MS = 5_000L

/**
 * Trình phát của cả app: chạy trên điện thoại ([phone]) hoặc trên loa Google, mà nơi điều khiển không phải biết đang ở đâu.
 *
 * [phone] luôn giữ hàng chờ, thứ tự trộn và chế độ lặp, kể cả khi loa đang phát. Loa chỉ nhận [SPEAKER_WINDOW] bài kế
 * tiếp theo đúng thứ tự sẽ phát, và được gửi thêm khi gần hết. Lý do: một lệnh Cast không chứa nổi hàng nghìn bài, và
 * trình phát Cast của Media3 không trộn bài được. Nhờ vậy hàng chờ đã lưu không bao giờ bị thay bằng phần nằm trên loa.
 *
 * Trước [attach] thì chỉ có điện thoại. Mọi hàm gọi trên luồng chính, trừ [track].
 */
@UnstableApi
internal class SpeakerPlayer(
    private val phone: ExoPlayer,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : ForwardingSimpleBasePlayer(phone) {
    private enum class Phase {
        /** Đang gửi bài, hoặc loa đang mở nó. */
        LOADING,

        /** Loa đang giữ bài hiện tại; trạng thái phát lấy từ loa. */
        LOADED,

        /** Hết hàng chờ. */
        ENDED,

        /** Chưa có gì trên loa; chờ prepare. */
        STOPPED,
        FAILED,
    }

    /** Một bài đã gửi. [uid] là chỗ của nó trong hàng chờ của [phone]. */
    private class Sent(val serial: Long, val uid: Any)

    /** Gọi khi bắt đầu hoặc thôi phát ra loa. */
    var onCasting: (Boolean) -> Unit = {}

    /** Gọi sau [onCasting] khi rời loa mà không phải do người nghe chọn điện thoại. */
    var onLost: () -> Unit = {}

    /** Gọi khi loa thật sự đang phát một bài. */
    var onAudible: () -> Unit = {}

    /**
     * Người nghe vừa chọn phát lại trên điện thoại. Không có nó thì mọi lần rời loa, như mất WiFi hay loa bị tắt, đều
     * tạm dừng: không bao giờ tự phát ra loa ngoài.
     */
    var phoneChosen = false

    /** Người nghe vừa chọn loa khác: rời loa này là chuyện bình thường, và loa kia phát tiếp. */
    var anotherSpeakerChosen = false
        set(value) {
            field = value
            if (!value) playsOnNextSpeaker = false
        }
    private var playsOnNextSpeaker = false

    var isCasting = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val scratch = Timeline.Window()

    private var phase = Phase.STOPPED
    private var error: PlaybackException? = null
    private var wantsToPlay = false

    /** Vị trí trong bài hiện tại khi loa chưa cho biết gì. */
    private var positionMs = 0L

    /** Địa chỉ gốc của [SpeakerServer], null khi server chưa chạy. */
    private var base: String? = null

    private var sent = emptyList<Sent>()

    /** Bài trong [sent] mà loa đang phát. */
    private var at = 0
    private var isSent = false
    private var failedAtMs = -REPEATED_ERROR_MS
    private var lastSerial = 0L

    /** Chỗ của bài hiện tại, để biết nó vừa bị thay hoặc bị bỏ khỏi hàng chờ. */
    private var currentUid: Any? = null

    @Volatile private var inQueue = emptyMap<String, MediaItem>()

    private val sendLater = Runnable(::send)
    private val giveUp = Runnable(::fail)

    init {
        phone.addListener(
            object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (isCasting && reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) queueEdited()
                }

                override fun onRepeatModeChanged(repeatMode: Int) = orderChanged()
                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = orderChanged()
            },
        )
    }

    /** Dùng [cast] từ đây: một [CastPlayer] dựng trên [phone], với [transfer] là nơi chuyển trạng thái. */
    fun attach(cast: Player) {
        setPlayer(cast)
        cast.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = follow()
            },
        )
    }

    /** Gọi khi phiên Cast vừa có hoặc vừa mất, trước khi [CastPlayer] đổi trình phát. */
    val transfer = CastPlayer.TransferCallback { _, to -> if (to === phone) toPhone() else toSpeaker() }

    /** Bài [id] nếu nó đang trong hàng chờ; loa chỉ được tải những bài này. Gọi từ luồng nào cũng được. */
    fun track(id: Long): Track? = inQueue[id.toString()]?.toTrack()

    /** Server vừa chạy ở [base], có thể là địa chỉ mới; null khi vừa dừng. */
    fun serverChanged(base: String?) {
        this.base = base
        if (!isCasting || base == null) return
        if (phase == Phase.LOADED) positionMs = player.currentPosition
        if (phase == Phase.LOADED || phase == Phase.LOADING) load()
        invalidateState()
    }

    /** Loa báo không phát được bài hiện tại. */
    fun speakerFailed() {
        if (!isCasting || phase != Phase.LOADED && !(phase == Phase.LOADING && isSent)) return
        if (phase == Phase.LOADED || clock() - failedAtMs > REPEATED_ERROR_MS) return fail()
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, DOUBT_MS)
    }

    /** Loa đã phát hết những bài nó có. */
    fun speakerFinished() {
        if (phase != Phase.LOADED) return
        val next = upcoming(1).firstOrNull()
        if (next != null) {
            phone.seekToDefaultPosition(next)
            remember(0)
            load()
        } else {
            phase = Phase.ENDED
            positionMs = phone.currentMediaItem?.mediaMetadata?.durationMs ?: 0
            watch()
        }
        invalidateState()
    }

    /** Có người bảo loa dừng hẳn, ví dụ bằng giọng nói. Phiên vẫn còn; bấm phát thì gửi lại từ [positionMs]. */
    fun speakerStopped() {
        if (phase != Phase.LOADED) return
        phase = Phase.STOPPED
        wantsToPlay = false
        watch()
        invalidateState()
    }

    private val isActive get() = phase == Phase.LOADED || phase == Phase.LOADING

    private fun toSpeaker() {
        val idle = phone.playbackState == Player.STATE_IDLE
        val ended = phone.playbackState == Player.STATE_ENDED
        wantsToPlay = phone.playWhenReady && !idle && !ended || playsOnNextSpeaker
        anotherSpeakerChosen = false
        phone.pause()
        isCasting = true
        phoneChosen = false
        listQueue()
        remember(phone.currentPosition)
        when {
            phone.mediaItemCount == 0 -> phase = Phase.STOPPED
            ended -> phase = Phase.ENDED
            else -> load()
        }
        onCasting(true)
    }

    private fun toPhone() {
        val position = when (phase) {
            Phase.LOADED -> player.currentPosition
            Phase.ENDED -> 0
            else -> positionMs
        }
        if (phone.mediaItemCount > 0) phone.seekTo(phone.currentMediaItemIndex, position)
        val lost = !phoneChosen && !anotherSpeakerChosen
        playsOnNextSpeaker = anotherSpeakerChosen && wantsToPlay && isActive
        val resume = phoneChosen && wantsToPlay && isActive
        phone.playWhenReady = resume
        isCasting = false
        phoneChosen = false
        // Tới khi CastPlayer đổi xong, trạng thái vẫn lấy từ đây, không lấy phần hàng chờ còn trên loa.
        wantsToPlay = resume
        positionMs = position
        phase = if (phone.mediaItemCount > 0) Phase.LOADING else Phase.STOPPED
        error = null
        base = null
        sent = emptyList()
        isSent = false
        inQueue = emptyMap()
        handler.removeCallbacksAndMessages(null)
        onCasting(false)
        if (lost) onLost()
    }

    /** Ghi nhớ bài hiện tại của [phone] và vị trí trong nó. */
    private fun remember(positionMs: Long) {
        this.positionMs = positionMs
        currentUid = if (phone.mediaItemCount == 0) null else uidAt(phone.currentMediaItemIndex)
    }

    private fun listQueue() {
        inQueue = (0 until phone.mediaItemCount).map(phone::getMediaItemAt).associateBy { it.mediaId }
    }

    private fun queueEdited() {
        listQueue()
        val wasEmpty = currentUid == null
        val uid = if (phone.mediaItemCount == 0) null else uidAt(phone.currentMediaItemIndex)
        when {
            uid == null -> {
                if (isActive) {
                    phase = Phase.ENDED
                    player.stop()
                }
                sent = emptyList()
                remember(0)
                watch()
            }
            uid != currentUid -> {
                remember(phone.currentPosition)
                if (isActive || wasEmpty && phase == Phase.ENDED) load()
            }
            else -> orderChanged()
        }
        invalidateState()
    }

    private fun orderChanged() {
        if (isCasting && phase == Phase.LOADED) postSend()
    }

    /** Gửi bài hiện tại từ [positionMs]. Gửi ở lượt sau, vì một thao tác có thể đổi hàng chờ rồi mới đổi thứ tự trộn. */
    private fun load() {
        phase = Phase.LOADING
        error = null
        isSent = false
        sent = emptyList()
        handler.removeCallbacks(giveUp)
        watch()
        postSend()
    }

    private fun postSend() {
        handler.removeCallbacks(sendLater)
        handler.post(sendLater)
    }

    private fun send() {
        val base = base ?: return
        if (!isCasting) return
        if (phase == Phase.LOADED) return fixTail(base)
        if (phase != Phase.LOADING || isSent || phone.mediaItemCount == 0) return
        val songs = listOf(phone.currentMediaItemIndex) + upcoming(SPEAKER_WINDOW - 1)
        sent = songs.map { Sent(++lastSerial, uidAt(it)) }
        at = 0
        isSent = true
        // Trước khi gửi: Media3 lấy giá trị này để biết loa có phát ngay không.
        player.playWhenReady = wantsToPlay
        player.setMediaItems(songs.zip(sent) { song, slot -> speakerItem(song, base, slot) }, 0, positionMs)
    }

    private fun speakerItem(index: Int, base: String, slot: Sent) =
        phone.getMediaItemAt(index).toTrack().toSpeakerItem(base, slot.serial)

    /**
     * Làm cho phần phía sau bài đang phát trên loa khớp với hàng chờ, không động tới bài đang phát. Danh sách bài của loa
     * về trễ; chưa khớp số bài thì để lần sau, và [follow] vẫn chặn được nếu loa kịp sang nhầm bài.
     */
    private fun fixTail(base: String) {
        val wanted = upcoming(SPEAKER_WINDOW - 1)
        val tail = sent.drop(at + 1)
        val same = tail.zip(wanted).takeWhile { (slot, song) -> slot.uid == uidAt(song) }.size
        val isWrong = same < tail.size
        if (!isWrong && same >= minOf(TOP_UP_BELOW, wanted.size)) return
        if (player.mediaItemCount - player.currentMediaItemIndex - 1 != tail.size) return
        if (isWrong) {
            val first = player.currentMediaItemIndex + 1 + same
            player.removeMediaItems(first, player.mediaItemCount)
        }
        val more = wanted.drop(same)
        val slots = more.map { Sent(++lastSerial, uidAt(it)) }
        sent = sent.take(at + 1 + same) + slots
        if (more.isNotEmpty()) player.addMediaItems(more.zip(slots) { song, slot -> speakerItem(song, base, slot) })
    }

    /** Loa vừa báo gì đó: theo nó sang bài mới, và gửi thêm bài. */
    private fun follow() {
        if (!isCasting) return
        if (phase != Phase.LOADED && !(phase == Phase.LOADING && isSent)) return
        val slot = slotOnSpeaker()
        if (slot == null || phase == Phase.LOADING && player.playbackState != Player.STATE_READY) return watch()
        if (phase == Phase.LOADING) {
            phase = Phase.LOADED
            // Vừa bấm phát hoặc dừng trong lúc loa còn đang mở bài.
            if (player.playWhenReady != wantsToPlay) player.playWhenReady = wantsToPlay
        } else if (player.playbackState != Player.STATE_IDLE) {
            wantsToPlay = player.playWhenReady
        }
        if (slot != at) {
            val expected = upcoming(1).firstOrNull()
            val index = indexOf(sent[slot].uid)
            if (index == null || slot == at + 1 && index != expected) {
                // Hàng chờ đổi mà chưa kịp báo cho loa.
                expected?.let(phone::seekToDefaultPosition)
                remember(0)
                load()
                return invalidateState()
            }
            at = slot
            phone.seekToDefaultPosition(index)
            remember(0)
        }
        positionMs = player.currentPosition
        if (player.playbackState == Player.STATE_READY && player.playWhenReady) onAudible()
        watch()
        // Chỉ gửi thêm khi loa mở được bài, để cả hàng chờ hỏng thì không chạy mãi.
        if (player.playbackState == Player.STATE_READY) postSend()
        invalidateState()
    }

    /** Hẹn giờ bỏ cuộc trong lúc chờ loa; loa phát được thì hủy. */
    private fun watch() {
        val waiting = isCasting &&
            (phase == Phase.LOADING || phase == Phase.LOADED && wantsToPlay && player.playbackState != Player.STATE_READY)
        if (!waiting) handler.removeCallbacks(giveUp) else if (!handler.hasCallbacks(giveUp)) handler.postDelayed(giveUp, SPEAKER_TIMEOUT_MS)
    }

    private fun fail() {
        if (!isCasting) return
        handler.removeCallbacks(giveUp)
        phase = Phase.FAILED
        failedAtMs = clock()
        positionMs = 0
        error = PlaybackException("The speaker could not play this song", null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
        invalidateState()
    }

    /** Các bài kế tiếp theo thứ tự sẽ phát, gồm cả lặp lại, tối đa [count]. */
    private fun upcoming(count: Int): List<Int> = buildList {
        val timeline = phone.currentTimeline
        if (timeline.isEmpty) return@buildList
        var index = phone.currentMediaItemIndex
        while (size < count) {
            index = timeline.getNextWindowIndex(index, phone.repeatMode, phone.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) break
            add(index)
        }
    }

    private fun uidAt(index: Int): Any = phone.currentTimeline.getWindow(index, scratch).uid

    private fun indexOf(uid: Any): Int? {
        val current = phone.currentMediaItemIndex
        if (current < phone.mediaItemCount && uidAt(current) == uid) return current
        return (0 until phone.mediaItemCount).firstOrNull { uidAt(it) == uid }
    }

    private fun slotOnSpeaker(): Int? {
        val serial = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return null
        return sent.indexOfFirst { it.serial == serial }.takeIf { it >= 0 }
    }

    private var lengths: KnownLengths? = null

    /** Dùng lại khi hàng chờ không đổi: SimpleBasePlayer so cả hàng chờ khi thấy một đối tượng khác. */
    private fun queue(): Timeline {
        val timeline = phone.currentTimeline
        if (timeline.isEmpty) return timeline
        return lengths?.takeIf { it.of === timeline } ?: KnownLengths(timeline).also { lengths = it }
    }

    override fun getState(): State {
        val state = super.getState()
        val onSpeaker = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        if (!isCasting && !onSpeaker) return state

        val queue = queue()
        val slot = if (phase == Phase.LOADED) slotOnSpeaker() else null
        val index = slot?.let { indexOf(sent[it].uid) } ?: phone.currentMediaItemIndex
        val position = if (slot != null) state.contentPositionMsSupplier else PositionSupplier.getConstant(positionMs)
        val isLive = slot != null && state.playbackState != Player.STATE_IDLE
        return state.buildUpon()
            .setPlaylist(queue, Tracks.EMPTY, if (queue.isEmpty) null else phone.getMediaItemAt(index).mediaMetadata)
            .setCurrentMediaItemIndex(if (queue.isEmpty) C.INDEX_UNSET else index)
            .setPlaybackState(
                when (phase) {
                    Phase.LOADED -> if (isLive) state.playbackState else Player.STATE_BUFFERING
                    Phase.LOADING -> Player.STATE_BUFFERING
                    Phase.ENDED -> Player.STATE_ENDED
                    Phase.STOPPED, Phase.FAILED -> Player.STATE_IDLE
                },
            )
            .setPlayWhenReady(if (isLive) state.playWhenReady else wantsToPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(error)
            .setIsLoading(false)
            .setRepeatMode(phone.repeatMode)
            .setShuffleModeEnabled(phone.shuffleModeEnabled)
            .setTrackSelectionParameters(phone.trackSelectionParameters)
            .setContentPositionMs(position)
            .setContentBufferedPositionMs(position)
            .setTotalBufferedDurationMs(PositionSupplier.ZERO)
            // Media3 tính vị trí nhảy theo danh sách của loa; ở đây tính theo hàng chờ của điện thoại.
            .clearPositionDiscontinuity()
            .setAvailableCommands(commands(state.availableCommands))
            .build()
    }

    /** Mọi việc với hàng chờ làm được như trên điện thoại; âm lượng là của loa. */
    private fun commands(speaker: Player.Commands): Player.Commands {
        val all = phone.availableCommands.buildUpon().removeAll(*NOT_ON_SPEAKER)
            .addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, phone.mediaItemCount > 0)
        for (command in VOLUME) all.addIf(command, speaker.contains(command))
        return all.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!isCasting) return super.handleSetPlayWhenReady(playWhenReady)
        wantsToPlay = playWhenReady
        if (phase == Phase.LOADED || phase == Phase.LOADING && isSent) player.playWhenReady = playWhenReady
        watch()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (!isCasting) return super.handlePrepare()
        if (phase == Phase.STOPPED || phase == Phase.FAILED) {
            error = null
            if (phone.mediaItemCount > 0) load() else phase = Phase.ENDED
        }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        if (!isCasting) return super.handleStop()
        if (phase == Phase.LOADED) positionMs = player.currentPosition
        if (isActive) player.stop()
        phase = Phase.STOPPED
        error = null
        watch()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex >= phone.mediaItemCount) return done()
        val position = if (positionMs == C.TIME_UNSET) 0 else positionMs
        val isSameSong = mediaItemIndex == phone.currentMediaItemIndex
        phone.seekTo(mediaItemIndex, position)
        remember(position)
        if (phase == Phase.LOADED && isSameSong && slotOnSpeaker() != null) {
            player.seekTo(position)
        } else if (isActive || phase == Phase.ENDED) {
            load()
        }
        return done()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        if (!isCasting) return super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
        if (startIndex == C.INDEX_UNSET) phone.setMediaItems(mediaItems) else phone.setMediaItems(mediaItems, startIndex, startPositionMs)
        if (phase == Phase.ENDED && mediaItems.isNotEmpty()) load()
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (!isCasting) return super.handleAddMediaItems(index, mediaItems)
        phone.addMediaItems(index, mediaItems)
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
        phone.moveMediaItems(fromIndex, toIndex, newIndex)
        return done()
    }

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (!isCasting) return super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems)
        phone.replaceMediaItems(fromIndex, toIndex, mediaItems)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleRemoveMediaItems(fromIndex, toIndex)
        phone.removeMediaItems(fromIndex, toIndex)
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleSetRepeatMode(repeatMode)
        phone.repeatMode = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (!isCasting) return super.handleSetShuffleModeEnabled(shuffleModeEnabled)
        phone.shuffleModeEnabled = shuffleModeEnabled
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacksAndMessages(null)
        return super.handleRelease()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private companion object {
        val VOLUME = intArrayOf(
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
        val NOT_ON_SPEAKER = VOLUME + intArrayOf(
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SET_VOLUME,
        )
    }
}

/** Hàng chờ của [of] với độ dài lấy từ thư viện: khi loa phát, ExoPlayer không mở file nên không biết. */
@UnstableApi
private class KnownLengths(val of: Timeline) : ForwardingTimeline(of) {
    private val window = Window()

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        super.getWindow(windowIndex, window, defaultPositionProjectionUs)
        val lengthMs = window.mediaItem.mediaMetadata.durationMs ?: 0
        if (lengthMs > 0) window.durationUs = Util.msToUs(lengthMs)
        window.isSeekable = true
        window.isDynamic = false
        window.isPlaceholder = false
        return window
    }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        super.getPeriod(periodIndex, period, setIds)
        period.durationUs = getWindow(period.windowIndex, window).durationUs
        period.isPlaceholder = false
        return period
    }
}
