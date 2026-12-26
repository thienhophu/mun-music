package com.munmusic.app.transfer

import kotlinx.coroutines.Job
import java.security.MessageDigest

private val VALID_ID = Regex("[A-Za-z0-9_-]{16,64}")

/**
 * Nhớ mã của các file đang nhận và đã lưu, để cùng một mã không bao giờ lưu thành hai file. Gọi được từ nhiều luồng.
 *
 * Trình duyệt có thể tự gửi lại một yêu cầu khi mất câu trả lời, và người dùng có thể bấm gửi lại: cả hai giữ nguyên mã.
 *
 * @param capacity số file đã lưu được nhớ; quá số này thì quên file cũ nhất.
 */
internal class UploadIds(private val capacity: Int) {
    sealed interface Claim {
        /** Người gọi được nhận file này và phải gọi [saved] hoặc [release]. */
        data object Granted : Claim
        data class Saved(val name: String) : Claim
        /** Một yêu cầu khác đang nhận file này; [finished] xong khi yêu cầu đó có kết quả. */
        class Busy(val finished: Job) : Claim
        /** Mã này thuộc về một file khác. */
        data object Mismatch : Claim
    }

    private class Receiving(val file: String, val finished: Job)
    private class SavedFile(val file: String, val name: String)

    private val receiving = HashMap<String, Receiving>()
    private val savedFiles = LinkedHashMap<String, SavedFile>()

    @Synchronized
    fun claim(id: String, path: String, total: Long): Claim {
        val file = fingerprint(path, total)
        savedFiles[id]?.let { return if (it.file == file) Claim.Saved(it.name) else Claim.Mismatch }
        receiving[id]?.let { return if (it.file == file) Claim.Busy(it.finished) else Claim.Mismatch }
        receiving[id] = Receiving(file, Job())
        return Claim.Granted
    }

    /** Gọi ngay sau khi lưu thành công, trước mọi việc có thể bị hủy. */
    @Synchronized
    fun saved(id: String, name: String) {
        val done = receiving.remove(id) ?: return
        savedFiles[id] = SavedFile(done.file, name)
        if (savedFiles.size > capacity) savedFiles.remove(savedFiles.keys.first())
        done.finished.cancel()
    }

    /** Trả mã lại sau khi file đã được dọn, để gửi lại được. Không làm gì nếu đã [saved]. */
    @Synchronized
    fun release(id: String) {
        receiving.remove(id)?.finished?.cancel()
    }

    @Synchronized
    fun savedName(id: String, path: String, total: Long): String? =
        savedFiles[id]?.takeIf { it.file == fingerprint(path, total) }?.name

    /** Chỉ giữ mã băm: đường dẫn có thể dài tới 8 KB và ta nhớ hàng nghìn file. */
    private fun fingerprint(path: String, total: Long) =
        MessageDigest.getInstance("SHA-256").digest("$total\n$path".toByteArray()).toString(Charsets.ISO_8859_1)

    companion object {
        fun isValid(id: String) = VALID_ID.matches(id)
    }
}
