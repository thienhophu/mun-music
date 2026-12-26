package com.munmusic.app.cast

import androidx.core.net.toUri
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.common.images.WebImage
import com.munmusic.app.library.Track
import com.google.android.gms.cast.MediaMetadata as CastMetadata

private const val PRELOAD_SECONDS = 15.0

/** Kiểu nội dung cho loa, theo đuôi file: loa không tự dò như ExoPlayer. */
internal fun speakerMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "mp3" -> "audio/mpeg"
    "m4a", "mp4" -> "audio/mp4"
    "aac" -> "audio/aac"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    "ogg", "oga", "opus" -> "audio/ogg"
    "webm" -> "audio/webm"
    else -> "application/octet-stream"
}

/**
 * Bài gửi cho loa: địa chỉ trên [SpeakerServer] và vài chữ để loa có màn hình hiện ra. Đường dẫn file và id thư viện nằm
 * lại trên điện thoại. [serial] là số riêng của lần gửi này, để nhận ra loa đang phát lần nào.
 */
@UnstableApi
internal fun Track.toSpeakerItem(base: String, serial: Long): MediaItem = MediaItem.Builder()
    .setMediaId(serial.toString())
    .setUri("$base/track/$id/$serial")
    .setMimeType(speakerMime(displayName))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri("$base/cover/$id".toUri())
            .setDurationMs(durationMs)
            .build(),
    )
    .build()

/** Bộ đổi mặc định của Media3 gửi cả [MediaItem] sang loa, gồm mọi thứ app để trong đó. Ở đây chỉ gửi phần loa cần. */
@UnstableApi
internal class SpeakerItemConverter : MediaItemConverter {
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val file = requireNotNull(mediaItem.localConfiguration)
        val from = mediaItem.mediaMetadata
        val metadata = CastMetadata(CastMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            from.title?.let { putString(CastMetadata.KEY_TITLE, it.toString()) }
            from.artist?.let { putString(CastMetadata.KEY_ARTIST, it.toString()) }
            from.artworkUri?.let { addImage(WebImage(it)) }
        }
        val info = MediaInfo.Builder(file.uri.toString())
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(requireNotNull(file.mimeType))
            .setMetadata(metadata)
            .apply { from.durationMs?.takeIf { it > 0 }?.let(::setStreamDuration) }
            .build()
        return MediaQueueItem.Builder(info).setPreloadTime(PRELOAD_SECONDS).build()
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val address = mediaQueueItem.media?.contentId.orEmpty()
        return MediaItem.Builder().setMediaId(address.substringAfterLast('/')).setUri(address).build()
    }
}
