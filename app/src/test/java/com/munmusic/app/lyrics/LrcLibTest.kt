package com.munmusic.app.lyrics

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Hỏi một server thật trên máy này; không bao giờ gọi lrclib.net. */
@RunWith(RobolectricTestRunner::class)
class LrcLibTest {
    @Volatile private var answer = "[]"
    @Volatile private var status = 200
    @Volatile private var path = ""
    @Volatile private var parameters = emptyMap<String, String>()
    @Volatile private var agent: String? = null

    private val server = embeddedServer(CIO, port = 0, host = "127.0.0.1", watchPaths = emptyList()) {
        routing {
            get("{...}") {
                path = call.request.path()
                parameters = call.request.queryParameters.entries().associate { it.key to it.value.single() }
                agent = call.request.headers["User-Agent"]
                call.respondText(answer, ContentType.Application.Json, HttpStatusCode.fromValue(status))
            }
        }
    }.start()
    private val lib = LrcLib("http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().single().port }}")

    @After fun stop() = server.stop(0, 0)

    private fun record(duration: Double, lrc: String?, instrumental: Boolean = false) = JSONObject()
        .put("duration", duration).put("instrumental", instrumental).put("syncedLyrics", lrc ?: JSONObject.NULL).toString()

    private fun find() = lib.find("T", "A", 180_000)

    @Test fun sendsOnlyTheTitleAndArtist() {
        lib.find("Lạc trôi", "Sơn Tùng & bạn", 180_000)
        assertEquals("/api/search", path)
        assertEquals(mapOf("track_name" to "Lạc trôi", "artist_name" to "Sơn Tùng & bạn"), parameters)
        assertEquals("MunMusic", agent)
    }

    @Test fun picksTheClosestLengthWithSyncedLines() {
        answer = listOf(
            record(183.0, "[00:01]xa"), record(181.0, "[00:01]gần"), record(180.0, null), record(180.0, "no times"),
            record(180.0, "[00:01]nhạc", instrumental = true), "{}", "null",
        ).toString()
        assertEquals("[00:01]gần", find())
    }

    @Test fun aRemixOfAnotherLengthIsNotUsed() {
        answer = listOf(record(184.0, "[00:01]remix")).toString()
        assertNull(find())
    }

    @Test fun nothingFoundIsNotAnError() = assertNull(find())

    @Test fun aBadAnswerIsAnIOException() {
        for (bad in listOf("<html>", "{}", "", "[" + " ".repeat(2_100_000) + "]")) {
            answer = bad
            assertThrows(bad.take(9), IOException::class.java) { find() }
        }
        answer = "[]"
        for (code in listOf(404, 429, 500)) {
            status = code
            assertThrows("$code", IOException::class.java) { find() }
        }
    }

    @Test fun noServerIsAnIOException() {
        server.stop(0, 0)
        assertThrows(IOException::class.java) { find() }
    }
}
