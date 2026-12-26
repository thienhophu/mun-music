package com.munmusic.app.playback

import android.Manifest
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.MunMusicApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** App thật, service thật; chỉ MediaStore là giả. Nối từ ngoài vào bằng tên service như Android Auto. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = MunMusicApp::class)
class PlaybackServiceTest {
    private val app = RuntimeEnvironment.getApplication() as MunMusicApp

    private fun <T> ListenableFuture<T>.result(): T {
        waitUntil("an answer") { isDone }
        return get()
    }

    @Test fun aBrowserFindsTheLibraryAndTheModeButtons() {
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        val binder = service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name))
        assertNotNull(binder)
        shadowOf(app).setComponentNameAndServiceForBindService(name, binder)

        val browser = MediaBrowser.Builder(app, SessionToken(app, name)).buildAsync().result()
        assertEquals("root", browser.getLibraryRoot(null).result().value?.mediaId)
        assertEquals(4, browser.getChildren("root", 0, 10, null).result().value?.size)
        assertEquals(listOf("Song A"), browser.getChildren("songs", 0, 10, null).result().value?.map { it.mediaMetadata.title })

        fun buttons() = browser.mediaButtonPreferences.map { it.displayName.toString() }
        waitUntil("buttons") { buttons() == listOf("Shuffle off", "Repeat off") }
        browser.shuffleModeEnabled = true
        waitUntil("shuffle shown") { buttons() == listOf("Shuffle on", "Repeat off") }

        browser.release()
        service.destroy()
    }

    init {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        val media = FakeMedia()
        media.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, media)
        app.container.library.refresh()
        waitUntil("scanned") { app.container.library.index.value.tracks.isNotEmpty() }
    }

    private class FakeMedia : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = null
        override fun query(uri: Uri, columns: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
            MatrixCursor(columns).apply {
                newRow().add(MediaStore.Audio.Media._ID, 1).add(MediaStore.Audio.Media.TITLE, "Song A")
                    .add(MediaStore.Audio.Media.DISPLAY_NAME, "a.mp3").add(MediaStore.Audio.Media.RELATIVE_PATH, "Music/")
            }
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    }
}
