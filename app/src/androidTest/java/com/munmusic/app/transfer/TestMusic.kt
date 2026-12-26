package com.munmusic.app.transfer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import java.io.File

/**
 * Thư mục riêng của test trong bộ nhớ thật. Mọi truy vấn và mọi lần xóa chỉ nằm trong thư mục này, nên không chạm tới
 * nhạc của người dùng. Test chỉ chạy trên máy từ Android 11.
 */
class TestMusic : ExternalResource() {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val resolver: ContentResolver = context.contentResolver
    val sink = newSink()

    /** Một đối tượng khác không biết file của [sink] đang được nhận, như khi app vừa khởi động lại. */
    fun newSink() = MediaStoreTrackSink(context, FOLDER)

    data class Row(val uri: Uri, val name: String, val folder: String, val pending: Boolean, val file: File)

    /** Truy vấn thường, như một app nghe nhạc khác thấy. */
    fun visible(): List<Row> = rows(null)

    fun everything(): List<Row> = rows(MediaStore.MATCH_INCLUDE)

    private fun rows(matchPending: Int?): List<Row> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Media.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$FOLDER%"))
            matchPending?.let { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, it) }
        }
        val columns = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.RELATIVE_PATH, Media.IS_PENDING, Media.DATA)
        val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return resolver.query(collection, columns, query, null)!!.use {
            buildList {
                while (it.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, it.getLong(0))
                    add(Row(uri, it.getString(1), it.getString(2), it.getInt(3) == 1, File(it.getString(4))))
                }
            }
        }
    }

    fun save(path: String, bytes: ByteArray, sink: TrackSink = this.sink): PendingTrack =
        write(path, bytes, sink).also { it.commit() }

    fun write(path: String, bytes: ByteArray, sink: TrackSink = this.sink): PendingTrack =
        sink.create(parseUploadPath(path)!!).also { track -> track.output.use { it.write(bytes) } }

    fun bytes(row: Row): ByteArray = resolver.openInputStream(row.uri)!!.use { it.readBytes() }

    override fun before() = clear()

    override fun after() = clear()

    private fun clear() {
        everything().forEach { resolver.delete(it.uri, null, null) }
        assertEquals("test files left on the phone", emptyList<Row>(), everything())
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStorageDirectory(), FOLDER)
        // delete() chỉ xóa được thư mục rỗng.
        folder.walkBottomUp().filter { it.isDirectory }.forEach { it.delete() }
        assertEquals("test folder left on the phone", false, folder.exists())
    }

    companion object {
        const val FOLDER = "Music/MunMusic/zz-mun-instrumented-test/"
    }
}
