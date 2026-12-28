package com.munmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LyricPlayerTest {
    private val player = LyricPlayer(testExoPlayer())
    private val reported = mutableListOf<Pair<String, String>>()

    init {
        player.setMediaItems(tracks(1L..2L).map { it.toMediaItem() })
        waitUntil("song 1") { seen() == "Song 1" to "Artist" }
        player.addListener(
            object : Player.Listener {
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    reported += mediaMetadata.lines()
                }
            },
        )
    }

    @After fun release() = player.release()

    private fun MediaMetadata.lines() = title.toString() to artist.toString()
    private fun seen() = player.mediaMetadata.lines()

    @Test fun theSessionSeesTheLineAndTheQueueKeepsTheSong() {
        player.show("1", "line", "next")
        assertEquals("line" to "next", seen())
        assertEquals(artUri(track(1)), player.mediaMetadata.artworkUri)
        assertEquals("Song 1", player.currentMediaItem!!.mediaMetadata.title)
        player.clear()
        assertEquals("Song 1" to "Artist", seen())
        assertEquals(listOf("line" to "next", "Song 1" to "Artist"), reported)
    }

    @Test fun aLyricCoverKeepsTheRealTitle() {
        val cover = Uri.parse("content://cover")
        player.show("1", "line", "next")
        player.showCover("1", cover)
        assertEquals("Song 1" to "Artist", seen())
        assertEquals(cover, player.mediaMetadata.artworkUri)
        assertEquals(artUri(track(1)), player.currentMediaItem!!.mediaMetadata.artworkUri)
        assertEquals(listOf("line" to "next", "Song 1" to "Artist"), reported)
        player.seekToNextMediaItem()
        waitUntil("song 2") { reported.last() == "Song 2" to "Artist" }
        assertEquals(artUri(track(2)), player.mediaMetadata.artworkUri)
    }

    @Test fun aLineNeverShowsOnAnotherSong() {
        player.show("1", "line", "next")
        player.seekToNextMediaItem()
        waitUntil("song 2") { reported.last() == "Song 2" to "Artist" }
        player.show("1", "late", "")
        assertEquals("Song 2" to "Artist", seen())
        assertEquals("Song 2" to "Artist", reported.last())
    }

    /** Trình phát bên trong báo tên thật mỗi khi nó dựng lại metadata; nơi nghe phải thấy lại câu đang hát. */
    @Test fun theLineSurvivesAnUpdateOfTheSong() {
        player.show("1", "line", "next")
        player.replaceMediaItem(0, track(1, "Renamed").toMediaItem())
        waitUntil("renamed") { player.currentMediaItem!!.mediaMetadata.title == "Renamed" }
        assertEquals("line" to "next", reported.last())
        player.clear()
        assertEquals("Renamed" to "Artist", reported.last())
    }

    @Test fun theSameLineIsReportedOnce() {
        repeat(2) { player.show("1", "line", "") }
        repeat(2) { player.clear() }
        assertEquals(2, reported.size)
    }
}
