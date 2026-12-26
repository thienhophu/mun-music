package com.munmusic.app.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BadTrackSkipperTest {
    private val missing = mutableSetOf<String>()
    private val player = testExoPlayer { it.mediaId in missing }
    private val reports = mutableListOf<Pair<String, Boolean>>()
    private val skipper = BadTrackSkipper(player) { title, skipped -> reports += title to skipped }

    init {
        player.addListener(skipper)
    }

    @After fun release() = player.release()

    private fun play(ids: LongRange, start: Int = 0) {
        player.setMediaItems(tracks(ids).map { it.toMediaItem() }, start, 0)
        player.prepare()
        player.play()
    }

    @Test fun missingFileIsNamedAndTheNextOnePlays() {
        missing += "1"
        play(1L..3L)
        waitUntil("track 2 ready") { player.playbackState == Player.STATE_READY }
        assertEquals("2", player.currentMediaItem?.mediaId)
        assertTrue(player.playWhenReady)
        assertEquals(listOf("Song 1" to true), reports)
    }

    @Test fun wholeQueueBrokenStopsEvenWhenRepeating() {
        missing += listOf("1", "2", "3")
        player.repeatMode = Player.REPEAT_MODE_ALL
        play(1L..3L)
        waitUntil("three reports") { reports.size == 3 }
        waitUntil("idle") { player.playbackState == Player.STATE_IDLE }
        assertEquals(listOf("Song 1" to true, "Song 2" to true, "Song 3" to false), reports)
    }

    @Test fun lastTrackBrokenStopsWithoutClaimingASkip() {
        missing += "3"
        play(1L..3L, start = 2)
        waitUntil("report") { reports.isNotEmpty() }
        assertEquals(listOf("Song 3" to false), reports)
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test fun repeatOneStillMovesPastABrokenTrack() {
        missing += "1"
        player.repeatMode = Player.REPEAT_MODE_ONE
        play(1L..2L)
        waitUntil("track 2 ready") { player.playbackState == Player.STATE_READY }
        assertEquals("2", player.currentMediaItem?.mediaId)
    }

    @Test fun countRestartsAfterATrackReallyPlays() {
        missing += "1"
        player.repeatMode = Player.REPEAT_MODE_ALL
        play(1L..2L)
        waitUntil("track 2 ready") { player.playbackState == Player.STATE_READY }
        skipper.onTrackAudible()
        player.seekTo(0, 0)
        waitUntil("fails again") { reports.size == 2 }
        assertEquals("still skips instead of giving up", "Song 1" to true, reports[1])
    }

    /** Dưới offload, chip đầy bộ đệm có thể tới trước khi vị trí phát nhích lên. */
    @Test fun countRestartsWhenTheAudioChipHasTakenTheTrack() {
        missing += "1"
        player.repeatMode = Player.REPEAT_MODE_ALL
        play(1L..2L)
        waitUntil("track 2 ready") { player.playbackState == Player.STATE_READY }
        skipper.offloadListener().onSleepingForOffloadChanged(true)
        player.seekTo(0, 0)
        waitUntil("fails again") { reports.size == 2 }
        assertEquals("Song 1" to true, reports[1])
    }

    @Test fun wakingFromOffloadSleepDoesNotRestartTheCount() {
        missing += "1"
        player.repeatMode = Player.REPEAT_MODE_ALL
        play(1L..2L)
        waitUntil("track 2 ready") { player.playbackState == Player.STATE_READY }
        skipper.offloadListener().onSleepingForOffloadChanged(false)
        player.seekTo(0, 0)
        waitUntil("fails again") { reports.size == 2 }
        assertEquals("Song 1" to false, reports[1])
    }

    @Test fun startingAnotherQueueRestartsTheCount() {
        missing += (1..200).map { "$it" }
        play(1L..200L)
        waitUntil("some fail") { reports.size >= 2 }
        play(200L..201L)
        waitUntil("track 201 ready") { player.playbackState == Player.STATE_READY }
        assertEquals("201", player.currentMediaItem?.mediaId)
    }

    @Test fun nextTrackFailingAtTheEndOfAGoodOneIsTheOneNamed() {
        missing += "2"
        play(1L..3L)
        waitUntil("track 1 ready") { player.playbackState == Player.STATE_READY }
        player.seekTo(179_900)
        waitUntil("track 3") { player.currentMediaItem?.mediaId == "3" }
        assertEquals(listOf("Song 2" to true), reports)
    }
}
