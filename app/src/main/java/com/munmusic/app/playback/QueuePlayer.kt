package com.munmusic.app.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.munmusic.app.lyrics.ShownLyric
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.random.Random

/** Vị trí các bài theo thứ tự sẽ phát, từ đầu tới cuối hàng chờ. */
internal fun Timeline.playOrder(shuffle: Boolean): List<Int> = buildList(windowCount) {
    var i = getFirstWindowIndex(shuffle)
    while (i >= 0) {
        add(i)
        i = getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
    }
}

/**
 * ExoPlayer với thứ tự trộn bài theo ý người nghe. Mặc định của ExoPlayer chèn bài mới vào chỗ ngẫu nhiên,
 * và có thể đặt bài đang phát ở giữa, khiến các bài đứng trước nó không bao giờ được phát.
 *
 * - Bật trộn bài hoặc mở hàng chờ mới: bài đang phát đứng đầu, các bài khác xáo trộn phía sau.
 * - Thêm bài có vị trí: phát ngay sau bài đứng trước nó trong danh sách.
 * - Thêm bài không vị trí: phát cuối cùng.
 * - Nạp lại hàng chờ đã lưu: giữ thứ tự trộn cũ, xem [keepOrder].
 *
 * [exo] giữ hàng chờ và thứ tự trộn; [player] là nơi nhận lệnh, có thể đang phát ra loa từ hàng chờ đó.
 *
 * [lyric] thay tên bài và ca sĩ ở mọi nơi vẽ theo trình phát: xe, thông báo, màn hình khóa. Giao diện trong app đọc từ bài
 * trong hàng chờ nên không đổi.
 *
 * Nút bài sau và bài trước trên xe, tai nghe và thông báo luôn được nhận khi có hàng chờ, xem [seekToNext].
 */
@UnstableApi
class QueuePlayer(private val player: Player, private val exo: ExoPlayer, private val random: Random = Random.Default) :
    ForwardingPlayer(player) {
    constructor(exo: ExoPlayer, random: Random = Random.Default) : this(exo, exo, random)

    private var kept: Pair<List<MediaItem>, List<Int>>? = null

    /** Nơi nghe đăng ký qua lớp này. */
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    internal var lyric: ShownLyric? = null
        set(value) {
            if (field == value) return
            field = value
            tellMetadata()
        }

    /** ExoPlayer báo danh sách lệnh và tên bài của riêng nó. Đứng sau cùng để báo lại cho đúng. */
    private val corrector = object : Player.Listener {
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            val all = getAvailableCommands()
            if (all != availableCommands) listeners.forEach { it.onAvailableCommandsChanged(all) }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (lyric != null) tellMetadata()
        }
    }

    override fun addListener(listener: Player.Listener) {
        player.removeListener(corrector)
        super.addListener(listener)
        listeners += listener
        player.addListener(corrector)
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners -= listener
    }

    private fun tellMetadata() {
        val shown = mediaMetadata
        listeners.forEach { it.onMediaMetadataChanged(shown) }
    }

    /** Ở câu cuối không có câu kế tiếp, nên dòng dưới trở lại là tên bài. */
    override fun getMediaMetadata(): MediaMetadata {
        val song = super.getMediaMetadata()
        val lyric = lyric ?: return song
        return song.buildUpon().setTitle(lyric.line).setArtist(lyric.next ?: song.title).build()
    }

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().addIf(Player.COMMAND_SEEK_TO_NEXT, mediaItemCount > 0).build()

    override fun isCommandAvailable(command: Int): Boolean =
        super.isCommandAvailable(command) || (command == Player.COMMAND_SEEK_TO_NEXT && mediaItemCount > 0)

    /**
     * Ở bài cuối, không lặp lại, thì về bài đầu theo thứ tự phát. ExoPlayer bỏ qua lệnh này và báo là không có nút, nên
     * trên xe nút biến mất hoặc bấm không có gì xảy ra.
     */
    override fun seekToNext() {
        if (hasNextMediaItem() || mediaItemCount == 0) {
            super.seekToNext()
        } else {
            seekToDefaultPosition(currentTimeline.getFirstWindowIndex(shuffleModeEnabled))
        }
        prepareIfStopped()
    }

    /** Đã nghe quá 3 giây, hoặc đang ở bài đầu, thì về đầu bài: ExoPlayer đã làm sẵn. */
    override fun seekToPrevious() {
        super.seekToPrevious()
        prepareIfStopped()
    }

    override fun setShuffleModeEnabled(enabled: Boolean) {
        if (enabled && !shuffleModeEnabled) shuffleAfterCurrent()
        super.setShuffleModeEnabled(enabled)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) =
        newQueue(mediaItems) { super.setMediaItems(mediaItems) }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) =
        newQueue(mediaItems) { super.setMediaItems(mediaItems, resetPosition) }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
        newQueue(mediaItems) { super.setMediaItems(mediaItems, startIndex, startPositionMs) }

    override fun addMediaItem(mediaItem: MediaItem) = addMediaItems(listOf(mediaItem))

    override fun addMediaItem(index: Int, mediaItem: MediaItem) = addMediaItems(index, listOf(mediaItem))

    override fun addMediaItems(mediaItems: List<MediaItem>) = insert(mediaItemCount, mediaItems.size, last = true) {
        super.addMediaItems(mediaItems)
    }

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) =
        insert(index.coerceAtMost(mediaItemCount), mediaItems.size, last = false) {
            super.addMediaItems(index, mediaItems)
        }

    /** Lần tới hàng chờ được đặt thành đúng [mediaItems] thì dùng lại thứ tự trộn [order], không xáo mới. */
    internal fun keepOrder(mediaItems: List<MediaItem>, order: List<Int>) {
        kept = mediaItems to order
    }

    private inline fun newQueue(mediaItems: List<MediaItem>, change: () -> Unit) {
        val order = kept?.takeIf { it.first == mediaItems }?.second
        kept = null
        change()
        if (!shuffleModeEnabled) return
        if (order != null) setOrder(order) else shuffleAfterCurrent()
    }

    private fun shuffleAfterCurrent() {
        if (mediaItemCount == 0) return
        val current = currentMediaItemIndex
        setOrder(listOf(current) + (0 until mediaItemCount).filter { it != current }.shuffled(random))
    }

    private inline fun insert(index: Int, count: Int, last: Boolean, change: () -> Unit) {
        if (!shuffleModeEnabled) return change()
        val order = exo.currentTimeline.playOrder(shuffle = true).mapTo(ArrayList()) { if (it >= index) it + count else it }
        order.addAll(if (last) order.size else order.indexOf(index - 1) + 1, (index until index + count).toList())
        change()
        setOrder(order)
    }

    private fun setOrder(order: List<Int>) =
        exo.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), random.nextLong()))
}

/** Trình phát dừng hẳn sau khi cả hàng chờ lỗi, hoặc hàng chờ vừa nạp chưa mở file; chọn bài khác thì phải chuẩn bị. */
internal fun Player.prepareIfStopped() {
    if (playbackState == Player.STATE_IDLE && mediaItemCount > 0) prepare()
}
