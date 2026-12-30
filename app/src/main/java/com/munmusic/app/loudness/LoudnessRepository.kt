package com.munmusic.app.loudness

import android.util.Log
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

/** Mức chung của mọi bài. Đa số nhạc phát hành to hơn mức này, nên giảm xuống là cân bằng được. */
internal const val TARGET_LUFS = -16f

/** Mức giảm khi chưa đo được bài nào: nhạc phát hành thường ở khoảng -10 LUFS. */
private const val USUAL_CHANGE_DB = -6f

/** Chỉ giảm, không tăng: tăng thì có thể rè, và phải tự xử lý âm thanh nên mất audio offload. */
internal fun changeDb(loudness: Float): Float = (TARGET_LUFS - loudness).coerceAtMost(0f)

internal fun volumeOf(changeDb: Float): Float = 10f.pow(changeDb / 20)

/** [failed] bài không đọc được nằm trong [done]. */
data class LoudnessProgress(val done: Int, val total: Int, val failed: Int)

/** Đổi khi file bị thay, để bài được đo lại. */
private val Track.measuredAs get() = "$fileVersion/$key"

/**
 * Cân bằng âm lượng giữa các bài: giữ công tắc, đo dần cả thư viện khi đang bật, và cho biết mỗi bài phát ở mức nào.
 *
 * [measure] chạy trên [ioDispatcher], từng bài một, và phải dừng sớm khi được bảo thôi.
 */
class LoudnessRepository internal constructor(
    private val library: StateFlow<LibraryIndex>,
    private val store: LoudnessStore,
    private val measure: (track: Track, isCancelled: () -> Boolean) -> Float,
    wasOn: Boolean,
    private val saveOn: (Boolean) -> Unit,
    scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _isOn = MutableStateFlow(wasOn)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    /** Độ to theo [measuredAs]; null khi chưa đọc bản lưu. */
    private val _known = MutableStateFlow<Map<String, Float>?>(null)
    internal val known: StateFlow<Map<String, Float>?> = _known.asStateFlow()

    /** Không lưu lại: lỗi có thể do thiếu quyền hoặc thẻ nhớ bị rút. Thử lại khi thư viện đổi. */
    private val failed = MutableStateFlow(emptySet<String>())

    private val wanted = MutableStateFlow(emptyList<Track>())

    /** null khi thư viện trống hoặc chưa đọc bản lưu. */
    val progress: Flow<LoudnessProgress?> = combine(library, _known, failed) { index, known, failed ->
        if (known == null || index.tracks.isEmpty()) return@combine null
        val unreadable = index.tracks.count { it.measuredAs in failed }
        LoudnessProgress(index.tracks.count { it.measuredAs in known } + unreadable, index.tracks.size, unreadable)
    }.flowOn(Dispatchers.Default)

    init {
        scope.launch { library.collect { failed.value = emptySet() } }
        scope.launch {
            _isOn.collectLatest { on ->
                if (!on) return@collectLatest
                if (_known.value == null) _known.value = withContext(ioDispatcher) { store.load() }
                while (true) measureOne(nextToMeasure())
            }
        }
    }

    fun setOn(on: Boolean) {
        _isOn.value = on
        saveOn(on)
    }

    /** Các bài sắp nghe, được đo trước phần còn lại của thư viện. */
    internal fun prefer(tracks: List<Track>) {
        wanted.value = tracks
    }

    /** Âm lượng từ 0 tới 1 để phát [track]. Bài chưa đo thì theo mức giảm trung bình của các bài đã đo. */
    internal fun volume(track: Track): Float {
        if (!_isOn.value) return 1f
        val known = _known.value.orEmpty()
        val loudness = known[track.measuredAs]
        val change = when {
            loudness != null -> changeDb(loudness)
            known.isEmpty() -> USUAL_CHANGE_DB
            else -> known.values.map(::changeDb).average().toFloat()
        }
        return volumeOf(change)
    }

    /** Chờ tới khi có bài cần đo. */
    private suspend fun nextToMeasure(): Track = combine(wanted, library, failed) { wanted, index, failed ->
        val known = _known.value.orEmpty()
        (wanted.asSequence() + index.tracks).firstOrNull { it.measuredAs !in known && it.measuredAs !in failed }
    }.mapNotNull { it }.first()

    private suspend fun measureOne(track: Track) {
        val song = track.measuredAs
        try {
            val loudness = withContext(ioDispatcher) {
                measure(track) { !isActive }.also { store.add(song, it) }
            }
            _known.update { it.orEmpty() + (song to loudness) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LoudnessRepository", "Could not measure a song", e)
            failed.update { it + song }
        }
    }
}
