package com.munmusic.app.loudness

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/** Đoạn yên lặng hơn mức này không được tính, để khoảng lặng đầu và cuối bài không kéo kết quả xuống. */
private const val SILENCE_LUFS = -70.0

/** Đoạn nhỏ hơn trung bình chừng này cũng bỏ: tai nhớ phần to của bài, không nhớ phần dạo đầu. */
private const val QUIET_PART_LU = 10.0

/** Mỗi khối dài 400 ms, khối sau bắt đầu sau khối trước 100 ms. */
private const val STEPS_PER_BLOCK = 4

/**
 * Đo độ to của cả bài theo tai người nghe, chuẩn ITU-R BS.1770-4 (LUFS). Đưa mẫu vào bằng [add] rồi đọc [loudness].
 *
 * Khác chuẩn một chỗ: bài một kênh được tính như hai kênh giống nhau, vì điện thoại phát nó ra cả hai tai.
 */
internal class LoudnessMeter(sampleRate: Int, private val channels: Int) {
    init {
        require(sampleRate > 0 && channels > 0) { "$sampleRate Hz, $channels channels" }
    }

    private val filters = Array(channels) { listOf(highShelf(sampleRate), highPass(sampleRate)) }
    private val stepFrames = (sampleRate / 10).coerceAtLeast(1)
    private var frames = 0
    private var channel = 0
    private var sum = 0.0

    /** Năng lượng của từng bước 100 ms. */
    private var steps = DoubleArray(4096)
    private var stepCount = 0

    /** [samples] xen kẽ các kênh, trong khoảng -1 tới 1. Một khung có thể bị cắt giữa hai lần gọi. */
    fun add(samples: FloatArray, count: Int = samples.size) {
        for (i in 0 until count) {
            var x = samples[i].toDouble()
            for (filter in filters[channel]) x = filter.next(x)
            sum += x * x
            if (++channel < channels) continue
            channel = 0
            if (++frames == stepFrames) endStep()
        }
    }

    private fun endStep() {
        if (stepCount == steps.size) steps = steps.copyOf(stepCount * 2)
        steps[stepCount++] = sum / stepFrames * if (channels == 1) 2 else 1
        frames = 0
        sum = 0.0
    }

    /** Âm vô cực khi bài im lặng hoặc ngắn hơn một khối. */
    fun loudness(): Float {
        val blocks = (0..stepCount - STEPS_PER_BLOCK).map { start ->
            (start until start + STEPS_PER_BLOCK).sumOf { steps[it] } / STEPS_PER_BLOCK
        }
        val audible = blocks.filter { lufs(it) > SILENCE_LUFS }
        if (audible.isEmpty()) return Float.NEGATIVE_INFINITY
        val floor = lufs(audible.average()) - QUIET_PART_LU
        return lufs(audible.filter { lufs(it) > floor }.average()).toFloat()
    }

    private fun lufs(energy: Double) = -0.691 + 10 * log10(energy)
}

private class Biquad(
    private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun next(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

// Chuẩn chỉ cho hệ số ở 48 kHz. Các số dưới đây là bộ lọc gốc của nó, tính lại được cho mọi tần số lấy mẫu.

/** Đầu người làm tiếng cao nghe to hơn. */
private fun highShelf(sampleRate: Int): Biquad {
    val k = tan(PI * 1681.974450955533 / sampleRate)
    val q = 0.7071752369554196
    val high = 10.0.pow(3.999843853973347 / 20)
    val band = high.pow(0.4996667741545416)
    val a0 = 1 + k / q + k * k
    return Biquad(
        (high + band * k / q + k * k) / a0, 2 * (k * k - high) / a0, (high - band * k / q + k * k) / a0,
        2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0,
    )
}

/** Tai gần như không nghe được tiếng rất trầm. */
private fun highPass(sampleRate: Int): Biquad {
    val k = tan(PI * 38.13547087602444 / sampleRate)
    val q = 0.5003270373238773
    val a0 = 1 + k / q + k * k
    return Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
}
