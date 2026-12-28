package com.munmusic.app.lyrics

import org.json.JSONArray
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlin.math.abs

private const val TIMEOUT_MS = 10_000
private const val MAX_BYTES = 2_000_000

/** Lệch hơn thì là bản khác, ví dụ remix hay live, và lời sẽ chạy sai nhịp. */
private const val MAX_DIFFERENCE_MS = 3_000.0

/** Kho lyric miễn phí lrclib.net. Chỉ gửi tên bài và ca sĩ; độ dài được so ngay tại đây. */
class LrcLib(private val baseUrl: String = "https://lrclib.net") {
    /**
     * Chữ LRC của bản khớp nhất, hoặc null khi không có bản nào khớp. Chặn luồng gọi.
     *
     * @throws IOException khi không hỏi được, hoặc câu trả lời không đọc được.
     */
    fun find(title: String, artist: String, durationMs: Long): String? {
        val query = "track_name=${encode(title)}&artist_name=${encode(artist)}"
        val connection = URI("$baseUrl/api/search?$query").toURL().openConnection() as HttpURLConnection
        val records = try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // Không đặt thì Android gửi cả đời máy và phiên bản hệ điều hành.
            connection.setRequestProperty("User-Agent", "MunMusic")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("LRCLIB answered ${connection.responseCode}")
            JSONArray(connection.inputStream.use { it.readText() })
        } catch (e: JSONException) {
            throw IOException("Unreadable answer from LRCLIB", e)
        } finally {
            connection.disconnect()
        }
        return (0 until records.length()).mapNotNull(records::optJSONObject)
            .filter { !it.optBoolean("instrumental") && !it.isNull("syncedLyrics") }
            .map { abs(it.optDouble("duration") * 1_000 - durationMs) to it.optString("syncedLyrics") }
            .filter { (difference, lrc) -> difference <= MAX_DIFFERENCE_MS && parseLrc(lrc) != null }
            .minByOrNull { (difference, _) -> difference }?.second
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun InputStream.readText(): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val count = read(buffer)
            if (count < 0) return bytes.toString("UTF-8")
            bytes.write(buffer, 0, count)
            if (bytes.size() > MAX_BYTES) throw IOException("The answer from LRCLIB is too long")
        }
    }
}
