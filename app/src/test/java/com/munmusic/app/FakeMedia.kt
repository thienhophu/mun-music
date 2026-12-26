package com.munmusic.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import org.robolectric.shadows.ShadowContentResolver
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger

/** MediaStore giả có các bài tên [titles], id từ 1. */
internal class FakeMedia(@Volatile var titles: List<String> = listOf("Song A")) : ContentProvider() {
    val coversAsked = AtomicInteger()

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
                    .add(Media.DISPLAY_NAME, "$title.mp3").add(Media.RELATIVE_PATH, "Music/")
            }
        }

    override fun openTypedAssetFile(uri: Uri, type: String, options: Bundle?): AssetFileDescriptor {
        coversAsked.incrementAndGet()
        throw FileNotFoundException("no cover")
    }

    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
}
