package com.munmusic.app

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.munmusic.app.ui.coverImageLoader
import kotlinx.coroutines.CompletableDeferred

class MunMusicApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    /** Cho ContentProvider: Android mở nó trước khi [onCreate] chạy xong, lúc đó chưa có [container]. */
    internal val ready = CompletableDeferred<AppContainer>()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ready.complete(container)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = coverImageLoader(this)
}
