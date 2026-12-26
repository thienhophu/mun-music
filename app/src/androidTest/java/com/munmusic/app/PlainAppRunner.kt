package com.munmusic.app

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/** Không khởi động [MunMusicApp] trong test: test chạy trên điện thoại thật và không được mở database playlist của người dùng. */
class PlainAppRunner : AndroidJUnitRunner() {
    override fun newApplication(loader: ClassLoader, className: String, context: Context): Application =
        super.newApplication(loader, Application::class.java.name, context)
}
