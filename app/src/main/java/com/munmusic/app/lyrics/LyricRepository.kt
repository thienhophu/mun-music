package com.munmusic.app.lyrics

import android.util.Log
import com.munmusic.app.library.Track
import com.munmusic.app.library.UNKNOWN_ARTIST
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Sau chừng này thì hỏi lại bài không có lyric: có thể đã có người đóng góp. */
private const val ASK_AGAIN_MS = 30L * 24 * 60 * 60 * 1_000

/** Ca sĩ thứ hai trở đi. Không cắt ở dấu gạch chéo dính liền, như AC/DC. */
private val OTHER_ARTISTS = Regex("""\s*[,;].*|\s+(?:&|/|x|feat\.?|ft\.?)\s.*""", RegexOption.IGNORE_CASE)
private val FEATURING = Regex("""\s*[(\[](?:feat|ft)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

/** Lâu hơn thì coi như không hỏi được. */
private const val MAX_WAIT_MS = 20_000L

sealed interface LyricResult {
    data class Found(val lyrics: Lyrics) : LyricResult

    /** Không có lyric chạy theo nhạc cho bài này. */
    data object None : LyricResult

    /** Không hỏi được, ví dụ mất mạng; hỏi lại sau thì có thể được. */
    data object Failed : LyricResult
}

/** Lyric của từng bài: bản đã lưu trong [dir] trước, chưa có thì hỏi [find] rồi lưu lại. */
class LyricRepository(
    private val dir: File,
    private val find: (title: String, artist: String, durationMs: Long) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val waitMs: Long = MAX_WAIT_MS,
) {
    /**
     * Yêu cầu mạng chặn luồng và không hủy được, nên chạy ở đây: nơi hỏi bỏ đi lúc nào cũng được, và sóng yếu ở bài này không
     * giữ chân bài sau.
     */
    private val requests = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))

    /** Yêu cầu đang chạy của từng bài, để không gửi cùng một tên hai lần. */
    private val running = HashMap<File, Deferred<LyricResult>>()

    /** Những gì gửi đi. Kho lyric tìm bản có đủ mọi chữ được gửi, nên tên phụ làm hụt kết quả. */
    private class Question(track: Track) {
        val title = track.title.replace(FEATURING, "").trim().ifEmpty { track.title }
        val artist = track.artist.replace(OTHER_ARTISTS, "").trim().ifEmpty { track.artist }
    }

    suspend fun load(track: Track): LyricResult {
        // Thiếu ca sĩ hay độ dài thì không biết bản nào đúng, nên cũng không gửi gì đi.
        if (track.artist.equals(UNKNOWN_ARTIST, ignoreCase = true) || track.artist.isBlank() || track.durationMs <= 0) return LyricResult.None
        withContext(Dispatchers.IO) { saved(track) }?.let { return it }
        return withTimeoutOrNull(waitMs) { request(track).await() } ?: LyricResult.Failed
    }

    private fun request(track: Track): Deferred<LyricResult> {
        val file = fileOf(track)
        return synchronized(running) {
            running.getOrPut(file) {
                requests.async {
                    try {
                        // Yêu cầu trước của bài này có thể vừa xong.
                        saved(track) ?: ask(track)
                    } finally {
                        synchronized(running) { running.remove(file) }
                    }
                }
            }
        }
    }

    private fun saved(track: Track): LyricResult? {
        val file = fileOf(track)
        return try {
            when {
                !file.exists() -> null
                file.length() > 0 -> parseLrc(file.readText())?.let(LyricResult::Found)
                now() - file.lastModified() < ASK_AGAIN_MS -> LyricResult.None
                else -> null
            }
        } catch (e: IOException) {
            Log.w("LyricRepository", "Could not read saved lyrics", e)
            null
        }
    }

    private fun ask(track: Track): LyricResult {
        val lrc = try {
            Question(track).run { find(title, artist, track.durationMs) }
        } catch (e: IOException) {
            // Chỉ ghi loại lỗi: nội dung lỗi có thể chứa địa chỉ, và trong đó có tên bài.
            Log.i("LyricRepository", "Lyrics: failed, ${e.javaClass.simpleName}")
            return LyricResult.Failed
        }
        Log.i("LyricRepository", if (lrc == null) "Lyrics: none" else "Lyrics: found")
        try {
            save(track, lrc)
        } catch (e: IOException) {
            Log.w("LyricRepository", "Could not save lyrics", e)
        }
        return lrc?.let(::parseLrc)?.let(LyricResult::Found) ?: LyricResult.None
    }

    /** [lrc] null thì nhớ là bài không có lyric, bằng một file rỗng. */
    internal fun save(track: Track, lrc: String?) {
        val file = fileOf(track)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No folder for lyrics")
        val part = File(dir, "${file.name}.part")
        part.writeText(lrc.orEmpty())
        part.setLastModified(now())
        if (!part.renameTo(file)) throw IOException("Could not keep lyrics")
    }

    /** Sửa thẻ nhạc thì thành file khác, nên bài được hỏi lại. */
    private fun fileOf(track: Track): File {
        val key = Question(track).run { "$title\n$artist\n${track.durationMs / 1_000}" }
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.lrc")
    }
}
