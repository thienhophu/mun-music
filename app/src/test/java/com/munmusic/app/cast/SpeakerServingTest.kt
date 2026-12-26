package com.munmusic.app.cast

import android.net.wifi.WifiManager
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.FakeMedia
import com.munmusic.app.R
import com.munmusic.app.playback.testExoPlayer
import com.munmusic.app.playback.toMediaItem
import com.munmusic.app.playback.tracks
import com.munmusic.app.playback.waitUntil
import com.munmusic.app.silentWav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import kotlin.concurrent.thread

/** Từ lúc nối loa tới lúc rời: server thật, file thật qua MediaStore giả; chỉ loa là giả. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SpeakerServingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sound = silentWav()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val phone = testExoPlayer()
    private val layer = SpeakerPlayer(phone)
    private val cast = FakeCast(phone, layer.transfer)
    private val address = MutableStateFlow<String?>("127.0.0.1")
    private val reasons = mutableListOf<Int>()
    private val serving = SpeakerServing(app, scope, layer, address) { reasons += it }

    init {
        FakeMedia().apply { sound = this@SpeakerServingTest.sound }.install(app)
        layer.attach(cast)
        layer.onCasting = { if (it) serving.start() else serving.stop() }
        layer.setMediaItems(tracks(1L..2L).map { it.toMediaItem() })
        layer.prepare()
        waitUntil("ready") { layer.playbackState == Player.STATE_READY }
    }

    @After fun stop() {
        serving.stop()
        scope.cancel()
        layer.release()
    }

    private fun loads(count: Int): Load {
        waitUntil("load $count") { cast.speaker.loads.size == count }
        return cast.speaker.loads.last()
    }

    private val Load.address get() = items.first().localConfiguration!!.uri.toString()

    /** Trả lời của server, hoặc -1 khi không còn ai nghe. Hỏi từ luồng khác, vì luồng chính là của app. */
    private fun ask(url: String): Pair<Int, ByteArray> {
        var answer = -1 to ByteArray(0)
        thread {
            try {
                val connection = URI(url).toURL().openConnection() as HttpURLConnection
                answer = connection.responseCode to (if (connection.responseCode == 200) connection.inputStream.readBytes() else ByteArray(0))
            } catch (_: IOException) {
            }
        }.join()
        return answer
    }

    @Test fun theSpeakerCanFetchTheSongUntilItLeaves() {
        cast.connect()
        val url = loads(1).address
        val (status, body) = ask(url)
        assertEquals(200, status)
        assertArrayEquals(sound.readBytes(), body)
        assertEquals("not in the queue", 404, ask(url.replace("/track/1/", "/track/3/")).first)
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertEquals(1, shadowOf(app.getSystemService(WifiManager::class.java)).activeLockCount)

        cast.disconnect()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertEquals(0, shadowOf(app.getSystemService(WifiManager::class.java)).activeLockCount)
        waitUntil("the server is gone") { ask(url).first == -1 }
    }

    /** Tạm dừng rồi quên: máy phải được ngủ. Phát lại thì khóa được giữ lại, và server vẫn còn. */
    @Test fun aLongPauseLetsThePhoneSleep() {
        fun held() = ShadowPowerManager.getLatestWakeLock().isHeld to
            shadowOf(app.getSystemService(WifiManager::class.java)).activeLockCount
        fun pass(minutes: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(minutes))
        layer.play()
        waitUntil("playing") { layer.isPlaying }
        cast.connect()
        val url = loads(1).address
        cast.speaker.opens()
        pass(60)
        assertEquals("playing", true to 1, held())
        layer.pause()
        pass(5)
        assertEquals("a short pause", true to 1, held())
        layer.play()
        pass(1)
        layer.pause()
        pass(9)
        assertEquals("counted from the last pause", true to 1, held())
        pass(2)
        assertEquals(false to 0, held())
        assertEquals("the server stays", 200, ask(url).first)
        layer.play()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true to 1, held())
    }

    /** Service tắt đột ngột thì chỉ có scope bị hủy. */
    @Test fun theServerDiesWithTheService() {
        cast.connect()
        val url = loads(1).address
        scope.cancel()
        waitUntil("the server is gone") { ask(url).first == -1 }
    }

    @Test fun everyConnectionHasNewAddresses() {
        cast.connect()
        val first = loads(1).address
        cast.disconnect()
        cast.connect()
        assertNotEquals(URI(first).path.split('/')[1], URI(loads(2).address).path.split('/')[1])
    }

    @Test fun aShortGapInTheWifiIsForgiven() {
        cast.connect()
        val first = loads(1).address
        address.value = null
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        address.value = "127.0.0.1"
        assertNotEquals(first, loads(2).address)
        assertTrue(reasons.isEmpty())
    }

    @Test fun noWifiIsExplained() {
        address.value = null
        cast.connect()
        waitUntil("gave up") { reasons.isNotEmpty() }
        assertEquals(listOf(R.string.speaker_no_wifi), reasons)
    }

    @Test fun anAddressThatCannotBeUsedIsExplained() {
        address.value = "203.0.113.7"
        cast.connect()
        waitUntil("gave up") { reasons.isNotEmpty() }
        assertEquals(listOf(R.string.speaker_failed), reasons)
    }
}
