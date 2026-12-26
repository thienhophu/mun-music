package com.munmusic.app.cast

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.android.gms.cast.framework.CastContext
import com.munmusic.app.FakeMedia
import com.munmusic.app.MunMusicApp
import com.munmusic.app.R
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.playback.PlaybackService
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.playback.testExoPlayer
import com.munmusic.app.playback.toMediaItem
import com.munmusic.app.playback.track
import com.munmusic.app.playback.waitUntil
import com.munmusic.app.ui.player.speakerNote
import com.munmusic.app.ui.player.speakerRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Robolectric không có Google Play services, đúng như máy không có nó. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SpeakersTest {
    private val scope = CoroutineScope(Dispatchers.Main)

    @After fun stop() = scope.cancel()

    private fun shown(speakers: Speakers): List<SpeakerList> {
        val shown = mutableListOf<SpeakerList>()
        val job = scope.launch { speakers.list().toList(shown) }
        waitUntil("the list ends") { job.isCompleted }
        return shown
    }

    @Test fun withoutPlayServicesTheListSaysSo() {
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope)
        assertEquals(listOf(SpeakerList.Searching, SpeakerList.NoPlayServices), shown(speakers))
        val back = scope.launch { speakers.usePhone() }
        waitUntil("nothing to leave") { back.isCompleted }
        assertNull(speakers.connected.value)
    }

    @Test fun aBrokenCastLibraryIsTheSameAsNone() {
        var tries = 0
        val broken: suspend (android.content.Context) -> CastContext? = { tries++; error("broken") }
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope, broken)
        repeat(2) { assertEquals(SpeakerList.NoPlayServices, shown(speakers).last()) }
        assertEquals(1, tries)
    }

    @Config(application = MunMusicApp::class)
    @Test fun theServicePlaysAsBeforeWithoutPlayServices() {
        val app = RuntimeEnvironment.getApplication() as MunMusicApp
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        FakeMedia().install(app)
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        val binder = service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name))
        shadowOf(app).setComponentNameAndServiceForBindService(name, binder)
        val connecting = MediaController.Builder(app, SessionToken(app, name)).buildAsync()
        waitUntil("connected") { connecting.isDone }
        val asked = scope.launch { app.container.speakers.cast() }
        waitUntil("the answer about Play services") { asked.isCompleted }

        val controller = connecting.get()
        waitUntil("scanned") { app.container.library.index.value.tracks.size == 1 }
        controller.setMediaItem(app.container.library.index.value.tracks.single().toMediaItem())
        waitUntil("the queue") { controller.mediaItemCount == 1 }
        controller.release()
        service.destroy()
    }

    @Test fun theSheetAlwaysExplainsItself() {
        val kitchen = Speaker("1", "Kitchen")
        val both = SpeakerList.Found(listOf(kitchen, Speaker("2", "Bedroom")))
        assertEquals(listOf("Kitchen", "Bedroom"), speakerRows(both, null).map { it.name })
        assertEquals("the connected one has its own row", listOf("Bedroom"), speakerRows(both, "Kitchen").map { it.name })
        assertEquals(R.string.devices_none, speakerNote(SpeakerList.Found(emptyList()), null))
        assertEquals(R.string.devices_no_wifi, speakerNote(SpeakerList.NoWifi, null))
        assertEquals(emptyList<Speaker>(), speakerRows(SpeakerList.NoPlayServices, null))
    }

    @Test fun noSpeakersIsOnlySaidAfterLooking() {
        val kitchen = listOf(Speaker("1", "Kitchen"))
        assertEquals(SpeakerList.Searching, speakerList(wifi = true, emptyList(), firstLook = true))
        assertEquals(SpeakerList.Found(kitchen), speakerList(wifi = true, kitchen, firstLook = true))
        assertEquals(SpeakerList.Found(emptyList()), speakerList(wifi = true, emptyList(), firstLook = false))
        assertEquals(SpeakerList.NoWifi, speakerList(wifi = false, kitchen, firstLook = false))
    }

    /** Phím âm lượng chỉnh loa khi nhạc ở loa, và chỉnh máy khi nhạc ở máy. */
    @Test fun volumeKeysFollowTheMusic() {
        val app = RuntimeEnvironment.getApplication()
        val phone = testExoPlayer()
        val layer = SpeakerPlayer(phone)
        val cast = FakeCast(phone, layer.transfer)
        layer.attach(cast)
        val session = MediaSession.Builder(app, layer).setId("speaker").build()
        val connection = PlayerConnection(app, MutableStateFlow(LibraryIndex(listOf(track(1)))), scope) { session.token }
        connection.connect()
        connection.play(listOf(track(1)), 0)
        waitUntil("playing") { connection.state.value.current != null }
        assertFalse(connection.changeSpeakerVolume(up = true))
        cast.connect()
        // waitUntil hỏi điều kiện hai lần, nên phím chỉ được bấm trong điều kiện khi còn chưa có tác dụng.
        var taken = false
        waitUntil("on the speaker") { taken || connection.changeSpeakerVolume(up = true).also { taken = it } }
        waitUntil("louder") { cast.speaker.deviceVolume == 6 }
        assertTrue(connection.changeSpeakerVolume(up = false))
        waitUntil("softer") { cast.speaker.deviceVolume == 5 }
        connection.disconnect()
        session.release()
        layer.release()
    }
}
