package com.munmusic.app.lyrics

import android.net.Uri
import com.munmusic.app.library.Track
import com.munmusic.app.library.UNKNOWN_ARTIST
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

private const val TIMEOUT_MS = 15_000

/** Tối đa 20 kết quả, mỗi cái vài KB. */
private const val MAX_BYTES = 2_000_000

/** Lệch hơn mức này thì là bản thu khác, lời sẽ chạy sai chỗ. */
private const val SAME_SONG_MS = 2_000

/**
 * Hỏi lời của LRCLIB. Đây là chỗ duy nhất trong app gọi ra internet, và chỉ gửi tên bài cùng ca sĩ: độ dài bài được so ở
 * đây, không gửi đi.
 */
class LrcLib(private val address: String = "https://lrclib.net") {
    /** Lời dạng LRC của [track], hoặc null khi LRCLIB không có. Không hỏi được thì ném [IOException]. */
    suspend fun find(track: Track): String? {
        if (track.artist.isBlank() || track.artist == UNKNOWN_ARTIST) return null
        val url = Uri.parse("$address/api/search").buildUpon()
            .appendQueryParameter("track_name", track.title)
            .appendQueryParameter("artist_name", track.artist)
            .build()
        return withContext(Dispatchers.IO) { pickLyrics(get(url.toString()), track.durationMs) }
    }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // Mặc định Android gửi kèm tên máy và phiên bản hệ điều hành.
            connection.setRequestProperty("User-Agent", "Android music player")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("LRCLIB answered ${connection.responseCode}")
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            connection.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    bytes.write(buffer, 0, read)
                    if (bytes.size() > MAX_BYTES) throw IOException("LRCLIB sent too much")
                }
            }
            return bytes.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }
}

/** Lời có mốc thời gian của bản thu dài gần [durationMs] nhất trong câu trả lời [json]. */
internal fun pickLyrics(json: String, durationMs: Long): String? {
    val results = try {
        JSONArray(json)
    } catch (e: JSONException) {
        throw IOException("LRCLIB sent something else", e)
    }
    return (0 until results.length()).mapNotNull(results::optJSONObject)
        .filter { !it.isNull("syncedLyrics") && parseLrc(it.optString("syncedLyrics")) != null }
        .map { abs(it.optDouble("duration", 0.0) * 1_000 - durationMs) to it.getString("syncedLyrics") }
        .filter { (difference, _) -> difference <= SAME_SONG_MS }
        .minByOrNull { (difference, _) -> difference }
        ?.second
}
