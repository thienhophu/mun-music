package com.munmusic.app.playback

import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.FakeMedia
import com.munmusic.app.MunMusicApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** App thật, service thật: Android tắt service sau khi tạm dừng lâu, rồi người dùng mở lại app. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = MunMusicApp::class)
class QueueAfterServiceRestartTest {
    private val app = RuntimeEnvironment.getApplication() as MunMusicApp

    init {
        FakeMedia((1..9).map { "Song $it" }).install(app)
        app.container.library.refresh()
        waitUntil("scanned") { app.container.library.index.value.tracks.isNotEmpty() }
    }

    private fun <T> ListenableFuture<T>.result(): T {
        waitUntil("an answer") { isDone }
        return get()
    }

    private fun <T> withService(block: ServiceController<PlaybackService>.(MediaBrowser) -> T): T {
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        val binder = service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name))
        shadowOf(app).setComponentNameAndServiceForBindService(name, binder)
        val browser = MediaBrowser.Builder(app, SessionToken(app, name)).buildAsync().result()
        return service.block(browser).also {
            browser.release()
            service.destroy()
        }
    }

    private fun Player.ids() = (0 until mediaItemCount).map { getMediaItemAt(it).mediaId.toInt() }

    @Test fun theAppFindsItsQueueAgainPaused() {
        val order = withService { app ->
            app.setMediaItems((2..8).map { MediaItem.Builder().setMediaId("$it").build() }, 3, 61_000)
            waitUntil("queue") { app.ids() == (2..8).toList() }
            app.shuffleModeEnabled = true
            app.repeatMode = Player.REPEAT_MODE_ALL
            waitUntil("modes") { app.currentTimeline.playOrder(true).first() == 3 }
            app.currentTimeline.playOrder(true)
        }
        withService { app ->
            waitUntil("restored") { app.ids() == (2..8).toList() }
            assertEquals(3, app.currentMediaItemIndex)
            assertEquals(61_000, app.currentPosition)
            assertEquals(Player.REPEAT_MODE_ALL, app.repeatMode)
            assertEquals(order, app.currentTimeline.playOrder(app.shuffleModeEnabled))
            assertFalse(app.playWhenReady)
        }
    }
}
