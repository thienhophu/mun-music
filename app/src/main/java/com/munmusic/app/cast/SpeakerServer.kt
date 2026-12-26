package com.munmusic.app.cast

import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom

private const val TOKEN_BYTES = 16
private const val BLOCK_BYTES = 64 * 1024
private const val STOP_TIMEOUT_MS = 2_000L

private val CORS = mapOf(
    HttpHeaders.AccessControlAllowOrigin to "*",
    HttpHeaders.AccessControlAllowMethods to "GET, HEAD, OPTIONS",
    HttpHeaders.AccessControlAllowHeaders to "Range, Content-Type, Accept-Encoding",
    HttpHeaders.AccessControlExposeHeaders to "Accept-Ranges, Content-Length, Content-Range, Content-Type",
)

/** Một file nhạc đang mở. [from] chỉ được gọi một lần. */
internal interface SpeakerAudio : Closeable {
    val length: Long
    val mime: String
    fun from(position: Long): InputStream
}

/** Những gì loa được tải: chỉ bài trong hàng chờ hiện tại. null nghĩa là không có, hoặc không được đưa ra. */
internal interface SpeakerFiles {
    /** Gọi trên luồng nền. */
    fun audio(id: Long): SpeakerAudio?

    /** Ảnh JPEG. */
    suspend fun cover(id: Long): ByteArray?
}

/**
 * Server chỉ để đọc, cho loa tải nhạc trong một lần nối. Tách hẳn server nhận nhạc. Mỗi server có một mã ngẫu nhiên
 * trong đường dẫn; ai không biết mã thì chỉ thấy 404. Không ghi log địa chỉ nào.
 *
 * `/<mã>/track/<id>/<số>` là nhạc, `/<mã>/cover/<id>` là ảnh bìa. `<số>` để cùng một bài nằm hai lần trong hàng chờ có
 * hai địa chỉ: Cast phân biệt các bài theo địa chỉ.
 */
internal class SpeakerServer(private val files: SpeakerFiles, random: SecureRandom = SecureRandom()) {
    private val token = ByteArray(TOKEN_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    private var server: EmbeddedServer<*, *>? = null

    /**
     * Chỉ nghe trên [host], ở một cổng còn trống bất kỳ, và trả về địa chỉ gốc. Chặn luồng gọi.
     *
     * @throws IOException nếu máy không có địa chỉ [host].
     */
    @Synchronized
    fun start(host: String): String {
        check(server == null) { "The server is already running" }
        val candidate = embeddedServer(CIO, port = 0, host = host, watchPaths = emptyList()) {
            intercept(ApplicationCallPipeline.Call) { answer(call) }
        }
        try {
            candidate.start(wait = false)
            val port = runBlocking { candidate.engine.resolvedConnectors().first().port }
            server = candidate
            return "http://$host:$port/$token"
        } catch (e: Exception) {
            candidate.stop(0, STOP_TIMEOUT_MS)
            throw e as? IOException ?: IOException("Could not start the server", e)
        }
    }

    /** Ngắt cả bài đang gửi dở. Gọi nhiều lần được. Chặn luồng gọi. */
    @Synchronized
    fun stop() {
        server?.stop(0, STOP_TIMEOUT_MS)
        server = null
    }

    private suspend fun answer(call: ApplicationCall) {
        try {
            route(call)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // Loa đã ngắt kết nối, ví dụ khi tua, hoặc file vừa biến mất.
        }
    }

    private suspend fun route(call: ApplicationCall) {
        val method = call.request.httpMethod
        val path = call.request.path().split('/')
        // "/a/b" tách thành "", "a", "b".
        val known = method in METHODS && path.size in 4..5 && path[0].isEmpty() && isToken(path[1])
        val id = path.getOrNull(3)?.takeIf { known }?.let(::number) ?: return call.notFound()
        val isTrack = path[2] == "track" && path.size == 5 && number(path[4]) != null
        val isCover = path[2] == "cover" && path.size == 4
        when {
            isTrack -> withContext(Dispatchers.IO) { files.audio(id) }?.use { call.sendAudio(it) } ?: call.notFound()
            isCover -> files.cover(id)?.let { call.sendCover(it) } ?: call.notFound()
            else -> call.notFound()
        }
    }

    private suspend fun ApplicationCall.sendAudio(audio: SpeakerAudio) {
        allowSpeakerPage()
        if (request.httpMethod == HttpMethod.Options) return respond(Empty(HttpStatusCode.NoContent))
        response.header(HttpHeaders.AcceptRanges, "bytes")
        val type = ContentType.parse(audio.mime)
        when (val part = partOf(request.headers[HttpHeaders.Range], audio.length)) {
            Part.Whole -> send(HttpStatusCode.OK, type, audio, 0 until audio.length)
            Part.Outside -> respond(
                Empty(HttpStatusCode.RequestedRangeNotSatisfiable, 0, headersOf(HttpHeaders.ContentRange, "bytes */${audio.length}")),
            )
            is Part.Bytes -> {
                response.header(HttpHeaders.ContentRange, "bytes ${part.range.first}-${part.range.last}/${audio.length}")
                send(HttpStatusCode.PartialContent, type, audio, part.range)
            }
        }
    }

    private suspend fun ApplicationCall.send(status: HttpStatusCode, type: ContentType, audio: SpeakerAudio, range: LongRange) {
        val length = range.last - range.first + 1
        if (request.httpMethod == HttpMethod.Head) return respond(Empty(status, length, type = type))
        respond(
            object : OutgoingContent.WriteChannelContent() {
                override val status = status
                override val contentType = type
                override val contentLength = length
                override suspend fun writeTo(channel: ByteWriteChannel) =
                    withContext(Dispatchers.IO) { audio.from(range.first).use { it.copyTo(channel, length) } }
            },
        )
    }

    private suspend fun ApplicationCall.sendCover(jpeg: ByteArray) {
        allowSpeakerPage()
        when (request.httpMethod) {
            HttpMethod.Options -> respond(Empty(HttpStatusCode.NoContent))
            HttpMethod.Head -> respond(Empty(HttpStatusCode.OK, jpeg.size.toLong(), type = ContentType.Image.JPEG))
            else -> respond(
                object : OutgoingContent.ByteArrayContent() {
                    override val contentType = ContentType.Image.JPEG
                    override val contentLength = jpeg.size.toLong()
                    override fun bytes() = jpeg
                },
            )
        }
    }

    private fun ApplicationCall.allowSpeakerPage() {
        CORS.forEach { (name, value) -> response.header(name, value) }
        response.header("X-Content-Type-Options", "nosniff")
        response.header(HttpHeaders.CacheControl, "no-store")
    }

    private suspend fun ApplicationCall.notFound() = respond(Empty(HttpStatusCode.NotFound, 0))

    /** So trong thời gian không đổi, để không dò được từng ký tự. */
    private fun isToken(text: String) = MessageDigest.isEqual(text.toByteArray(), token.toByteArray())

    private companion object {
        val METHODS = setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)

        fun number(text: String): Long? = text.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
    }
}

