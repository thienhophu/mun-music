package com.munmusic.app.transfer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import android.webkit.MimeTypeMap
import java.io.IOException
import java.io.OutputStream

/**
 * Lưu nhạc nhận được vào [folder] qua MediaStore. File đang nhận mang cờ `IS_PENDING`: app khác không thấy, và app bị
 * tắt đột ngột thì nó vẫn ẩn cho tới khi [removeLeftovers] dọn.
 *
 * Cả app chỉ tạo một đối tượng, vì nó biết file nào đang được nhận.
 */
class MediaStoreTrackSink(private val context: Context, private val folder: String = "Music/MunMusic/") : TrackSink {
    private val resolver: ContentResolver = context.contentResolver
    private val collection: Uri = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val receiving = mutableSetOf<Uri>()

    /** Hỏi thẳng hệ thống file, nên byte của các file đang nhận đã được trừ. */
    override fun freeBytes(): Long {
        val storage = context.getExternalFilesDir(null) ?: throw IOException("Shared storage is not available")
        return StatFs(storage.path).availableBytes
    }

    override fun create(path: UploadPath): PendingTrack {
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, path.fileName)
            put(Media.RELATIVE_PATH, folder + path.folders.joinToString("") { "$it/" })
            put(Media.MIME_TYPE, mimeTypeOf(path.extension))
            put(Media.IS_PENDING, 1)
        }
        // Khóa cả hai bước: removeLeftovers không được thấy file mới trước khi nó được đánh dấu đang nhận.
        val uri = synchronized(receiving) {
            val inserted = resolver.insert(collection, values) ?: throw IOException("MediaStore refused the file")
            inserted.also(receiving::add)
        }
        try {
            val output = resolver.openOutputStream(uri, "w") ?: throw IOException("MediaStore can't open the file")
            return Pending(uri, path.fileName, output)
        } catch (e: Exception) {
            runCatching { remove(uri) }
            throw e
        }
    }

    /**
     * Xóa các file dở còn sót khi app bị tắt đột ngột: chỉ file của chính app này, trong [folder], và không phải file
     * đang nhận.
     */
    fun removeLeftovers() {
        val leftovers = synchronized(receiving) { pendingFiles() - receiving }
        for (uri in leftovers) resolver.delete(uri, null, null)
    }

    private fun pendingFiles(): List<Uri> {
        val columns = arrayOf(Media._ID)
        val where = "${Media.IS_PENDING} = 1 AND ${Media.OWNER_PACKAGE_NAME} = ? AND ${Media.RELATIVE_PATH} LIKE ?"
        val values = arrayOf(context.packageName, "$folder%")
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            }
            resolver.query(collection, columns, query, null)
        } else {
            @Suppress("DEPRECATION")
            resolver.query(MediaStore.setIncludePending(collection), columns, where, values, null)
        }
        return cursor?.use {
            buildList { while (it.moveToNext()) add(ContentUris.withAppendedId(collection, it.getLong(0))) }
        }.orEmpty()
    }

    /** Xóa cả dòng trong danh mục lẫn file trên bộ nhớ. */
    private fun remove(uri: Uri) {
        try {
            resolver.delete(uri, null, null)
        } finally {
            synchronized(receiving) { receiving -= uri }
        }
    }

    private inner class Pending(private val uri: Uri, private val name: String, override val output: OutputStream) :
        PendingTrack {

        override fun commit(): String {
            val values = ContentValues().apply { put(Media.IS_PENDING, 0) }
            if (resolver.update(uri, values, null, null) != 1) throw IOException("The file is gone")
            synchronized(receiving) { receiving -= uri }
            // File đã lưu xong. Không hỏi được tên thật thì trả tên đã gửi, không được báo hỏng.
            return runCatching { savedName() }.getOrNull() ?: name
        }

        override fun abort() = remove(uri)

        override fun isStillSaved(): Boolean {
            val cursor = resolver.query(uri, arrayOf(Media._ID), null, null, null) ?: return true
            return cursor.use { it.count > 0 }
        }

        private fun savedName(): String? = resolver.query(uri, arrayOf(Media.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }
}

/** Kiểu file để MediaStore nhận vào danh mục nhạc. Máy cũ không biết vài đuôi, hoặc xếp chúng ngoài nhóm nhạc. */
internal fun mimeTypeOf(extension: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.takeIf { it.startsWith("audio/") }
        ?: when (extension) {
            "opus" -> "audio/ogg"
            else -> "audio/$extension"
        }
