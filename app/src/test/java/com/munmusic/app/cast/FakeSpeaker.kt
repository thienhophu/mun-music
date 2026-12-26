package com.munmusic.app.cast

import android.os.Looper
import androidx.media3.cast.CastPlayer
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Một lần gửi cả danh sách mới sang loa. */
internal class Load(val items: List<MediaItem>, val positionMs: Long, val play: Boolean)

/**
 * Loa giả, trễ như loa thật: lệnh gửi bài chỉ được ghi lại, tới khi test gọi [opens] thì loa mới có bài. Như trình phát Cast
 * của Media3, nó không trộn bài và không báo lỗi.
 */
@UnstableApi
internal class FakeSpeaker : SimpleBasePlayer(Looper.getMainLooper()) {
    val loads = mutableListOf<Load>()
    val songs get() = items.map(::songId)
    fun address(slot: Int) = items.ifEmpty { loads.last().items }[slot].localConfiguration!!.uri.toString()
    var stops = 0
    private var items = emptyList<MediaItem>()
    private var index = 0
    private var playing = false
    private var status = Player.STATE_IDLE
    private var position = 0L
    private var volume = 5

    /** Loa mở được bài đầu của lần gửi mới nhất. */
    fun opens() {
        val load = loads.last()
        items = load.items
        index = 0
        position = load.positionMs
        report(Player.STATE_READY, load.play)
    }

    fun report(status: Int, playing: Boolean = this.playing) {
        this.status = status
        this.playing = playing
        invalidateState()
    }

    /** App khác gửi nhạc của nó vào đúng trình phát mà ta đang dùng trên loa. */
    fun takenBy(address: String) {
        items = listOf(MediaItem.Builder().setMediaId(address.substringAfterLast('/')).setUri(address).build())
        index = 0
        position = 0
        report(Player.STATE_READY, playing = true)
    }

    /** Lúc đang tải thêm, Media3 coi loa là đang phát, kể cả khi nó đang tạm dừng: playWhenReady = "không phải PAUSED". */
    fun buffers() = report(Player.STATE_BUFFERING, playing = true)

    fun playsTo(ms: Long) {
        position = ms
        invalidateState()
    }

    fun nextSong(status: Int = Player.STATE_READY) {
        index++
        position = 0
        report(status)
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
        .setPlaylist(items.mapIndexed { i, item -> MediaItemData.Builder("$i ${item.mediaId}").setMediaItem(item).build() })
        .setCurrentMediaItemIndex(index)
        .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else status)
        .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
        .setContentPositionMs(position)
        .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(20).build())
        .setDeviceVolume(volume)
        .build()

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = done().also { playing = playWhenReady }
    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) = done().also {
        loads += Load(mediaItems, startPositionMs, playing)
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>) = done().also {
        items = items.take(index) + mediaItems + items.drop(index)
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = done().also {
        items = items.take(fromIndex) + items.drop(toIndex)
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = done().also {
        index = mediaItemIndex
        position = positionMs
    }

    override fun handleStop() = done().also {
        stops++
        status = Player.STATE_IDLE
    }

    override fun handleIncreaseDeviceVolume(flags: Int) = done().also { volume++ }
    override fun handleDecreaseDeviceVolume(flags: Int) = done().also { volume-- }
    override fun handlePrepare() = done()
    override fun handleRelease() = done()
}

/** Id bài trong địa chỉ mà loa nhận được. */
internal fun songId(item: MediaItem): Long = item.localConfiguration!!.uri.pathSegments.let { it[it.size - 2].toLong() }

/** Đổi giữa điện thoại và loa đúng như `CastPlayerImpl` của Media3 1.11.2, nhưng loa là giả. */
@UnstableApi
internal class FakeCast(
    private val phone: Player,
    private val transfer: CastPlayer.TransferCallback,
    val speaker: FakeSpeaker = FakeSpeaker(),
    /** Đã có phiên Cast từ trước: Media3 bắt đầu ngay ở loa và không gọi [transfer]. */
    startsOnSpeaker: Boolean = false,
) : ForwardingSimpleBasePlayer(if (startsOnSpeaker) speaker else phone) {

    fun connect() = switchTo(speaker)
    fun disconnect() = switchTo(phone)

    private fun switchTo(new: Player) {
        val old = player
        if (new === old) return
        transfer.transferState(old, new)
        if (new.playbackState == Player.STATE_IDLE) new.prepare()
        old.stop()
        setPlayer(new)
    }
}
