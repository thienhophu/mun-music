package com.munmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackItemsTest {
    /** Như khi item đi qua MediaController: URI phát bị bỏ, chỉ còn requestMetadata. */
    private fun MediaItem.sent() = buildUpon().setUri(null as Uri?).build()

    private fun request(uri: String?, id: String = "") = MediaItem.Builder().setMediaId(id)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri?.let(Uri::parse)).build())
        .build()

    private val library = { id: Long -> if (id in 1L..5L) track(id) else null }

    @Test fun trackSurvivesTheTripThroughAnItem() = 
        track(5).copy(fileVersion = "17-900").let { assertEquals(it, it.toMediaItem().sent().toTrack()) }

    @Test fun libraryTrackWinsOverWhatTheControllerSent() {
        val item = resolveItem(request("https://example.com/a.mp3", id = "5")) { id -> track(id, "Renamed") }!!
        assertEquals("content://media/external/audio/media/5", item.localConfiguration?.uri.toString())
        assertEquals("Renamed", item.mediaMetadata.title)
    }

    @Test fun nothingElseTheControllerSentIsKept() {
        val evil = Uri.parse("content://evil/x")
        val sent = track(5).toMediaItem().buildUpon()
            .setUri(evil)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(evil).setSearchQuery("x").build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Fake").setArtworkUri(evil).build())
            .build()
        assertEquals(track(5).toMediaItem(), resolveItem(sent, library))
    }

    @Test fun onlySongsOfTheLibraryAreAccepted() {
        assertEquals("5", resolveItem(request(null, "songs/track/5"), library)?.mediaId)
        for (id in listOf("", "6", "x", "songs/track/6", "songs", "content://media/external/audio/media/5")) {
            assertNull(id, resolveItem(request("content://media/external/audio/media/5", id), library))
        }
    }

    @Test fun startIndexFollowsTheChosenTrackWhenOthersAreRefused() {
        val bad = request("https://example.com/a.mp3")
        val good = tracks(1L..3L).map { it.toMediaItem().sent() }
        val queue = resolveQueue(listOf(bad, good[0], bad, good[1], good[2]), startIndex = 3, library)
        assertEquals(listOf("1", "2", "3"), queue.items.map { it.mediaId })
        assertEquals(1, queue.startIndex)
        assertEquals("unset stays unset", -1, resolveQueue(good, -1, library).startIndex)
        assertEquals("refused last track falls back into range", 2, resolveQueue(good + bad, 3, library).startIndex)
    }
}
