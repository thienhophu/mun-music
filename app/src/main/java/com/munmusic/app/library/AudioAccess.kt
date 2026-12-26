package com.munmusic.app.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal val AUDIO_PERMISSION =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

internal fun Context.canReadAudio() =
    checkSelfPermission(AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED
