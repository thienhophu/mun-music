package com.munmusic.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.munmusic.app.transfer.TransferService
import com.munmusic.app.ui.MunApp
import com.munmusic.app.ui.theme.MunTheme

class MainActivity : ComponentActivity() {
    private val container get() = (application as MunMusicApp).container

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
                    transfer = TransferService.state,
                    onTransfer = { on -> if (on) TransferService.start(this) else TransferService.stop(this) },
                )
            }
        }
    }

    // Chỉ nối với trình phát khi app đang hiện. Xoay máy thì giữ nguyên, không nối lại.
    override fun onStart() {
        super.onStart()
        container.player.connect()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) container.player.disconnect()
    }
}
