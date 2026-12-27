package com.munmusic.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsTest {
    private fun lines(text: String) = parseLrc(text)?.lines?.map { it.startMs to it.text }

    @Test fun linesGetTheirTimes() {
        assertEquals(
            listOf(1_000L to "Một", 62_340L to "Hai", 63_005L to "Ba", 64_000L to "Bốn"),
            lines("[ti:Tên bài]\r\n[00:01.00] Một\r\n[01:02.34]Hai\n[01:03.005]Ba\n[1:04]  Bốn  \nkhông có giờ\n"),
        )
    }

    @Test fun aRepeatedLineIsPutInOrder() {
        assertEquals(listOf(1_000L to "La", 2_000L to "Đi", 3_000L to "La"), lines("[00:01.00][00:03.00]La\n[00:02.00]Đi"))
    }

    @Test fun offsetAndWordTimesAreHandled() {
        assertEquals(listOf(500L to "Xin chào"), lines("[offset:+500]\n[00:01.00]<00:01.00>Xin <00:01.50>chào"))
        assertEquals(listOf(0L to "A"), lines("[offset:5000]\n[00:01.00]A"))
    }

    @Test fun textWithoutUsableLinesIsNoLyrics() {
        for (text in listOf("", "chỉ có chữ", "[00:01.00]\n[00:02.00] ", "[ar:Ca sĩ]", "[99999:00]x")) assertNull(text, parseLrc(text))
    }

    @Test fun theLineBeingSungAndTheNextOneAreShown() {
        val lyrics = parseLrc("[00:01.00]Một\n[00:02.00]\n[00:05.00]Hai\n[00:06.00]Ba")!!
        fun at(ms: Long) = LyricsNow.Following(lyrics, lyrics.indexAt(ms)).shown()
        assertNull("before the first line", at(999))
        assertEquals("skips the instrumental part", ShownLyric("Một", "Hai"), at(1_000))
        assertNull("instrumental", at(2_000))
        assertEquals(ShownLyric("Hai", "Ba"), at(5_999))
        assertEquals(ShownLyric("Ba", null), at(600_000))
        for (now in listOf(LyricsNow.NoSong, LyricsNow.Loading, LyricsNow.Failed, LyricsNow.Missing)) assertNull(now.shown())
    }
}
