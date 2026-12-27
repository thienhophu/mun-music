package com.munmusic.app.lyrics

import com.munmusic.app.library.UNKNOWN_ARTIST
import com.munmusic.app.playback.track
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.request.userAgent
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class LrcLibTest {
    private val song = track(1, "Mưa & nắng").copy(artist = "Đen Vâu", durationMs = 200_400)

    private fun result(duration: Any, synced: String?) =
        """{"id":1,"trackName":"x","duration":$duration,"plainLyrics":"x","syncedLyrics":${synced?.let { "\"$it\"" }}}"""

    private fun <T> withServer(answer: suspend (ApplicationCall) -> Unit, block: suspend (LrcLib) -> T): T = runBlocking {
        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") { routing { get("{path...}") { answer(call) } } }
        server.start()
        try {
            block(LrcLib("http://127.0.0.1:${server.engine.resolvedConnectors().first().port}"))
        } finally {
            server.stop(0, 0)
        }
    }

    @Test fun onlyTheTitleAndArtistAreSent() {
        val asked = mutableListOf<Any?>()
        val found = withServer({ call ->
            asked += call.request.path()
            asked += call.request.queryParameters.entries().associate { it.key to it.value.single() }
            asked += call.request.userAgent()
            call.respondText("[${result(200, "[00:01.00]Trời mưa")}]")
        }) { it.find(song) }
        assertEquals("[00:01.00]Trời mưa", found)
        assertEquals(
            listOf("/api/search", mapOf("track_name" to "Mưa & nắng", "artist_name" to "Đen Vâu"), "Android music player"), asked,
        )
    }

    @Test fun aSongWithoutAnArtistIsNotAskedFor() {
        assertNull(withServer({ throw AssertionError("asked") }) { it.find(song.copy(artist = UNKNOWN_ARTIST)) })
    }

    @Test fun aRefusalIsNotAnAnswer() {
        val server = { call: suspend (LrcLib) -> String? ->
            withServer({ it.respondText("busy", status = HttpStatusCode.ServiceUnavailable) }, call)
        }
        assertThrows(IOException::class.java) { server { it.find(song) } }
        assertThrows(IOException::class.java) { pickLyrics("<html>", 1) }
    }

    @Test fun theRecordingOfTheSameLengthIsChosen() {
        val far = result(260, "[00:01.00]Bản dài")
        val near = result(199, "[00:01.00]Gần")
        val nearest = result(200.5, "[00:01.00]Đúng")
        val plain = result(200.4, null)
        assertEquals("[00:01.00]Đúng", pickLyrics("[$far,$plain,$near,$nearest]", 200_400))
        assertNull(pickLyrics("[$far,$plain]", 200_400))
        assertNull(pickLyrics("[]", 200_400))
    }
}
