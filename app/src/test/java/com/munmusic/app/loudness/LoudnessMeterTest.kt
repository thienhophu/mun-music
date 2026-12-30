package com.munmusic.app.loudness

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import android.media.AudioFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class LoudnessMeterTest {
    /** Các đoạn sin 1 kHz, mỗi đoạn là (dBFS, giây), giống nhau ở mọi kênh. */
    private fun tone(vararg parts: Pair<Double, Double>, rate: Int = 48_000, channels: Int = 2): Float {
        val meter = LoudnessMeter(rate, channels)
        for ((level, seconds) in parts) {
            val peak = 10.0.pow(level / 20)
            meter.add(FloatArray((rate * seconds).toInt() * channels) { (peak * sin(2 * PI * 1000 * (it / channels) / rate)).toFloat() })
        }
        return meter.loudness()
    }

    // Tín hiệu mẫu 1 tới 5 của EBU Tech 3341, sai số cho phép 0,1.

    @Test fun aSteadyToneReadsItsLevel() {
        assertEquals(-23f, tone(-23.0 to 20.0), 0.1f)
        assertEquals(-33f, tone(-33.0 to 20.0), 0.1f)
    }

    @Test fun quietPartsAreLeftOut() {
        assertEquals(-23f, tone(-36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0), 0.1f)
        assertEquals(-23f, tone(-72.0 to 10.0, -36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0, -72.0 to 10.0), 0.1f)
        assertEquals(-23f, tone(-26.0 to 20.0, -20.0 to 20.1, -26.0 to 20.0), 0.1f)
    }

    @Test fun theSampleRateDoesNotMatter() {
        for (rate in listOf(22_050, 44_100, 96_000)) assertEquals("$rate", -23f, tone(-23.0 to 5.0, rate = rate), 0.1f)
    }

    @Test fun oneChannelCountsAsTwo() = assertEquals(-23f, tone(-23.0 to 5.0, channels = 1), 0.1f)

    @Test fun silenceAndVeryShortSoundsHaveNoLoudness() {
        assertEquals(Float.NEGATIVE_INFINITY, LoudnessMeter(44_100, 2).loudness())
        assertEquals(Float.NEGATIVE_INFINITY, tone(-90.0 to 5.0))
        assertEquals(Float.NEGATIVE_INFINITY, tone(-23.0 to 0.3))
    }

    @Test fun theSizeOfThePiecesDoesNotMatter() {
        val random = Random(1)
        val sound = FloatArray(200_000) { random.nextFloat() - 0.5f }
        val whole = LoudnessMeter(44_100, 2).apply { add(sound) }.loudness()
        val pieces = LoudnessMeter(44_100, 2)
        sound.toList().chunked(333).forEach { pieces.add(it.toFloatArray()) }
        assertEquals(whole, pieces.loudness(), 0f)
    }

    @Test fun everySampleFormatReadsTheSame() {
        fun read(encoding: Int, size: Int, fill: ByteBuffer.() -> Unit): FloatArray {
            // Dữ liệu thật thường không bắt đầu ở đầu buffer.
            val buffer = ByteBuffer.allocate(size + 4).order(ByteOrder.nativeOrder()).apply { position(4); fill(); flip(); position(4) }
            val out = FloatArray(size)
            return out.copyOf(readSamples(buffer, encoding, out))
        }
        val expected = floatArrayOf(0.5f, -1f)
        assertArrayEquals(expected, read(AudioFormat.ENCODING_PCM_16BIT, 4) { putShort(16384).putShort(-32768) }, 0f)
        assertArrayEquals(expected, read(AudioFormat.ENCODING_PCM_FLOAT, 8) { putFloat(0.5f).putFloat(-1f) }, 0f)
        assertArrayEquals(expected, read(AudioFormat.ENCODING_PCM_8BIT, 2) { put(192.toByte()).put(0) }, 0f)
        assertArrayEquals(expected, read(AudioFormat.ENCODING_PCM_24BIT_PACKED, 6) { put(byteArrayOf(0, 0, 0x40, 0, 0, -128)) }, 0f)
        assertArrayEquals(expected, read(AudioFormat.ENCODING_PCM_32BIT, 8) { putInt(1 shl 30).putInt(Int.MIN_VALUE) }, 0f)
        assertArrayEquals(floatArrayOf(0f), read(AudioFormat.ENCODING_PCM_FLOAT, 4) { putFloat(Float.NaN) }, 0f)
        assertThrows(IOException::class.java) { read(AudioFormat.ENCODING_AC3, 2) {} }
    }
}
