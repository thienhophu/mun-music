package com.munmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueuePlayerTest {
    private val player = QueuePlayer(testExoPlayer(), Random(1))

    @After fun release() = player.release()

    private fun items(ids: LongRange): List<MediaItem> = tracks(ids).map { it.toMediaItem() }

    /** Id theo thứ tự sẽ phát, hỏi thẳng trình phát bằng cách nhảy từng bài từ đầu. */
    private fun plays(): List<String> {
        val order = player.currentTimeline
        val ids = mutableListOf<String>()
        var i = order.getFirstWindowIndex(player.shuffleModeEnabled)
        while (i != -1) {
            ids += player.getMediaItemAt(i).mediaId
            i = order.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return ids
    }

    @Test fun turningShuffleOnStartsFromTheCurrentTrackAndKeepsAll() {
        player.setMediaItems(items(1L..20L), 12, 0)
        player.shuffleModeEnabled = true
        val order = plays()
        assertEquals("13", order.first())
        assertEquals((1..20).map { "$it" }.toSet(), order.toSet())
        assertEquals(20, order.size)
        assertNotEquals("really shuffled", order.sortedBy { it.toInt() }, order)
        assertEquals(12, player.currentMediaItemIndex)
    }

    @Test fun newQueueWhileShuffledStartsWithTheChosenTrack() {
        player.setMediaItems(items(1L..3L), 0, 0)
        player.shuffleModeEnabled = true
        player.setMediaItems(items(10L..29L), 7, 0)
        assertEquals("17", plays().first())
        assertEquals(20, plays().size)
    }

    @Test fun insertedTrackPlaysNextWhileShuffled() {
        player.setMediaItems(items(1L..10L), 4, 0)
        player.shuffleModeEnabled = true
        player.seekToNextMediaItem()
        val before = plays()
        player.addMediaItems(player.currentMediaItemIndex + 1, items(99L..99L))
        assertEquals(before.take(2) + "99" + before.drop(2), plays())
    }

    @Test fun insertedTrackPlaysNextWhenTheCurrentOneIsLastInTheList() {
        player.setMediaItems(items(1L..10L), 9, 0)
        player.shuffleModeEnabled = true
        val before = plays()
        player.addMediaItem(10, items(99L..99L).single())
        assertEquals(before.take(1) + "99" + before.drop(1), plays())
    }

    @Test fun addedTracksPlayLastWhileShuffled() {
        player.setMediaItems(items(1L..10L), 9, 0)
        player.shuffleModeEnabled = true
        val before = plays()
        player.addMediaItem(items(99L..99L).single())
        player.addMediaItems(items(100L..101L))
        assertEquals(before + listOf("99", "100", "101"), plays())
        player.shuffleModeEnabled = false
        assertEquals((1..10).map { "$it" } + listOf("99", "100", "101"), plays())
    }

    @Test fun removingKeepsTheRestOfTheShuffledOrder() {
        player.setMediaItems(items(1L..10L), 0, 0)
        player.shuffleModeEnabled = true
        val before = plays()
        player.removeMediaItem(5)
        assertEquals(before - "6", plays())
    }

    @Test fun sameTrackCanBeQueuedTwice() {
        player.setMediaItems(items(1L..3L), 0, 0)
        player.shuffleModeEnabled = true
        val before = plays()
        player.addMediaItems(1, items(1L..1L))
        assertEquals(before.take(1) + "1" + before.drop(1), plays())
    }

    @Test fun addingToAnEmptyShuffledQueueWorks() {
        player.shuffleModeEnabled = true
        player.addMediaItem(items(1L..1L).single())
        assertEquals(listOf("1"), plays())
    }
}
