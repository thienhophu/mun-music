package com.munmusic.app.transfer

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Server Ktor thật trên 127.0.0.1, cổng do hệ điều hành chọn; chỉ chỗ lưu file là giả. */
class TransferServerTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val spare = 50L * 1024 * 1024
    private val events = CopyOnWriteArrayList<TransferEvent>()
    private val sink by lazy { FolderSink(folder.root) }
    private val music = FakeMusic(listOf("Trốn \"tìm\"" to "Đen\\Vâu", "b" to "B", "c" to "C"))
    private val song = Random(1).nextBytes(300_000)
    private val page = "<!DOCTYPE html><title>Mun Music</title>".toByteArray()

    private var server: TransferServer? = null
    private var port = 0

    @After fun stopServer() {
        server?.stop()
    }

    private class FolderSink(private val root: File) : TrackSink {
        val created = CopyOnWriteArrayList<FakeTrack>()
        @Volatile var free = Long.MAX_VALUE
        @Volatile var createFails = false
        @Volatile var commitFails = false
        @Volatile var beforeCommit: () -> Unit = {}
        @Volatile var savedAs: (String) -> String = { it }
        @Volatile var wrap: (OutputStream) -> OutputStream = { it }
        override fun freeBytes() = free
        override fun create(path: UploadPath): PendingTrack {
            if (createFails) throw IOException("secret detail")
            val file = File(path.folders.fold(root, ::File).apply { mkdirs() }, path.fileName)
            return FakeTrack(file, wrap(file.outputStream()), beforeCommit, commitFails, savedAs).also { created += it }
        }
    }

    private class FakeTrack(
        val file: File,
        override val output: OutputStream,
        private val beforeCommit: () -> Unit,
        private val commitFails: Boolean,
        private val savedAs: (String) -> String,
    ) : PendingTrack {
        val commits = AtomicInteger()
        val aborts = AtomicInteger()
        override fun commit(): String {
            beforeCommit()
            if (commitFails) throw IOException("secret detail")
            commits.incrementAndGet()
            return savedAs(file.name)
        }
        override fun abort() {
            aborts.incrementAndGet()
            file.delete()
        }
        override fun isStillSaved() = file.exists()
    }

    private fun FakeTrack.assertCommitted() = assertEquals(1 to 0, commits.get() to aborts.get())
    private fun FakeTrack.assertAborted() {
        assertEquals(0 to 1, commits.get() to aborts.get())
        assertFalse(file.exists())
    }

    private fun start(
        limits: TransferLimits = TransferLimits(),
        clock: () -> Long = { 0 },
        ids: UploadIds = UploadIds(limits.rememberedIds),
        onEvent: (TransferEvent) -> Unit = { events += it },
    ) = TransferServer(sink, music, page, limits, clock, ids, onEvent).also {
        server = it
        port = it.start("127.0.0.1", 0..0)
    }

    private class Answer(val status: Int, val body: ByteArray, val headers: Map<String, String>) {
        val text get() = body.decodeToString()
        override fun toString() = "$status $text"
    }

    private fun request(method: String, target: String, body: ByteArray? = null, marker: String? = "1", uploadId: String? = null): Answer {
        val connection = URI("http://127.0.0.1:$port$target").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        uploadId?.let { connection.setRequestProperty("X-Upload-Id", it) }
        marker?.let { connection.setRequestProperty("X-Mun-Music", it) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val headers = connection.headerFields.filterKeys { it != null }.entries.associate { it.key.lowercase() to it.value.joinToString() }
        return Answer(status, stream?.readBytes() ?: ByteArray(0), headers)
    }

    private fun target(path: String) = "/api/upload?path=" + URLEncoder.encode(path, "UTF-8").replace("+", "%20")

    private fun upload(path: String, body: ByteArray = song, marker: String? = "1") =
        request("PUT", target(path), body, marker)

    /** Gửi từng byte theo ý mình, để giả các trình duyệt gửi dở, gửi thừa hoặc gửi chậm. */
    private inner class RawClient : AutoCloseable {
        private val socket = Socket(InetAddress.getByName("127.0.0.1"), port).apply { soTimeout = 20_000 }
        private val input = socket.getInputStream().buffered()

        fun headers(first: String, vararg headers: String, host: String = "127.0.0.1") = apply {
            send((listOf("$first HTTP/1.1", "Host: $host") + headers).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
        }

        fun put(path: String, length: Long, marker: String = "1") =
            headers("PUT ${target(path)}", "Content-Length: $length", "X-Mun-Music: $marker")

        fun send(bytes: ByteArray) = apply {
            socket.getOutputStream().write(bytes)
            socket.getOutputStream().flush()
        }

        fun answer(): Answer? {
            val status = input.line() ?: return null
            val headers = generateSequence { input.line()?.takeIf { it.isNotEmpty() } }
                .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
            return Answer(status.split(' ')[1].toInt(), body, headers)
        }

        /** Nhỏ giọt từng byte cho tới khi server ngắt. Server đọc mãi thì hết giờ và test hỏng. */
        fun assertCutOffWhileSending() = eventually("connection cut off") {
            runCatching { send(ByteArray(1)) }.isFailure
        }

        override fun close() = socket.close()

        private fun InputStream.line(): String? {
            val line = ByteArrayOutputStream()
            while (true) {
                val b = read()
                if (b == -1) return if (line.size() == 0) null else line.toString("UTF-8")
                if (b == '\n'.code) return line.toString("UTF-8").removeSuffix("\r")
                line.write(b)
            }
        }
    }

    private fun eventually(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) fail("Timed out: $what")
            Thread.sleep(5)
        }
    }

    private fun failures() = events.filterIsInstance<TransferEvent.Failed>()

    // Trang web, đường lạ và header chung

    @Test fun servesThePage() {
        start()
        val answer = request("GET", "/")
        assertEquals(200, answer.status)
        assertArrayEquals(page, answer.body)
        assertEquals("text/html; charset=utf-8", answer.headers["content-type"]?.lowercase())
    }

    @Test fun everyAnswerCarriesTheSecurityHeadersAndNoCors() {
        start()
        val answers = listOf(
            request("GET", "/"), request("GET", "/nope"), upload("a.mp3"), upload("a.mp3", marker = null),
        )
        assertEquals(listOf(200, 404, 201, 403), answers.map { it.status })
        for (answer in answers) {
            assertEquals("nosniff", answer.headers["x-content-type-options"])
            assertEquals("no-referrer", answer.headers["referrer-policy"])
            assertEquals("no-store", answer.headers["cache-control"])
            val policy = answer.headers["content-security-policy"].orEmpty()
            for (rule in listOf("default-src 'none'", "script-src 'unsafe-inline'", "style-src 'unsafe-inline'", "connect-src 'self'", "frame-ancestors 'none'")) {
                assertTrue("$rule in $policy", rule in policy.split("; "))
            }
            assertTrue(answer.headers.keys.none { it.startsWith("access-control") || it == "set-cookie" })
        }
    }

    @Test fun unknownRoutesSayNothing() {
        start()
        val answers = listOf(
            request("POST", "/api/upload", song), request("POST", "/", song), request("OPTIONS", target("a.mp3")),
            request("PUT", "/api/upload/x?path=a.mp3", song), request("GET", "/index.html"), request("POST", "/api/login", song),
        )
        for (answer in answers) assertEquals("404 ", answer.toString())
        assertTrue(sink.created.isEmpty())
    }

    // Nhận file

    @Test fun savesTheExactBytes() {
        start()
        val answer = upload("Nhạc Việt/bài 100%+1.flac")
        assertEquals("201 bài 100%+1.flac", answer.toString())
        val track = sink.created.single()
        track.assertCommitted()
        assertEquals(File(folder.root, "Nhạc Việt/bài 100%+1.flac"), track.file)
        assertArrayEquals(song, track.file.readBytes())
        assertEquals(TransferEvent.Progress("bài 100%+1.flac", events.first().let { it as TransferEvent.Progress }.received, 300_000), events.first())
        assertEquals(TransferEvent.Done("bài 100%+1.flac"), events.last())
    }

    @Test fun anEmptyFileIsNotAnError() {
        start()
        assertEquals(201, upload("a.mp3", ByteArray(0)).status)
        sink.created.single().assertCommitted()
    }

    @Test fun anotherSiteCannotSendFiles() {
        start()
        // Trang web lạ không kèm được header riêng, và điều đó được xét trước mọi thứ khác.
        for (marker in listOf(null, "", "0", "true", "11")) {
            assertEquals("403 Reload this page and try again.", upload("a.mp3", marker = marker).toString())
        }
        assertEquals(403, upload("cover.jpg", marker = null).status)
        // Trang đã trỏ tên miền của nó về điện thoại thì kèm được header, nhưng Host lộ ra tên miền.
        for (host in listOf("evil.example", "evil.example:8080", "127.0.0.1.evil.example")) {
            RawClient().use {
                it.headers("PUT ${target("a.mp3")}", "Content-Length: 0", "X-Mun-Music: 1", host = host)
                assertEquals(host, 403, it.answer()!!.status)
            }
        }
        assertTrue(sink.created.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun aWrongFormatDoesNotBlockTheNextFile() {
        start()
        val refused = upload("cover.jpg")
        assertEquals("415 Only MP3, M4A, AAC, FLAC, WAV, OGG and OPUS files can be sent.", refused.toString())
        assertTrue(sink.created.isEmpty())
        assertEquals(201, upload("a.mp3").status)
    }

    @Test fun aMissingOrBrokenPathIsRefused() {
        start()
        for (query in listOf("", "?", "?path", "?path=", "?path=%zz.mp3", "?path=%", "?other=a.mp3")) {
            assertEquals(query, 415, RawClient().use {
                it.headers("PUT /api/upload$query", "Content-Length: 0", "X-Mun-Music: 1").answer()!!.status
            })
        }
        assertTrue(sink.created.isEmpty())
    }

    @Test fun theLengthMustBeDeclared() {
        start()
        RawClient().use {
            it.headers("PUT ${target("a.mp3")}", "Transfer-Encoding: chunked", "X-Mun-Music: 1")
            it.send("3\r\nabc\r\n0\r\n\r\n".toByteArray())
            assertEquals(411, it.answer()!!.status)
        }
        RawClient().use {
            // Header riêng được xét trước độ dài.
            it.headers("PUT ${target("a.mp3")}", "Transfer-Encoding: chunked").send("0\r\n\r\n".toByteArray())
            assertEquals(403, it.answer()!!.status)
        }
        RawClient().use { assertEquals(400, it.put("a.mp3", -5).answer()!!.status) }
        assertTrue(sink.created.isEmpty())
    }

    @Test fun keepsFiftyMegabytesFree() {
        start()
        sink.free = spare + song.size - 1
        val refused = upload("a.mp3")
        assertEquals("507 The phone doesn't have enough free space for this file.", refused.toString())
        assertTrue(sink.created.isEmpty())
        assertEquals(listOf("a.mp3"), failures().map { it.name })
        sink.free = spare + song.size
        assertEquals(201, upload("a.mp3").status)
    }

    @Test fun aHugeDeclaredLengthIsRefused() {
        start()
        sink.free = 0
        RawClient().use { assertEquals(507, it.put("a.mp3", Long.MAX_VALUE).answer()!!.status) }
        assertTrue(sink.created.isEmpty())
    }

    @Test fun freeSpaceCountsUploadsInProgress() {
        start()
        sink.free = spare + 1_000
        RawClient().use { first ->
            first.put("a.mp3", 800)
            eventually("first upload started") { sink.created.size == 1 }
            assertEquals(507, upload("b.mp3", ByteArray(300)).status)
            assertEquals(201, upload("c.mp3", ByteArray(200)).status)
            first.send(ByteArray(800))
            assertEquals(201, first.answer()!!.status)
        }
        assertEquals(201, upload("b.mp3", ByteArray(300)).status)
    }

    @Test fun aLostConnectionLeavesNothingAndTheFileCanBeSentAgain() {
        start()
        RawClient().use { it.put("a.mp3", 1000).send(ByteArray(100)) }
        eventually("failure reported") { failures().isNotEmpty() }
        sink.created.single().assertAborted()
        assertEquals("a.mp3", failures().single().name)
        assertEquals(201, upload("a.mp3").status)
        assertArrayEquals(song, sink.created[1].file.readBytes())
    }

    @Test fun aStalledUploadIsAborted() {
        start(TransferLimits(stallTimeout = 100.milliseconds, drainTime = 100.milliseconds))
        RawClient().use {
            it.put("a.mp3", 1_000_000).send(ByteArray(100))
            assertEquals(408, it.answer()!!.status)
            it.assertCutOffWhileSending()
        }
        sink.created.single().assertAborted()
        assertEquals(1, failures().size)
    }

    @Test fun aWriteErrorIsReportedAndCleanedUp() {
        start()
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = throw IOException("secret detail")
                override fun close() = file.close()
            }
        }
        assertSaveFails()
        sink.created.single().assertAborted()
        sink.wrap = { it }
        assertEquals(201, upload("a.mp3").status)
    }

    @Test fun anErrorWhileClosingTheFileIsAWriteError() {
        start()
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = file.write(b)
                override fun close() = file.close().also { throw IOException("secret detail") }
            }
        }
        assertSaveFails()
        sink.created.single().assertAborted()
    }

    @Test fun aFailedCommitIsAborted() {
        start()
        sink.commitFails = true
        assertSaveFails()
        sink.created.single().assertAborted()
    }

    @Test fun aFailedCreateIsReported() {
        start()
        sink.createFails = true
        assertSaveFails()
    }

    private fun assertSaveFails() {
        assertEquals("500 The phone couldn't save this file. Try again.", upload("a.mp3").toString())
        assertEquals("The phone couldn't save this file. Try again.", failures().single().reason)
        assertTrue(events.none { it is TransferEvent.Done })
    }

    @Test fun bytesBeyondTheDeclaredLengthAreNotWritten() {
        start()
        RawClient().use {
            it.put("a.mp3", 1000).send(song.copyOf(5000))
            assertEquals(201, it.answer()!!.status)
        }
        assertArrayEquals(song.copyOf(1000), sink.created.single().file.readBytes())
    }

    @Test fun onlyAFewUploadsRunAtOnce() {
        start()
        val clients = List(3) { RawClient().put("$it.mp3", 10) }
        try {
            eventually("three uploads started") { sink.created.size == 3 }
            assertEquals("503 Too many files at once. Try again in a moment.", upload("x.mp3").toString())
            assertEquals(3, sink.created.size)
            clients[0].send(ByteArray(10))
            assertEquals(201, clients[0].answer()!!.status)
            // Chỗ được trả lại trước khi trình duyệt nhận câu trả lời.
            assertEquals(201, upload("x.mp3").status)
        } finally {
            clients.forEach { it.close() }
        }
        eventually("others aborted") { failures().size == 2 }
    }

    // Từ chối trong lúc trình duyệt còn đang gửi

    @Test fun aRefusalReachesAClientThatSendsSeveralMegabytesFirst() {
        start()
        val body = ByteArray(8_000_000)
        assertEquals(403, upload("a.mp3", body, marker = null).status)
        assertEquals(415, upload("a.jpg", body).status)
        RawClient().use {
            it.put("a.mp3", body.size.toLong(), "x").send(body)
            assertEquals("403 Reload this page and try again.", it.answer().toString())
            // Đã đọc bỏ hết thân nên cùng kết nối dùng tiếp được.
            assertEquals(200, it.headers("GET /").answer()!!.status)
        }
    }

    @Test fun aWriteErrorReachesAClientThatIsStillSending() {
        start()
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = throw IOException()
                override fun close() = file.close()
            }
        }
        assertEquals(500, upload("a.mp3", ByteArray(8_000_000)).status)
    }

    @Test fun aRefusedBodyIsReadOnlyUpToALimit() {
        start(TransferLimits(drainBytes = 1_000_000, drainTime = 10.minutes))
        RawClient().use {
            it.put("a.mp3", Long.MAX_VALUE, "x")
            assertEquals(403, it.answer()!!.status)
            var sent = 0L
            try {
                while (sent < 500_000_000) sent += ByteArray(100_000).also { block -> it.send(block) }.size
                fail("The server kept reading")
            } catch (_: IOException) {
                // Server đã ngắt kết nối.
            }
        }
    }

    @Test fun aRefusedBodyIsWaitedForOnlyForAWhile() {
        start(TransferLimits(drainTime = 100.milliseconds))
        RawClient().use {
            it.put("a.mp3", 1_000_000, "x")
            assertEquals(403, it.answer()!!.status)
            it.assertCutOffWhileSending()
        }
    }

    // Mã của từng file, để trình duyệt gửi lại cùng một file mà không lưu hai lần

    private val id = "0123456789abcdef0123456789abcdef"

    private fun uploadWithId(path: String, uploadId: String, body: ByteArray = song, marker: String? = "1") =
        request("PUT", target(path), body, marker, uploadId = uploadId)

    private fun RawClient.putWithId(path: String, length: Int, uploadId: String = id) =
        headers("PUT ${target(path)}", "Content-Length: $length", "X-Mun-Music: 1", "X-Upload-Id: $uploadId")

    private fun later(block: () -> Answer) = FutureTask(block).also { Thread(it).start() }

    private fun FutureTask<Answer>.answer() = get(20, TimeUnit.SECONDS).toString()

    /** Đủ lâu để một yêu cầu đi sai đường kịp mở file thứ hai. */
    private fun assertStillOnly(creates: Int) {
        Thread.sleep(100)
        assertEquals(creates, sink.created.size)
    }

    @Test fun aFileResentAfterALostReplyIsSavedOnce() {
        start()
        sink.savedAs = { "a (1).mp3" }
        RawClient().use { it.putWithId("a.mp3", song.size).send(song) }
        eventually("saved") { sink.created.singleOrNull()?.commits?.get() == 1 }
        // Đã lưu rồi thì hết chỗ cũng không còn quan trọng.
        sink.free = 0
        repeat(2) { assertEquals("201 a (1).mp3", uploadWithId("a.mp3", id).toString()) }
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aFileResentDuringTheCommitWaitsForIt() {
        val release = CountDownLatch(1)
        sink.beforeCommit = { release.await(20, TimeUnit.SECONDS) }
        start()
        val first = later { uploadWithId("a.mp3", id) }
        eventually("first started") { sink.created.size == 1 }
        val second = later { uploadWithId("a.mp3", id) }
        assertStillOnly(1)
        release.countDown()
        assertEquals("201 a.mp3", first.answer())
        assertEquals("201 a.mp3", second.answer())
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aResentFileTakesOverWhenTheFirstTryDies() {
        // Listener chậm: lần gửi sau không được vượt lên trước tin báo hỏng của lần trước.
        start(onEvent = {
            if (it is TransferEvent.Failed) Thread.sleep(300)
            events += it
        })
        val second: FutureTask<Answer>
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size).send(ByteArray(100))
            eventually("first started") { events.isNotEmpty() }
            second = later { uploadWithId("a.mp3", id) }
            assertStillOnly(1)
        }
        assertEquals("201 a.mp3", second.answer())
        assertEquals(2, sink.created.size)
        assertEquals(0 to 1, sink.created[0].commits.get() to sink.created[0].aborts.get())
        sink.created[1].assertCommitted()
        assertArrayEquals(song, sink.created[1].file.readBytes())
        assertEquals(
            listOf(TransferEvent.Failed("a.mp3", "The connection was lost. Send this file again."), TransferEvent.Done("a.mp3")),
            finalEvents(),
        )
    }

    @Test fun aResentFileWaitsOnlyForAWhile() {
        start(TransferLimits(resendWait = 100.milliseconds))
        RawClient().use { first ->
            first.putWithId("a.mp3", 1000).send(ByteArray(100))
            eventually("first started") { sink.created.size == 1 }
            assertEquals("503 The phone is still receiving this file. Try again in a moment.", uploadWithId("a.mp3", id, ByteArray(1000)).toString())
            first.send(ByteArray(900))
            assertEquals("201 a.mp3", first.answer().toString())
        }
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, ByteArray(1000)).toString())
        sink.created.single().assertCommitted()
        assertTrue(failures().isEmpty())
    }

    @Test fun waitingFilesDoNotBlockTheUploadLimit() {
        start()
        val firsts = List(3) { RawClient().putWithId("$it.mp3", song.size, id + it).send(ByteArray(10)) }
        val resent = try {
            eventually("three uploads started") { sink.created.size == 3 }
            List(3) { later { uploadWithId("$it.mp3", id + it) } }.also { assertStillOnly(3) }
        } finally {
            firsts.forEach { it.close() }
        }
        assertEquals(List(3) { "201 $it.mp3" }, resent.map { it.answer() })
        assertEquals(3, sink.created.sumOf { it.commits.get() })
        assertEquals(3, sink.created.sumOf { it.aborts.get() })
    }

    @Test fun onlyAFewResentFilesWaitAtOnce() {
        start()
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size).send(ByteArray(10))
            eventually("first started") { sink.created.size == 1 }
            val resent = List(4) { later { uploadWithId("a.mp3", id) } }
            eventually("one is turned away") { resent.any { it.isDone } }
            assertEquals(503, resent.single { it.isDone }.get().status)
            first.send(song.copyOfRange(10, song.size))
            assertEquals(201, first.answer()!!.status)
            assertEquals(3, resent.count { it.answer() == "201 a.mp3" })
        }
        sink.created.single().assertCommitted()
    }

    @Test fun aFailedFileCanBeSentAgainWithTheSameId() {
        start()
        RawClient().use { it.putWithId("a.mp3", 1000).send(ByteArray(100)) }
        eventually("aborted") { failures().size == 1 }
        sink.commitFails = true
        assertEquals(500, uploadWithId("a.mp3", id, ByteArray(1000)).status)
        sink.commitFails = false
        sink.createFails = true
        assertEquals(500, uploadWithId("a.mp3", id, ByteArray(1000)).status)
        sink.createFails = false
        sink.free = 0
        assertEquals(507, uploadWithId("a.mp3", id, ByteArray(1000)).status)
        sink.free = Long.MAX_VALUE
        assertEquals(201, uploadWithId("a.mp3", id, ByteArray(1000)).status)
        assertEquals(1, sink.created.sumOf { it.commits.get() })
    }

    @Test fun anIdBelongsToOnePathAndLength() {
        start()
        val mismatch = "400 This file doesn't match the one sent before. Reload this page and send it again."
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size)
            eventually("first started") { sink.created.size == 1 }
            assertEquals(mismatch, uploadWithId("b.mp3", id).toString())
            first.send(song)
            assertEquals(201, first.answer()!!.status)
        }
        for ((path, body) in listOf("b.mp3" to song, "x/a.mp3" to song, "a.mp3" to song + 1)) {
            assertEquals(mismatch, uploadWithId(path, id, body).toString())
        }
        sink.created.single().assertCommitted()
    }

    @Test fun badIdsAreRefused() {
        start()
        for (bad in listOf("", "short", "a".repeat(65), "0123456789abcde/", "0123456789 abcdef", "0123456789abcdef\u00e9")) {
            assertEquals(bad, "400 This page sent a wrong file id. Reload it and try again.", uploadWithId("a.mp3", bad).toString())
        }
        assertEquals(403, uploadWithId("a.mp3", "bad", marker = null).status)
        assertTrue(sink.created.isEmpty())
    }

    @Test fun differentIdsOrNoIdsAreDifferentFiles() {
        start()
        repeat(2) { assertEquals(201, uploadWithId("a.mp3", id + it).status) }
        repeat(2) { assertEquals(201, upload("a.mp3").status) }
        assertEquals(4, sink.created.size)
    }

    @Test fun theOldestIdsAreForgotten() {
        start(TransferLimits(rememberedIds = 2))
        for (n in 1..3) assertEquals(201, uploadWithId("$n.mp3", id + n).status)
        for (n in 2..3) assertEquals(201, uploadWithId("$n.mp3", id + n).status)
        assertEquals(3, sink.created.size)
        assertEquals(201, uploadWithId("1.mp3", id + 1).status)
        assertEquals(4, sink.created.size)
    }

    @Test fun aFileSavedWhileStoppingIsRememberedAfterARestart() {
        stopDuringCommit()
        port = server!!.start("127.0.0.1", 0..0)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, ByteArray(100)).toString())
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    /** Mỗi lần bật lại là một server mới; chỉ bộ nhớ mã là dùng chung. */
    @Test fun aFileResentToANewServerIsSavedOnce() {
        val ids = UploadIds(10)
        start(ids = ids)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id).toString())
        server!!.stop()

        start(ids = ids)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id).toString())
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aFileDeletedOnThePhoneCanBeSentAgain() {
        start()
        val saved = "/api/upload?path=a.mp3&size=${song.size}"
        assertEquals(201, uploadWithId("a.mp3", id).status)
        assertEquals("200 a.mp3", request("GET", saved, uploadId = id).toString())
        assertTrue(sink.created.single().file.delete())
        assertEquals(404, request("GET", saved, uploadId = id).status)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id).toString())
        assertEquals(2, sink.created.size)
        assertArrayEquals(song, sink.created[1].file.readBytes())
    }

    @Test fun thePageCanAskWhetherAFileWasSaved() {
        start()
        fun ask(path: String = "a.mp3", size: Int = song.size, uploadId: String? = id, marker: String? = "1") =
            request("GET", target(path) + "&size=$size", marker = marker, uploadId = uploadId).toString()
        assertEquals("404 ", ask())
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size)
            eventually("first started") { sink.created.size == 1 }
            assertEquals("404 ", ask())
            first.send(song)
            assertEquals(201, first.answer()!!.status)
        }
        assertEquals("200 a.mp3", ask())
        assertEquals("404 ", ask(path = "b.mp3"))
        assertEquals("404 ", ask(size = 1))
        assertEquals("404 ", ask(uploadId = null))
        assertEquals("404 ", ask(uploadId = "bad"))
        assertEquals("403 Reload this page and try again.", ask(marker = null))
        assertEquals(1, sink.created.size)
    }

    // Nhạc và playlist trên điện thoại

    private fun post(target: String, body: String = "", marker: String? = "1") = request("POST", target, body.toByteArray(), marker)

    @Test fun listsSongsAndPlaylists() {
        start()
        assertEquals("""200 {"created":1,"playlists":[{"id":1,"name":"Đi \"xa\"","entries":[]}]}""", post("/api/playlists", " Đi \"xa\"\n").toString())
        val answer = request("GET", "/api/music")
        assertEquals("application/json; charset=utf-8", answer.headers["content-type"]?.lowercase())
        assertEquals(
            """{"songs":[{"id":1,"title":"Trốn \"tìm\"","artist":"Đen\\Vâu","album":"","folder":"Music/","file":"1.mp3","ms":61000},""" +
                """{"id":2,"title":"b","artist":"B","album":"","folder":"Music/","file":"2.mp3","ms":62000},""" +
                """{"id":3,"title":"c","artist":"C","album":"","folder":"Music/","file":"3.mp3","ms":63000}],""" +
                """"playlists":[{"id":1,"name":"Đi \"xa\"","entries":[]}]}""",
            answer.text,
        )
    }

    @Test fun changesAPlaylist() {
        start()
        post("/api/playlists", "Mix")
        fun entries(answer: Answer) = answer.toString().substringAfter("\"entries\":").removeSuffix("}]}")
        assertEquals("[[1,3],[2,1],[3,2]]", entries(post("/api/playlists/add?id=1", "3\n1\n2")))
        assertEquals("[[3,2],[1,3],[2,1]]", entries(post("/api/playlists/move?id=1&row=3&to=0")))
        assertEquals("[[1,3]]", entries(post("/api/playlists/remove?id=1", "2\n3\n")))
    }

    @Test fun badPlaylistRequestsChangeNothing() {
        start()
        post("/api/playlists", "Mix")
        val answers = listOf(
            post("/api/playlists", " \n"), post("/api/playlists", "x".repeat(201)),
            post("/api/playlists/add?id=1", ""), post("/api/playlists/add?id=1", "1\nx"), post("/api/playlists/add", "1"),
            post("/api/playlists/remove?id=x", "1"), post("/api/playlists/move?id=1&row=1"),
            post("/api/playlists/add?id=1", "1\n".repeat(600_000)),
        )
        for (answer in answers) assertEquals(400, answer.status)
        assertEquals(listOf("Mix" to 0), music.lists.map { it.name to it.entries.size })
    }

    @Test fun anotherSiteCannotSeeOrChangeMusic() {
        start()
        val answers = listOf(request("GET", "/api/music", marker = null), post("/api/playlists", "Mix", marker = null)) +
            listOf("add", "remove", "move").map { post("/api/playlists/$it?id=1&row=1&to=0", "1", marker = null) }
        for (answer in answers) assertEquals("403 Reload this page and try again.", answer.toString())
        assertTrue(music.lists.isEmpty())
    }

    // Sự kiện

    @Test fun progressIsSentAtMostFiveTimesASecond() {
        val clock = AtomicInteger()
        start(clock = { clock.get().toLong() })
        RawClient().use { client ->
            client.put("a.mp3", 40)
            // Mỗi 10 byte là 100 ms; chờ server nhận xong mới tăng đồng hồ.
            repeat(4) { step ->
                client.send(ByteArray(10))
                if (step < 3) {
                    eventually("block $step written") { sink.created.singleOrNull()?.file?.length() == (step + 1) * 10L }
                    if (step % 2 == 0) eventually("progress $step") { events.size == step / 2 + 1 }
                    clock.addAndGet(100)
                }
            }
            assertEquals(201, client.answer()!!.status)
        }
        assertEquals(
            listOf(TransferEvent.Progress("a.mp3", 10, 40), TransferEvent.Progress("a.mp3", 30, 40), TransferEvent.Done("a.mp3")),
            events.toList(),
        )
    }

    @Test fun aListenerThatThrowsDoesNotBreakTheUpload() {
        start { events += it; throw IllegalStateException("broken screen") }
        assertEquals(201, upload("a.mp3").status)
        sink.created.single().assertCommitted()
        assertTrue(events.last() is TransferEvent.Done)
    }

    @Test fun secretsStayOutOfEventsAndErrors() {
        start()
        sink.createFails = true
        val texts = listOf(upload("a.mp3"), upload("a.jpg"))
            .map { it.text } + events.map { it.toString() }
        assertTrue(texts.none { "secret detail" in it })
    }

    // Cổng, dừng và chạy lại

    @Test fun usesTheNextPortWhenTheFirstIsBusy() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { busy ->
            val first = busy.localPort.coerceAtMost(65_515)
            val chosen = TransferServer(sink, music, page) { events += it }.also { server = it }.start("127.0.0.1", first..first + 20)
            assertTrue(chosen in first + 1..first + 20)
            port = chosen
            assertEquals(200, request("GET", "/").status)
        }
    }

    @Test fun saysSoWhenEveryPortIsBusy() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { busy ->
            val server = TransferServer(sink, music, page) { }
            try {
                server.start("127.0.0.1", busy.localPort..busy.localPort)
                fail("Started on a busy port")
            } catch (e: IOException) {
                assertEquals("No free port from ${busy.localPort} to ${busy.localPort}.", e.message)
            }
            // Lần hỏng không để lại gì cản lần sau.
            this.server = server
            port = server.start("127.0.0.1", 0..0)
            assertEquals(200, request("GET", "/").status)
        }
    }

    @Test fun stopAbortsUploadsAndFreesThePort() {
        val server = start()
        RawClient().use {
            it.put("a.mp3", 1000).send(ByteArray(100))
            eventually("upload started") { events.isNotEmpty() }
            server.stop()
            sink.created.single().assertAborted()
            assertEquals("Receiving was turned off.", failures().single().reason)
            server.stop()
            assertNull(runCatching { it.answer() }.getOrNull())
        }
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close()
        assertEquals(port, server.start("127.0.0.1", port..port))
        assertEquals(201, upload("a.mp3").status)
    }

    @Test fun stopWaitsForAWriteThatIsRunning() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = file.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writing.countDown()
                    release.await(20, TimeUnit.SECONDS)
                    file.write(b, off, len)
                }
                override fun close() = file.close()
            }
        }
        val server = start()
        RawClient().use {
            // Cả file đã tới, nhưng lệnh dừng đến trước khi lưu xong.
            it.put("a.mp3", 100).send(ByteArray(100))
            assertTrue(writing.await(20, TimeUnit.SECONDS))
            val stopping = Thread { server.stop() }.apply { start() }
            eventually("server is stopping") { runCatching { Socket("127.0.0.1", port).close() }.isFailure }
            release.countDown()
            stopping.join()
        }
        sink.created.single().assertAborted()
    }

    /** Gọi stop() đúng lúc commit đang chạy, rồi mới cho commit làm tiếp. */
    private fun stopDuringCommit() {
        val committing = CountDownLatch(1)
        val release = CountDownLatch(1)
        sink.beforeCommit = {
            committing.countDown()
            release.await(20, TimeUnit.SECONDS)
        }
        val server = start()
        RawClient().use {
            it.putWithId("a.mp3", 100).send(ByteArray(100))
            assertTrue(committing.await(20, TimeUnit.SECONDS))
            val stopping = Thread { server.stop() }.apply { start() }
            eventually("server is stopping") { runCatching { Socket("127.0.0.1", port).close() }.isFailure }
            // Cổng đóng ngay trước khi các yêu cầu bị hủy; chờ để stop() chắc chắn đang đợi commit.
            eventually("stop is waiting") { stopping.state == Thread.State.TIMED_WAITING }
            Thread.sleep(50)
            release.countDown()
            stopping.join()
        }
    }

    private fun finalEvents() = events.filter { it !is TransferEvent.Progress }

    @Test fun aFileSavedWhileStoppingIsOnlyDone() {
        stopDuringCommit()
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aFailedCommitWhileStoppingIsOnlyFailed() {
        sink.commitFails = true
        stopDuringCommit()
        sink.created.single().assertAborted()
        assertEquals(listOf(TransferEvent.Failed("a.mp3", "The phone couldn't save this file. Try again.")), finalEvents())
    }

    @Test fun saysSoWhenTheAddressIsNotOnThisDevice() {
        val server = TransferServer(sink, music, page) { }
        try {
            // 192.0.2.0/24 chỉ dùng trong tài liệu, không máy nào có.
            server.start("192.0.2.1")
            fail("Started on a foreign address")
        } catch (e: IOException) {
            assertEquals("The phone doesn't have the address 192.0.2.1 right now. Check the WiFi.", e.message)
        }
    }

    @Test fun startingTwiceIsAMistake() {
        val server = start()
        try {
            server.start("127.0.0.1", 0..0)
            fail("Started twice")
        } catch (_: IllegalStateException) {
        }
        assertEquals(200, request("GET", "/").status)
    }
}
