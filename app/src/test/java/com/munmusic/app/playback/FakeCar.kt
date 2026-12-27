package com.munmusic.app.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import org.robolectric.shadows.ShadowContentResolver

private const val AUTHORITY = "androidx.car.app.connection"

/** Phần của Android Auto cho biết điện thoại có đang nối với xe không. */
internal class FakeCar(private val app: Context) : ContentProvider() {
    @Volatile var connected = false
        set(value) {
            field = value
            app.sendBroadcast(Intent("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"))
        }

    init {
        attachInfo(app, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, this)
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = null
    override fun query(uri: Uri, columns: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
        MatrixCursor(arrayOf("CarConnectionState")).apply { addRow(arrayOf(if (connected) 2 else 0)) }

    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
}