/** Chỉ có header. [length] là độ dài mà GET sẽ trả, cho HEAD. */
private class Empty(
    override val status: HttpStatusCode,
    override val contentLength: Long? = null,
    override val headers: Headers = Headers.Empty,
    type: ContentType? = null,
) : OutgoingContent.NoContent() {
    override val contentType = type
}

private sealed interface Part {
    data object Whole : Part
    data object Outside : Part
    class Bytes(val range: LongRange) : Part
}

private val RANGE = Regex("bytes=(\\d*)-(\\d*)")

/** Chỉ nhận một đoạn. Nhiều đoạn hoặc sai cú pháp thì gửi cả file, như HTTP cho phép. */
private fun partOf(header: String?, length: Long): Part {
    val (first, last) = header?.let(RANGE::matchEntire)?.destructured ?: return Part.Whole
    if (first.isEmpty()) {
        if (last.isEmpty()) return Part.Whole
        val count = last.toLongOrNull() ?: Long.MAX_VALUE
        return if (count == 0L || length == 0L) Part.Outside else Part.Bytes((length - count).coerceAtLeast(0) until length)
    }
    // Số quá lớn so với Long thì cũng ở ngoài file.
    val from = first.toLongOrNull() ?: Long.MAX_VALUE
    val to = last.toLongOrNull() ?: Long.MAX_VALUE
    return when {
        to < from -> Part.Whole
        from >= length -> Part.Outside
        else -> Part.Bytes(from..minOf(to, length - 1))
    }
}

/** File bị cắt ngắn trong lúc gửi thì ngắt kết nối, để loa không chờ phần không bao giờ tới. */
private suspend fun InputStream.copyTo(channel: ByteWriteChannel, length: Long) {
    val block = ByteArray(BLOCK_BYTES)
    var left = length
    while (left > 0) {
        val count = read(block, 0, minOf(left, block.size.toLong()).toInt())
        if (count == -1) throw IOException("The file ended early")
        channel.writeFully(block, 0, count)
        left -= count
    }
}
