package com.munmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.LibraryIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lưu hàng chờ của [player] mỗi khi nó đổi, và nạp lại khi service mới bắt đầu. Android tắt service một lúc sau khi tạm
 * dừng, nên không có bản lưu thì người nghe mất hàng chờ.
 *
 * Nạp lại không bao giờ tự phát và luôn nhường lựa chọn của người dùng. Trừ [saved], mọi hàm gọi trên luồng chính.
 */
@UnstableApi
internal class QueueKeeper(
    private val player: QueuePlayer,
    private val store: QueueStore,
    private val library: Flow<LibraryIndex>,
    private val scope: CoroutineScope,
) : Player.Listener {
    /** Đọc lại chỉ khi hàng chờ đổi: chuyển bài hay tạm dừng không phải đi qua hàng nghìn bài. */
    private var items = emptyList<MediaItem>()
    private var order: List<Int>? = null
    private var queueChanged = false

    /** Đã có bài từ khi service chạy hoặc từ lần xóa hết trước. */
    private var hadQueue = false

    /** Người dùng đã tự chọn trộn bài hay lặp lại từ khi service chạy; bản lưu không được đè lên. */
    private var modesChosen = false
    private var applying = false

    /** Xe đang chờ hàng chờ được nạp, xem [showInCar]. Chỉ tính cho một lần nạp: Media3 không báo khi xe đi. */
    private var carIsWaiting = false

    private var restoring: Job? = null

    init {
        player.addListener(this)
    }

    /** Nạp hàng chờ đã lưu, tạm dừng, nếu trình phát đang trống. Chờ tới khi thư viện có bài. */
    fun restoreIfEmpty() {
        if (player.mediaItemCount > 0 || restoring?.isActive == true) return
        restoring = scope.launch(Dispatchers.Main) {
            val queue = saved(library.first { it.tracks.isNotEmpty() })
            val forCar = carIsWaiting
            carIsWaiting = false
            if (queue == null) return@launch
            if (player.mediaItemCount > 0) return@launch
            // Bấm phát lúc không có gì để phát vẫn để lại ý định phát.
            player.pause()
            expect(queue)
            // Không prepare khi chỉ có app: chưa ai bấm phát thì không mở file và không hiện thông báo.
            player.setMediaItems(queue.items, queue.index, queue.positionMs)
            if (forCar) player.prepare()
        }
    }

    /**
     * Cho xe thấy bài đang nghe dở, tạm dừng. Phải prepare: khi trình phát chưa chuẩn bị, Media3 báo cho xe là không có
     * gì để phát, và xe không mở màn hình đang phát.
     */
    fun showInCar() {
        if (player.mediaItemCount == 0) {
            carIsWaiting = true
            restoreIfEmpty()
        } else if (player.playbackState == Player.STATE_IDLE) {
            // Dừng vì lỗi thì ý định phát vẫn còn, mà vừa nối xe không được tự phát.
            player.pause()
            player.prepare()
        }
    }

    /** Hàng chờ đã lưu, chỉ gồm bài có trong [index]; null khi không có gì để nạp. Gọi từ luồng nào cũng được. */
    suspend fun saved(index: LibraryIndex): RestoredQueue? =
        store.load()?.let { withContext(Dispatchers.Default) { it.restoreFrom(index) } }

    /**
     * Gọi ngay trước khi Media3 đặt hàng chờ để phát tiếp; [queue] là bản lưu nếu dùng nó. Ném lỗi khi trong lúc đó hàng
     * chờ đã có bài: Media3 sẽ phát hàng chờ đang có thay vì đè lên.
     */
    fun resuming(queue: RestoredQueue?) {
        check(player.mediaItemCount == 0) { "The queue is no longer empty" }
        restoring?.cancel()
        carIsWaiting = false
        queue?.let(::expect)
    }

    /** Chế độ và thứ tự trộn phải có trước khi hàng chờ được đặt vào. */
    private fun expect(queue: RestoredQueue) {
        if (!modesChosen) {
            applying = true
            player.repeatMode = queue.repeatMode
            player.shuffleModeEnabled = queue.order != null
            applying = false
        }
        queue.order?.let { player.keepOrder(queue.items, it) }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
        queueChanged = true
        if (!timeline.isEmpty) hadQueue = true
        // Kể cả khi hàng chờ lại trống: người dùng vừa tự xóa, không đưa bản cũ về.
        restoring?.cancel()
        carIsWaiting = false
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        queueChanged = true
        if (!applying) modesChosen = true
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        if (!applying) modesChosen = true
    }

    /** Vị trí nhích đều khi phát không gây ra sự kiện nào trong số này. */
    override fun onEvents(player: Player, events: Player.Events) {
        val paused = events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && !player.playWhenReady
        val ended = events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED
        if (queueChanged || paused || ended || events.containsAny(*SAVED_EVENTS)) save()
    }

    /** Lưu trạng thái lúc này. Hàng chờ chưa từng có bài thì giữ nguyên bản lưu cũ, vì có thể nó chưa được nạp. */
    fun save() {
        if (queueChanged) {
            queueChanged = false
            items = List(player.mediaItemCount, player::getMediaItemAt)
            order = if (player.shuffleModeEnabled) player.currentTimeline.playOrder(shuffle = true) else null
        }
        if (items.isEmpty()) {
            if (hadQueue) store.save(QueueSnapshot(emptyList()))
            hadQueue = false
            return
        }
        // Đã phát hết thì lần sau nghe lại bài cuối từ đầu, như khi bấm phát lúc này.
        val positionMs = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        store.save(QueueSnapshot(items, player.currentMediaItemIndex, positionMs, order, player.repeatMode))
    }

    private companion object {
        val SAVED_EVENTS = intArrayOf(
            Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_REPEAT_MODE_CHANGED,
        )
    }
}
