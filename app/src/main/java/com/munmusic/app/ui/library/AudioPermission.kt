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
import androidx.compose.runtime.saveable.listSaver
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

internal enum class AccessAction { AskPermission, OpenSettings }

/**
 * Các quyết định về quyền đọc nhạc, tách khỏi Android để test được.
 *
 * `canAskAgain` là shouldShowRequestPermissionRationale: chỉ true sau khi người dùng
 * đã từ chối một lần và vẫn còn được hỏi lại.
 */
internal class AudioAccessState(granted: Boolean, asked: Boolean = false) {
    var granted by mutableStateOf(granted)
        private set

    /** Đã mở hộp xin quyền trong phiên này. */
    var asked = asked
        private set

    /** Ghi nhận quyền lúc này; [onGranted] chỉ chạy khi quyền chuyển từ tắt sang bật. */
    fun update(now: Boolean, onGranted: () -> Unit) {
        val newGrant = now && !granted
        granted = now
        if (newGrant) onGranted()
    }

    fun markAsked() {
        asked = true
    }

    /** Tự hỏi khi vào app, trừ khi đã hỏi hoặc người dùng đã từ chối. */
    fun shouldAskOnEntry(canAskAgain: Boolean): Boolean =
        !granted && !asked && !canAskAgain

    /** Đã hỏi mà không còn được hỏi lại thì hộp xin quyền không hiện nữa, chỉ còn Cài đặt. */
    fun buttonAction(canAskAgain: Boolean): AccessAction =
        if (canAskAgain || !asked) AccessAction.AskPermission else AccessAction.OpenSettings

    companion object {
        /** Giữ qua lần xoay máy: quyền được bật trong lúc activity dựng lại vẫn phải báo onGranted. */
        val Saver = listSaver<AudioAccessState, Boolean>(
            save = { listOf(it.granted, it.asked) },
            restore = { AudioAccessState(granted = it[0], asked = it[1]) },
        )
    }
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

    val state = rememberSaveable(saver = AudioAccessState.Saver) { AudioAccessState(context.canReadAudio()) }

    fun update() = state.update(context.canReadAudio()) { currentOnGranted() }
    fun canAskAgain() = activity?.shouldShowRequestPermissionRationale(AUDIO_PERMISSION) == true

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { update() }
    fun ask() {
        state.markAsked()
        launcher.launch(AUDIO_PERMISSION)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { update() }
    LaunchedEffect(Unit) {
        update()
        if (state.shouldAskOnEntry(canAskAgain())) ask()
    }

    return AudioAccess(state.granted) {
        when (state.buttonAction(canAskAgain())) {
            AccessAction.AskPermission -> ask()
            AccessAction.OpenSettings -> context.openAppSettings()
        }
    }
}

internal fun Context.canReadAudio() =
    checkSelfPermission(AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppSettings() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
