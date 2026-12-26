package com.munmusic.app.transfer

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.discard
import io.ktor.utils.io.exhausted
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val SESSION_HEADER = "X-Session"
private const val PAGE_HEADER = "X-Mun-Music"
private const val UPLOAD_ID_HEADER = "X-Upload-Id"
private const val SPARE_BYTES = 50L * 1024 * 1024
private const val BLOCK_BYTES = 64 * 1024
private const val MAX_PIN_BYTES = 16
private const val PROGRESS_INTERVAL_MS = 200L
private const val STOP_TIMEOUT_MS = 5_000L
private const val SAVE_FAILED = "The phone couldn't save this file. Try again."

private val SECURITY_HEADERS = mapOf(
    "X-Content-Type-Options" to "nosniff",
    // form-action 'none': form của trang không tự gửi được, nên PIN không thể rơi vào URL.
    "Content-Security-Policy" to "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
        "img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    "Referrer-Policy" to "no-referrer",
    "Cache-Control" to "no-store",
)

/** Tiến độ nhận file. [name] giống nhau trong mọi sự kiện của cùng một file. */
sealed interface TransferEvent {
    val name: String

    data class Progress(override val name: String, val received: Long, val total: Long) : TransferEvent
    data class Done(override val name: String) : TransferEvent
    data class Failed(override val name: String, val reason: String) : TransferEvent
}

/** Các giới hạn của server, tách riêng để test không phải chờ thật. */
internal data class TransferLimits(
    val uploads: Int = 3,
    val stallTimeout: Duration = 30.seconds,
    val loginTimeout: Duration = 10.seconds,
    val drainBytes: Long = 64L * 1024 * 1024,
    val drainTime: Duration = 10.seconds,
    /**
     * Dài hơn [stallTimeout], nên kết nối đầu đã chết thì thường có kết quả trước. Lưu file quá chậm thì vẫn có thể
     * hết giờ; khi đó trả 503 và trang web gửi lại sau.
     */
    val resendWait: Duration = 35.seconds,
    val rememberedIds: Int = 10_000,
)

/**
 * Server HTTP nhận nhạc từ trình duyệt trong mạng nội bộ. Không phụ thuộc Android.
 *
 * [onEvent] được gọi từ luồng của server, có thể nhiều luồng cùng lúc: hãy trả về nhanh, tự chuyển sang luồng giao diện
 * và không gọi [stop] trong đó. Listener ném lỗi thì lỗi bị bỏ qua.
 */
