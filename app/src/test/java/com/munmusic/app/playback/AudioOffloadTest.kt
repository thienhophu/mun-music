package com.munmusic.app.playback

import android.os.Bundle
import android.os.Process
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.munmusic.app.MunMusicApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric không có chip âm thanh: chỉ kiểm tra được cài đặt, offload thật phải thử trên điện thoại. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AudioOffloadTest {
    @Test fun offloadIsOnAndOnlyWithGaplessPlayback() {
        val preferences = offloadPreferences()
        assertEquals(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED, preferences.audioOffloadMode)
        assertTrue(preferences.isGaplessSupportRequired)
    }

    /** Service cần [MunMusicApp] thật để lấy thư viện. */
    @Config(application = MunMusicApp::class)
    @Test fun theServicePlayerUsesThesePreferences() {
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        val controller = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.munmusic.app", /* pid = */ 1, Process.myUid(), /* libraryVersion = */ 0, /* interfaceVersion = */ 0,
            /* trusted = */ true, Bundle.EMPTY, /* isPackageNameVerified = */ true,
        )
        try {
            val player = service.get().onGetSession(controller)!!.player
            assertEquals(offloadPreferences(), player.trackSelectionParameters.audioOffloadPreferences)
        } finally {
            service.destroy()
        }
    }
}
