package com.munmusic.app.lyrics

/** Một câu hát. [text] trống là đoạn dạo nhạc. */
data class LyricLine(val startMs: Long, val text: String)

/** Lời có mốc thời gian, [lines] xếp theo giờ và có ít nhất một câu có chữ. */
class Lyrics(val lines: List<LyricLine>) {
    /** Câu đang hát ở [positionMs], hoặc -1 khi chưa tới câu đầu. */
    fun indexAt(positionMs: Long): Int = lines.indexOfLast { it.startMs <= positionMs }

    /** Tối đa [count] câu có chữ kể từ câu [from]. */
    fun sungFrom(from: Int, count: Int): List<IndexedValue<LyricLine>> =
        lines.withIndex().drop(from.coerceAtLeast(0)).filter { it.value.text.isNotEmpty() }.take(count)
}

private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val WORD_STAMP = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
private val OFFSET = Regex("""\[offset:\s*([+-]?\d{1,6})\s*]""", RegexOption.IGNORE_CASE)

/** Đọc lời dạng LRC. Dòng không có mốc thời gian thì bỏ; không có câu nào dùng được thì null. */
fun parseLrc(text: String): Lyrics? {
    // Theo quy ước của LRC, số dương là lời hiện sớm hơn.
    val offset = OFFSET.find(text)?.groupValues?.get(1)?.toLong() ?: 0
    val lines = text.lineSequence().flatMap { raw ->
        val line = raw.trim()
        // Một câu hát lại nhiều lần có thể mang nhiều mốc ở đầu dòng.
        val stamps = ArrayList<Long>()
        var end = 0
        while (true) {
            val stamp = STAMP.matchAt(line, end) ?: break
            stamps += stamp.toMs()
            end = stamp.range.last + 1
        }
        val words = line.substring(end).replace(WORD_STAMP, "").trim()
        stamps.map { LyricLine((it - offset).coerceAtLeast(0), words) }
    }.sortedBy { it.startMs }.toList()
    return if (lines.any { it.text.isNotEmpty() }) Lyrics(lines) else null
}

private fun MatchResult.toMs(): Long {
    val (minutes, seconds, fraction) = destructured
    return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()
}
