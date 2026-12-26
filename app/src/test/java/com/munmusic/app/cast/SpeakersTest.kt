package com.munmusic.app.cast

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.mediarouter.media.MediaRouter
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.android.gms.cast.framework.CastContext
import com.munmusic.app.FakeMedia
import com.munmusic.app.MainActivity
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
import kotlinx.coroutines.CompletableDeferred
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
        speakers.usePhone()
        assertNull(speakers.connected.value)
    }

    /** Tính năng Cast có thể gửi số liệu cho Google, nên không gì của nó được chạy khi chưa mở bảng chọn thiết bị. */
    @Config(application = MunMusicApp::class)
    @Test fun nothingOfCastRunsBeforeTheSheetIsOpened() {
        val app = RuntimeEnvironment.getApplication() as MunMusicApp
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        FakeMedia().install(app)
        val service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        val binder = service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name))
        shadowOf(app).setComponentNameAndServiceForBindService(name, binder)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitUntil("scanned") { app.container.library.index.value.tracks.size == 1 }
        app.container.player.play(app.container.library.index.value.tracks, 0)
        waitUntil("the app controls the service") { app.container.player.state.value.current != null }
        val end = System.currentTimeMillis() + 500
        waitUntil("time to misbehave") { System.currentTimeMillis() > end }

        assertFalse("asked for Cast", app.container.speakers.wasAsked)
        assertNull("Google's Cast library", CastContext.getSharedInstance())
        val router = MediaRouter::class.java.getDeclaredField("sGlobal").apply { isAccessible = true }
        assertNull("the search for speakers", router.get(null))
        activity.pause().stop().destroy()
        service.destroy()
    }

    /** Hai loa trùng tên là hai loa; chỉ chính loa đang nối mới bị bỏ khỏi danh sách. */
    @Test fun twoSpeakersMayHaveTheSameName() {
        val first = Speaker("1", "Kitchen", device = "a")
        val second = Speaker("2", "Kitchen", device = "b")
        assertEquals(listOf(second), speakerRows(SpeakerList.Found(listOf(first, second)), first))
        assertEquals("one device found twice", 1, speakerRows(SpeakerList.Found(listOf(first, first.copy(id = "3"))), null).size)
    }

    /** Trong bảng của Android cũng đổi được từ loa này sang loa khác; mã mà thư viện Cast báo cho việc đó không được công bố. */
    @Test fun choosingAnotherSpeakerIsSeenFromTheRoute() {
        assertTrue(movesOn(ended = "a", selected = "b"))
        assertFalse("the same speaker, gone", movesOn(ended = "a", selected = "a"))
        assertFalse("back to the phone, or WiFi lost", movesOn(ended = "a", selected = null))
        assertFalse(movesOn(ended = null, selected = "b"))
    }

    /** Mở bảng chọn rồi đóng ngay, trước khi thư viện Cast nạp xong. */
    private fun openAndClose(speakers: Speakers) {
        val sheet = scope.launch { speakers.list().toList(mutableListOf()) }
        waitUntil("loading") { speakers.wasAsked }
        sheet.cancel()
        waitUntil("closed") { sheet.isCompleted }
    }

    @Test fun closingTheSheetEarlyStillTellsTheService() {
        // Không dựng được bản thật khi không có Play services; ở đây chỉ cần một đối tượng để nhận ra.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val cast = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, CastContext::class.java) as CastContext
        val answer = CompletableDeferred<CastContext?>()
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope) { answer.await() }
        openAndClose(speakers)
        answer.complete(cast)
        waitUntil("the service is told") { speakers.ready.value === cast }
    }

    @Test fun aFailureAfterClosingTheSheetIsNotKept() {
        var tries = 0
        val first = CompletableDeferred<CastContext?>()
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope) { if (++tries == 1) first.await() else null }
        openAndClose(speakers)
        first.complete(null)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shown(speakers)
        assertEquals(2, tries)
    }

    @Test fun openingTheSheetAgainTriesAgain() {
        var tries = 0
        val broken: suspend (android.content.Context) -> CastContext? = { tries++; null }
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope, broken)
        repeat(2) { shown(speakers) }
        assertEquals(2, tries)
    }

    @Test fun aBrokenCastLibraryIsTheSameAsNone() {
        var tries = 0
        val broken: suspend (android.content.Context) -> CastContext? = { tries++; error("broken") }
        val speakers = Speakers(RuntimeEnvironment.getApplication(), scope, broken)
        repeat(2) { assertEquals(SpeakerList.NoPlayServices, shown(speakers).last()) }
        assertEquals(2, tries)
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
        assertEquals(SpeakerList.NoPlayServices, shown(app.container.speakers).last())

        val controller = connecting.get()
        waitUntil("scanned") { app.container.library.index.value.tracks.size == 1 }
        controller.setMediaItem(app.container.library.index.value.tracks.single().toMediaItem())
        waitUntil("the queue") { controller.mediaItemCount == 1 }
        controller.release()
        service.destroy()
    }

    @Test fun theSheetAlwaysExplainsItself() {
        val kitchen = Speaker("1", "Kitchen", device = "a")
        val both = SpeakerList.Found(listOf(kitchen, Speaker("2", "Bedroom", device = "b")))
        assertEquals(listOf("Kitchen", "Bedroom"), speakerRows(both, null).map { it.name })
        assertEquals("the connected one has its own row", listOf("Bedroom"), speakerRows(both, kitchen).map { it.name })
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
