package com.munmusic.app

import android.content.Context
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.MediaStoreScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Nơi tạo và giữ các đối tượng sống cùng app (dependency injection thủ công). */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scanner = MediaStoreScanner(appContext.contentResolver)

    val library = LibraryRepository(scanner::scan, scanner.changes, appScope)
}
