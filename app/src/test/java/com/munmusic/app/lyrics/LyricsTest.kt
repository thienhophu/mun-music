package com.munmusic.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Nghỉ dài sau B, câu C cách D nửa phút, nghỉ hai giây sau D. */
internal const val SONG = "[00:10]A\n[00:14]B\n[00:18]\n[00:30]C\n[01:00]D\n[01:03]\n[01:05]E"

class LyricsTest {
    private val song = parseLrc(SONG)!!

    private fun parsed(text: String) = parseLrc(text)?.lines?.map { it.startMs to it.text }

    @Test fun readsEveryFormOfTimestamp() = assertEquals(
        listOf(1_000L to "A", 2_500L to "B", 3_125L to "C", 60_000L to "A"),
        parsed("\uFEFF[ar:X]\r\n[00:01.00][01:00.00] A\r\n[00:02.5]B\r\n[00:03.125]C\r\nno time\r\n"),
    )

    @Test fun wordTimesAreRemoved() = assertEquals(listOf(1_000L to "one two"), parsed("[00:01.00]<00:01.00>one <00:01.50>two"))

    @Test fun aPositiveOffsetShowsLinesEarlier() = assertEquals(listOf(500L to "A"), parsed("[offset:+500]\n[00:01.00]A"))

    /** Lời gốc rồi lời dịch. */
    @Test fun theFirstOfTwoLinesAtOneTimeWins() = assertEquals(listOf(1_000L to "gốc"), parsed("[00:01.00]gốc\n[00:01.00]dịch"))

    @Test fun textWithoutTimesIsNotSynced() {
        assertNull(parseLrc("A\nB"))
        assertNull(parseLrc("[00:01.00]\n[ti:X]"))
        assertNull(parseLrc(""))
    }

    @Test fun hugeNumbersAreNotTimes() = assertNull(parseLrc("[99999999999999999999:00]A"))

    @Test fun linesFollowThePosition() {
        assertEquals(LyricMoment(null, null, listOf("A", "B", "C", "D", "E"), 10_000), song.at(0))
        assertEquals(LyricMoment("A", "B", listOf("B", "C", "D", "E"), 14_000), song.at(10_000))
        assertEquals("a long rest after B", LyricMoment("B", null, listOf("C", "D", "E"), 18_000), song.at(17_999))
        assertEquals(LyricMoment(null, null, listOf("C", "D", "E"), 30_000), song.at(18_000))
        assertEquals("the next line is 30 seconds away", LyricMoment("C", null, listOf("D", "E"), 40_000), song.at(39_999))
        assertEquals(LyricMoment(null, null, listOf("D", "E"), 60_000), song.at(40_000))
        assertEquals("a 2 second rest does not flicker", LyricMoment("D", "E", listOf("E"), 65_000), song.at(64_000))
        assertEquals(LyricMoment("E", null, emptyList(), 75_000), song.at(65_000))
        assertEquals(LyricMoment(null, null, emptyList(), null), song.at(75_000))
    }

    private fun lines(current: String?, next: String?) = LyricMoment(current, next, emptyList(), null).twoLines()

    @Test fun aLongLineTakesBothRows() {
        assertEquals("A" to "B", lines("A", "B"))
        assertEquals("A" to "", lines("A", null))
        assertNull(lines(null, null))
        assertEquals(
            "Anh chạy xe qua con đường" to "ngày xưa mình từng đi qua",
            lines("Anh chạy xe qua con đường ngày xưa mình từng đi qua", "B"),
        )
        val words = "một hai ba bốn năm sáu bảy tám chín mười một hai ba bốn năm sáu bảy tám"
        assertEquals("the second row holds about 28 letters", "hai ba bốn năm sáu bảy tám", lines(words, null)!!.second)
        assertEquals("nowhere to cut", "x".repeat(50) to "B", lines("x".repeat(50), "B"))
    }
}
