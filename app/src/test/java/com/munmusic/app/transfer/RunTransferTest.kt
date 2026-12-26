package com.munmusic.app.transfer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.net.Socket
import java.net.URI
import java.security.SecureRandom

/** Một lần bật, từ lúc chọn địa chỉ tới lúc mất mạng. Server thật, chỉ mạng là giả. */
class RunTransferTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val wifi = "wlan0" to "127.0.0.1"
    private val networks = MutableStateFlow(listOf(wifi))
    private val sink = object : TrackSink {
        override fun freeBytes() = 0L
        override fun create(path: UploadPath) = throw IOException()
    }

    private fun server() = TransferServer(sink, PinAuth({ 0 }, SecureRandom()), ByteArray(0)) {}

    private fun answers(url: String) = runCatching { URI(url).let { Socket(it.host, it.port).close() } }.isSuccess

    @Test fun withoutWifiNothingIsStarted() = runBlocking {
        networks.value = listOf("rmnet0" to "10.0.0.1")
        val end = runTransfer(networks, { fail("must not start"); server() }) { }
        assertEquals(TransferEnd.NoNetwork, end)
    }

    @Test fun losingTheAddressStopsTheServer() = runBlocking {
        val url = CompletableDeferred<String>()
        val end = async(Dispatchers.Default) { runTransfer(networks, { server() }, url::complete) }
        assertTrue(url.await().startsWith("http://127.0.0.1:"))
        assertTrue(answers(url.await()))

        // Có thêm mạng khác mà địa chỉ đang dùng vẫn còn thì chạy tiếp.
        networks.value = listOf("wlan1" to "192.168.1.9", wifi)
        Thread.sleep(100)
        assertTrue(end.isActive && answers(url.await()))

        networks.value = listOf("wlan0" to "192.168.1.77")
        assertEquals(TransferEnd.NetworkLost, end.await())
        assertFalse(answers(url.await()))
    }

    @Test fun cancellingStopsTheServerBeforeItReturns() = runBlocking {
        val url = CompletableDeferred<String>()
        val job = async(Dispatchers.Default) { runTransfer(networks, { server() }, url::complete) }
        assertTrue(answers(url.await()))
        job.cancelAndJoin()
        assertFalse(answers(url.await()))
    }

    @Test fun anAddressThatIsNotOursIsAReadableError() = runBlocking {
        networks.value = listOf("wlan0" to "192.0.2.1")
        try {
            runTransfer(networks, { server() }) { fail("must not run") }
            fail("must throw")
        } catch (e: IOException) {
            assertEquals("The phone doesn't have the address 192.0.2.1 right now. Check the WiFi.", e.message)
        }
    }
}
