package com.munmusic.app

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.munmusic.app.ui.coverImageLoader

class MunMusicApp : Application(), SingletonImageLoader.Factory {
    @Volatile
    lateinit var container: AppContainer
        private set

    /** Android mở ContentProvider trước khi [onCreate] chạy xong: lúc đó là null. */
    val containerOrNull: AppContainer? get() = if (::container.isInitialized) container else null

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = coverImageLoader(this)
}
