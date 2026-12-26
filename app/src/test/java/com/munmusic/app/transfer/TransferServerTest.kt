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
import java.security.SecureRandom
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
    private val auth = PinAuth({ 0 }, SecureRandom())
    private val events = CopyOnWriteArrayList<TransferEvent>()
    private val sink by lazy { FolderSink(folder.root) }
    private val song = Random(1).nextBytes(300_000)
    private val page = "<!DOCTYPE html><title>Mun Music</title>".toByteArray()
    private val wrongPin = if (auth.pin == "000000") "000001" else "000000"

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
        auth: PinAuth = this.auth,
        onEvent: (TransferEvent) -> Unit = { events += it },
    ) = TransferServer(sink, auth, page, limits, clock, ids, onEvent).also {
        server = it
        port = it.start("127.0.0.1", 0..0)
    }

    private class Answer(val status: Int, val body: ByteArray, val headers: Map<String, String>) {
        val text get() = body.decodeToString()
        override fun toString() = "$status $text"
    }

    private fun request(method: String, target: String, body: ByteArray? = null, token: String? = null, marker: String? = null, uploadId: String? = null): Answer {
        val connection = URI("http://127.0.0.1:$port$target").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        token?.let { connection.setRequestProperty("X-Session", it) }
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

    private fun tryPin(pin: ByteArray, marker: String? = "1") = request("POST", "/api/login", pin, marker = marker)

    private fun login(auth: PinAuth = this.auth) = tryPin(auth.pin.toByteArray()).text

    private fun target(path: String) = "/api/upload?path=" + URLEncoder.encode(path, "UTF-8").replace("+", "%20")

    private fun upload(path: String, body: ByteArray = song, token: String? = login()) =
        request("PUT", target(path), body, token)

    /** Gửi từng byte theo ý mình, để giả các trình duyệt gửi dở, gửi thừa hoặc gửi chậm. */
    private inner class RawClient : AutoCloseable {
        private val socket = Socket(InetAddress.getByName("127.0.0.1"), port).apply { soTimeout = 20_000 }
        private val input = socket.getInputStream().buffered()

        fun headers(first: String, vararg headers: String) = apply {
            send((listOf("$first HTTP/1.1", "Host: 127.0.0.1") + headers).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
        }

        fun put(path: String, length: Long, token: String?) =
            headers("PUT ${target(path)}", "Content-Length: $length", "X-Session: $token")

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
            request("GET", "/"), request("GET", "/nope"), upload("a.mp3"), upload("a.mp3", token = null),
            tryPin(wrongPin.toByteArray()),
        )
        assertEquals(listOf(200, 404, 201, 401, 401), answers.map { it.status })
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
        val token = login()
        val answers = listOf(
            request("POST", "/api/upload", song), request("POST", "/", song), request("OPTIONS", target("a.mp3")),
            request("PUT", "/api/upload/x?path=a.mp3", song, token), request("GET", "/index.html"),
        )
        for (answer in answers) assertEquals("404 ", answer.toString())
        assertTrue(sink.created.isEmpty())
    }

    // Đăng nhập

    @Test fun loginGivesATokenOnlyForTheRightPin() {
        start()
        val wrong = tryPin(wrongPin.toByteArray())
        assertEquals("401 Wrong PIN.", wrong.toString())
        val right = tryPin("${auth.pin}\n".toByteArray())
        assertEquals(200, right.status)
        assertTrue(auth.isValid(right.text))
    }

    @Test fun loginLocksAfterFiveWrongPins() {
        start()
        val statuses = List(5) { tryPin(wrongPin.toByteArray()).status }
        assertEquals(listOf(401, 401, 401, 401, 429), statuses)
        assertEquals("429 Too many wrong PINs. Try again in 60 seconds.", tryPin(auth.pin.toByteArray()).toString())
    }

    @Test fun aLoginFromAnotherSiteIsNotAnAttempt() {
        start()
        // Trang web lạ chỉ gửi được yêu cầu không có header riêng; năm lần như vậy không được khóa PIN.
        for (marker in listOf(null, "", "0", "true", "11")) {
            assertEquals("403 Reload this page and enter the PIN again.", tryPin(wrongPin.toByteArray(), marker).toString())
        }
        assertEquals(403, tryPin(auth.pin.toByteArray(), marker = null).status)
        // Vẫn còn đủ năm lần thử.
        assertEquals(List(4) { 401 }, List(4) { tryPin(wrongPin.toByteArray()).status })
        assertEquals(200, tryPin(auth.pin.toByteArray()).status)
    }

    @Test fun aHugeLoginBodyIsJustAWrongPin() {
        start()
        val body = auth.pin.toByteArray() + ByteArray(3_000_000) { ' '.code.toByte() }
        assertEquals("401 Wrong PIN.", tryPin(body).toString())
    }

    @Test fun aLoginThatNeverFinishesIsDropped() {
        start(TransferLimits(loginTimeout = 100.milliseconds, drainTime = 100.milliseconds))
        RawClient().use {
            it.headers("POST /api/login", "X-Mun-Music: 1", "Content-Length: 1000000").send("12".toByteArray())
            assertEquals(408, it.answer()!!.status)
            it.assertCutOffWhileSending()
        }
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

    @Test fun withoutASessionNothingIsCreated() {
        start()
        for (token in listOf(null, "", "made up", auth.pin)) assertEquals(401, upload("a.mp3", token = token).status)
        // Phiên được xét trước mọi thứ khác.
        assertEquals(401, upload("cover.jpg", token = null).status)
        assertTrue(sink.created.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun aWrongFormatDoesNotBlockTheNextFile() {
        start()
        val token = login()
        val refused = upload("cover.jpg", token = token)
        assertEquals("415 Only MP3, M4A, AAC, FLAC, WAV, OGG and OPUS files can be sent.", refused.toString())
        assertTrue(sink.created.isEmpty())
        assertEquals(201, upload("a.mp3", token = token).status)
    }

    @Test fun aMissingOrBrokenPathIsRefused() {
        start()
        val token = login()
        for (query in listOf("", "?", "?path", "?path=", "?path=%zz.mp3", "?path=%", "?other=a.mp3")) {
            assertEquals(query, 415, RawClient().use {
                it.headers("PUT /api/upload$query", "Content-Length: 0", "X-Session: $token").answer()!!.status
            })
        }
        assertTrue(sink.created.isEmpty())
    }

    @Test fun theLengthMustBeDeclared() {
        start()
        val token = login()
        RawClient().use {
            it.headers("PUT ${target("a.mp3")}", "Transfer-Encoding: chunked", "X-Session: $token")
            it.send("3\r\nabc\r\n0\r\n\r\n".toByteArray())
            assertEquals(411, it.answer()!!.status)
        }
        RawClient().use {
            // Phiên được xét trước độ dài.
            it.headers("PUT ${target("a.mp3")}", "Transfer-Encoding: chunked").send("0\r\n\r\n".toByteArray())
            assertEquals(401, it.answer()!!.status)
        }
        RawClient().use { assertEquals(400, it.put("a.mp3", -5, token).answer()!!.status) }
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
        RawClient().use { assertEquals(507, it.put("a.mp3", Long.MAX_VALUE, login()).answer()!!.status) }
        assertTrue(sink.created.isEmpty())
    }

    @Test fun freeSpaceCountsUploadsInProgress() {
        start()
        val token = login()
        sink.free = spare + 1_000
        RawClient().use { first ->
            first.put("a.mp3", 800, token)
            eventually("first upload started") { sink.created.size == 1 }
            assertEquals(507, upload("b.mp3", ByteArray(300), token).status)
            assertEquals(201, upload("c.mp3", ByteArray(200), token).status)
            first.send(ByteArray(800))
            assertEquals(201, first.answer()!!.status)
        }
        assertEquals(201, upload("b.mp3", ByteArray(300), token).status)
    }

    @Test fun aLostConnectionLeavesNothingAndTheFileCanBeSentAgain() {
        start()
        val token = login()
        RawClient().use { it.put("a.mp3", 1000, token).send(ByteArray(100)) }
        eventually("failure reported") { failures().isNotEmpty() }
        sink.created.single().assertAborted()
        assertEquals("a.mp3", failures().single().name)
        assertEquals(201, upload("a.mp3", token = token).status)
        assertArrayEquals(song, sink.created[1].file.readBytes())
    }

    @Test fun aStalledUploadIsAborted() {
        start(TransferLimits(stallTimeout = 100.milliseconds, drainTime = 100.milliseconds))
        val token = login()
        RawClient().use {
            it.put("a.mp3", 1_000_000, token).send(ByteArray(100))
            assertEquals(408, it.answer()!!.status)
            it.assertCutOffWhileSending()
        }
        sink.created.single().assertAborted()
        assertEquals(1, failures().size)
    }

    @Test fun aWriteErrorIsReportedAndCleanedUp() {
        start()
        val token = login()
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = throw IOException("secret detail")
                override fun close() = file.close()
            }
        }
        assertSaveFails(token)
        sink.created.single().assertAborted()
        sink.wrap = { it }
        assertEquals(201, upload("a.mp3", token = token).status)
    }

    @Test fun anErrorWhileClosingTheFileIsAWriteError() {
        start()
        sink.wrap = { file ->
            object : OutputStream() {
                override fun write(b: Int) = file.write(b)
                override fun close() = file.close().also { throw IOException("secret detail") }
            }
        }
        assertSaveFails(login())
        sink.created.single().assertAborted()
    }

    @Test fun aFailedCommitIsAborted() {
        start()
        sink.commitFails = true
        assertSaveFails(login())
        sink.created.single().assertAborted()
    }

    @Test fun aFailedCreateIsReported() {
        start()
        sink.createFails = true
        assertSaveFails(login())
    }

    private fun assertSaveFails(token: String) {
        assertEquals("500 The phone couldn't save this file. Try again.", upload("a.mp3", token = token).toString())
        assertEquals("The phone couldn't save this file. Try again.", failures().single().reason)
        assertTrue(events.none { it is TransferEvent.Done })
    }

    @Test fun bytesBeyondTheDeclaredLengthAreNotWritten() {
        start()
        val token = login()
        RawClient().use {
            it.put("a.mp3", 1000, token).send(song.copyOf(5000))
            assertEquals(201, it.answer()!!.status)
        }
        assertArrayEquals(song.copyOf(1000), sink.created.single().file.readBytes())
    }

    @Test fun onlyAFewUploadsRunAtOnce() {
        start()
        val token = login()
        val clients = List(3) { RawClient().put("$it.mp3", 10, token) }
        try {
            eventually("three uploads started") { sink.created.size == 3 }
            assertEquals("503 Too many files at once. Try again in a moment.", upload("x.mp3", token = token).toString())
            assertEquals(3, sink.created.size)
            clients[0].send(ByteArray(10))
            assertEquals(201, clients[0].answer()!!.status)
            // Chỗ được trả lại trước khi trình duyệt nhận câu trả lời.
            assertEquals(201, upload("x.mp3", token = token).status)
        } finally {
            clients.forEach { it.close() }
        }
        eventually("others aborted") { failures().size == 2 }
    }

    // Từ chối trong lúc trình duyệt còn đang gửi

    @Test fun aRefusalReachesAClientThatSendsSeveralMegabytesFirst() {
        start()
        val body = ByteArray(8_000_000)
        assertEquals(401, upload("a.mp3", body, token = null).status)
        assertEquals(415, upload("a.jpg", body).status)
        RawClient().use {
            it.put("a.mp3", body.size.toLong(), "made up").send(body)
            assertEquals("401 Enter the PIN again.", it.answer().toString())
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
            it.put("a.mp3", Long.MAX_VALUE, "made up")
            assertEquals(401, it.answer()!!.status)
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
            it.put("a.mp3", 1_000_000, "made up")
            assertEquals(401, it.answer()!!.status)
            it.assertCutOffWhileSending()
        }
    }

    // Mã của từng file, để trình duyệt gửi lại cùng một file mà không lưu hai lần

    private val id = "0123456789abcdef0123456789abcdef"

    private fun uploadWithId(path: String, uploadId: String, body: ByteArray = song, token: String? = login()) =
        request("PUT", target(path), body, token, uploadId = uploadId)

    private fun RawClient.putWithId(path: String, length: Int, token: String, uploadId: String = id) =
        headers("PUT ${target(path)}", "Content-Length: $length", "X-Session: $token", "X-Upload-Id: $uploadId")

    private fun later(block: () -> Answer) = FutureTask(block).also { Thread(it).start() }

    private fun FutureTask<Answer>.answer() = get(20, TimeUnit.SECONDS).toString()

    /** Đủ lâu để một yêu cầu đi sai đường kịp mở file thứ hai. */
    private fun assertStillOnly(creates: Int) {
        Thread.sleep(100)
        assertEquals(creates, sink.created.size)
    }

    @Test fun aFileResentAfterALostReplyIsSavedOnce() {
        start()
        val token = login()
        sink.savedAs = { "a (1).mp3" }
        RawClient().use { it.putWithId("a.mp3", song.size, token).send(song) }
        eventually("saved") { sink.created.singleOrNull()?.commits?.get() == 1 }
        // Đã lưu rồi thì hết chỗ cũng không còn quan trọng.
        sink.free = 0
        repeat(2) { assertEquals("201 a (1).mp3", uploadWithId("a.mp3", id, token = token).toString()) }
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aFileResentDuringTheCommitWaitsForIt() {
        val release = CountDownLatch(1)
        sink.beforeCommit = { release.await(20, TimeUnit.SECONDS) }
        start()
        val token = login()
        val first = later { uploadWithId("a.mp3", id, token = token) }
        eventually("first started") { sink.created.size == 1 }
        val second = later { uploadWithId("a.mp3", id, token = token) }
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
        val token = login()
        val second: FutureTask<Answer>
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size, token).send(ByteArray(100))
            eventually("first started") { events.isNotEmpty() }
            second = later { uploadWithId("a.mp3", id, token = token) }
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
        val token = login()
        RawClient().use { first ->
            first.putWithId("a.mp3", 1000, token).send(ByteArray(100))
            eventually("first started") { sink.created.size == 1 }
            assertEquals("503 The phone is still receiving this file. Try again in a moment.", uploadWithId("a.mp3", id, ByteArray(1000), token).toString())
            first.send(ByteArray(900))
            assertEquals("201 a.mp3", first.answer().toString())
        }
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, ByteArray(1000), token).toString())
        sink.created.single().assertCommitted()
        assertTrue(failures().isEmpty())
    }

    @Test fun waitingFilesDoNotBlockTheUploadLimit() {
        start()
        val token = login()
        val firsts = List(3) { RawClient().putWithId("$it.mp3", song.size, token, id + it).send(ByteArray(10)) }
        val resent = try {
            eventually("three uploads started") { sink.created.size == 3 }
            List(3) { later { uploadWithId("$it.mp3", id + it, token = token) } }.also { assertStillOnly(3) }
        } finally {
            firsts.forEach { it.close() }
        }
        assertEquals(List(3) { "201 $it.mp3" }, resent.map { it.answer() })
        assertEquals(3, sink.created.sumOf { it.commits.get() })
        assertEquals(3, sink.created.sumOf { it.aborts.get() })
    }

    @Test fun onlyAFewResentFilesWaitAtOnce() {
        start()
        val token = login()
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size, token).send(ByteArray(10))
            eventually("first started") { sink.created.size == 1 }
            val resent = List(4) { later { uploadWithId("a.mp3", id, token = token) } }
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
        val token = login()
        RawClient().use { it.putWithId("a.mp3", 1000, token).send(ByteArray(100)) }
        eventually("aborted") { failures().size == 1 }
        sink.commitFails = true
        assertEquals(500, uploadWithId("a.mp3", id, ByteArray(1000), token).status)
        sink.commitFails = false
        sink.createFails = true
        assertEquals(500, uploadWithId("a.mp3", id, ByteArray(1000), token).status)
        sink.createFails = false
        sink.free = 0
        assertEquals(507, uploadWithId("a.mp3", id, ByteArray(1000), token).status)
        sink.free = Long.MAX_VALUE
        assertEquals(201, uploadWithId("a.mp3", id, ByteArray(1000), token).status)
        assertEquals(1, sink.created.sumOf { it.commits.get() })
    }

    @Test fun anIdBelongsToOnePathAndLength() {
        start()
        val token = login()
        val mismatch = "400 This file doesn't match the one sent before. Reload this page and send it again."
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size, token)
            eventually("first started") { sink.created.size == 1 }
            assertEquals(mismatch, uploadWithId("b.mp3", id, token = token).toString())
            first.send(song)
            assertEquals(201, first.answer()!!.status)
        }
        for ((path, body) in listOf("b.mp3" to song, "x/a.mp3" to song, "a.mp3" to song + 1)) {
            assertEquals(mismatch, uploadWithId(path, id, body, token).toString())
        }
        sink.created.single().assertCommitted()
    }

    @Test fun badIdsAreRefused() {
        start()
        val token = login()
        for (bad in listOf("", "short", "a".repeat(65), "0123456789abcde/", "0123456789 abcdef", "0123456789abcdef\u00e9")) {
            assertEquals(bad, "400 This page sent a wrong file id. Reload it and try again.", uploadWithId("a.mp3", bad, token = token).toString())
        }
        assertEquals(401, uploadWithId("a.mp3", "bad", token = null).status)
        assertTrue(sink.created.isEmpty())
    }

    @Test fun differentIdsOrNoIdsAreDifferentFiles() {
        start()
        val token = login()
        repeat(2) { assertEquals(201, uploadWithId("a.mp3", id + it, token = token).status) }
        repeat(2) { assertEquals(201, upload("a.mp3", token = token).status) }
        assertEquals(4, sink.created.size)
    }

    @Test fun theOldestIdsAreForgotten() {
        start(TransferLimits(rememberedIds = 2))
        val token = login()
        for (n in 1..3) assertEquals(201, uploadWithId("$n.mp3", id + n, token = token).status)
        for (n in 2..3) assertEquals(201, uploadWithId("$n.mp3", id + n, token = token).status)
        assertEquals(3, sink.created.size)
        assertEquals(201, uploadWithId("1.mp3", id + 1, token = token).status)
        assertEquals(4, sink.created.size)
    }

    @Test fun aFileSavedWhileStoppingIsRememberedAfterARestart() {
        stopDuringCommit()
        port = server!!.start("127.0.0.1", 0..0)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, ByteArray(100)).toString())
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    /** Mỗi lần bật lại là một server mới với PIN mới; chỉ bộ nhớ mã là dùng chung. */
    @Test fun aFileResentToANewServerIsSavedOnce() {
        val ids = UploadIds(10)
        start(ids = ids)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id).toString())
        server!!.stop()

        val newAuth = PinAuth({ 0 }, SecureRandom())
        start(ids = ids, auth = newAuth)
        assertEquals(401, uploadWithId("a.mp3", id, token = "old").status)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, token = login(newAuth)).toString())
        sink.created.single().assertCommitted()
        assertEquals(listOf(TransferEvent.Done("a.mp3")), finalEvents())
    }

    @Test fun aFileDeletedOnThePhoneCanBeSentAgain() {
        start()
        val token = login()
        val saved = "/api/upload?path=a.mp3&size=${song.size}"
        assertEquals(201, uploadWithId("a.mp3", id, token = token).status)
        assertEquals("200 a.mp3", request("GET", saved, token = token, uploadId = id).toString())
        assertTrue(sink.created.single().file.delete())
        assertEquals(404, request("GET", saved, token = token, uploadId = id).status)
        assertEquals("201 a.mp3", uploadWithId("a.mp3", id, token = token).toString())
        assertEquals(2, sink.created.size)
        assertArrayEquals(song, sink.created[1].file.readBytes())
    }

    @Test fun thePageCanAskWhetherAFileWasSaved() {
        start()
        val token = login()
        fun ask(path: String = "a.mp3", size: Int = song.size, uploadId: String? = id, session: String? = token) =
            request("GET", target(path) + "&size=$size", token = session, uploadId = uploadId).toString()
        assertEquals("404 ", ask())
        RawClient().use { first ->
            first.putWithId("a.mp3", song.size, token)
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
        assertEquals("401 Enter the PIN again.", ask(session = null))
        assertEquals(1, sink.created.size)
    }

    // Sự kiện

    @Test fun progressIsSentAtMostFiveTimesASecond() {
        val clock = AtomicInteger()
        start(clock = { clock.get().toLong() })
        val token = login()
        RawClient().use { client ->
            client.put("a.mp3", 40, token)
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
        val token = login()
        sink.createFails = true
        val texts = listOf(upload("a.mp3", token = token), upload("a.jpg", token = token), upload("a.mp3", token = "x"))
            .map { it.text } + events.map { it.toString() }
        assertTrue(texts.none { token in it || auth.pin in it || "secret detail" in it })
    }

    // Cổng, dừng và chạy lại

    @Test fun usesTheNextPortWhenTheFirstIsBusy() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { busy ->
            val first = busy.localPort.coerceAtMost(65_515)
            val chosen = TransferServer(sink, auth, page) { events += it }.also { server = it }.start("127.0.0.1", first..first + 20)
            assertTrue(chosen in first + 1..first + 20)
            port = chosen
            assertEquals(200, request("GET", "/").status)
        }
    }

    @Test fun saysSoWhenEveryPortIsBusy() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { busy ->
            val server = TransferServer(sink, auth, page) { }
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
            it.put("a.mp3", 1000, login()).send(ByteArray(100))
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
            it.put("a.mp3", 100, login()).send(ByteArray(100))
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
            it.putWithId("a.mp3", 100, login()).send(ByteArray(100))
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
        val server = TransferServer(sink, auth, page) { }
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
