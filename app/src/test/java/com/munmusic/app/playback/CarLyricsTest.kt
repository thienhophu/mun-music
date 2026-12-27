package com.munmusic.app.playback

import android.net.Uri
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
import com.munmusic.app.playback.LyricScreen.Off
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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

/** Bài 1 có lyric [SONG], các bài khác không có. App đang mở to trên xe, trừ khi test nói khác. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CarLyricsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player = LyricPlayer(testExoPlayer())
    private val inCar = MutableStateFlow(true)
    private val loaded = mutableListOf<Long>()
    private val saved = mutableListOf<Boolean>()
    private val drawnAt = mutableListOf<Triple<Long, String?, Long>>()
    private val drawn = mutableSetOf<Uri>()
    private var drawMs = 0L
    private var load: suspend (Track) -> LyricResult = {
        if (it.id == 1L) LyricResult.Found(parseLrc(SONG)!!) else LyricResult.None
    }

    private fun start(on: Boolean = true, songs: LongRange = 1L..2L, open: Boolean = true): CarLyrics {
        player.setMediaItems(tracks(songs).map { it.toMediaItem() })
        return CarLyrics(
            player,
            { track ->
                loaded += track.id
                load(track)
            },
            inCar, on, { saved += it },
            drawCover = { track, moment ->
                drawnAt += Triple(track.id, moment.current, player.currentPosition)
                // Như LyricCovers: ảnh đã vẽ rồi thì có ngay.
                Uri.parse("cover://${track.id}/${moment.current}/${moment.upcoming.size}").also { if (drawn.add(it)) delay(drawMs) }
            },
            scope,
        ).apply { if (open) listOpened("songs") }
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

    private fun coverIs(expected: String) = waitUntil("$expected; now ${player.mediaMetadata.artworkUri}") {
        player.mediaMetadata.artworkUri.toString() == expected
    }
    private fun realCover(id: Long) = coverIs(artUri(track(id)).toString())

    @Test fun theSmallCardShowsLyricsInTheCover() {
        start(open = false)
        player.seekTo(10_000)
        coverIs("cover://1/A/4")
        assertEquals("the title stays", "Song 1" to "Artist", seen)
        player.seekTo(20_000)
        coverIs("cover://1/null/3")
        player.seekTo(80_000)
        realCover(1)
        player.seekToNextMediaItem()
        realCover(2)
    }

    /** Xe có thể mở danh sách trước khi app biết chắc là đang nối xe. */
    @Test fun aListOpenedBeforeTheCarIsKnownStillCounts() {
        inCar.value = false
        start()
        settle()
        inCar.value = true
        player.seekTo(10_000)
        shows("A", "B")
    }

    @Test fun aSlowPictureDoesNotDelayTheNextLine() {
        load = { LyricResult.Found(parseLrc("[00:10]A\n[00:14]B\n[00:15]C")!!) }
        drawMs = 500
        start(open = false)
        player.seekTo(13_000)
        coverIs("cover://1/A/2")
        player.prepare()
        player.play()
        coverIs("cover://1/C/0")
        // Vẽ B từ 13,7 tới 14,2 giây. Chờ tiếp mà tính từ lúc bắt đầu vẽ thì C trễ tới 15,2.
        val start = drawnAt.first { it.second == "C" }.third
        assertTrue("C is due at 14.7 s, drawn at $start", start in 14_600..14_990)
    }

    @Test fun theOldLyricsAreNotUsedOnTheNextSong() {
        load = { LyricResult.Found(parseLrc(if (it.id == 1L) SONG else "[00:10]X")!!) }
        start(open = false)
        player.seekTo(10_000)
        coverIs("cover://1/A/4")
        drawnAt.clear()
        player.seekTo(1, 30_000)
        waitUntil("asked") { loaded.last() == 2L }
        settle()
        assertEquals("nothing drawn for song 1", emptyList<Any>(), drawnAt.filter { it.first == 1L })
    }

    @Test fun openingTheAppMovesTheLyricsOutOfTheCover() {
        val lyrics = start(open = false)
        player.seekTo(10_000)
        coverIs("cover://1/A/4")
        lyrics.listOpened("songs")
        lyrics.listOpened("folders")
        shows("A", "B")
        realCover(1)
        lyrics.listClosed("songs")
        settle()
        assertEquals("one list is still open", "A" to "B", seen)
        lyrics.listClosed("folders")
        coverIs("cover://1/A/4")
        assertEquals("Song 1" to "Artist", seen)
        assertEquals("lyrics are not loaded again", 1, loaded.size)
    }

    @Test fun theButtonAlsoTurnsTheLyricCoverOff() {
        val lyrics = start(open = false)
        player.seekTo(10_000)
        coverIs("cover://1/A/4")
        lyrics.toggle()
        realCover(1)
    }

    /** Rút dây khi app đang mở to: xe không kịp báo đóng danh sách nào. */
    @Test fun theNextDriveStartsOnTheSmallCard() {
        start()
        player.seekTo(10_000)
        shows("A", "B")
        inCar.value = false
        shows("Song 1", "Artist")
        realCover(1)
        inCar.value = true
        coverIs("cover://1/A/4")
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

    /** Mở to trên xe thì Android Auto theo dõi mọi tab, kể cả tab không ở trước mặt. */
    @Test fun withTheButtonOffAnOpenAppLoadsNothing() {
        val lyrics = start(on = false)
        lyrics.openTab()
        player.seekToNextMediaItem()
        settle()
        assertEquals(Off, lyrics.screen.value)
        player.clearMediaItems()
        settle()
        assertEquals("the reason stays the same", Off, lyrics.screen.value)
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

    @Test fun theButtonFillsAndEmptiesTheTab() {
        val lyrics = start(on = false)
        lyrics.openTab()
        player.seekTo(10_000)
        lyrics.tabShows(Off)
        lyrics.toggle()
        lyrics.tabShows(Lines(listOf("A", "B", "C", "D", "E"), singing = true))
        shows("A", "B")
        lyrics.toggle()
        lyrics.tabShows(Off)
        shows("Song 1", "Artist")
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