class TransferServer internal constructor(
    private val sink: TrackSink,
    private val auth: PinAuth,
    private val page: ByteArray,
    private val limits: TransferLimits,
    private val clock: () -> Long,
    /** Đưa vào từ ngoài để server mới vẫn nhớ các file mà server cũ đã lưu. */
    private val ids: UploadIds = UploadIds(limits.rememberedIds),
    private val onEvent: (TransferEvent) -> Unit,
) {
    constructor(sink: TrackSink, auth: PinAuth, page: ByteArray, onEvent: (TransferEvent) -> Unit) :
        this(sink, auth, page, UploadIds(), onEvent)

    internal constructor(
        sink: TrackSink,
        auth: PinAuth,
        page: ByteArray,
        ids: UploadIds,
        onEvent: (TransferEvent) -> Unit,
    ) : this(sink, auth, page, TransferLimits(), { System.nanoTime() / 1_000_000 }, ids, onEvent)

    private var server: EmbeddedServer<*, *>? = null
    private val active = mutableSetOf<Upload>()
    private val resendsWaiting = AtomicInteger()

    private class Upload(val total: Long) {
        @Volatile var received = 0L
    }

    private class Reply(val status: HttpStatusCode, val body: ByteArray, val type: ContentType = ContentType.Text.Plain) {
        constructor(status: HttpStatusCode, text: String) : this(status, text.toByteArray())
    }

    private companion object {
        val SESSION_NEEDED = Reply(HttpStatusCode.Unauthorized, "Enter the PIN again.")
        val NOT_FOUND = Reply(HttpStatusCode.NotFound, "")
    }

    /** Lý do dừng nhận một file, kèm câu trả lời cho trình duyệt. */
    private class UploadFailed(val status: HttpStatusCode, override val message: String, cause: Throwable? = null) :
        Exception(message, cause)

    /**
     * Mở cổng đầu tiên còn trống trong [ports] và trả về cổng đó. Chặn luồng gọi, nên không gọi từ luồng giao diện.
     *
     * @throws IOException nếu máy không có địa chỉ [host] hoặc không cổng nào còn trống.
     */
    @Synchronized
    fun start(host: String, ports: IntRange = 8080..8089): Int {
        check(server == null) { "The server is already running" }
        var lastFailure: BindException? = null
        for (port in ports) {
            val candidate = embeddedServer(CIO, port = port, host = host, watchPaths = emptyList()) {
                intercept(ApplicationCallPipeline.Call) { answer(call) }
            }
            try {
                candidate.start(wait = false)
            } catch (e: Exception) {
                candidate.stop(0, STOP_TIMEOUT_MS)
                if (e !is BindException) throw e
                // Sai địa chỉ thì cổng nào cũng hỏng, thử tiếp vô ích.
                if (!hasAddress(host)) {
                    throw IOException("The phone doesn't have the address $host right now. Check the WiFi.", e)
                }
                lastFailure = e
                continue
            }
            server = candidate
            return runBlocking { candidate.engine.resolvedConnectors().first().port }
        }
        throw IOException("No free port from ${ports.first} to ${ports.last}.", lastFailure)
    }

    /** Cổng 0 là cổng trống bất kỳ, nên chỉ hỏng khi máy không có địa chỉ này. */
    private fun hasAddress(host: String) = try {
        ServerSocket(0, 1, InetAddress.getByName(host)).close()
        true
    } catch (_: BindException) {
        false
    }

    /**
     * Hủy các file đang nhận, đóng cổng và chờ dọn xong (tối đa 5 giây). Gọi nhiều lần được; sau đó [start] lại được.
     * Chặn luồng gọi, nên không gọi từ luồng giao diện.
     */
    @Synchronized
    fun stop() {
        server?.stop(0, STOP_TIMEOUT_MS)
        server = null
    }

    private suspend fun answer(call: ApplicationCall) {
        val reply = try {
            route(call)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Reply(HttpStatusCode.InternalServerError, "Something went wrong on the phone. Try again.")
        }
        try {
            SECURITY_HEADERS.forEach { (name, value) -> call.response.header(name, value) }
            call.respondBytes(reply.body, reply.type.withCharset(Charsets.UTF_8), reply.status)
        } catch (_: IOException) {
            // Trình duyệt đã ngắt kết nối, không còn ai để trả lời.
        }
        discardRest(call.request.receiveChannel())
    }

    private suspend fun route(call: ApplicationCall): Reply {
        val path = call.request.path()
        return when (call.request.httpMethod) {
            HttpMethod.Get if path == "/" -> Reply(HttpStatusCode.OK, page, ContentType.Text.Html)
            HttpMethod.Post if path == "/api/login" -> login(call)
            HttpMethod.Get if path == "/api/upload" -> savedUpload(call)
            HttpMethod.Put if path == "/api/upload" -> upload(call)
            else -> NOT_FOUND
        }
    }

    /**
     * Đọc bỏ phần thân mà ta không dùng. Nhiều trình duyệt gửi hết thân rồi mới đọc câu trả lời; đóng kết nối ngay thì
     * chúng báo lỗi mạng thay vì hiện câu từ chối. Quá giới hạn thì ngắt, để không ai bắt điện thoại đọc mãi.
     */
    private suspend fun discardRest(body: ByteReadChannel) {
        val finished = withTimeoutOrNull(limits.drainTime) {
            body.discard(limits.drainBytes)
            body.exhausted()
        }
        if (finished != true) body.cancel(IOException("Unwanted request body"))
    }

    private suspend fun login(call: ApplicationCall): Reply {
        // Trang web lạ gửi được POST tới đây nhưng không kèm được header riêng khi không có CORS. Từ chối trước khi tính
        // là một lần thử, để trang đó không khóa được PIN.
        if (call.request.headers[PAGE_HEADER] != "1") {
            return Reply(HttpStatusCode.Forbidden, "Reload this page and enter the PIN again.")
        }
        val attempt = withTimeoutOrNull(limits.loginTimeout) { readPin(call.receiveChannel()) }
            ?: return Reply(HttpStatusCode.RequestTimeout, "The connection stalled. Try again.")
        return when (val result = auth.login(attempt)) {
            is LoginResult.Ok -> Reply(HttpStatusCode.OK, result.token)
            LoginResult.WrongPin -> Reply(HttpStatusCode.Unauthorized, "Wrong PIN.")
            is LoginResult.Locked -> {
                val wait = if (result.seconds == 1) "1 second" else "${result.seconds} seconds"
                Reply(HttpStatusCode.TooManyRequests, "Too many wrong PINs. Try again in $wait.")
            }
        }
    }

    /** Thân dài quá thì không đọc tiếp và trả chuỗi rỗng, tức là một PIN sai. */
    private suspend fun readPin(body: ByteReadChannel): String {
        val bytes = ByteArray(MAX_PIN_BYTES + 1)
        var size = 0
        while (size < bytes.size) {
            val count = body.readAvailable(bytes, size, bytes.size - size)
            if (count == -1) return bytes.decodeToString(0, size).trim()
            size += count
        }
        return ""
    }

    /** Mọi điều kiện được xét xong trước khi đọc thân và trước [TrackSink.create]. */
    private suspend fun upload(call: ApplicationCall): Reply {
        if (!hasSession(call)) return SESSION_NEEDED
        val total = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (total == null || total < 0) {
            return Reply(HttpStatusCode.LengthRequired, "The browser didn't say how big this file is.")
        }
        val rawPath = parameter(call, "path").orEmpty()
        val path = parseUploadPath(rawPath)
            ?: return Reply(HttpStatusCode.UnsupportedMediaType, "Only MP3, M4A, AAC, FLAC, WAV, OGG and OPUS files can be sent.")
        val id = call.request.headers[UPLOAD_ID_HEADER]
        if (id != null && !UploadIds.isValid(id)) {
            return Reply(HttpStatusCode.BadRequest, "This page sent a wrong file id. Reload it and try again.")
        }
        val claim = id?.let { claim(it, rawPath, total) { reply -> return reply } }
        // Từ đây tới try không được có điểm dừng nào, nếu không mã có thể bị giữ mãi.
        val upload = Upload(total)
        val name = path.fileName
        // Kết quả thật của file, chỉ báo một lần ở cuối.
        var outcome: TransferEvent? = null
        return try {
            admit(upload)
            Reply(HttpStatusCode.Created, receive(call, path, upload, claim) { outcome = it })
        } catch (e: UploadFailed) {
            // Hết lượt gửi cùng lúc: file chưa bắt đầu, trang web sẽ gửi lại.
            outcome = if (e.status == HttpStatusCode.ServiceUnavailable) null else TransferEvent.Failed(name, e.message)
            Reply(e.status, e.message)
        } catch (e: CancellationException) {
            outcome = outcome ?: TransferEvent.Failed(name, "Receiving was turned off.")
            throw e
        } catch (e: Throwable) {
            outcome = outcome ?: TransferEvent.Failed(name, SAVE_FAILED)
            throw e
        } finally {
            synchronized(active) { active -= upload }
            // Báo trước khi trả mã: yêu cầu đang chờ mã này sẽ nhận thay ngay, và sự kiện của nó phải đến sau.
            outcome?.let(::emit)
            claim?.let(ids::release)
        }
    }

    private fun hasSession(call: ApplicationCall) = auth.isValid(call.request.headers[SESSION_HEADER])

    private fun parameter(call: ApplicationCall, name: String): String? = try {
        call.request.queryParameters[name]
    } catch (_: Exception) {
        null // mã hóa URL sai
    }

    /**
     * Giữ mã [id] cho yêu cầu này, hoặc gọi [answer] với câu trả lời nếu không cần nhận file nữa.
     *
     * Mã đang được một yêu cầu khác nhận thì chờ yêu cầu đó: lưu được thì dùng chung kết quả, hỏng thì nhận thay.
     * Lúc chờ không giữ chỗ nhận file nào, nên không thể chặn chính yêu cầu mà nó chờ.
     */
    private suspend inline fun claim(
        id: String,
        path: String,
        total: Long,
        answer: (Reply) -> Nothing,
    ): UploadIds.Claim.Granted {
        val deadline = TimeSource.Monotonic.markNow() + limits.resendWait
        while (true) {
            when (val claim = ids.claim(id, path, total)) {
                is UploadIds.Claim.Granted -> return claim
                is UploadIds.Claim.Saved -> if (isStillSaved(claim)) answer(Reply(HttpStatusCode.Created, claim.name))
                UploadIds.Claim.Mismatch -> answer(
                    Reply(
                        HttpStatusCode.BadRequest,
                        "This file doesn't match the one sent before. Reload this page and send it again.",
                    ),
                )
                is UploadIds.Claim.Busy -> if (!waitFor(claim.finished, -deadline.elapsedNow())) {
                    answer(
                        Reply(
                            HttpStatusCode.ServiceUnavailable,
                            "The phone is still receiving this file. Try again in a moment.",
                        ),
                    )
                }
            }
        }
    }

    /** Người dùng đã xóa file thì quên nó, để lần gửi lại lưu bản mới. Không hỏi được thì coi như còn, tránh lưu hai bản. */
    private suspend fun isStillSaved(claim: UploadIds.Claim.Saved): Boolean {
        val still = withContext(Dispatchers.IO) { runCatching(claim.isStillSaved).getOrDefault(true) }
        if (!still) ids.forget(claim)
        return still
    }

    /** Trả false nếu hết giờ, hoặc đã có quá nhiều yêu cầu đang chờ: mỗi yêu cầu có thể giữ tới 1 MB dữ liệu chưa đọc. */
    private suspend fun waitFor(first: Job, time: Duration): Boolean = try {
        resendsWaiting.incrementAndGet() <= limits.uploads && withTimeoutOrNull(time) { first.join() } != null
    } finally {
        resendsWaiting.decrementAndGet()
    }

    /**
     * Trang web hỏi một file đã lưu chưa khi không nhận được câu trả lời. Cần cho file lớn: gửi lại cả file chỉ để
     * nghe câu trả lời thì bị ngắt ở giới hạn của [discardRest].
     */
    private suspend fun savedUpload(call: ApplicationCall): Reply {
        if (!hasSession(call)) return SESSION_NEEDED
        val saved = ids.findSaved(
            id = call.request.headers[UPLOAD_ID_HEADER].orEmpty(),
            path = parameter(call, "path").orEmpty(),
            total = parameter(call, "size")?.toLongOrNull() ?: -1,
        )
        return if (saved != null && isStillSaved(saved)) Reply(HttpStatusCode.OK, saved.name) else NOT_FOUND
    }

    /** Giữ một chỗ nhận file. Phần chưa nhận của các file khác cũng tính là chỗ đã dùng. */
    private fun admit(upload: Upload) = synchronized(active) {
        if (active.size >= limits.uploads) {
            throw UploadFailed(HttpStatusCode.ServiceUnavailable, "Too many files at once. Try again in a moment.")
        }
        val promised = active.sumOf { it.total - it.received }
        if (upload.total > saving { sink.freeBytes() } - SPARE_BYTES - promised) {
            throw UploadFailed(HttpStatusCode.InsufficientStorage, "The phone doesn't have enough free space for this file.")
        }
        active += upload
    }

    /**
     * Lưu file và trả tên cuối cùng. [onOutcome] nhận kết quả ngay khi biết, vì nếu server bị dừng trong lúc commit
     * thì [withContext] ném [CancellationException] thay cho kết quả, dù file đã lưu xong hay đã lỗi.
     */
    private suspend fun receive(
        call: ApplicationCall,
        path: UploadPath,
        upload: Upload,
        claim: UploadIds.Claim.Granted?,
        onOutcome: (TransferEvent) -> Unit,
    ): String =
        withContext(Dispatchers.IO) {
            val body = call.receiveChannel()
            val track = saving { sink.create(path) }
            var saved = false
            try {
                copy(body, track.output, upload, path.fileName)
                val name = saving {
                    track.output.close()
                    track.commit()
                }
                saved = true
                claim?.let { ids.saved(it, name, track::isStillSaved) }
                onOutcome(TransferEvent.Done(path.fileName))
                name
            } catch (e: UploadFailed) {
                onOutcome(TransferEvent.Failed(path.fileName, e.message))
                throw e
            } finally {
                if (!saved) {
                    runCatching { track.output.close() }
                    runCatching { track.abort() }
                }
            }
        }

    private suspend fun copy(body: ByteReadChannel, output: OutputStream, upload: Upload, name: String) {
        val block = ByteArray(BLOCK_BYTES)
        var lastProgress: Long? = null
        while (upload.received < upload.total) {
            val count = read(body, block, minOf(block.size.toLong(), upload.total - upload.received).toInt())
            saving { output.write(block, 0, count) }
            upload.received += count
            val now = clock()
            if (lastProgress == null || now - lastProgress >= PROGRESS_INTERVAL_MS) {
                lastProgress = now
                emit(TransferEvent.Progress(name, upload.received, upload.total))
            }
        }
        // Lệnh dừng có thể đến trong lúc ghi khối cuối.
        currentCoroutineContext().ensureActive()
    }

    private suspend fun read(body: ByteReadChannel, block: ByteArray, length: Int): Int {
        val count = try {
            withTimeoutOrNull(limits.stallTimeout) { body.readAvailable(block, 0, length) }
        } catch (e: IOException) {
            // Dừng server cũng làm hỏng thân yêu cầu; khi đó phải báo là bị hủy, không phải mất mạng.
            currentCoroutineContext().ensureActive()
            throw connectionLost(e)
        }
        if (count == null) throw UploadFailed(HttpStatusCode.RequestTimeout, "The connection stalled. Send this file again.")
        if (count == -1) throw connectionLost()
        return count
    }

    private fun connectionLost(cause: Throwable? = null) =
        UploadFailed(HttpStatusCode.BadRequest, "The connection was lost. Send this file again.", cause)

    /** Lỗi từ phía lưu file. Chi tiết không gửi ra ngoài. */
    private inline fun <T> saving(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        throw UploadFailed(HttpStatusCode.InternalServerError, SAVE_FAILED, e)
    }

    private fun emit(event: TransferEvent) {
        runCatching { onEvent(event) }
    }
}
