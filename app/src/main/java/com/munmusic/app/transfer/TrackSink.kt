package com.munmusic.app.transfer

import java.io.OutputStream

/** Nơi lưu nhạc nhận được. Server gọi từ nhiều luồng cùng lúc, nên phải an toàn với nhiều luồng. */
interface TrackSink {
    /** Số byte còn trống lúc này, đã trừ phần các file đang nhận đã ghi. */
    fun freeBytes(): Long

    /** Mở chỗ ghi cho một file mới. File chưa được hiện trong thư viện cho tới [PendingTrack.commit]. */
    fun create(path: UploadPath): PendingTrack
}

/**
 * Một file đang nhận. Server luôn đóng [output] trước, rồi kết thúc bằng đúng một [commit] thành công hoặc một [abort].
 * Nếu [commit] ném lỗi thì file coi như chưa lưu và server gọi tiếp [abort] để dọn.
 */
interface PendingTrack {
    val output: OutputStream

    /** Đưa file vào thư viện và trả tên cuối cùng (có thể khác tên gửi lên nếu bị trùng). */
    fun commit(): String

    /** Xóa phần đã ghi. */
    fun abort()

    /**
     * Sau khi [commit] thành công: file có còn trong máy không, hay người dùng đã xóa. Có thể được gọi rất lâu sau đó,
     * cả khi server đã dừng.
     */
    fun isStillSaved(): Boolean = true
}
