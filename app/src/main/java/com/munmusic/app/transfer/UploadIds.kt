package com.munmusic.app.transfer

import kotlinx.coroutines.Job
import java.security.MessageDigest

private val VALID_ID = Regex("[A-Za-z0-9_-]{16,64}")

/**
 * Nhớ mã của các file đang nhận và đã lưu, để cùng một mã không bao giờ lưu thành hai file. Gọi được từ nhiều luồng.
 *
 * Trình duyệt có thể tự gửi lại một yêu cầu khi mất câu trả lời, và người dùng có thể bấm gửi lại: cả hai giữ nguyên mã.
 * Người dùng hay bấm gửi lại sau khi tắt bật server, nên một đối tượng này được dùng chung cho mọi server của app.
 *
 * @param capacity số file đã lưu được nhớ; quá số này thì quên file cũ nhất.
 */
internal class UploadIds(private val capacity: Int = 10_000) {
    sealed interface Claim {
        /** Người gọi được nhận file này và phải đưa lại đối tượng này cho [saved] hoặc [release]. */
        class Granted internal constructor(internal val id: String, internal val file: String) : Claim {
            internal val finished = Job()
        }

        /** Đã lưu. [isStillSaved] hỏi nơi lưu nên có thể chặn luồng. */
        class Saved internal constructor(
            internal val id: String,
            internal val file: String,
            val name: String,
            val isStillSaved: () -> Boolean,
        ) : Claim

        /** Một yêu cầu khác đang nhận file này; [finished] xong khi yêu cầu đó có kết quả. */
        class Busy(val finished: Job) : Claim

        /** Mã này thuộc về một file khác. */
        data object Mismatch : Claim
    }

    private val receiving = HashMap<String, Claim.Granted>()
    private val savedFiles = LinkedHashMap<String, Claim.Saved>()

    @Synchronized
    fun claim(id: String, path: String, total: Long): Claim {
        val file = fingerprint(path, total)
        savedFiles[id]?.let { return if (it.file == file) it else Claim.Mismatch }
        receiving[id]?.let { return if (it.file == file) Claim.Busy(it.finished) else Claim.Mismatch }
        return Claim.Granted(id, file).also { receiving[id] = it }
    }

    /** Gọi ngay sau khi lưu thành công, trước mọi việc có thể bị hủy. */
    @Synchronized
    fun saved(claim: Claim.Granted, name: String, isStillSaved: () -> Boolean) {
        if (!receiving.remove(claim.id, claim)) return
        savedFiles[claim.id] = Claim.Saved(claim.id, claim.file, name, isStillSaved)
        if (savedFiles.size > capacity) savedFiles.remove(savedFiles.keys.first())
        claim.finished.cancel()
    }

    /** Trả mã lại sau khi file đã được dọn, để gửi lại được. Không làm gì nếu [claim] không còn giữ mã. */
    @Synchronized
    fun release(claim: Claim.Granted) {
        if (receiving.remove(claim.id, claim)) claim.finished.cancel()
    }

    /** Quên một file đã lưu mà người dùng đã xóa, để gửi lại được. */
    @Synchronized
    fun forget(claim: Claim.Saved) {
        savedFiles.remove(claim.id, claim)
    }

    @Synchronized
    fun findSaved(id: String, path: String, total: Long): Claim.Saved? =
        savedFiles[id]?.takeIf { it.file == fingerprint(path, total) }

    /** Chỉ giữ mã băm: đường dẫn có thể dài tới 8 KB và ta nhớ hàng nghìn file. */
    private fun fingerprint(path: String, total: Long) =
        MessageDigest.getInstance("SHA-256").digest("$total\n$path".toByteArray()).toString(Charsets.ISO_8859_1)

    companion object {
        fun isValid(id: String) = VALID_ID.matches(id)
    }
}
