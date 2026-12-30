package com.munmusic.app.loudness

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** Giải mã bằng bộ giải mã thật của máy. File thử nằm trong bộ nhớ đệm của app, không vào thư viện nhạc. */
@RunWith(AndroidJUnit4::class)
class LoudnessOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule val folder = TemporaryFolder(context.cacheDir)

    private fun measure(file: File, isCancelled: () -> Boolean = { false }) =
        measureLoudness(context, Uri.fromFile(file), isCancelled)

    /** Tiếng sin 1 kHz, hai kênh, dài 10 giây, ở mức [dbfs]. */
    private fun wav(dbfs: Double): File {
        val rate = 44_100
        val frames = rate * 10
        val bytes = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(frames * 4)
        repeat(frames) {
            val sample = (32_767 * 10.0.pow(dbfs / 20) * sin(2 * PI * 1000 * it / rate)).toInt().toShort()
            bytes.putShort(sample).putShort(sample)
        }
        return folder.newFile().apply { writeBytes(bytes.array()) }
    }

    @Test fun aToneReadsItsLevel() {
        assertEquals(-23f, measure(wav(-23.0)), 0.1f)
        assertEquals(-10f, measure(wav(-10.0)), 0.1f)
    }

    @Test fun itStopsWhenTold() {
        assertThrows(CancellationException::class.java) { measure(wav(-23.0)) { true } }
    }

    @Test fun aBrokenFileIsAnError() {
        val file = folder.newFile().apply { writeText("not music") }
        assertThrows(Exception::class.java) { measure(file) }
    }
}
