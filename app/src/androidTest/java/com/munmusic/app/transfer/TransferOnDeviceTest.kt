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
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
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
    private fun start(sink: TrackSink = music.sink) {
        auth = newAuth()
        server = TransferServer(sink, auth, page, ids) { events += it }.also { port = it.start("127.0.0.1") }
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
        report(speed)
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

    private fun report(speed: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("speed", speed) })

    private fun argument(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    private fun report(what: String, bytes: Long, nanos: Long) =
        report("%s: %.0f MB, %.1f MB/s".format(what, bytes / 1e6, bytes * 1e3 / nanos))

    /** Nhận rồi bỏ đi, để đo riêng server mà không tính bộ nhớ. */
    private object Discard : TrackSink {
        override fun freeBytes() = Long.MAX_VALUE
        override fun create(path: UploadPath) = object : PendingTrack {
            override val output = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            override fun commit() = path.fileName
            override fun abort() = Unit
        }
    }

    /**
     * Đo tốc độ, chỉ chạy khi có `-e savedMb <số> -e discardedMb <số>`: vào MediaStore, vào [Discard], và một
     * ServerSocket thuần làm mốc so sánh. Cả hai phía cùng ở trên điện thoại, nên đây không phải tốc độ WiFi.
     */
    @Test fun serverSpeedOnLoopback() {
        val saved = argument("savedMb")?.toLong()?.times(1_000_000)
        val discarded = argument("discardedMb")?.toLong()?.times(1_000_000)
        assumeTrue(saved != null && discarded != null)
        val block = Random(3).nextBytes(65_536)
        fun Client.sendBlocks(size: Long) {
            for (n in 0 until size / block.size) send(block)
        }
        fun upload(what: String, sink: TrackSink, size: Long) {
            start(sink)
            Client().use {
                val token = it.login()
                val begin = System.nanoTime()
                it.put("big.flac", size, token)
                it.sendBlocks(size)
                assertEquals(201, it.answer().first)
                report(what, size, System.nanoTime() - begin)
            }
            server!!.stop()
            music.everything().forEach { music.resolver.delete(it.uri, null, null) }
        }
        repeat(3) {
            upload("a) MediaStore", music.sink, saved!! / block.size * block.size)
            upload("b) server, discarded", Discard, discarded!! / block.size * block.size)
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { plain ->
                port = plain.localPort
                val size = discarded / block.size * block.size
                val sender = thread { Client().use { it.sendBlocks(size); it.socket.shutdownOutput(); it.socket.getInputStream().read() } }
                val (received, nanos) = plain.receiveAll()
                sender.join()
                assertEquals(size, received)
                report("c) plain socket, discarded", received, nanos)
            }
        }
    }

    /**
     * Mức trần của mạng, chỉ chạy khi có `-e wifiAddress <địa chỉ của điện thoại>`: máy tính nối vào cổng 8099, gửi dữ
     * liệu tùy ý rồi đóng phía gửi. Không có gì được lưu.
     */
    @Test fun plainSocketOverWifi() {
        val address = argument("wifiAddress")
        assumeTrue(address != null)
        repeat(3) {
            ServerSocket(8099, 1, InetAddress.getByName(address)).use { plain ->
                val (received, nanos) = plain.receiveAll()
                report("plain socket over WiFi", received, nanos)
            }
        }
    }

    /** Phía gửi có thể hỏng giữa chừng, nên không chờ mãi. */
    private fun ServerSocket.receiveAll(): Pair<Long, Long> = apply { soTimeout = 60_000 }.accept().use { socket ->
        socket.soTimeout = 60_000
        val input = socket.getInputStream()
        val buffer = ByteArray(65_536)
        var received = 0L
        val begin = System.nanoTime()
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            received += count
        }
        received to System.nanoTime() - begin
    }
}
