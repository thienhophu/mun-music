package com.munmusic.app

import android.app.SearchManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.munmusic.app.library.canReadAudio
import com.munmusic.app.playback.playable
import com.munmusic.app.transfer.TransferService
import com.munmusic.app.ui.MunApp
import com.munmusic.app.ui.theme.MunTheme
import kotlinx.coroutines.launch

/**
 * Câu người dùng nói để mở nhạc, trống khi chỉ bảo "mở nhạc"; null khi [intent] không phải yêu cầu đó. App nào cũng gửi
 * được intent này nên không tin nội dung. Mở lại từ danh sách app gần đây thì Android gửi lại intent cũ, phải bỏ qua.
 */
internal fun spokenQuery(intent: Intent): String? {
    if (intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return null
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return runCatching { intent.getStringExtra(SearchManager.QUERY) }.getOrNull().orEmpty()
}

class MainActivity : ComponentActivity() {
    private val container get() = (application as MunMusicApp).container
    private var volumeKeyTaken = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // App luôn tối nên icon trên thanh hệ thống luôn phải sáng.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            MunTheme {
                MunApp(
                    container.library,
                    container.player,
                    container.collection,
                    container.speakers,
                    container.loudness,
                    transfer = TransferService.state,
                    onTransfer = { on -> if (on) TransferService.start(this) else TransferService.stop(this) },
                )
            }
        }
        // Dựng lại màn hình thì không phát lại câu cũ.
        if (savedInstanceState == null) playSpoken(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        playSpoken(intent)
    }

    private fun playSpoken(intent: Intent) {
        val query = spokenQuery(intent) ?: return
        lifecycleScope.launch {
            val found = container.library.awaitLoaded().playable(query)
            if (found.isEmpty()) {
                container.player.showMessage(getString(if (canReadAudio()) R.string.search_empty else R.string.permission_needed))
            } else {
                container.player.play(found, 0)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val isVolume = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!isVolume) return super.onKeyDown(keyCode, event)
        volumeKeyTaken = container.player.changeSpeakerVolume(up = keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        return volumeKeyTaken || super.onKeyDown(keyCode, event)
    }

    /** Đã nhận nửa đầu của một lần bấm thì không đưa nửa sau cho Android. */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val isVolume = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        return isVolume && volumeKeyTaken || super.onKeyUp(keyCode, event)
    }

    // Chỉ nối với trình phát khi app đang hiện. Xoay máy thì giữ nguyên, không nối lại.
    override fun onStart() {
        super.onStart()
        container.checkAudioAccess()
        container.player.connect()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) container.player.disconnect()
    }
}
