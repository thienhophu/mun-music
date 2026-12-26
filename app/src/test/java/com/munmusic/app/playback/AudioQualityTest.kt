package com.munmusic.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioQualityTest {
    @Test fun losslessShowsBitDepth() {
        assertEquals("FLAC 24-bit/96 kHz", qualityLabel("audio/flac", 24, 96_000, null))
        assertEquals("FLAC 16-bit/44.1 kHz", qualityLabel("audio/flac", 16, 44_100, null))
        assertEquals("PCM 16-bit/22.05 kHz", qualityLabel("audio/raw", 16, 22_050, 705_600))
    }

    @Test fun lossyShowsBitrate() {
        assertEquals("MP3 320 kbps/44.1 kHz", qualityLabel("audio/mpeg", null, 44_100, 320_000))
        assertEquals("AAC 256 kbps/44.1 kHz", qualityLabel("audio/mp4a-latm", null, 44_100, 255_600))
    }

    @Test fun unknownPartsAreLeftOut() {
        assertEquals("OPUS 48 kHz", qualityLabel("audio/opus", null, 48_000, null))
        assertEquals("MP3 128 kbps", qualityLabel("audio/mpeg", null, null, 128_000))
        assertEquals("VORBIS", qualityLabel("audio/vorbis", null, null, null))
        assertEquals("44.1 kHz", qualityLabel(null, null, 44_100, null))
        assertEquals("NO_VALUE counts as unknown", "MP3", qualityLabel("audio/mpeg", -1, -1, -1))
        assertNull(qualityLabel(null, null, null, null))
    }
}
