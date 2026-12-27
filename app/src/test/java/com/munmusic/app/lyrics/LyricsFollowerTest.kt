package com.munmusic.app.lyrics

import androidx.media3.common.util.UnstableApi
import com.munmusic.app.playback.QueuePlayer
import com.munmusic.app.playback.testExoPlayer
import com.munmusic.app.playback.toMediaItem
import com.munmusic.app.playback.tracks
import com.munmusic.app.playback.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LyricsFollowerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player = QueuePlayer(testExoPlayer())
    private val inCar = MutableStateFlow(true)
    private val asked = mutableListOf<Long>()
    private var failures = 0
    private val follower = LyricsFollower(player, scope, inCar) { track ->
        asked += track.id
        if (failures-- > 0) throw IOException("offline")
        when (track.id) {
            1L -> parseLrc("[00:10.00]Một\n[00:20.00]Hai\n[00:30.00]Ba")
            2L -> null
            else -> awaitCancellation()
        }
    }

    @After fun release() {
        scope.cancel()
        player.release()
    }

    private fun queue() = player.setMediaItems(tracks(1L..3L).map { it.toMediaItem() })
    private val line get() = follower.now.value.shown()?.line

    @Test fun seekingAndPlayingMoveTheLine() {
        queue()
        player.prepare()
        waitUntil("the lyrics") { (follower.now.value as? LyricsNow.Following)?.index == -1 }
        player.seekTo(20_000)
        waitUntil("the second line") { line == "Hai" }
        player.seekTo(9_000)
        waitUntil("before the first line") { line == null }
        player.play()
        waitUntil("the first line") { line == "Một" }
        waitUntil("the next line, on its own") { line == "Hai" }
    }

    @Test fun eachSongHasItsOwnAnswer() {
        queue()
        waitUntil("the first song") { follower.now.value is LyricsNow.Following }
        player.seekToNextMediaItem()
        waitUntil("no lyrics") { follower.now.value == LyricsNow.Missing }
        player.seekToNextMediaItem()
        waitUntil("still looking") { follower.now.value == LyricsNow.Loading }
        player.clearMediaItems()
        waitUntil("nothing") { follower.now.value == LyricsNow.NoSong }
    }

    @Test fun nothingIsAskedForOutsideTheCar() {
        inCar.value = false
        waitUntil("left the car") { follower.now.value == LyricsNow.NoSong }
        asked.clear()
        queue()
        val end = System.currentTimeMillis() + 300
        waitUntil("time passed") { System.currentTimeMillis() > end }
        assertEquals(emptyList<Long>(), asked)
        inCar.value = true
        waitUntil("in the car") { follower.now.value is LyricsNow.Following }
    }

    @Test fun itTriesAgainWhenTheNetworkIsBack() {
        failures = 1
        queue()
        waitUntil("failed") { follower.now.value == LyricsNow.Failed }
        player.pause()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
        waitUntil("found") { follower.now.value is LyricsNow.Following }
    }
}
