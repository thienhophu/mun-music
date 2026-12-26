package com.munmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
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

    private fun resolved(item: MediaItem) = resolveItem(item) { null }?.localConfiguration?.uri?.toString()

    @Test fun trackSurvivesTheTripThroughAnItem() = assertEquals(track(5), track(5).toMediaItem().sent().toTrack())

    @Test fun libraryTrackWinsOverWhatTheControllerSent() {
        val item = resolveItem(request("https://example.com/a.mp3", id = "5")) { id -> track(id, "Renamed") }!!
        assertEquals("content://media/external/audio/media/5", item.localConfiguration?.uri.toString())
        assertEquals("Renamed", item.mediaMetadata.title)
    }

    @Test fun trackGoneFromTheLibraryKeepsItsMediaStoreUri() {
        val item = track(5).toMediaItem().sent()
        assertEquals("content://media/external/audio/media/5", resolved(item))
        assertEquals("Song 5", resolveItem(item) { null }?.mediaMetadata?.title)
    }

    @Test fun onlyMediaStoreAudioUrisAreAccepted() {
        assertEquals("content://media/external_primary/audio/media/9", resolved(request("content://media/external_primary/audio/media/9")))
        for (uri in listOf(
            null, "https://example.com/a.mp3", "file:///sdcard/a.mp3", "content://evil/external/audio/media/9",
            "content://media/external/images/media/9", "content://media/external/audio/albums/9",
            "content://media/external/audio/media", "content://media/external/audio/media/x",
            "content://10@media/external/audio/media/9", "content://media/external/audio/media/9/../../x",
            "content://media/external/audio/media/9?x=1",
        )) assertNull(uri, resolved(request(uri)))
    }

    @Test fun startIndexFollowsTheChosenTrackWhenOthersAreRefused() {
        val bad = request("https://example.com/a.mp3")
        val good = tracks(1L..3L).map { it.toMediaItem().sent() }
        val queue = resolveQueue(listOf(bad, good[0], bad, good[1], good[2]), startIndex = 3) { null }
        assertEquals(listOf("1", "2", "3"), queue.items.map { it.mediaId })
        assertEquals(1, queue.startIndex)
        assertEquals("unset stays unset", -1, resolveQueue(good, -1) { null }.startIndex)
        assertEquals("refused last track falls back into range", 2, resolveQueue(good + bad, 3) { null }.startIndex)
    }
}
