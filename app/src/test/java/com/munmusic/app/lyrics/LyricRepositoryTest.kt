package com.munmusic.app.lyrics

import com.munmusic.app.lyrics.LyricResult.Failed
import com.munmusic.app.lyrics.LyricResult.Found
import com.munmusic.app.lyrics.LyricResult.None
import com.munmusic.app.playback.track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.days

@RunWith(RobolectricTestRunner::class)
class LyricRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir by lazy { File(folder.root, "lyrics") }
    private var asked = 0
    private var question: Pair<String, String>? = null
    private var offline = false
    private var lrc: String? = "[00:01]A"
    private var clock = System.currentTimeMillis()
    private val repo by lazy { newRepo() }

    private fun newRepo(dir: File = this.dir) = LyricRepository(
        dir,
        { title, artist, _ ->
            question = title to artist
            asked++
            if (offline) throw IOException("offline") else lrc
        },
        { clock },
    )

    @Test fun aSongIsAskedForOnce() = runBlocking {
        assertEquals("A", (repo.load(track(1)) as Found).lyrics.lines.single().text)
        offline = true
        assertTrue("still there after the app restarts", newRepo().load(track(1)) is Found)
        assertEquals(1, asked)
    }

    @Test fun noLyricsIsRememberedForThirtyDays() = runBlocking {
        lrc = null
        repeat(2) { assertEquals(None, repo.load(track(1))) }
        clock += 29.days.inWholeMilliseconds
        assertEquals(None, repo.load(track(1)))
        assertEquals(1, asked)
        clock += 2.days.inWholeMilliseconds
        repo.load(track(1))
        assertEquals(2, asked)
    }

    @Test fun aNetworkErrorIsNotRemembered() = runBlocking {
        offline = true
        assertEquals(Failed, repo.load(track(1)))
        offline = false
        assertTrue(repo.load(track(1)) is Found)
    }

    @Test fun songsThatCannotBeMatchedAreNotSent() = runBlocking {
        assertEquals(None, repo.load(track(1).copy(artist = "Unknown artist")))
        assertEquals(None, repo.load(track(2).copy(durationMs = 0)))
        assertEquals(0, asked)
    }

    @Test fun onlyTheFirstArtistAndThePlainTitleAreSent() = runBlocking {
        fun sent(title: String, artist: String) = runBlocking { repo.load(track(1).copy(title = title, artist = artist)) }.let { question }
        assertEquals("Ở Lại Đây" to "Gill", sent("Ở Lại Đây", "Gill,   Yang"))
        assertEquals("T" to "A", sent("T (feat. B)", "A ft. B"))
        assertEquals("T (Remix)" to "A", sent("T [ft. C & D] (Remix)", "A & B"))
        assertEquals("T" to "AC/DC", sent("T", "AC/DC"))
        assertEquals("U" to "A", sent("U", "A / B"))
        assertEquals("(feat. B)" to ", B", sent("(feat. B)", ", B"))
    }

    @Test fun editedTagsAreAskedForAgain() = runBlocking {
        repo.load(track(1))
        repo.load(track(1).copy(title = "Other"))
        assertEquals(2, asked)
    }

    @Test fun aDamagedFileIsReplaced() = runBlocking {
        repo.load(track(1))
        dir.listFiles()!!.single().writeText("rubbish")
        assertTrue(repo.load(track(1)) is Found)
        assertEquals(2, asked)
    }

    @Test fun aFullDiskStillShowsTheLyrics() = runBlocking {
        val blocked = folder.newFile()
        assertTrue(newRepo(dir = blocked).load(track(1)) is Found)
    }
}
