package com.munmusic.app.lyrics

import android.content.Context
import androidx.car.app.connection.CarConnection
import androidx.core.content.edit
import androidx.lifecycle.Observer
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.io.File

private const val SHOWN = "shown"

/** Phần lời trên xe sống cùng app: có đang nối xe không, người nghe có bật lời không, và lời đã tải. */
class CarLyrics(context: Context, scope: CoroutineScope) {
    private val settings by lazy { context.getSharedPreferences("lyrics", Context.MODE_PRIVATE) }
    private val store = LyricsStore(File(context.noBackupFilesDir, "lyrics"), find = LrcLib()::find)

    val isInCar: StateFlow<Boolean> = carConnections(context).stateIn(scope, SharingStarted.WhileSubscribed(), false)

    private val _isShown by lazy { MutableStateFlow(settings.getBoolean(SHOWN, false)) }

    /** Người nghe muốn thấy lời thay tên bài và ca sĩ. Nhớ qua các lần mở app. */
    val isShown: StateFlow<Boolean> get() = _isShown.asStateFlow()

    /** Gọi trên luồng chính. */
    fun toggle() {
        _isShown.value = !_isShown.value
        settings.edit { putBoolean(SHOWN, _isShown.value) }
    }

    suspend fun lyricsOf(track: Track): Lyrics? = store.lyricsOf(track)
}

/** Android Auto tự báo khi nối và khi rời xe; phiên của Media3 thì không báo lúc xe rời đi. */
private fun carConnections(context: Context): Flow<Boolean> = callbackFlow {
    val type = CarConnection(context).type
    val observer = Observer<Int> { trySend(it != CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
    type.observeForever(observer)
    awaitClose { type.removeObserver(observer) }
}.flowOn(Dispatchers.Main)
