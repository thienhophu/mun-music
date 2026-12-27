package com.munmusic.app.lyrics

import com.munmusic.app.library.Track
import com.munmusic.app.playback.track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

private const val DAY = 24L * 60 * 60 * 1_000

@RunWith(RobolectricTestRunner::class)
class LyricsStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val asked = mutableListOf<Long>()
    private var now = System.currentTimeMillis()
    private var answer: () -> String? = { "[00:01.00]La" }

    private fun store() = LyricsStore(File(temp.root, "lyrics"), { now }) { song: Track ->
        asked += song.id
        answer()
    }

    private fun first(track: Track) = runBlocking { store().lyricsOf(track)?.lines?.first()?.text }

    @Test fun eachSongIsAskedForOnce() {
        assertEquals("La", first(track(1)))
        answer = { throw IOException("offline") }
        assertEquals("La", first(track(1)))
        assertEquals(listOf(1L), asked)
        assertThrows("another song", IOException::class.java) { first(track(2)) }
        assertThrows("another recording", IOException::class.java) { first(track(1).copy(durationMs = 1)) }
    }

    @Test fun aFailureIsNotRemembered() {
        answer = { throw IOException("offline") }
        assertThrows(IOException::class.java) { first(track(1)) }
        answer = { "[00:01.00]La" }
        assertEquals("La", first(track(1)))
    }

    @Test fun aSongWithoutLyricsIsAskedForAgainAfterAMonth() {
        answer = { null }
        assertNull(first(track(1)))
        now += 29 * DAY
        assertNull(first(track(1)))
        assertEquals(1, asked.size)
        now += 2 * DAY
        answer = { "[00:01.00]Mới" }
        assertEquals("Mới", first(track(1)))
    }
}
