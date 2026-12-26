package com.munmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Chạy với session và trình phát thật của Media3; chỉ âm thanh là giả. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerConnectionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val library = MutableStateFlow(LibraryIndex(tracks(1L..6000L)))
    private val missing = mutableSetOf<String>()
    private val player = QueuePlayer(testExoPlayer { it.mediaId in missing })
    private val session = MediaSession.Builder(context, player)
        .setCallback(object : MediaSession.Callback {
            private val real = SessionCallback(scope, testCarLibrary(library), testQueueKeeper(player, library, scope), testCollection(library))
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: List<MediaItem>) =
                real.onAddMediaItems(s, c, items)

            override fun onSetMediaItems(
                s: MediaSession, c: MediaSession.ControllerInfo, items: List<MediaItem>, index: Int, ms: Long,
            ) = real.onSetMediaItems(s, c, items, index, ms)
        })
        .build()
    private val connection = PlayerConnection(context, library, scope) { session.token }
    private val state get() = connection.state.value

    @After fun release() {
        connection.disconnect()
        scope.cancel()
        session.release()
        player.release()
    }

    /** Thứ tự thật của trình phát trong service. */
    private fun reallyPlays() = player.currentTimeline.playOrder(player.shuffleModeEnabled)
        .map { it to player.getMediaItemAt(it).mediaId.toLong() }

    private fun shown() = state.queue.map { it.index to it.track.id }

    private fun play(tracks: List<Track>, start: Int = 0) {
        connection.play(tracks, start)
        waitUntil("queue shown") { shown() == reallyPlays() && state.queue.size == tracks.size && state.isPlaying }
    }

    private fun waitForSameQueue(size: Int) =
        waitUntil("same queue of $size") { shown() == reallyPlays() && state.queue.size == size }

    @Test fun playBeforeConnectingStartsTheChosenTrack() {
        play(tracks(1L..5L), 2)
        assertEquals(track(3), state.current)
        assertEquals(2, state.currentIndex)
        waitUntil("ready") { player.playbackState == Player.STATE_READY }
        assertTrue(player.playWhenReady)
    }

    @Test fun shownQueueIsTheRealOneAfterEveryShuffledEdit() {
        play(tracks(1L..30L), 12)
        connection.toggleShuffle()
        waitUntil("shuffled") { state.shuffle && shown() == reallyPlays() && shown().first() == 12 to 13L }

        connection.playNext(track(100))
        waitForSameQueue(31)
        assertEquals(100L, state.queue[1].track.id)

        connection.addToQueue(track(101))
        waitForSameQueue(32)
        assertEquals(101L, state.queue.last().track.id)

        val removed = state.queue[5]
        val rest = state.queue.map { it.track.id } - removed.track.id
        connection.removeFromQueue(removed.index)
        waitForSameQueue(31)
        assertEquals(rest, state.queue.map { it.track.id })
        assertEquals("the current entry did not move", 13L, state.current?.id)

        connection.toggleShuffle()
        waitUntil("in order") { !state.shuffle && shown() == reallyPlays() }
        assertEquals(state.queue.indices.toList(), state.queue.map { it.index })
    }

    @Test fun sameTrackTwiceIsToldApartByPosition() {
        play(tracks(1L..3L))
        connection.playNext(track(1))
        waitForSameQueue(4)
        assertEquals(0, state.currentIndex)
        connection.next()
        waitUntil("second copy") { player.currentMediaItemIndex == 1 && state.currentIndex == 1 }
        assertEquals(1L, state.current?.id)
        connection.removeFromQueue(0)
        waitForSameQueue(3)
        assertEquals(listOf(1L, 2L, 3L), state.queue.map { it.track.id })
        waitUntil("still the second copy") { state.currentIndex == 0 && state.current?.id == 1L }
    }

    @Test fun rescanUpdatesNamesAndKeepsRemovedTracks() {
        play(tracks(1L..3L), 1)
        library.value = LibraryIndex(listOf(track(1), track(2, "New name")))
        assertEquals("New name", state.current?.title)
        assertEquals(listOf("Song 1", "New name", "Song 3"), state.queue.map { it.track.title })
        assertEquals(1, state.currentIndex)
        assertTrue(state.isPlaying)
    }

    /** Bấm vào danh sách mà mọi bài vừa rời thư viện: hàng chờ cũ không được tự chạy tiếp. */
    @Test fun songsThatJustLeftTheLibraryAreReportedAndNothingElseStarts() {
        val gone = tracks(7001L..7003L)
        connection.play(gone, 1)
        waitUntil("reported") { state.message == "Can't play \"Song 7002\"" }
        connection.messageShown(state.message!!)
        play(tracks(1L..3L))
        connection.togglePlay()
        waitUntil("paused") { !player.playWhenReady && !state.isPlaying }
        for (request in listOf<() -> Unit>(
            { connection.play(gone, 0) }, { connection.playNext(gone[0]) }, { connection.addToQueue(gone[0]) },
        )) {
            request()
            waitUntil("reported") { state.message == "Can't play \"Song 7001\"" }
            connection.messageShown(state.message!!)
        }
        val end = System.currentTimeMillis() + 300
        waitUntil("time passed") { System.currentTimeMillis() > end }
        assertFalse(player.playWhenReady)
        assertEquals(listOf(1L, 2L, 3L), reallyPlays().map { it.second })
    }

    @Test fun queueOfThousandsIsDeliveredWhole() {
        play(tracks(1L..6000L), 4321)
        assertEquals(4322L, state.current?.id)
    }

    @Test fun emptyQueue() {
        connection.addToQueue(track(1))
        waitForSameQueue(1)
        assertFalse(state.isPlaying)
        connection.removeFromQueue(0)
        waitUntil("empty") { state.current == null && state.queue.isEmpty() }
        assertEquals(-1, state.currentIndex)
        connection.playNext(track(2))
        waitUntil("plays") { state.current?.id == 2L && state.isPlaying }
    }

    @Test fun addingToAQueueEmptiedWhilePlayingLoadsPaused() {
        play(tracks(1L..1L))
        connection.removeFromQueue(0)
        waitUntil("empty") { state.current == null && state.queue.isEmpty() }
        connection.addToQueue(track(2))
        waitUntil("loaded") { state.current?.id == 2L && player.playbackState == Player.STATE_READY }
        assertFalse(player.playWhenReady)
        assertFalse(state.isPlaying)
    }

    @Test fun playAtPlaysTheChosenEntryOfAShuffledQueue() {
        play(tracks(1L..30L), 12)
        connection.toggleShuffle()
        waitUntil("shuffled") { state.shuffle && shown() == reallyPlays() && shown().first() == 12 to 13L }
        val chosen = state.queue[7]
        val order = shown()
        connection.playAt(chosen.index)
        waitUntil("chosen") { state.currentIndex == chosen.index && state.current?.id == chosen.track.id }
        assertEquals(chosen.index, player.currentMediaItemIndex)
        assertEquals("the order is kept", order, shown())
        assertTrue(state.isPlaying)
    }

    @Test fun playAtTellsTheSecondCopyOfASongApart() {
        play(tracks(1L..3L))
        connection.addToQueue(track(1))
        waitForSameQueue(4)
        connection.playAt(3)
        waitUntil("second copy") { player.currentMediaItemIndex == 3 && state.currentIndex == 3 }
        assertEquals(1L, state.current?.id)
    }

    @Test fun playAtTheCurrentEntryResumesWhereItWasPaused() {
        play(tracks(1L..2L))
        waitUntil("ready") { player.playbackState == Player.STATE_READY }
        connection.seekTo(60_000)
        connection.togglePlay()
        waitUntil("paused") { !player.playWhenReady && !state.isPlaying }
        connection.playAt(0)
        waitUntil("resumed") { player.playWhenReady && state.isPlaying }
        assertTrue(player.currentPosition >= 60_000)
    }

    @Test fun playAtStartsAQueueThatWasOnlyLoaded() {
        connection.addToQueue(track(1))
        waitForSameQueue(1)
        connection.playAt(0)
        waitUntil("plays") { state.isPlaying }
    }

    @Test fun playAtIgnoresAnEntryThatIsGone() {
        play(tracks(1L..2L))
        connection.playAt(5)
        connection.playAt(1)
        waitUntil("second") { state.currentIndex == 1 }
    }

    @Test fun messageShownKeepsANewerMessage() {
        play(tracks(1L..2L))
        session.setSessionExtras(PlaybackMessage(5, "First").toExtras())
        waitUntil("first") { state.message == "First" }
        session.setSessionExtras(PlaybackMessage(6, "Second").toExtras())
        waitUntil("second") { state.message == "Second" }
        connection.messageShown("First")
        assertEquals("Second", state.message)
        connection.messageShown("Second")
        assertNull(state.message)
    }

    @Test fun repeatCyclesThroughAllThenOneThenOff() {
        play(tracks(1L..2L))
        for (mode in listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)) {
            connection.cycleRepeat()
            waitUntil("mode $mode") { state.repeatMode == mode && player.repeatMode == mode }
        }
    }

    @Test fun messageIsShownOnceEvenAfterReconnecting() {
        play(tracks(1L..2L))
        session.setSessionExtras(PlaybackMessage(5, "Can't play").toExtras())
        waitUntil("message") { state.message == "Can't play" }
        connection.messageShown("Can't play")
        assertNull(state.message)
        connection.disconnect()
        connection.connect()
        connection.toggleShuffle()
        waitUntil("reconnected") { state.shuffle }
        assertNull(state.message)
    }

    @Test fun stateAndPositionStayWhileTheScreenIsAway() {
        play(tracks(1L..2L))
        waitUntil("ready") { player.playbackState == Player.STATE_READY }
        connection.seekTo(60_000)
        connection.disconnect()
        waitUntil("queue still shown") { state.queue.size == 2 }
        assertEquals(1L, state.current?.id)
        assertTrue(connection.positionMs() >= 60_000)
    }

    @Test fun errorWhileTheScreenWasAwayIsReportedOnReturn() {
        play(tracks(1L..2L))
        connection.disconnect()
        session.setSessionExtras(PlaybackMessage(5, "Can't play").toExtras())
        connection.connect()
        waitUntil("message") { state.message == "Can't play" }
        assertEquals(2, state.queue.size)
    }

    @Test fun playAfterTheWholeQueueFailedTriesAgain() {
        missing += "1"
        connection.play(tracks(1L..2L), 0)
        waitUntil("failed") { player.playerError != null }
        connection.next()
        waitUntil("plays 2") { player.playbackState == Player.STATE_READY && player.currentMediaItemIndex == 1 }
    }

    @Test fun jumpsReportSeeks() {
        play(tracks(1L..2L))
        waitUntil("ready") { player.playbackState == Player.STATE_READY }
        val before = connection.jumps.value
        connection.seekTo(60_000)
        waitUntil("jump") { connection.jumps.value > before }
        assertTrue(connection.positionMs() >= 60_000)
    }

    @Test fun releasedSessionLeavesNothingPlaying() {
        play(tracks(1L..2L))
        session.release()
        waitUntil("cleared") { state.current == null }
        assertTrue(state.queue.isEmpty())
    }
}
