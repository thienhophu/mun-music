package com.munmusic.app.library

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CHANGE_WINDOW_MS = 500L

/**
 * Giữ thư viện mới nhất. Quét ngay khi tạo, khi gọi [refresh] và khi có [changes].
 *
 * Mọi lần quét đi qua một hàng chờ và chạy lần lượt, nên kết quả cũ không thể đè lên kết quả mới.
 */
class LibraryRepository(
    private val scan: suspend () -> List<Track>,
    changes: Flow<Unit>,
    scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _index = MutableStateFlow(LibraryIndex(emptyList()))
    val index: StateFlow<LibraryIndex> = _index.asStateFlow()

    private val _loaded = MutableStateFlow(false)

    /** true khi lần quét đầu đã xong, kể cả khi nó thất bại. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Chỉ giữ một yêu cầu chờ: nhiều yêu cầu đến trong lúc đang quét chỉ cần thêm một lần quét. */
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        refresh()
        scope.launch {
            for (request in requests) scanOnce()
        }
        scope.launch {
            val pending = changes.conflate().produceIn(this)
            for (change in pending) {
                delay(CHANGE_WINDOW_MS)
                pending.tryReceive()
                refresh()
            }
        }
    }

    fun refresh() {
        requests.trySend(Unit)
    }

    /** Thư viện sau khi lần quét đầu xong; rỗng nếu lần đó thất bại. */
    suspend fun awaitLoaded(): LibraryIndex {
        loaded.first { it }
        return index.value
    }

    private suspend fun scanOnce() {
        try {
            _index.value = withContext(ioDispatcher) { LibraryIndex(scan()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Thiếu quyền hoặc MediaStore lỗi: giữ thư viện đang có, lần quét sau thử lại.
            Log.w("LibraryRepository", "Quét nhạc thất bại", e)
        }
        _loaded.value = true
    }
}
