package com.munmusic.app.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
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
 */
@UnstableApi
class QueuePlayer(private val exo: ExoPlayer, private val random: Random = Random.Default) : ForwardingPlayer(exo) {
    private var kept: Pair<List<MediaItem>, List<Int>>? = null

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
        val order = currentTimeline.playOrder(shuffle = true).mapTo(ArrayList()) { if (it >= index) it + count else it }
        order.addAll(if (last) order.size else order.indexOf(index - 1) + 1, (index until index + count).toList())
        change()
        setOrder(order)
    }

    private fun setOrder(order: List<Int>) =
        exo.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), random.nextLong()))
}
