package com.munmusic.app.lyrics

import kotlin.math.abs

/** Câu dài hơn thì chiếm cả hai dòng chữ trên xe. */
private const val LONG_LINE = 40

/** Thẻ nhạc hẹp cho dòng trên xuống hàng, nhưng cắt cụt dòng dưới nếu dài hơn chừng này. */
private const val SECOND_ROW = 28

/** Nghỉ ngắn hơn thì giữ câu cũ, để chữ không nháy. */
private const val SHORT_REST_MS = 4_000L

/** Câu kế xa hơn mức này thì câu đang hiện chỉ ở lại [HOLD_MS]. */
private const val LONG_WAIT_MS = 15_000L
private const val HOLD_MS = 10_000L

private val TIME = Regex("""\[(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?\]""")
private val WORD_TIME = Regex("""<\d{1,4}:\d{1,2}(?:[.:]\d{1,3})?>""")
private val OFFSET = Regex("""\[offset:\s*([+-]?\d{1,7})\s*\]""", RegexOption.IGNORE_CASE)

/** [text] trống là đoạn nghỉ. */
data class LyricLine(val startMs: Long, val text: String)

/**
 * Những gì hiện ở một vị trí phát. [current] null khi đang nghỉ. [next] chỉ có khi nó nối liền câu này. [upcoming] không
 * gồm [current]. [nextChangeMs] là vị trí mà những điều trên đổi, null khi không còn gì đổi.
 */
data class LyricMoment(val current: String?, val next: String?, val upcoming: List<String>, val nextChangeMs: Long?)

/** Lời có mốc thời gian. [lines] đã sắp theo thời gian, mỗi mốc một dòng. */
class Lyrics(val lines: List<LyricLine>) {
    private class Sung(val startMs: Long, val endMs: Long, val text: String)

    private val sung = lines.indices.filter { lines[it].text.isNotEmpty() }.map { Sung(lines[it].startMs, endOf(it), lines[it].text) }

    private fun endOf(i: Int): Long {
        val line = lines[i]
        val following = lines.getOrNull(i + 1) ?: return line.startMs + HOLD_MS
        if (following.text.isNotEmpty()) {
            return if (following.startMs - line.startMs > LONG_WAIT_MS) line.startMs + HOLD_MS else following.startMs
        }
        val next = lines.subList(i + 1, lines.size).firstOrNull { it.text.isNotEmpty() }
        return if (next != null && next.startMs - following.startMs < SHORT_REST_MS) next.startMs else following.startMs
    }

    fun at(positionMs: Long): LyricMoment {
        val i = sung.indexOfLast { it.startMs <= positionMs }
        val current = sung.getOrNull(i)?.takeIf { positionMs < it.endMs }
        val next = sung.getOrNull(i + 1)
        return LyricMoment(
            current = current?.text,
            next = next?.text?.takeIf { next.startMs == current?.endMs },
            upcoming = sung.drop(i + 1).map { it.text },
            nextChangeMs = current?.endMs ?: next?.startMs,
        )
    }
}

/** Đọc định dạng LRC; null khi không có câu nào có mốc thời gian. */
fun parseLrc(text: String): Lyrics? {
    val offset = OFFSET.find(text)?.groupValues?.get(1)?.toLong() ?: 0
    val lines = text.removePrefix("\uFEFF").lines().flatMap { raw ->
        var rest = raw.trim()
        val starts = mutableListOf<Long>()
        while (true) {
            val time = TIME.matchAt(rest, 0) ?: break
            val (minutes, seconds, fraction) = time.destructured
            starts += (minutes.toLong() * 60 + seconds.toLong()) * 1_000 + fraction.padEnd(3, '0').toLong()
            rest = rest.substring(time.range.last + 1).trimStart()
        }
        val words = rest.replace(WORD_TIME, "").trim()
        starts.map { LyricLine((it - offset).coerceAtLeast(0), words) }
    }
    if (lines.all { it.text.isEmpty() }) return null
    return Lyrics(
        lines.groupBy { it.startMs }.toSortedMap().values.map { same -> same.firstOrNull { it.text.isNotEmpty() } ?: same.first() },
    )
}

/** Hai dòng chữ trên xe, hoặc null khi đang nghỉ. */
fun LyricMoment.twoLines(): Pair<String, String>? {
    val line = current ?: return null
    val spaces = if (line.length > LONG_LINE) line.indices.filter { line[it] == ' ' } else emptyList()
    val cut = spaces.filter { line.length - it - 1 <= SECOND_ROW }.ifEmpty { spaces }.minByOrNull { abs(it - line.length / 2) }
    return if (cut == null) line to next.orEmpty() else line.take(cut) to line.drop(cut + 1)
}
