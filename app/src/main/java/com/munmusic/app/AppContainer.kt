package com.munmusic.app

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.SessionToken
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.MediaStoreScanner
import com.munmusic.app.playback.PlaybackService
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.transfer.MediaStoreTrackSink
import com.munmusic.app.transfer.UploadIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob

/** Nơi tạo và giữ các đối tượng sống cùng app (dependency injection thủ công). */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scanner = MediaStoreScanner(appContext.contentResolver)

    val library = LibraryRepository(scanner::scan, scanner.changes, appScope)

    val collection = CollectionRepository(CollectionDb.open(appContext), library.index)

    val trackSink = MediaStoreTrackSink(appContext)

    /** Sống lâu hơn từng lần bật server, để gửi lại sau khi tắt bật không lưu hai bản. */
    internal val uploadIds = UploadIds()

    val player = PlayerConnection(
        appContext,
        library.index,
        MainScope(),
        sessionToken = { SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java)) },
    )
}
