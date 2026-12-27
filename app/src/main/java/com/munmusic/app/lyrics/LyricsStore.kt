package com.munmusic.app.lyrics

import android.util.Log
import com.munmusic.app.library.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** LRCLIB được bổ sung dần, nên bài không có lời thì lâu lâu hỏi lại. */
private const val ASK_AGAIN_MS = 30L * 24 * 60 * 60 * 1_000

/** Bấm qua nhanh nhiều bài thì không hỏi cho từng bài. */
private const val SETTLE_MS = 500L

/** Lời đã tải, mỗi bài một file trong [folder]; file trống là LRCLIB không có. Mỗi bài chỉ hỏi [find] một lần. */
class LyricsStore(
    private val folder: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val find: suspend (Track) -> String?,
) {
    /** Lời của [track], hoặc null khi không có. Chưa lưu mà không hỏi được thì ném [IOException]. */
    suspend fun lyricsOf(track: Track): Lyrics? {
        val file = File(folder, fileName(track))
        val saved = withContext(Dispatchers.IO) { read(file) }
        if (saved != null) return parseLrc(saved)
        delay(SETTLE_MS)
        val found = find(track).orEmpty()
        withContext(Dispatchers.IO) { write(file, found) }
        return parseLrc(found)
    }

    private fun read(file: File): String? = try {
        when {
            !file.exists() -> null
            file.length() == 0L && now() - file.lastModified() > ASK_AGAIN_MS -> null
            else -> file.readText()
        }
    } catch (e: IOException) {
        Log.w("LyricsStore", "Ignored unreadable lyrics", e)
        null
    }

    /** Ghi ra file tạm rồi đổi tên, để file dở không bị coi là lời. Không ghi được thì chỉ là lần sau tải lại. */
    private fun write(file: File, text: String) {
        try {
            folder.mkdirs()
            val unfinished = File.createTempFile("lyrics", null, folder)
            unfinished.writeText(text)
            if (!unfinished.renameTo(file)) unfinished.delete()
        } catch (e: IOException) {
            Log.w("LyricsStore", "Could not save lyrics", e)
        }
    }

    /** Theo nội dung chứ không theo id: file bị thay bằng bản thu khác thì phải tìm lời khác. */
    private fun fileName(track: Track): String =
        MessageDigest.getInstance("SHA-256")
            .digest("${track.title}\n${track.artist}\n${track.durationMs}".toByteArray())
            .joinToString("") { "%02x".format(it) } + ".lrc"
}
