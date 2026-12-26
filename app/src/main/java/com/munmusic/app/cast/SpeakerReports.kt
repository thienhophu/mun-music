package com.munmusic.app.cast

import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaStatus

/**
 * Dịch trạng thái mà loa gửi về thành các việc của [speaker]. Trình phát Cast của Media3 không báo lỗi, nên phải nghe riêng.
 */
@UnstableApi
internal class SpeakerReports(private val speaker: SpeakerPlayer) {
    private var last: Pair<Int, String?>? = null

    /** [address] là của bài mà trạng thái này nói tới. [isLoadingNext]: loa đang tự sang bài kế trong danh sách của nó. */
    fun onStatus(address: String?, state: Int, idleReason: Int, isLoadingNext: Boolean) {
        val isIdle = state == MediaStatus.PLAYER_STATE_IDLE
        if (state != MediaStatus.PLAYER_STATE_UNKNOWN) speaker.speakerHolds(address.takeUnless { isIdle })
        // Giữa hai bài, loa cũng báo là rảnh vì bài trước đã hết. Chỉ là hết thật khi nó không mở bài nào nữa.
        val isOver = isIdle && (!isLoadingNext || idleReason == MediaStatus.IDLE_REASON_ERROR)
        val report = if (isOver) idleReason to address else null
        // Loa gửi lại cùng một trạng thái nhiều lần; chỉ lần đổi mới đáng nghe.
        if (report == last) return
        last = report
        when (report?.first) {
            MediaStatus.IDLE_REASON_ERROR -> speaker.speakerFailed(address)
            MediaStatus.IDLE_REASON_FINISHED -> speaker.speakerFinished(address)
            MediaStatus.IDLE_REASON_CANCELED -> speaker.speakerStopped(address)
        }
    }
}

/** Phiên với loa [ended] kết thúc vì người nghe đã chọn loa khác. [selected] là loa đang được chọn, null khi là điện thoại. */
internal fun movesOn(ended: String?, selected: String?): Boolean = ended != null && selected != null && ended != selected
