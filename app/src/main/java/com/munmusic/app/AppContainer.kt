package com.munmusic.app

import android.content.Context

/** Nơi tạo và giữ các đối tượng sống cùng app (dependency injection thủ công). */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
}
