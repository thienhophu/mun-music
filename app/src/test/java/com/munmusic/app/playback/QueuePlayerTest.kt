package com.munmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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

    @Test fun theNextButtonAtTheEndGoesBackToTheFirstTrack() {
        player.setMediaItems(items(1L..5L), 4, 0)
        player.seekToNext()
        assertEquals("1", player.currentMediaItem?.mediaId)
        player.shuffleModeEnabled = true
        val order = plays()
        repeat(4) { player.seekToNext() }
        assertEquals(order.last(), player.currentMediaItem?.mediaId)
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.seekToNext()
        assertEquals("first in the shuffled order", order.first(), player.currentMediaItem?.mediaId)
        // Nút trong app vẫn dừng ở bài cuối như trước.
        repeat(9) { player.seekToNextMediaItem() }
        assertEquals(order.last(), player.currentMediaItem?.mediaId)
    }

    @Test fun thePreviousButtonRestartsATrackAfterThreeSeconds() {
        player.setMediaItems(items(1L..3L), 1, 3_500)
        player.seekToPrevious()
        assertEquals("2" to 0L, player.currentMediaItem?.mediaId to player.currentPosition)
        player.seekToPrevious()
        assertEquals("1" to 0L, player.currentMediaItem?.mediaId to player.currentPosition)
        player.seekTo(2_000)
        player.seekToPrevious()
        assertEquals("nothing before the first", "1" to 0L, player.currentMediaItem?.mediaId to player.currentPosition)
    }

    /** Media3 gửi cho các nơi nối vào đúng danh sách lệnh nhận được ở đây, không hỏi lại trình phát. */
    @Test fun listenersAreToldTheNextButtonStays() {
        val told = mutableListOf<Boolean>()
        val listener = object : Player.Listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                told += availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT)
            }
        }
        player.addListener(listener)
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        player.setMediaItems(items(1L..2L), 0, 0)
        player.seekToNextMediaItem()
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(told.last())
        player.clearMediaItems()
        assertFalse(told.last())
        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
        player.removeListener(listener)
        val before = told.size
        player.setMediaItems(items(1L..1L))
        assertEquals(before, told.size)
    }

    @Test fun theButtonsPrepareAQueueThatHasNotBeenOpened() {
        player.setMediaItems(items(1L..3L))
        assertEquals(Player.STATE_IDLE, player.playbackState)
        player.seekToNext()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertFalse(player.playWhenReady)
    }
}
