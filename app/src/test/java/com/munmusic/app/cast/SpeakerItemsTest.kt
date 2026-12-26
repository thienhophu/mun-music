package com.munmusic.app.cast

import androidx.media3.common.util.UnstableApi
import com.munmusic.app.playback.track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SpeakerItemsTest {
    private val song = track(345, "Secret title").copy(relativePath = "Music/Private/", displayName = "my file.FLAC")
    private val item = song.toSpeakerItem("http://10.0.0.5:4000/abc", 12)

    @Test fun everyReceivedFormatHasItsType() {
        val types = mapOf(
            "a.mp3" to "audio/mpeg", "a.MP3" to "audio/mpeg", "a.m4a" to "audio/mp4", "a.aac" to "audio/aac", "a.flac" to "audio/flac",
            "a.wav" to "audio/wav", "a.ogg" to "audio/ogg", "a.opus" to "audio/ogg", "a.b.mp3" to "audio/mpeg",
            "noext" to "application/octet-stream", "a.wma" to "application/octet-stream",
        )
        assertEquals(types, types.mapValues { speakerMime(it.key) })
    }

    @Test fun theAddressSaysNothingAboutTheFile() {
        assertEquals("http://10.0.0.5:4000/abc/track/345/12", item.localConfiguration!!.uri.toString())
        assertEquals("http://10.0.0.5:4000/abc/cover/345", item.mediaMetadata.artworkUri.toString())
    }

    @Test fun theSpeakerGetsOnlyWhatItShows() {
        val sent = SpeakerItemConverter().toMediaQueueItem(item)
        val media = sent.media!!
        assertEquals("http://10.0.0.5:4000/abc/track/345/12", media.contentId)
        assertEquals("audio/flac", media.contentType)
        assertEquals(180_000, media.streamDuration)
        assertEquals("Secret title", media.metadata!!.getString("com.google.android.gms.cast.metadata.TITLE"))
        assertEquals("http://10.0.0.5:4000/abc/cover/345", media.metadata!!.images.single().url.toString())
        val json = sent.toJson().toString()
        for (hidden in listOf("Private", "my file", "content:")) assertFalse(hidden, json.contains(hidden))
        // Một lệnh Cast chứa tối đa 64 KB, nên mỗi bài phải nhỏ.
        assertTrue("${json.length}", json.length < 1_000)
    }

    @Test fun theSpeakersAnswerIsRecognized() {
        val converter = SpeakerItemConverter()
        assertEquals("12", converter.toMediaItem(converter.toMediaQueueItem(item)).mediaId)
        assertNull(converter.toMediaItem(converter.toMediaQueueItem(item)).mediaMetadata.title)
    }
}
