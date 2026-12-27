package com.munmusic.app.library

import android.content.ContentResolver
import android.content.ContentUris
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

internal const val UNKNOWN_ARTIST = "Unknown artist"
private const val UNKNOWN_ALBUM = "Unknown album"

private val PROJECTION = arrayOf(
    Media._ID, Media.TITLE, Media.ARTIST, Media.ALBUM, Media.ALBUM_ID,
    Media.TRACK, Media.DURATION, Media.RELATIVE_PATH, Media.DISPLAY_NAME,
    Media.DATE_MODIFIED, Media.SIZE,
)

/** Nhạc Android đánh dấu là nhạc, cộng mọi file app đã nhận qua WiFi. */
private const val SELECTION = "${Media.IS_MUSIC} != 0 OR ${Media.RELATIVE_PATH} LIKE 'Music/MunMusic/%'"

class MediaStoreScanner(private val resolver: ContentResolver) {
    private val collection: Uri = Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Phát một tín hiệu mỗi khi danh mục nhạc của máy thay đổi. */
    val changes: Flow<Unit> = callbackFlow {
        // Handler null: Android báo ngay trên luồng của nó, không đụng luồng giao diện.
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(collection, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    /** Đọc cả thư viện. Chưa có quyền thì Android chỉ trả về file do chính app tạo. */
    fun scan(): List<Track> {
        val cursor = checkNotNull(resolver.query(collection, PROJECTION, SELECTION, null, null)) {
            "MediaStore did not answer"
        }
        return cursor.use(::readTracks)
    }
}

fun readTracks(cursor: Cursor): List<Track> {
    val id = cursor.getColumnIndexOrThrow(Media._ID)
    val title = cursor.getColumnIndexOrThrow(Media.TITLE)
    val artist = cursor.getColumnIndexOrThrow(Media.ARTIST)
    val album = cursor.getColumnIndexOrThrow(Media.ALBUM)
    val albumId = cursor.getColumnIndexOrThrow(Media.ALBUM_ID)
    val trackNumber = cursor.getColumnIndexOrThrow(Media.TRACK)
    val duration = cursor.getColumnIndexOrThrow(Media.DURATION)
    val relativePath = cursor.getColumnIndexOrThrow(Media.RELATIVE_PATH)
    val displayName = cursor.getColumnIndexOrThrow(Media.DISPLAY_NAME)
    val modified = cursor.getColumnIndexOrThrow(Media.DATE_MODIFIED)
    val size = cursor.getColumnIndexOrThrow(Media.SIZE)

    return buildList(cursor.count) {
        while (cursor.moveToNext()) {
            val fileName = cursor.getString(displayName).orEmpty()
            add(
                Track(
                    id = cursor.getLong(id),
                    uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, cursor.getLong(id)).toString(),
                    title = cleanTag(cursor.getString(title), fileName.substringBeforeLast('.')),
                    artist = cleanTag(cursor.getString(artist), UNKNOWN_ARTIST),
                    album = cleanTag(cursor.getString(album), UNKNOWN_ALBUM),
                    albumId = cursor.getLong(albumId),
                    trackNumber = cursor.getInt(trackNumber),
                    durationMs = cursor.getLong(duration),
                    relativePath = cursor.getString(relativePath).orEmpty(),
                    displayName = fileName,
                    fileVersion = "${cursor.getLong(modified)}-${cursor.getLong(size)}",
                ),
            )
        }
    }
}
