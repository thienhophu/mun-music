package com.munmusic.app.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.media.browse.MediaBrowser as PlatformBrowser
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.service.media.MediaBrowserService
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CarSide
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.session.legacy.MediaBrowserCompat
import androidx.media3.session.legacy.MediaMetadataCompat
import androidx.media3.session.legacy.PlaybackStateCompat
import com.munmusic.app.FakeMedia
import com.munmusic.app.MunMusicApp
import com.munmusic.app.silentWav
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

private const val AUTO = "com.google.android.projection.gearhead"
private const val SYSTEM_UI = "com.android.systemui"

/** App thật, service thật, nối từ ngoài vào bằng đường kiểu cũ như Android Auto; chỉ MediaStore và âm thanh là giả. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = MunMusicApp::class)
class CarControlsTest {
    private val app = RuntimeEnvironment.getApplication() as MunMusicApp
    private val media = FakeMedia((1..5).map { "Song $it" }).apply { sound = silentWav() }.install(app)
    private val name = ComponentName(app, PlaybackService::class.java)
    private var service: ServiceController<PlaybackService>? = null
    private val browsers = mutableListOf<PlatformBrowser>()

    init {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        rescan { it == 5 }
    }

    private fun rescan(done: (Int) -> Boolean) {
        app.container.library.refresh()
        waitUntil("scanned") { done(app.container.library.index.value.tracks.size) }
    }

    @After fun stop() {
        browsers.forEach { it.disconnect() }
        ShadowBinder.reset()
        service?.destroy()
    }

    private fun start(intent: Intent? = null): PlaybackService =
        Robolectric.buildService(PlaybackService::class.java, intent).create().also { service = it }.get()

    private val PlaybackService.session: MediaLibrarySession
        get() = onGetSession(MediaSession.ControllerInfo.createTestOnlyControllerInfo("x", 1, 1, 0, 0, true, Bundle.EMPTY, true))!!

    /** Xe nối vào service rồi mới điều khiển; thông báo của Media3 cũng nối lúc đó, và nút trên xe lấy theo nó. */
    private fun PlaybackService.car(): CarSide {
        onBind(Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(name))
        waitUntil("the notification") { session.mediaNotificationControllerInfo != null }
        return CarSide(session, AUTO, Process.myUid() + 1)
    }

    private val Player.ids get() = (0 until mediaItemCount).map { getMediaItemAt(it).mediaId.toInt() }

    private fun items(ids: IntRange) = ids.map { MediaItem.Builder().setMediaId("$it").build() }

    /** Người dùng nghe dở bài 3 trong 5 bài, rồi Android tắt service. */
    private fun leaveASavedQueue(repeat: Int = Player.REPEAT_MODE_OFF) {
        start().session.player.run {
            repeatMode = repeat
            setMediaItems(app.container.library.index.value.tracks.sortedBy { it.id }.map { it.toMediaItem() }, 2, 61_000)
        }
        service!!.destroy()
        service = null
    }

    /** Làm thư viện như đang quét dở, cho tới khi đặt lại thành true. */
    @Suppress("UNCHECKED_CAST")
    private fun holdLibrary(): MutableStateFlow<Boolean> {
        val loaded = app.container.library.javaClass.getDeclaredField("_loaded")
            .apply { isAccessible = true }.get(app.container.library) as MutableStateFlow<Boolean>
        // Lúc mở đầu có hai lần quét. Lần còn dở mà xong sau thì đặt lại thành true.
        do {
            loaded.value = false
            Thread.sleep(300)
        } while (loaded.value)
        return loaded
    }

    /** Nối vào service bằng MediaBrowser của Android, dưới tên app [by]. */
    private fun caller(service: PlaybackService, by: String): Context {
        val binder = service.onBind(Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(name))
        shadowOf(app).setComponentNameAndServiceForBindService(name, binder)
        val uid = Process.myUid() + 1
        shadowOf(app.packageManager).setPackagesForUid(uid, by)
        ShadowBinder.setCallingUid(uid)
        return object : ContextWrapper(app) {
            override fun getPackageName() = by
            override fun getApplicationContext(): Context = app
        }
    }

    private fun browse(service: PlaybackService, by: String, hints: Bundle? = null): PlatformBrowser? {
        var failed = false
        val browser = PlatformBrowser(
            caller(service, by), name,
            object : PlatformBrowser.ConnectionCallback() {
                override fun onConnectionFailed() {
                    failed = true
                }
            },
            hints,
        )
        browsers += browser
        browser.connect()
        waitUntil("connected or refused") { browser.isConnected || failed }
        return browser.takeIf { !failed }
    }

    private fun PlatformBrowser.children(id: String): List<PlatformBrowser.MediaItem> {
        var found: List<PlatformBrowser.MediaItem>? = null
        subscribe(
            id,
            object : PlatformBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: List<PlatformBrowser.MediaItem>) {
                    found = children
                }
            },
        )
        waitUntil("children of $id") { found != null }
        return found!!
    }

    private fun key(code: Int) =
        Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))

    /** Android gửi nút bấm cho receiver khai báo trong manifest; trả service vừa được khởi động, nếu có. */
    private fun pressWithNothingRunning(code: Int): PlaybackService? {
        val receiver = app.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(app.packageName), 0)
            .single().activityInfo
        assertEquals(MediaButtonReceiver::class.java.name, receiver.name)
        assertTrue(receiver.exported)
        MediaButtonReceiver().onReceive(app, key(code))
        val started = shadowOf(app).nextStartedService ?: return null
        assertEquals(name, started.component)
        return start(started).also { service!!.startCommand(0, 1) }
    }

    private val PlaybackService.foreground: Notification? get() = shadowOf(this).lastForegroundNotification

    @Test fun thePlayButtonWakesAStoppedServiceWhereItLeftOff() {
        leaveASavedQueue()
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        assertNotNull("in the foreground before anything is loaded", woken.foreground)
        val player = woken.session.player
        // Đọc ngay lúc hàng chờ được đặt vào: âm thanh giả "phát" hết phần đã nạp trong chớp mắt, nên sau đó vị trí vô nghĩa.
        var placed: Pair<String?, Long>? = null
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (placed == null && !timeline.isEmpty) placed = player.currentMediaItem?.mediaId to player.currentPosition
            }
        })
        waitUntil("playing the old queue") { player.playWhenReady && player.mediaItemCount == 5 }
        assertEquals("3" to 61_000L, placed)
        settle()
        assertFalse(shadowOf(woken).isStoppedBySelf)
    }

    @Test fun thePlayButtonWithoutASavedQueuePlaysEverything() {
        val player = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)!!.session.player
        waitUntil("playing") { player.playWhenReady && player.mediaItemCount == 5 }
        assertEquals(0, player.currentMediaItemIndex)
    }

    /** Service được gọi dậy mà không lên foreground thì Android làm văng app. */
    @Test fun thePlayButtonWithNothingToPlayStopsQuietly() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        media.titles = emptyList()
        rescan { it == 0 }
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        assertNotNull(woken.foreground)
        waitUntil("stopped") { shadowOf(woken).isStoppedBySelf }
        assertTrue(shadowOf(woken).isForegroundStopped)
        assertFalse("a song added later must not start by itself", woken.session.player.playWhenReady)
    }

    /** Đang có cuộc gọi: Android không cho phát. Media3 vẫn hiện bài, tạm dừng, nên lời hứa với Android được giữ. */
    @Test fun thePlayButtonDuringACallKeepsTheQueuePaused() {
        leaveASavedQueue()
        shadowOf(app.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        assertNotNull(woken.foreground)
        waitUntil("the queue") { woken.session.player.mediaItemCount == 5 }
        settle()
        settle()
        assertFalse(woken.session.player.playWhenReady)
        assertEquals("3", woken.session.player.currentMediaItem?.mediaId)
        assertFalse(shadowOf(woken).isStoppedBySelf)
    }

    /** App đã nạp hàng chờ mà chưa mở file, hoặc cả hàng chờ vừa lỗi: xe vẫn phải thấy bài, và không tự phát. */
    @Test fun aQueueThatIsNotOpenIsShownPausedInTheCar() {
        val service = start()
        val car = service.car()
        val player = service.session.player
        player.setMediaItems(app.container.library.index.value.tracks.map { it.toMediaItem() })
        player.playWhenReady = true
        assertEquals(Player.STATE_IDLE, player.playbackState)
        browse(service, AUTO)
        waitUntil("paused") { car.state?.state == PlaybackStateCompat.STATE_PAUSED }
        assertFalse(player.playWhenReady)
    }

    /** Với xe, Media3 đưa câu này vào trạng thái phát rồi rút ra ngay, nên ở đây chỉ thấy được qua MediaController. */
    @Test fun aSkippedSongIsExplainedInTheCar() {
        val service = start()
        val told = mutableListOf<String>()
        val listener = object : MediaController.Listener {
            override fun onError(controller: MediaController, sessionError: SessionError) {
                told += sessionError.message
            }
        }
        val controller = MediaController.Builder(app, service.session.token).setListener(listener).buildAsync()
        waitUntil("connected") { controller.isDone }
        assertTrue(controller.get().isConnected)
        media.broken = setOf(1)
        service.session.player.run {
            setMediaItems(app.container.library.index.value.tracks.map { it.toMediaItem() })
            prepare()
        }
        waitUntil("told") { told.firstOrNull() == "Can't play \"Song 1\", skipped to the next song" }
        controller.get().release()
    }

    @Test fun aSlowLibraryKeepsTheServiceInTheForeground() {
        leaveASavedQueue()
        val gate = holdLibrary()
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        settle()
        assertNotNull(woken.foreground)
        assertFalse(shadowOf(woken).isForegroundStopped)
        assertFalse(shadowOf(woken).isStoppedBySelf)
        gate.value = true
        waitUntil("playing") { woken.session.player.run { playWhenReady && currentMediaItem?.mediaId == "3" } }
    }

    /** Như [waitUntil] nhưng chạy từng việc một, và không lúc nào service được rời foreground, dù chỉ thoáng qua. */
    private fun PlaybackService.staysInForegroundUntil(what: String, condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            assertTrue("timed out waiting for: $what", System.currentTimeMillis() < end)
            while (!main.isIdle) {
                main.runOneTask()
                assertFalse("left the foreground before: $what", shadowOf(this).isForegroundStopped)
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            Thread.sleep(5)
        }
    }

    private val PlaybackService.title get() = foreground?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    /** Mất foreground giữa chừng thì phải xin lại từ nền, và Android 12 trở lên có thể từ chối. */
    @Test fun theForegroundIsKeptUntilTheSavedQueuePlays() {
        leaveASavedQueue(Player.REPEAT_MODE_ALL)
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        woken.staysInForegroundUntil("the song's notification") { woken.title?.startsWith("Song") == true }
        assertEquals(Player.REPEAT_MODE_ALL, woken.session.player.repeatMode)
        assertTrue(woken.session.player.playWhenReady)
        val end = System.currentTimeMillis() + 1_500
        woken.staysInForegroundUntil("time passed") { System.currentTimeMillis() > end }
    }

    @Test fun aSlowLibraryKeepsTheForegroundUntilPlayback() {
        leaveASavedQueue(Player.REPEAT_MODE_ALL)
        val gate = holdLibrary()
        val woken = pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_PLAY)!!
        val end = System.currentTimeMillis() + 1_500
        woken.staysInForegroundUntil("time passed") { System.currentTimeMillis() > end }
        assertEquals("Loading", woken.title)
        gate.value = true
        woken.staysInForegroundUntil("the song's notification") { woken.title?.startsWith("Song") == true }
        assertTrue(woken.session.player.playWhenReady)
    }

    /** Media3 nhớ mãi là đã từng lên foreground, kể cả sau khi đã rời. */
    @Test fun aServiceThatLeftTheForegroundReturnsToItWhenWoken() {
        val service = start()
        service.setForegroundServiceTimeoutMs(0)
        service.car()
        val player = service.session.player
        player.setMediaItems(app.container.library.index.value.tracks.map { it.toMediaItem() })
        player.prepare()
        player.play()
        waitUntil("in the foreground") { service.foreground != null }
        player.pause()
        waitUntil("left it") { shadowOf(service).isForegroundStopped }

        // Đang có cuộc gọi: mất quyền phát, và xin lại thì bị từ chối.
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        val request = audio.lastAudioFocusRequest.audioFocusRequest
        val listener = request.javaClass.getDeclaredField("mFocusListener").apply { isAccessible = true }.get(request)
        (listener as AudioManager.OnAudioFocusChangeListener).onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        settle()
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        service.onStartCommand(key(KeyEvent.KEYCODE_MEDIA_PLAY), 0, 2)
        assertFalse("the promise to Android is kept at once", shadowOf(service).isForegroundStopped)
        waitUntil("left it again") { shadowOf(service).isForegroundStopped }
        assertFalse(player.playWhenReady)
        assertEquals(5, player.mediaItemCount)
        val left = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertTrue("no Loading left behind", left.extras.getCharSequence(Notification.EXTRA_TITLE).toString().startsWith("Song"))
    }

    /** Database chưa trả lời thì chưa biết bài có được yêu thích không; trái tim rỗng lúc đó sẽ làm người lái bấm nhầm thành bỏ. */
    @Test fun noHeartUntilTheFavoritesAreKnown() {
        val collection = app.container.collection
        runBlocking { collection.toggleFavorite(app.container.library.index.value.tracks.first { it.title == "Song 1" }) }
        val answered = MutableStateFlow(false)
        collection.javaClass.declaredFields.filter { it.name.endsWith("avoriteKeys") }.forEach { field ->
            field.isAccessible = true
            val real = field.get(collection) as Flow<*>
            field.set(
                collection,
                flow {
                    answered.first { it }
                    emitAll(real)
                },
            )
        }
        val service = start()
        val car = service.car()
        service.session.player.setMediaItems(app.container.library.index.value.tracks.sortedBy { it.id }.map { it.toMediaItem() })
        waitUntil("the queue") { car.state?.let { car.can(PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM) } == true }
        settle()
        assertEquals(listOf("Shuffle off", "Repeat off"), car.buttons)
        answered.value = true
        waitUntil("a full heart") { car.buttons == listOf("Shuffle off", "In favorites", "Repeat off") }
    }

    /** Để việc còn đang chờ, nếu có, kịp chạy. */
    private fun settle() {
        val end = System.currentTimeMillis() + 1_500
        waitUntil("time passed") { System.currentTimeMillis() > end }
    }

    @Test fun onlyPlayButtonsWakeTheService() {
        assertNull(pressWithNothingRunning(KeyEvent.KEYCODE_MEDIA_NEXT))
    }

    /** Thẻ "nghe tiếp" của Android; không khai báo receiver thì Media3 từ chối câu hỏi này. */
    @Test fun theSystemIsToldWhichSongWouldResume() {
        leaveASavedQueue()
        val recent = Bundle().apply { putBoolean(MediaBrowserService.BrowserRoot.EXTRA_RECENT, true) }
        shadowOf(app.packageManager).setPackagesForUid(Process.myUid() + 1, SYSTEM_UI)
        val service = start()
        val browser = browse(service, SYSTEM_UI, recent)!!
        assertEquals(listOf("Song 3"), browser.children(browser.root).map { it.description.title })
        assertEquals("asking is not playing", 0, service.session.player.mediaItemCount)
    }

    @Test fun theCarShowsTheLastSongWithoutPlayingIt() {
        leaveASavedQueue()
        val service = start()
        val car = service.car()
        val browser = browse(service, AUTO)!!
        waitUntil("the last song") { car.metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE) == "Song 3" }
        waitUntil("a state the car can show") { car.state?.state !in listOf(null, PlaybackStateCompat.STATE_NONE) }
        settle()
        assertFalse(service.session.player.playWhenReady)
        assertNull("no foreground service without playback", service.foreground)
        assertEquals(listOf("Songs", "Playlists", "Folders", "Lyrics"), browser.children(browser.root).map { it.description.title })

        car.play()
        waitUntil("playing") { service.session.player.playWhenReady }
        assertEquals("3", service.session.player.currentMediaItem?.mediaId)
    }

    @Test fun anotherAppBrowsingChangesNothing() {
        leaveASavedQueue()
        val service = start()
        browse(service, "com.android.bluetooth")
        settle()
        assertEquals(0, service.session.player.mediaItemCount)
    }

    @Test fun theCarIsToldHowToDrawLists() {
        val extras = browse(start(), AUTO)!!.extras!!
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, extras.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM, extras.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE),
        )
        assertTrue(extras.getBoolean("android.media.browse.SEARCH_SUPPORTED"))
    }

    @Test fun nextAndPreviousWorkAtBothEnds() {
        val service = start()
        val car = service.car()
        val player = service.session.player
        car.pick("songs/track/5")
        waitUntil("playing the last song") { player.playWhenReady && player.currentMediaItem?.mediaId == "5" }
        waitUntil("both buttons") {
            car.state != null && car.can(PlaybackStateCompat.ACTION_SKIP_TO_NEXT) && car.can(PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)
        }
        car.next()
        waitUntil("back to the first song") { player.currentMediaItemIndex == 0 }
        assertTrue(player.playWhenReady)
        assertEquals("repeat stays off", Player.REPEAT_MODE_OFF, player.repeatMode)
        // Bài giả hết rất nhanh; dừng để bài không tự chuyển.
        player.pause()
        player.seekTo(0, 0)
        assertTrue(car.can(PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS))
        car.previous()
        settle()
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test fun steeringWheelKeysReachTheRunningService() {
        val service = start()
        val player = service.session.player
        player.setMediaItems(app.container.library.index.value.tracks.map { it.toMediaItem() })
        fun press(code: Int) = service.onStartCommand(key(code), 0, 1)
        press(KeyEvent.KEYCODE_MEDIA_NEXT)
        waitUntil("next") { player.currentMediaItemIndex == 1 }
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitUntil("play") { player.playWhenReady }
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        waitUntil("pause") { !player.playWhenReady }
        // Bài giả chạy rất nhanh; quá 3 giây thì nút này chỉ về đầu bài.
        player.seekTo(1, 0)
        press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        waitUntil("previous") { player.currentMediaItemIndex == 0 }
    }

    @Test fun aSongTouchedInTheCarsQueuePlays() {
        val service = start()
        val player = service.session.player
        val car = service.car()
        player.setMediaItems(app.container.library.index.value.tracks.map { it.toMediaItem() })
        waitUntil("the queue") { car.state?.let { car.can(PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM) } == true }
        car.pickFromQueue(3)
        waitUntil("playing it") { player.currentMediaItemIndex == 3 && player.playWhenReady }
    }

    @Test fun theFavoriteButtonShowsAndChangesTheCurrentSong() {
        val service = start()
        val car = service.car()
        val player = service.session.player
        val collection = app.container.collection
        fun favorites() = runBlocking { collection.favorites.first().map { it.title } }
        assertTrue("no song, no heart", car.buttons.none { "favorites" in it })

        car.pick("songs/track/2")
        waitUntil("picked") { player.mediaItemCount == 5 }
        player.pause()
        player.seekTo(1, 0)
        waitUntil("an empty heart") { car.buttons == listOf("Shuffle off", "Not in favorites", "Repeat off") }
        car.press("Not in favorites")
        waitUntil("a full heart") { car.buttons == listOf("Shuffle off", "In favorites", "Repeat off") }
        assertEquals(listOf("Song 2"), favorites())
        car.next()
        waitUntil("the next song has its own heart") { "Not in favorites" in car.buttons }
        car.previous()
        waitUntil("and back") { "In favorites" in car.buttons }

        // Đổi trong app thì xe cũng thấy.
        runBlocking { collection.toggleFavorite(player.currentMediaItem!!.toTrack()) }
        waitUntil("removed in the app") { "Not in favorites" in car.buttons }
        car.press("Shuffle off")
        waitUntil("other buttons still work") { car.buttons.first() == "Shuffle on" }
    }

    /** Đang nối xe, dừng ở câu "A" của Song 1; bài đó đã có lyric trong máy nên không hỏi mạng. */
    private fun inCarWithLyrics(): Triple<FakeCar, PlaybackService, CarSide> {
        media.durationMs = 180_000
        media.artist = "Artist"
        app.container.library.refresh()
        val index = app.container.library.index
        waitUntil("lengths") { index.value.tracks.all { it.durationMs > 0 } }
        val songs = index.value.tracks.sortedBy { it.id }
        songs.forEach { app.container.lyrics.save(it, if (it.id == 1L) "[00:10]A\n[00:14]B" else null) }
        val phone = FakeCar(app).apply { connected = true }
        val service = start()
        val car = service.car()
        service.session.player.run {
            setMediaItems(songs.map { it.toMediaItem() })
            prepare()
            waitUntil("open") { isCurrentMediaItemSeekable }
            seekTo(10_000)
        }
        return Triple(phone, service, car)
    }

    /** Xe mở danh sách [id]; trả về việc đóng nó. Chỉ MediaBrowserCompat mới cho Media3 biết một danh sách đang được mở. */
    private fun open(service: PlaybackService, id: String, onRows: (List<String>) -> Unit = {}): () -> Unit {
        val browser = MediaBrowserCompat(caller(service, AUTO), name, MediaBrowserCompat.ConnectionCallback(), null)
        browser.connect()
        waitUntil("connected") { browser.isConnected }
        val rows = object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String?, children: List<MediaBrowserCompat.MediaItem>?, options: Bundle?) =
                onRows(children.orEmpty().map { it.description.title.toString() })
        }
        browser.subscribe(id, Bundle.EMPTY, rows)
        return {
            browser.unsubscribe(id, rows)
            browser.disconnect()
        }
    }

    private val CarSide.showsLyricCover get() = "/lyrics/" in metadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI).orEmpty()

    private val CarSide.lines
        get() = metadata?.run { getString(MediaMetadataCompat.METADATA_KEY_TITLE) to getString(MediaMetadataCompat.METADATA_KEY_ARTIST) }

    @Test fun theSmallCardGetsLyricsInTheCoverAndTheOpenAppInTheTitle() {
        val (_, service, car) = inCarWithLyrics()
        open(service, "root")
        waitUntil("the button") { car.buttons.first() == "Lyrics off" }
        car.press("Lyrics off")
        waitUntil("the small card") { car.showsLyricCover }
        assertEquals("Song 1", car.lines?.first)
        val close = open(service, "songs")
        waitUntil("the open app") { car.lines == "A" to "B" && !car.showsLyricCover }
        close()
        waitUntil("the small card again") { car.showsLyricCover && car.lines?.first == "Song 1" }
    }

    @Test fun theLyricsButtonSwapsTheTitleInTheCar() {
        val (_, service, car) = inCarWithLyrics()
        open(service, "songs")
        waitUntil("the button") { car.buttons == listOf("Lyrics off", "Not in favorites", "Shuffle off", "Repeat off") }
        assertEquals("Song 1", car.lines?.first)
        car.press("Lyrics off")
        waitUntil("the line") { car.lines == "A" to "B" }
        waitUntil("the button is on") { car.buttons.first() == "Lyrics on" }
        car.press("Lyrics on")
        waitUntil("the title") { car.lines?.first == "Song 1" }
    }

    @Test fun theTabNeedsTheButton() {
        val (_, service, car) = inCarWithLyrics()
        waitUntil("the button") { car.buttons.first() == "Lyrics off" }
        var rows = emptyList<String>()
        val close = open(service, "lyrics") { rows = it }
        waitUntil("how to turn them on") { rows == listOf("Turn on Lyrics in the player to see them here") }
        settle()
        assertEquals(1, rows.size)
        car.press("Lyrics off")
        waitUntil("the lines") { rows == listOf("▶\uFE0E A", "\u2003 B") }
        close()
    }

    @Test fun unpluggingTheCarRestoresThePhone() {
        val (phone, service, car) = inCarWithLyrics()
        open(service, "songs")
        waitUntil("the button") { car.buttons.first() == "Lyrics off" }
        car.press("Lyrics off")
        waitUntil("the line") { car.lines == "A" to "B" }
        phone.connected = false
        waitUntil("the title") { car.lines?.first == "Song 1" }
        waitUntil("the usual buttons") { car.buttons == listOf("Shuffle off", "Not in favorites", "Repeat off") }
    }

    @Test fun theLyricsChoiceAndTheRealTitleSurviveARestart() {
        val (_, _, car) = inCarWithLyrics()
        waitUntil("the button") { car.buttons.first() == "Lyrics off" }
        car.press("Lyrics off")
        waitUntil("the line") { car.showsLyricCover }
        service!!.destroy()
        val again = start()
        val carAgain = again.car()
        browse(again, AUTO)
        waitUntil("the saved queue") { again.session.player.mediaItemCount == 5 }
        assertEquals("Song 1", again.session.player.currentMediaItem!!.mediaMetadata.title)
        waitUntil("still on") { carAgain.buttons.firstOrNull() == "Lyrics on" && carAgain.showsLyricCover }
    }
}
