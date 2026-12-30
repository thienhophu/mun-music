package com.munmusic.app.loudness

import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.playback.track
import com.munmusic.app.playback.tracks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

@RunWith(RobolectricTestRunner::class)
class LoudnessRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val library = MutableStateFlow(LibraryIndex(tracks(1L..3L)))
    private val asked = CopyOnWriteArrayList<Long>()
    private val saved = CopyOnWriteArrayList<Boolean>()
    private val levels = mutableMapOf(1L to -10f, 2L to -22f, 3L to -8f)

    /** Mỗi lượt cho đo xong một bài. */
    private val turns = Semaphore(0)

    private fun measure(track: Track, isCancelled: () -> Boolean): Float {
        asked += track.id
        while (!turns.tryAcquire(5, TimeUnit.MILLISECONDS)) if (isCancelled()) throw CancellationException()
        return levels[track.id] ?: throw IOException("broken")
    }

    private fun repository(on: Boolean = true, scope: CoroutineScope = this.scope) =
        LoudnessRepository(library, LoudnessStore(File(folder.root, "loudness")), ::measure, on, saved::add, scope)

    private fun LoudnessRepository.awaitDone(done: Int) =
        runBlocking { withTimeout(5_000) { progress.first { it?.done == done }!! } }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(condition())
    }

    @After fun stop() = scope.cancel()

    @Test fun loudSongsAreTurnedDownAndQuietOnesAreLeftAlone() {
        turns.release(100)
        val loudness = repository()
        loudness.awaitDone(3)
        assertEquals(volumeOf(-6f), loudness.volume(track(1)), 0.001f)
        assertEquals(0.501f, loudness.volume(track(1)), 0.001f)
        assertEquals(1f, loudness.volume(track(2)), 0f)
        assertEquals(volumeOf(-8f), loudness.volume(track(3)), 0.001f)
        // Bài chưa đo: trung bình của -6, 0 và -8 dB.
        assertEquals(volumeOf(-14f / 3), loudness.volume(track(9)), 0.001f)
        loudness.setOn(false)
        assertEquals(1f, loudness.volume(track(1)), 0f)
        assertEquals(listOf(false), saved)
    }

    @Test fun nothingIsMeasuredWhileItIsOff() {
        turns.release(100)
        val loudness = repository(on = false)
        Thread.sleep(200)
        assertEquals(emptyList<Long>(), asked)
        assertEquals(1f, loudness.volume(track(1)), 0f)
        loudness.setOn(true)
        loudness.awaitDone(3)
    }

    @Test fun turningItOffStopsTheSongBeingMeasured() {
        val loudness = repository()
        waitFor { asked.size == 1 }
        loudness.setOn(false)
        Thread.sleep(100)
        turns.release(100)
        Thread.sleep(100)
        assertEquals(1, asked.size)
        assertEquals(100, turns.availablePermits())
        loudness.setOn(true)
        loudness.awaitDone(3)
    }

    @Test fun songsAboutToPlayGoFirst() {
        val loudness = repository()
        waitFor { asked.size == 1 }
        loudness.prefer(listOf(track(3)))
        turns.release(1)
        waitFor { asked.size == 2 }
        assertEquals(listOf(1L, 3L), asked)
    }

    @Test fun resultsSurviveARestartUntilTheFileChanges() {
        turns.release(100)
        val firstRun = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        repository(scope = firstRun).awaitDone(3)
        // Chờ dừng hẳn, không thì nó cũng đo lại khi thư viện đổi.
        runBlocking { firstRun.coroutineContext.job.cancelAndJoin() }
        asked.clear()
        library.value = LibraryIndex(listOf(track(1), track(2).copy(fileVersion = "new"), track(3)))
        repository().awaitDone(3)
        assertEquals(listOf(2L), asked)
    }

    /** Một bài hỏng không chặn các bài sau, và được thử lại khi thư viện đổi. */
    @Test fun aBrokenSongIsSkippedAndTriedAgainLater() {
        levels -= 1L
        turns.release(100)
        val loudness = repository()
        assertEquals(LoudnessProgress(done = 3, total = 3, failed = 1), loudness.awaitDone(3))
        levels[1L] = -10f
        library.value = LibraryIndex(tracks(1L..4L).also { levels[4L] = -9f })
        assertEquals(LoudnessProgress(done = 4, total = 4, failed = 0), loudness.awaitDone(4))
    }
}
