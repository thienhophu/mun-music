package com.munmusic.app.transfer

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

val SUPPORTED_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")

private const val MAX_NAME_BYTES = 200
private const val MAX_FOLDERS = 8

/** Ký tự đổi chiều chữ: có thể làm tên hiện ra khác tên thật, ví dụ giấu đuôi file. */
private val BIDI = Regex("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

/** Ký tự điều khiển, ngắt dòng, nửa ký tự lẻ và các ký tự mà bộ nhớ Android hoặc Windows không nhận. */
private val UNSAFE = Regex("[\\p{Cc}\\p{Cs}\\u2028\\u2029:*?\"<>|]")

private val WINDOWS_DEVICE = Regex("(?i)con|prn|aux|nul|conin\\$|conout\\$|(com|lpt)[0-9¹²³]")

/** Đường dẫn đã làm sạch. [extension] viết thường, không có dấu chấm. */
data class UploadPath(val folders: List<String>, val fileName: String, val extension: String)

/**
 * Làm sạch đường dẫn do trình duyệt gửi, [raw] đã giải mã URL đúng một lần. Dấu `%` còn lại là chữ bình thường.
 *
 * Đoạn cuối là file; các đoạn trước là thư mục, chỉ giữ 8 cấp đầu. Đoạn rỗng, `.` và `..` bị bỏ
 * nên kết quả luôn nằm dưới thư mục nhạc. Trả null nếu đuôi không hỗ trợ hoặc tên rỗng.
 */
fun parseUploadPath(raw: String): UploadPath? {
    val parts = raw.split('/', '\\')
    val name = clean(parts.last())
    val extension = name.substringAfterLast('.', "")
    if (extension.lowercase(Locale.ROOT) !in SUPPORTED_EXTENSIONS) return null
    val stem = shorten(clean(name.substringBeforeLast('.')), MAX_NAME_BYTES - extension.length - 1)
    if (stem.isEmpty()) return null
    val folders = parts.dropLast(1).asSequence()
        .map { shorten(clean(it), MAX_NAME_BYTES) }
        .filter { it.isNotEmpty() }
        .take(MAX_FOLDERS)
        .toList()
    return UploadPath(folders, "$stem.$extension", extension.lowercase(Locale.ROOT))
}

private fun clean(part: String): String {
    val safe = Normalizer.normalize(part, Normalizer.Form.NFC).replace(BIDI, "").replace(UNSAFE, "_")
    val name = safe.trim(::isDotOrSpace)
    // Windows hiểu CON, NUL... là thiết bị dù có đuôi gì; thêm "_" để chép nhạc sang máy tính vẫn được.
    val base = name.substringBefore('.')
    return if (WINDOWS_DEVICE.matches(base.trimEnd())) base.trimEnd() + "_" + name.drop(base.length) else name
}

private fun isDotOrSpace(c: Char) = c == '.' || c.isWhitespace()

/** Cắt còn tối đa [maxBytes] byte UTF-8, chỉ cắt giữa hai chữ. */
private fun shorten(name: String, maxBytes: Int): String {
    if (name.toByteArray().size <= maxBytes) return name
    val letters = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(name) }
    var end = 0
    var bytes = 0
    while (true) {
        val next = letters.next()
        if (next == BreakIterator.DONE) break
        bytes += name.substring(end, next).toByteArray().size
        if (bytes > maxBytes) break
        end = next
    }
    // Một chữ mang quá nhiều dấu rời, dài hơn cả giới hạn: đành cắt bớt dấu. Một ký tự Unicode tối đa 4 byte.
    if (end == 0) end = name.offsetByCodePoints(0, minOf(maxBytes / 4, name.codePointCount(0, name.length)))
    return name.take(end).trimEnd(::isDotOrSpace)
}
