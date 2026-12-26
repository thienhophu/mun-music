package com.munmusic.app.cast

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/** Server thật, hỏi bằng HTTP thô như loa: HttpURLConnection tự sửa vài header. */
class SpeakerServerTest {
    private val song = ByteArray(300_000) { (it % 251).toByte() }
    private val cover = byteArrayOf(1, 2, 3)
    private val queue = mutableSetOf(1L, 2L)
    private val open = AtomicInteger()

    private val files = object : SpeakerFiles {
        override fun audio(id: Long): SpeakerAudio? {
            if (id !in queue) return null
            open.incrementAndGet()
            return object : SpeakerAudio {
                override val length = song.size.toLong()
                override val mime = "audio/flac"
                override fun from(position: Long): InputStream = song.inputStream().apply { skip(position) }
                override fun close() {
                    open.decrementAndGet()
                }
            }
        }

        override suspend fun cover(id: Long) = cover.takeIf { id == 1L }
    }

    private val server = SpeakerServer(files)
    private val base = server.start("127.0.0.1")
    private val port = URI(base).port
    private val root = URI(base).path

    @After fun stop() = server.stop()

    private class Answer(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        operator fun get(name: String) = headers[name.lowercase()]
    }

    private fun ask(path: String, method: String = "GET", vararg headers: String): Answer =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val lines = listOf("$method $path HTTP/1.1", "Host: x", "Connection: close") + headers
            socket.getOutputStream().write((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray())
            val all = socket.getInputStream().readBytes()
            val split = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
            val head = String(all, 0, split, Charsets.ISO_8859_1).split("\r\n")
            Answer(
                head[0].split(" ")[1].toInt(),
                head.drop(1).associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() },
                all.copyOfRange(split + 4, all.size),
            )
        }

    @Test fun aSongIsSentWhole() {
        val answer = ask("$root/track/1/5")
        assertEquals(200, answer.status)
        assertEquals("audio/flac", answer["Content-Type"])
        assertEquals("300000", answer["Content-Length"])
        assertEquals("bytes", answer["Accept-Ranges"])
        assertArrayEquals(song, answer.body)
        assertEquals("the file is closed", 0, open.get())
    }

    @Test fun rangesAreForSeeking() {
        fun range(value: String) = ask("$root/track/1/5", "GET", "Range: $value")
        range("bytes=100-199").let {
            assertEquals(206, it.status)
            assertEquals("bytes 100-199/300000", it["Content-Range"])
            assertEquals("100", it["Content-Length"])
            assertArrayEquals(song.copyOfRange(100, 200), it.body)
        }
        assertArrayEquals(song.copyOfRange(299_990, 300_000), range("bytes=299990-").body)
        assertArrayEquals(song.copyOfRange(299_995, 300_000), range("bytes=-5").body)
        assertEquals("bytes 299999-299999/300000", range("bytes=299999-999999999")["Content-Range"])
        range("bytes=300000-").let {
            assertEquals(416, it.status)
            assertEquals("bytes */300000", it["Content-Range"])
            assertEquals(0, it.body.size)
        }
        assertEquals(416, range("bytes=-0").status)
        assertEquals("too big for a number", 416, range("bytes=99999999999999999999-").status)
        assertEquals(206, range("bytes=0-99999999999999999999").status)
        // Nhiều đoạn hoặc sai cú pháp: HTTP cho phép coi như không có Range.
        for (ignored in listOf("bytes=0-1,5-6", "bytes=9-1", "bytes=abc", "lines=1-2", "bytes=-")) {
            assertEquals(ignored, 200, range(ignored).status)
        }
        assertEquals(0, open.get())
    }

    @Test fun headTellsTheSizeWithoutTheSong() {
        val answer = ask("$root/track/1/5", "HEAD")
        assertEquals(200, answer.status)
        assertEquals("300000", answer["Content-Length"])
        assertEquals("audio/flac", answer["Content-Type"])
        assertEquals(0, answer.body.size)
        assertEquals(206, ask("$root/track/1/5", "HEAD", "Range: bytes=0-9").status)
        assertEquals(0, open.get())
    }

    /** Trình phát trên loa là một trang web ở tên miền khác. */
    @Test fun theSpeakerPageMayReadTheAnswers() {
        val preflight = ask("$root/track/1/5", "OPTIONS", "Origin: https://www.gstatic.com", "Access-Control-Request-Headers: range")
        assertEquals(204, preflight.status)
        for (answer in listOf(preflight, ask("$root/track/1/5"), ask("$root/cover/1"))) {
            assertEquals("*", answer["Access-Control-Allow-Origin"])
            assertEquals("GET, HEAD, OPTIONS", answer["Access-Control-Allow-Methods"])
            assertTrue(answer["Access-Control-Allow-Headers"]!!.contains("Range"))
            assertTrue(answer["Access-Control-Expose-Headers"]!!.contains("Content-Range"))
        }
    }

    @Test fun coversAreJpeg() {
        val answer = ask("$root/cover/1")
        assertEquals("image/jpeg", answer["Content-Type"])
        assertArrayEquals(cover, answer.body)
        assertEquals(404, ask("$root/cover/2").status)
    }

    @Test fun aSongThatLeftTheQueueIsGone() {
        assertEquals(200, ask("$root/track/2/1").status)
        queue -= 2
        assertEquals(404, ask("$root/track/2/1").status)
    }

    @Test fun everythingElseIsNotFound() {
        val token = root.removePrefix("/")
        val paths = listOf(
            "/", "/track/1/5", root, "$root/", "$root/track", "$root/track/", "$root/track/1", "$root/track/1/", "$root/track/1/x",
            "$root/track/9/5", "$root/track/x/5", "$root/track/-1/5", "$root/track/1/5/6", "$root/cover", "$root/../track/1/5",
            "/${token.dropLast(1)}/track/1/5", "/${token}0/track/1/5", "/${token.uppercase()}x/track/1/5", "/${"0".repeat(token.length)}/track/1/5",
            "$root/%2e%2e/etc/hosts", "$root/file/1/5",
        )
        for (path in paths) for (method in listOf("GET", "HEAD", "OPTIONS")) assertEquals("$method $path", 404, ask(path, method).status)
        for (method in listOf("POST", "PUT", "DELETE", "PATCH")) {
            assertEquals(method, 404, ask("$root/track/1/5", method, "Content-Length: 0").status)
        }
        assertNull("no CORS help for a wrong address", ask("/x/track/1/5")["Access-Control-Allow-Origin"])
        assertEquals(0, open.get())
    }

    /** Ít nhất 128 bit, và đổi mỗi lần. */
    @Test fun everySessionHasItsOwnToken() {
        assertTrue(root, Regex("/[0-9a-f]{32}").matches(root))
        val other = SpeakerServer(files)
        try {
            assertNotEquals(root, URI(other.start("127.0.0.1")).path)
        } finally {
            other.stop()
        }
    }

    @Test fun nothingAnswersAfterTheEnd() {
        val listening = Socket("127.0.0.1", port)
        listening.getOutputStream().write("GET $root/track/1/5 HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
        listening.getInputStream().read()
        server.stop()
        assertThrows(ConnectException::class.java) { Socket("127.0.0.1", port) }
        listening.use {
            it.soTimeout = 5_000
            // Bài đang gửi dở bị ngắt, không gửi nốt.
            runCatching { it.getInputStream().readBytes() }
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (open.get() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(0, open.get())
        server.stop()
    }

    @Test fun onlyTheGivenAddressIsUsed() {
        assertThrows(IOException::class.java) { SpeakerServer(files).start("203.0.113.7") }
        assertFalse(base.contains("0.0.0.0"))
    }

    /** Loa đóng kết nối giữa chừng mỗi khi tua. */
    @Test fun aSpeakerThatHangsUpDoesNotBreakTheServer() {
        repeat(20) {
            Socket("127.0.0.1", port).use { socket ->
                socket.getOutputStream().write("GET $root/track/1/5 HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                socket.getInputStream().read()
            }
        }
        assertEquals(200, ask("$root/track/1/5").status)
        val deadline = System.currentTimeMillis() + 5_000
        while (open.get() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(0, open.get())
    }
}
