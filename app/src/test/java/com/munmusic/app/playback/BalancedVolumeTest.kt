package com.munmusic.app.playback

import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.loudness.LoudnessRepository
import com.munmusic.app.loudness.LoudnessStore
import com.munmusic.app.loudness.volumeOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BalancedVolumeTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player = testExoPlayer()

    /** Bài chưa có ở đây thì còn đang đo. */
    private val levels: MutableMap<Long, Float> = ConcurrentHashMap()

    private fun start(on: Boolean): LoudnessRepository {
        val loudness = LoudnessRepository(
            MutableStateFlow(LibraryIndex(tracks(1L..2L))),
            LoudnessStore(File(folder.root, "loudness")),
            measure = { track, isCancelled ->
                while (track.id !in levels) if (isCancelled()) throw CancellationException() else Thread.sleep(5)
                levels.getValue(track.id)
            },
            wasOn = on, saveOn = {}, scope,
        )
        BalancedVolume(player, loudness, scope)
        return loudness
    }

    private fun play() {
        player.setMediaItems(tracks(1L..2L).map { it.toMediaItem() })
        player.prepare()
        player.play()
        waitUntil("playing") { player.isPlaying }
    }

    private fun waitForVolume(db: Float) = waitUntil("$db dB, was ${player.volume}") { player.volume == volumeOf(db) }

    @After fun stop() {
        scope.cancel()
        player.release()
    }

    @Test fun eachSongGetsItsOwnVolume() {
        levels += mapOf(1L to -10f, 2L to -8f)
        val loudness = start(on = true)
        waitUntil("measured") { loudness.known.value?.size == 2 }
        play()
        waitForVolume(-6f)
        player.seekToNextMediaItem()
        waitForVolume(-8f)
    }

    @Test fun theSwitchWorksInTheMiddleOfASong() {
        levels += mapOf(1L to -10f, 2L to -8f)
        val loudness = start(on = false)
        play()
        assertEquals(1f, player.volume)
        loudness.setOn(true)
        waitForVolume(-6f)
        loudness.setOn(false)
        waitForVolume(0f)
    }

    @Test fun aPlayingSongKeepsItsVolumeWhenItsResultArrives() {
        val loudness = start(on = true)
        play()
        waitForVolume(-6f)
        levels[1L] = -13f
        waitUntil("measured") { loudness.known.value?.size == 1 }
        repeat(20) { waitUntil("idle") { true }; Thread.sleep(5) }
        waitUntil("still the same") { player.volume == volumeOf(-6f) }
        player.seekToNextMediaItem()
        player.seekToPreviousMediaItem()
        waitForVolume(-3f)
    }

    @Test fun aSongNotHeardYetTakesItsResultRightAway() {
        start(on = true)
        player.setMediaItems(tracks(1L..2L).map { it.toMediaItem() })
        waitForVolume(-6f)
        levels[1L] = -13f
        waitForVolume(-3f)
    }
}
