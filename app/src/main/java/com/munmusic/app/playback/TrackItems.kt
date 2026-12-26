package com.munmusic.app.playback

import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.Track

private const val ALBUM_ID = "albumId"
private const val RELATIVE_PATH = "relativePath"
private const val DISPLAY_NAME = "displayName"

/** Item mang đủ thông tin của bài, để hàng chờ vẫn hiện đúng khi bài đã biến khỏi thư viện. */
@OptIn(UnstableApi::class)
internal fun Track.toMediaItem(): MediaItem {
    val mediaUri = Uri.parse(uri)
    return MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(mediaUri)
        // URI phát không đi qua MediaController, nên gửi kèm một bản ở đây.
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(mediaUri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setTrackNumber(trackNumber)
                .setDurationMs(durationMs)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(
                    Bundle().apply {
                        putLong(ALBUM_ID, albumId)
                        putString(RELATIVE_PATH, relativePath)
                        putString(DISPLAY_NAME, displayName)
                    },
                )
                .build(),
        )
        .build()
}

/** Ngược với [toMediaItem]; phần nào item không có thì để trống. */
@OptIn(UnstableApi::class)
internal fun MediaItem.toTrack(): Track {
    val extras = mediaMetadata.extras ?: Bundle.EMPTY
    return Track(
        id = mediaId.toLongOrNull() ?: -1,
        uri = (localConfiguration?.uri ?: requestMetadata.mediaUri)?.toString().orEmpty(),
        title = mediaMetadata.title?.toString().orEmpty(),
        artist = mediaMetadata.artist?.toString().orEmpty(),
        album = mediaMetadata.albumTitle?.toString().orEmpty(),
        albumId = extras.getLong(ALBUM_ID),
        trackNumber = mediaMetadata.trackNumber ?: 0,
        durationMs = mediaMetadata.durationMs ?: 0,
        relativePath = extras.getString(RELATIVE_PATH).orEmpty(),
        displayName = extras.getString(DISPLAY_NAME).orEmpty(),
    )
}

/**
 * Item phát được từ [item] do một controller gửi tới, hoặc null khi phải từ chối.
 * Chỉ nhận bài có trong thư viện hoặc URI nhạc của MediaStore, không bao giờ mở URI lạ.
 */
internal fun resolveItem(item: MediaItem, findTrack: (Long) -> Track?): MediaItem? {
    item.mediaId.toLongOrNull()?.let(findTrack)?.let { return it.toMediaItem() }
    val uri = item.requestMetadata.mediaUri?.takeIf(::isMediaStoreAudio) ?: return null
    return item.buildUpon().setUri(uri).build()
}

internal class ResolvedQueue(val items: List<MediaItem>, val startIndex: Int)

/** Bỏ các item bị từ chối mà vẫn bắt đầu ở đúng bài được chọn. */
internal fun resolveQueue(items: List<MediaItem>, startIndex: Int, findTrack: (Long) -> Track?): ResolvedQueue {
    var refusedBefore = 0
    val accepted = ArrayList<MediaItem>(items.size)
    items.forEachIndexed { i, item ->
        val resolved = resolveItem(item, findTrack)
        if (resolved != null) accepted += resolved else if (i < startIndex) refusedBefore++
    }
    val start = if (startIndex == C.INDEX_UNSET) {
        startIndex
    } else {
        (startIndex - refusedBefore).coerceIn(0, (accepted.size - 1).coerceAtLeast(0))
    }
    return ResolvedQueue(accepted, start)
}

/** Đúng dạng `content://media/<volume>/audio/media/<id>`, không thừa phần nào. */
private fun isMediaStoreAudio(uri: Uri): Boolean {
    val path = uri.pathSegments
    return uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
        uri.query == null && uri.fragment == null &&
        path.size == 4 && path[1] == "audio" && path[2] == "media" && path[3].toLongOrNull() != null
}
