package com.munmusic.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.munmusic.app.ui.MunNavHost
import com.munmusic.app.ui.theme.MunTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // App luôn tối nên icon trên thanh hệ thống luôn phải sáng.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val library = (application as MunMusicApp).container.library
        setContent {
            MunTheme {
                MunNavHost(library)
            }
        }
    }
}
