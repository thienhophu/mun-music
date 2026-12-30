package com.munmusic.app.loudness

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException

private const val WAIT_US = 10_000L

/** Bộ giải mã không nhận và không trả gì lâu hơn mức này thì bỏ bài đó, để không giữ các bài sau. */
private const val STUCK_MS = 10_000L

/**
 * Giải mã cả file ở [uri] và đo độ to, xem [LoudnessMeter.loudness]. Chạy tới khi xong trên luồng gọi nó, hoặc ném
 * [CancellationException] khi [isCancelled]. Ném lỗi khác khi file không đọc được.
 */
internal fun measureLoudness(context: Context, uri: Uri, isCancelled: () -> Boolean): Float {
    val thread = Process.myTid()
    val priority = Process.getThreadPriority(thread)
    // Nhường CPU cho nhạc đang phát và giao diện.
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val index = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("No audio in the file")
        extractor.selectTrack(index)
        val format = extractor.getTrackFormat(index)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            return decode(extractor, codec, isCancelled)
        } finally {
            codec.release()
        }
    } finally {
        extractor.release()
        Process.setThreadPriority(priority)
    }
}

private fun decode(extractor: MediaExtractor, codec: MediaCodec, isCancelled: () -> Boolean): Float {
    val info = MediaCodec.BufferInfo()
    var meter: LoudnessMeter? = null
    var shape: Triple<Int, Int, Int>? = null
    var samples = FloatArray(0)
    var allSent = false
    var movedAt = SystemClock.elapsedRealtime()
    while (true) {
        if (isCancelled()) throw CancellationException("Stopped measuring")
        var moved = false
        if (!allSent) {
            val slot = codec.dequeueInputBuffer(0)
            if (slot >= 0) {
                val size = extractor.readSampleData(codec.getInputBuffer(slot)!!, 0)
                allSent = size < 0
                if (allSent) {
                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } else {
                    codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
                moved = true
            }
        }
        // Còn dữ liệu để đưa vào thì không chờ đầu ra.
        val slot = codec.dequeueOutputBuffer(info, if (moved) 0 else WAIT_US)
        if (slot >= 0) {
            if (info.size > 0) {
                // Định dạng thật chỉ biết khi đã giải mã: file HE-AAC khai một nửa tần số lấy mẫu.
                val out = codec.getOutputFormat(slot)
                val now = Triple(
                    out.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    out.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    out.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
                )
                if (now != shape) {
                    shape = now
                    meter = LoudnessMeter(now.first, now.second)
                }
                val buffer = codec.getOutputBuffer(slot)!!
                buffer.position(info.offset).limit(info.offset + info.size)
                if (samples.size < info.size) samples = FloatArray(info.size)
                meter!!.add(samples, readSamples(buffer, now.third, samples))
            }
            codec.releaseOutputBuffer(slot, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                return meter?.loudness() ?: throw IOException("The file has no sound data")
            }
            moved = true
        }
        val time = SystemClock.elapsedRealtime()
        if (moved) movedAt = time else if (time - movedAt > STUCK_MS) throw IOException("The decoder is stuck")
    }
}

/** Đổi phần còn lại của [buffer] thành mẫu từ -1 tới 1 trong [out], trả về số mẫu. */
internal fun readSamples(buffer: ByteBuffer, encoding: Int, out: FloatArray): Int {
    val data = buffer.slice().order(ByteOrder.nativeOrder())
    fun fill(bytes: Int, next: () -> Float): Int {
        val count = data.remaining() / bytes
        for (i in 0 until count) out[i] = next()
        return count
    }
    return when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> fill(2) { data.short / 32_768f }
        // Bộ giải mã có thể trả NaN khi file hỏng; một mẫu như vậy làm hỏng cả phép đo.
        AudioFormat.ENCODING_PCM_FLOAT -> fill(4) { data.float.takeIf(Float::isFinite) ?: 0f }
        AudioFormat.ENCODING_PCM_8BIT -> fill(1) { ((data.get().toInt() and 0xFF) - 128) / 128f }
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> fill(3) {
            val low = data.get().toInt() and 0xFF
            val middle = data.get().toInt() and 0xFF
            (data.get().toInt() shl 16 or (middle shl 8) or low) / 8_388_608f
        }
        AudioFormat.ENCODING_PCM_32BIT -> fill(4) { data.int / 2_147_483_648f }
        else -> throw IOException("Unknown sample format $encoding")
    }
}
