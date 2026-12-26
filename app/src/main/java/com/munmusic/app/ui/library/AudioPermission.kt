package com.munmusic.app.ui.library

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

private val AUDIO_PERMISSION =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

/** Quyền đọc nhạc lúc này; [request] mở lại hộp xin quyền hoặc trang Cài đặt của app. */
class AudioAccess(val granted: Boolean, val request: () -> Unit)

/**
 * Tự xin quyền khi vào app lần đầu. [onGranted] chạy khi quyền vừa được bật,
 * kể cả khi người dùng bật trong Cài đặt rồi quay lại.
 */
@Composable
fun rememberAudioAccess(onGranted: () -> Unit): AudioAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val currentOnGranted by rememberUpdatedState(onGranted)

    // Lưu qua lần xoay máy: quyền được bật trong lúc activity dựng lại vẫn phải báo onGranted.
    var granted by rememberSaveable { mutableStateOf(context.canReadAudio()) }
    var asked by rememberSaveable { mutableStateOf(false) }

    fun update() {
        val now = context.canReadAudio()
        if (now && !granted) currentOnGranted()
        granted = now
    }

    // Android chỉ trả true sau khi người dùng đã từ chối một lần và vẫn còn được hỏi lại.
    fun deniedOnce() = activity?.shouldShowRequestPermissionRationale(AUDIO_PERMISSION) == true

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { update() }
    fun ask() {
        asked = true
        launcher.launch(AUDIO_PERMISSION)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { update() }
    LaunchedEffect(Unit) {
        if (!context.canReadAudio() && !asked && !deniedOnce()) ask()
    }

    return AudioAccess(granted) {
        // Đã hỏi mà không còn được hỏi lại thì hộp xin quyền sẽ không hiện nữa, chỉ còn Cài đặt.
        if (deniedOnce() || !asked) ask() else context.openAppSettings()
    }
}

private fun Context.canReadAudio() =
    checkSelfPermission(AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppSettings() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
