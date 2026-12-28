package com.munmusic.app

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/** MediaStore giả có các bài tên [titles], id từ 1. */
internal class FakeMedia(@Volatile var titles: List<String> = listOf("Song A")) : ContentProvider() {
    val coversAsked = AtomicInteger()

    /** File nhạc của mọi bài; null thì bài nào cũng không mở được. */
    var sound: File? = null

    /** Id của các bài hỏng dù có [sound]. */
    var broken = emptySet<Long>()

    /** Độ dài mà MediaStore báo cho mọi bài; null thì không rõ. */
    var durationMs: Long? = null

    /** Ca sĩ của mọi bài; null thì file không có thẻ đó. */
    var artist: String? = null

    fun install(context: Context) = apply {
        attachInfo(context, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, this)
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = null
    override fun query(uri: Uri, columns: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
        MatrixCursor(columns).apply {
            titles.forEachIndexed { i, title ->
                newRow().add(Media._ID, i + 1).add(Media.TITLE, title)
                    .add(Media.DISPLAY_NAME, "$title.mp3").add(Media.RELATIVE_PATH, "Music/").add(Media.DURATION, durationMs).add(Media.ARTIST, artist)
            }
        }

    override fun openTypedAssetFile(uri: Uri, type: String, options: Bundle?): AssetFileDescriptor {
        sound?.takeIf { !type.startsWith("image/") && ContentUris.parseId(uri) !in broken }?.let {
            return AssetFileDescriptor(ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY), 0, it.length())
        }
        coversAsked.incrementAndGet()
        throw FileNotFoundException("no cover")
    }

    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
}

/** File WAV im lặng, dài ba phút. */
internal fun silentWav(): File = File.createTempFile("silence", ".wav").apply {
    deleteOnExit()
    val rate = 8_000
    val bytes = rate * 180
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(rate).putInt(rate).putShort(1).putShort(8)
        .put("data".toByteArray()).putInt(bytes)
    RandomAccessFile(this, "rw").use {
        it.setLength(44L + bytes)
        it.write(header.array())
    }
}
