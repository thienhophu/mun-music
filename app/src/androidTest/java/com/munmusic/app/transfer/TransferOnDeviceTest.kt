package com.munmusic.app.transfer

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** Server thật, sink thật và trang thật, trên 127.0.0.1 của điện thoại, với PIN do chính test tạo. */
@RunWith(AndroidJUnit4::class)
class TransferOnDeviceTest {
    @get:Rule val music = TestMusic()

    private val ids = UploadIds()
    private val id = "0123456789abcdef0123456789abcdef"
    private val song = Random(1).nextBytes(300_000)
    private val events = CopyOnWriteArrayList<TransferEvent>()
    private val page by lazy { music.context.assets.open("transfer/index.html").use { it.readBytes() } }

    private var auth = newAuth()
    private var server: TransferServer? = null
    private var port = 0

    private fun newAuth() = PinAuth(SystemClock::elapsedRealtime, SecureRandom())

    /** Mỗi lần bật là một server mới với PIN mới, như trong app. */
    private fun start() {
        auth = newAuth()
        server = TransferServer(music.sink, auth, page, ids) { events += it }.also { port = it.start("127.0.0.1") }
    }

    @After fun stopServer() {
        server?.stop()
    }

    /** Dùng socket thẳng: Android chặn HTTP không mã hóa ở phía gửi, và socket cho phép ngắt giữa chừng. */
    private inner class Client : AutoCloseable {
        val socket = Socket("127.0.0.1", port).apply { soTimeout = 60_000 }
        private val input = socket.getInputStream().buffered()
        private val output = socket.getOutputStream()

        fun send(first: String, vararg headers: String) {
            send((listOf("$first HTTP/1.1", "Host: 127.0.0.1") + headers).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
        }

        fun send(bytes: ByteArray) {
            output.write(bytes)
            output.flush()
        }

        fun answer(): Pair<Int, ByteArray> {
            val status = line().split(' ')[1].toInt()
            var length = 0
            while (true) {
                val header = line()
                if (header.isEmpty()) break
                if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            val body = ByteArray(length)
            var size = 0
            while (size < length) size += input.read(body, size, length - size).also { check(it > 0) }
            return status to body
        }

        private fun line(): String = input.line()

        fun login(): String {
            send("POST /api/login", "X-Mun-Music: 1", "Content-Length: 6")
            send(auth.pin.toByteArray())
            val (status, body) = answer()
            assertEquals(200, status)
            return body.decodeToString()
        }

        fun put(path: String, length: Long, token: String, uploadId: String? = null) = send(
            "PUT /api/upload?path=" + URLEncoder.encode(path, "UTF-8").replace("+", "%20"),
            *listOfNotNull("X-Session: $token", "Content-Length: $length", uploadId?.let { "X-Upload-Id: $it" }).toTypedArray(),
        )

        fun upload(path: String, bytes: ByteArray, token: String, uploadId: String? = null): String {
            put(path, bytes.size.toLong(), token, uploadId)
            send(bytes)
            return answer().let { (status, body) -> "$status ${body.decodeToString()}" }
        }

        override fun close() = socket.close()
    }

    private fun InputStream.line(): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = read()
            check(b != -1) { "connection closed" }
            if (b == '\n'.code) return line.toString("UTF-8").removeSuffix("\r")
            line.write(b)
        }
    }

    private fun eventually(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) fail("Timed out: $what")
            Thread.sleep(10)
        }
    }

    @Test fun servesThePageAndSavesASong() {
        start()
        Client().use {
            it.send("GET /")
            val (status, body) = it.answer()
            assertEquals(200, status)
            assertArrayEquals(page, body)
        }
        Client().use { assertEquals("201 Trốn tìm.mp3", it.upload("Đen Vâu/Trốn tìm.mp3", song, it.login())) }
        val row = music.visible().single()
        assertEquals("${TestMusic.FOLDER}Đen Vâu/", row.folder)
        assertArrayEquals(song, music.bytes(row))
        assertEquals(TransferEvent.Done("Trốn tìm.mp3"), events.last())
    }

    @Test fun savesAHundredMegabytesUnchanged() {
        start()
        val blocks = 1600
        val seconds = Client().use {
            val token = it.login()
            val random = Random(3)
            // Tạo sẵn dữ liệu để không tính thời gian đó vào tốc độ.
            val data = List(16) { random.nextBytes(65_536) }
            val begin = SystemClock.elapsedRealtimeNanos()
            it.put("big.flac", blocks * 65_536L, token)
            repeat(blocks) { n -> it.send(data[n % 16].also { block -> block[0] = n.toByte() }) }
            assertEquals(201, it.answer().first)
            val taken = (SystemClock.elapsedRealtimeNanos() - begin) / 1e9
            music.resolver.openInputStream(music.visible().single().uri)!!.use { input ->
                val saved = ByteArray(65_536)
                repeat(blocks) { n ->
                    var size = 0
                    while (size < saved.size) size += input.read(saved, size, saved.size - size).also { count -> check(count > 0) }
                    assertArrayEquals(data[n % 16].also { block -> block[0] = n.toByte() }, saved)
                }
                assertEquals(-1, input.read())
            }
            taken
        }
        val speed = "Loopback upload: %.0f MB/s".format(blocks * 65_536 / 1e6 / seconds)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("speed", speed) })
    }

    @Test fun aResentFileIsSavedOnceEvenAfterTurningOffAndOn() {
        start()
        Client().use {
            val token = it.login()
            repeat(2) { _ -> assertEquals("201 a.mp3", it.upload("a.mp3", song, token, id)) }
        }
        server!!.stop()
        start()
        Client().use { assertEquals("201 a.mp3", it.upload("a.mp3", song, it.login(), id)) }
        assertEquals("a.mp3", music.everything().single().name)

        // Người dùng xóa file rồi gửi lại thì phải lưu lại.
        music.resolver.delete(music.visible().single().uri, null, null)
        Client().use { assertEquals("201 a.mp3", it.upload("a.mp3", song, it.login(), id)) }
        assertArrayEquals(song, music.bytes(music.visible().single()))
    }

    @Test fun stoppingDuringAnUploadLeavesNothingAndThePortIsFreeAtOnce() {
        repeat(3) { round ->
            start()
            assertEquals("round $round", 8080, port)
            Client().use {
                it.put("a.mp3", 50_000_000, it.login())
                it.send(ByteArray(5_000_000))
                eventually("receiving") { events.lastOrNull() is TransferEvent.Progress && music.everything().size == 1 }
                server!!.stop()
                // Kết nối phía trình duyệt vẫn còn mở khi server chạy lại.
                assertEquals(emptyList<Any>(), music.everything())
                assertTrue(events.last() is TransferEvent.Failed)
                start()
                assertEquals("round $round, again", 8080, port)
                server!!.stop()
            }
        }
    }

    @Test fun aLostConnectionLeavesNothing() {
        start()
        val token = Client().use { it.login() }
        Client().use {
            it.put("a.mp3", 50_000_000, token, id)
            it.send(song)
            eventually("receiving") { music.everything().size == 1 }
        }
        eventually("cleaned up") { music.everything().isEmpty() }
        Client().use { assertEquals("201 a.mp3", it.upload("a.mp3", song, token)) }
    }
}
