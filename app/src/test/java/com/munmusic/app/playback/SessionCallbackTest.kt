package com.munmusic.app.playback

import android.os.Bundle
import android.os.Process
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Bộ lọc ai được nối vào session. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SessionCallbackTest {
    private val player = testExoPlayer()
    private val session = MediaSession.Builder(RuntimeEnvironment.getApplication(), player).build()
    private val callback = SessionCallback(CoroutineScope(Dispatchers.Main)) { null }

    @After fun release() {
        session.release()
        player.release()
    }

    private fun accepts(uid: Int, trusted: Boolean): Boolean {
        val controller = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.example.other", /* pid = */ 1, uid, /* libraryVersion = */ 0, /* interfaceVersion = */ 0,
            trusted, Bundle.EMPTY, /* isPackageNameVerified = */ true,
        )
        return callback.onConnect(session, controller).isAccepted
    }

    @Test fun untrustedAppIsRejected() = assertFalse(accepts(Process.myUid() + 1, trusted = false))

    @Test fun thisAppIsAccepted() = assertTrue(accepts(Process.myUid(), trusted = false))

    @Test fun trustedControllerIsAccepted() = assertTrue(accepts(Process.myUid() + 1, trusted = true))
}
