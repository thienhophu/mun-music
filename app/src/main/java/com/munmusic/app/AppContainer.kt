package com.munmusic.app

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.SessionToken
import com.munmusic.app.cast.Speakers
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.MediaStoreScanner
import com.munmusic.app.library.canReadAudio
import com.munmusic.app.lyrics.LrcLib
import com.munmusic.app.lyrics.LyricRepository
import com.munmusic.app.playback.LYRIC_COVER_PX
import com.munmusic.app.playback.LyricCovers
import com.munmusic.app.playback.PlaybackService
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.playback.QueueStore
import com.munmusic.app.transfer.MediaStoreTrackSink
import com.munmusic.app.transfer.UploadIds
import com.munmusic.app.ui.CoverLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Nơi tạo và giữ các đối tượng sống cùng app (dependency injection thủ công). */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scanner = MediaStoreScanner(appContext.contentResolver)

    /** Quyền đọc nhạc lần xem gần nhất. Đọc trước lần quét đầu, để không lỡ quyền được bật trong lúc đó. */
    private var couldReadAudio = appContext.canReadAudio()

    val library = LibraryRepository(scanner::scan, scanner.changes, appScope)

    val collection = CollectionRepository(CollectionDb.open(appContext), library.index)

    /** Nằm ngoài bản sao lưu của Android: hàng chờ chỉ có nghĩa trên máy này. */
    val savedQueue = QueueStore(File(appContext.noBackupFilesDir, "queue"), appScope)

    val lyrics = LyricRepository(File(appContext.noBackupFilesDir, "lyrics"), LrcLib()::find)

    internal val lyricCovers = run {
        val covers = CoverLoader(appContext.contentResolver)
        LyricCovers { covers.load(it.uri, LYRIC_COVER_PX, it.fileVersion) }
    }

    val trackSink = MediaStoreTrackSink(appContext)

    /** Sống lâu hơn từng lần bật server, để gửi lại sau khi tắt bật không lưu hai bản. */
    internal val uploadIds = UploadIds()

    val speakers = Speakers(appContext, MainScope())

    val player = PlayerConnection(
        appContext,
        library.index,
        MainScope(),
        sessionToken = { SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java)) },
    )

    /**
     * Quét lại nếu quyền đọc nhạc vừa được bật. Bật trong Cài đặt không tắt app, và Android không báo; màn hình thì có thể
     * vừa được dựng và chỉ thấy quyền đã có. Gọi trên luồng chính, mỗi khi app hiện ra hoặc có nơi nối vào trình phát.
     */
    fun checkAudioAccess() {
        val now = appContext.canReadAudio()
        if (now && !couldReadAudio) library.refresh()
        couldReadAudio = now
    }
}
