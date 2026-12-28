package com.munmusic.app.playback

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.Track

private const val ALBUM_ID = "albumId"
private const val RELATIVE_PATH = "relativePath"
private const val DISPLAY_NAME = "displayName"
private const val FILE_VERSION = "fileVersion"

/** Item mang đủ thông tin của bài, để hàng chờ vẫn hiện đúng khi bài đã biến khỏi thư viện. */
@OptIn(UnstableApi::class)
internal fun Track.toMediaItem(): MediaItem {
    val mediaUri = uri.toUri()
    return MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(mediaUri)
        // URI phát không đi qua MediaController, nên gửi kèm một bản để giao diện đọc lại.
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
                .setArtworkUri(artUri(this))
                .setExtras(
                    Bundle().apply {
                        putLong(ALBUM_ID, albumId)
                        putString(RELATIVE_PATH, relativePath)
                        putString(DISPLAY_NAME, displayName)
                        putString(FILE_VERSION, fileVersion)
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
        fileVersion = extras.getString(FILE_VERSION).orEmpty(),
    )
}

/**
 * Item phát được từ [item] do một controller gửi tới, hoặc null khi phải từ chối. Chỉ dùng id để tìm bài trong thư
 * viện: tên, ảnh bìa và mọi URI controller gửi kèm đều bị bỏ.
 */
internal fun resolveItem(item: MediaItem, findTrack: (Long) -> Track?): MediaItem? =
    trackIdOf(item.mediaId)?.let(findTrack)?.toMediaItem()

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
