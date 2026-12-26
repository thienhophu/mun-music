package com.munmusic.app.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** false khi số lỗi liên tiếp đã bằng cả hàng chờ, để không quay vòng mãi qua các file hỏng. */
fun shouldSkip(consecutiveErrors: Int, queueSize: Int): Boolean = consecutiveErrors < queueSize

/** Gặp bài không phát được thì chuyển bài kế và báo qua [report]; hết bài để thử thì dừng. */
@UnstableApi
class BadTrackSkipper(
    private val player: Player,
    /** Số lỗi liên tiếp tối đa, khi nó nhỏ hơn hàng chờ. */
    private val limit: () -> Int = { Int.MAX_VALUE },
    private val report: (title: String, skipped: Boolean) -> Unit,
) : Player.Listener {
    private var errors = 0

    /** Gọi khi âm thanh thật sự ra loa, hoặc chip offload đã nhận. "Sẵn sàng" chưa đủ: file hỏng vẫn tới được đó. */
    fun onTrackAudible() {
        errors = 0
    }

    /**
     * Dưới offload, [onTrackAudible] có thể trễ vì luồng phát ngủ trước khi thấy vị trí nhích. Nó chỉ ngủ khi đang
     * phát và bộ đệm của chip đã đầy, tức chip đã nhận bài này; file thiếu hay không đọc được không tới được đó.
     */
    fun offloadListener() = object : ExoPlayer.AudioOffloadListener {
        override fun onSleepingForOffloadChanged(isSleepingForOffload: Boolean) {
            if (isSleepingForOffload) onTrackAudible()
        }
    }

    /** Hàng chờ mới hoặc vừa được sửa thì tính lại từ đầu, không mang theo lỗi của hàng chờ cũ. */
    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) errors = 0
    }

    override fun onPlayerError(error: PlaybackException) {
        errors++
        val title = player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
        val next = player.nextMediaItemIndex
        val skip = next != C.INDEX_UNSET && shouldSkip(errors, minOf(player.mediaItemCount, limit()))
        report(title, skip)
        if (skip) {
            player.seekToDefaultPosition(next)
            player.prepare()
        } else {
            errors = 0
        }
    }
}
