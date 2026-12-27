package com.munmusic.app.playback

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.Track
import com.munmusic.app.lyrics.LyricResult
import com.munmusic.app.lyrics.SONG
import com.munmusic.app.lyrics.parseLrc
import com.munmusic.app.playback.LyricScreen.Failed
import com.munmusic.app.playback.LyricScreen.Idle
import com.munmusic.app.playback.LyricScreen.Lines
import com.munmusic.app.playback.LyricScreen.Loading
import com.munmusic.app.playback.LyricScreen.None
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Bài 1 có lyric [SONG], các bài khác không có. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CarLyricsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player = LyricPlayer(testExoPlayer())
    private val inCar = MutableStateFlow(true)
    private val loaded = mutableListOf<Long>()
    private val saved = mutableListOf<Boolean>()
    private var load: suspend (Track) -> LyricResult = {
        if (it.id == 1L) LyricResult.Found(parseLrc(SONG)!!) else LyricResult.None
    }

    private fun start(on: Boolean = true, songs: LongRange = 1L..2L): CarLyrics {
        player.setMediaItems(tracks(songs).map { it.toMediaItem() })
        return CarLyrics(
            player,
            { track ->
                loaded += track.id
                load(track)
            },
            inCar, on, { saved += it }, scope,
        )
    }

    /** Như màn hình xe đang mở tab Lyrics. */
    private fun CarLyrics.openTab() = scope.launch { screen.collect {} }

    @After fun release() {
        scope.cancel()
        player.release()
    }

    private val seen get() = player.mediaMetadata.run { title.toString() to artist.toString() }
    private fun shows(title: String, artist: String) = waitUntil("$title, $artist; now $seen") { seen == title to artist }
    private fun CarLyrics.tabShows(expected: LyricScreen) = waitUntil("$expected") { screen.value == expected }
    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    @Test fun linesFollowSeeksAndSongs() {
        start()
        player.seekTo(10_000)
        shows("A", "B")
        player.seekTo(20_000)
        shows("Song 1", "Artist")
        player.seekTo(30_000)
        shows("C", "")
        player.seekToNextMediaItem()
        shows("Song 2", "Artist")
        player.seekTo(0, 10_000)
        shows("A", "B")
    }

    @Test fun aLineAppearsSlightlyEarly() {
        start()
        player.seekTo(9_700)
        shows("A", "B")
        player.seekTo(9_699)
        shows("Song 1", "Artist")
    }

    @Test fun linesMoveOnWhilePlaying() {
        start()
        player.seekTo(13_000)
        shows("A", "B")
        player.prepare()
        player.play()
        shows("B", "")
        assertTrue("not before its time", player.currentPosition >= 13_700)
    }

    @Test fun lyricsThatArriveLateAreDropped() {
        val slow = CompletableDeferred<LyricResult>()
        load = { if (it.id == 1L) slow.await() else LyricResult.None }
        val lyrics = start()
        player.seekTo(10_000)
        waitUntil("asked") { loaded == listOf(1L) }
        player.seekTo(1, 10_000)
        slow.complete(LyricResult.Found(parseLrc(SONG)!!))
        lyrics.tabShows(None)
        settle()
        assertEquals("Song 2" to "Artist", seen)
    }

    @Test fun nothingIsLoadedUnlessNeeded() {
        inCar.value = false
        val lyrics = start()
        lyrics.openTab()
        settle()
        assertEquals("not in the car", emptyList<Long>(), loaded)
        lyrics.toggle()
        assertFalse(lyrics.isOn.value)
    }

    @Test fun aCarWithoutTheButtonOrTheTabLoadsNothing() {
        start(on = false)
        settle()
        assertEquals(emptyList<Long>(), loaded)
    }

    @Test fun leavingTheCarBringsTheTitleBack() {
        start()
        player.seekTo(10_000)
        shows("A", "B")
        inCar.value = false
        shows("Song 1", "Artist")
        player.seekTo(14_000)
        settle()
        assertEquals("Song 1" to "Artist", seen)
    }

    @Test fun theButtonIsRemembered() {
        val lyrics = start(on = false)
        player.seekTo(10_000)
        lyrics.toggle()
        shows("A", "B")
        lyrics.toggle()
        shows("Song 1", "Artist")
        assertEquals(listOf(true, false), saved)
    }

    @Test fun theTabWorksWithTheButtonOff() {
        val lyrics = start(on = false)
        lyrics.openTab()
        player.seekTo(10_000)
        lyrics.tabShows(Lines(listOf("A", "B", "C", "D", "E"), singing = true))
        assertEquals("Song 1" to "Artist", seen)
        lyrics.toggle()
        shows("A", "B")
        lyrics.toggle()
        shows("Song 1", "Artist")
        assertEquals("the open tab keeps its lyrics", 1, loaded.size)
    }

    @Test fun theTabSaysWhyItIsEmpty() {
        val slow = CompletableDeferred<LyricResult>()
        load = { if (it.id == 1L) slow.await() else LyricResult.Failed }
        val lyrics = start(songs = LongRange.EMPTY)
        lyrics.openTab()
        lyrics.tabShows(Idle)
        player.setMediaItems(tracks(1L..2L).map { it.toMediaItem() })
        lyrics.tabShows(Loading)
        slow.complete(LyricResult.None)
        lyrics.tabShows(None)
        player.seekToNextMediaItem()
        lyrics.tabShows(Failed)
        player.clearMediaItems()
        lyrics.tabShows(Idle)
    }

    @Test fun aFailedLoadIsRetriedThreeTimes() {
        load = { LyricResult.Failed }
        start()
        waitUntil("asked") { loaded.size == 1 }
        settle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(59))
        settle()
        assertEquals(1, loaded.size)
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
            settle()
        }
        assertEquals(listOf(1L, 1L, 1L, 1L), loaded)
        player.seekToNextMediaItem()
        waitUntil("another song starts over") { loaded.last() == 2L }
    }

    @Test fun restsAndTheEndKeepTheTabUseful() {
        val lyrics = start()
        lyrics.openTab()
        player.seekTo(20_000)
        lyrics.tabShows(Lines(listOf("C", "D", "E"), singing = false))
        player.seekTo(80_000)
        lyrics.tabShows(Lines(listOf("E"), singing = false))
    }

    @Test fun theTabShowsEightRowsAtMost() {
        load = { LyricResult.Found(parseLrc((10..30).joinToString("\n") { "[00:$it]line $it" })!!) }
        val lyrics = start()
        lyrics.openTab()
        player.seekTo(10_000)
        lyrics.tabShows(Lines((10..17).map { "line $it" }, singing = true))
    }
}
