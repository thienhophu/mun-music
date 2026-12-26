package com.munmusic.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.munmusic.app.playback.CarLibrary
import com.munmusic.app.playback.PlaybackService
import com.munmusic.app.playback.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** App thật và màn hình thật, bắt đầu khi chưa có quyền đọc nhạc. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = MunMusicApp::class)
class MainActivityTest {
    private val app = RuntimeEnvironment.getApplication() as MunMusicApp
    private val media = FakeMedia(emptyList()).install(app)
    private val library = app.container.library
    private val car = CarLibrary(library::awaitLoaded, app.container.collection, app, library.index)
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    @After fun stop() = scope.cancel()

    init {
        // Ở đây không cần trình phát.
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        waitUntil("scanned") { library.loaded.value }
    }

    private fun allowInSettings(vararg songs: String) {
        media.titles = songs.toList()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
    }

    private fun onTheCar() = runBlocking { car.children("songs")!!.map { it.mediaMetadata.title.toString() } }

    /** Tiến trình còn sống vì xe hoặc service, và đã quét lúc chưa có quyền. */
    @Test fun permissionGrantedInSettingsIsNoticedWhenTheAppOpens() {
        assertEquals(listOf("Allow music access in Mun Music on your phone"), onTheCar())
        allowInSettings("Song A")
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start()
        waitUntil("scanned again") { library.index.value.tracks.size == 1 }
        assertEquals(listOf("Song A"), onTheCar())

        // Quyền không đổi thì không quét lại mỗi lần mở app.
        val index = library.index.value
        activity.stop().start()
        settle()
        assertEquals(index, library.index.value)
        activity.stop().destroy()
    }

    /** Bật quyền rồi lên xe luôn, không mở app. */
    @Test fun permissionGrantedInSettingsIsNoticedWhenTheCarConnects() {
        allowInSettings("Song A")
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        service.get().onGetSession(
            MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example.car", 1, 1, 0, 0, true, Bundle.EMPTY, true),
        )
        waitUntil("scanned again") { library.index.value.tracks.size == 1 }
        assertEquals(listOf("Song A"), onTheCar())
        service.destroy()
    }

    @Test fun aVoiceRequestWithoutPermissionSaysWhy() {
        assertEquals("No access to the music on this phone", answerToVoiceRequest())
        allowInSettings()
        assertEquals("No songs found", answerToVoiceRequest())
    }

    private fun answerToVoiceRequest(): String {
        val messages = CopyOnWriteArrayList<String>()
        val watching = scope.launch { app.container.player.state.collect { state -> state.message?.let(messages::add) } }
        val spoken = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        val activity = Robolectric.buildActivity(MainActivity::class.java, spoken).create().start()
        waitUntil("a message") { messages.isNotEmpty() }
        watching.cancel()
        activity.stop().destroy()
        messages.forEach(app.container.player::messageShown)
        return messages.first()
    }

    private fun settle() {
        val end = System.currentTimeMillis() + 300
        waitUntil("time passed") { System.currentTimeMillis() > end }
    }
}
