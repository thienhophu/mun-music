package com.munmusic.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.util.Locale

private val CODEC_NAMES = mapOf(
    "audio/mpeg" to "MP3",
    "audio/mp4a-latm" to "AAC",
    // Dữ liệu không nén, thường nằm trong file WAV.
    "audio/raw" to "PCM",
)

/**
 * Nhãn mô tả file nguồn, ví dụ "FLAC 24-bit/96 kHz"; không nói gì về tín hiệu ra loa.
 * Phần nào không biết (null hoặc không dương) thì bỏ, không biết gì thì trả null.
 */
fun qualityLabel(mime: String?, bits: Int?, sampleRate: Int?, bitrate: Int?): String? {
    val codec = mime?.let { CODEC_NAMES[it] ?: it.substringAfter('/').removePrefix("x-").uppercase(Locale.ROOT) }
    val depth = when {
        bits != null && bits > 0 -> "$bits-bit"
        bitrate != null && bitrate > 0 -> "${(bitrate + 500) / 1000} kbps"
        else -> null
    }
    val rate = sampleRate?.takeIf { it > 0 }
        ?.let { "${it.toBigDecimal().movePointLeft(3).stripTrailingZeros().toPlainString()} kHz" }
    val numbers = listOfNotNull(depth, rate).joinToString("/")
    return listOfNotNull(codec, numbers.ifEmpty { null }).joinToString(" ").ifEmpty { null }
}

/** Nhãn của track âm thanh đang được chọn phát. */
@OptIn(UnstableApi::class)
internal fun Tracks.qualityLabel(): String? {
    val format = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        .firstNotNullOfOrNull { group ->
            (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
        } ?: return null
    return qualityLabel(format.sampleMimeType, format.bitDepth(), format.sampleRate, format.averageBitrate)
}

@OptIn(UnstableApi::class)
private fun Format.bitDepth(): Int? =
    if (pcmEncoding == Format.NO_VALUE || pcmEncoding == C.ENCODING_INVALID) null else Util.getByteDepth(pcmEncoding) * 8
