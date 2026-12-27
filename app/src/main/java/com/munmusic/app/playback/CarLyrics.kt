package com.munmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.munmusic.app.library.Track
import com.munmusic.app.lyrics.LyricMoment
import com.munmusic.app.lyrics.LyricResult
import com.munmusic.app.lyrics.Lyrics
import com.munmusic.app.lyrics.twoLines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Đổi câu sớm chừng này, bù cho thời gian gửi sang xe. */
private const val LEAD_MS = 300L

private const val RETRY_MS = 60_000L
private const val RETRIES = 3

/** Tab Lyrics chỉ hiện câu đang hát và vài câu kế tiếp. */
private const val MAX_ROWS = 8

/** Nội dung của tab Lyrics trên xe. */
sealed interface LyricScreen {
    /** Chưa có bài nào. */
    data object Idle : LyricScreen
    data object Loading : LyricScreen
    data object None : LyricScreen
    data object Failed : LyricScreen

    /** [singing]: dòng đầu là câu đang hát; không thì mọi dòng là câu sắp tới. */
    data class Lines(val rows: List<String>, val singing: Boolean) : LyricScreen
}

/**
 * Lyric của bài đang phát, cho màn hình xe. Khi [isOn] thì lyric hiện qua [player]: app đang mở to thì câu đang hát thay tên
 * bài, còn ở thẻ nhỏ cạnh bản đồ thì nằm trong ảnh bìa do [drawCover] vẽ. [screen] là nội dung của tab Lyrics, và có người
 * nghe nó nghĩa là tab đang mở.
 *
 * Chỉ gọi [load] khi đang nối xe và một trong hai chỗ đó cần: mỗi bài mới là một lần gửi tên bài ra mạng. Chỉ thức dậy
 * đúng lúc phải đổi câu; tạm dừng thì không chạy gì. Tạo và gọi trên luồng chính.
 */
@UnstableApi
internal class CarLyrics(
    private val player: LyricPlayer,
    private val load: suspend (Track) -> LyricResult,
    inCar: Flow<Boolean>,
    wasOn: Boolean,
    private val saveOn: (Boolean) -> Unit,
    private val drawCover: suspend (Track, LyricMoment) -> Uri,
    scope: CoroutineScope,
) : Player.Listener {
    /** false cho tới khi biết chắc. */
    val inCar: StateFlow<Boolean> = inCar.stateIn(scope, SharingStarted.Eagerly, false)

    private val _isOn = MutableStateFlow(wasOn)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    private val song = MutableStateFlow(player.currentMediaItem)
    private val _screen = MutableStateFlow(waitingFor(song.value))
    val screen: StateFlow<LyricScreen> = _screen.asStateFlow()

    /**
     * Danh sách xe đang mở. Android Auto không báo app đang to hay nhỏ, nhưng mở to thì nó theo dõi các tab, thu nhỏ thì
     * thôi; vậy không còn danh sách nào nghĩa là chỉ còn thẻ nhỏ.
     */
    private val openLists = MutableStateFlow(emptySet<String>())

    /** Đổi khi phải tính lại ngay câu đang hát, ví dụ khi tua. */
    private val changes = MutableStateFlow(0)

    init {
        player.addListener(this)
        scope.launch(Dispatchers.Main) {
            // Rút dây thì xe không kịp báo đóng danh sách nào. Lúc đầu chưa biết có nối xe không thì không phải là rút dây.
            this@CarLyrics.inCar.dropWhile { !it }.collect { if (!it) openLists.value = emptySet() }
        }
        scope.launch(Dispatchers.Main) {
            openLists.map { it.isEmpty() }.distinctUntilChanged().collect { changes.update { it + 1 } }
        }
        val needed = combine(this.inCar, _isOn, _screen.subscriptionCount) { car, on, readers -> car && (on || readers > 0) }
        scope.launch(Dispatchers.Main) {
            combine(needed.distinctUntilChanged(), song, ::Pair).collectLatest { (isNeeded, item) ->
                player.clear()
                _screen.value = waitingFor(item)
                if (isNeeded && item != null) follow(item)
            }
        }
    }

    fun toggle() {
        _isOn.update { !it }
        saveOn(_isOn.value)
        changes.update { it + 1 }
    }

    /** Xe vừa mở một danh sách. */
    fun listOpened(id: String) = openLists.update { it + id }

    fun listClosed(id: String) = openLists.update { it - id }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) song.value = player.currentMediaItem
        if (events.containsAny(*TIMING_EVENTS)) changes.update { it + 1 }
    }

    private fun waitingFor(item: MediaItem?) = if (item == null) LyricScreen.Idle else LyricScreen.Loading

    private suspend fun follow(item: MediaItem) {
        val track = item.toTrack()
        var result = load(track)
        var retries = 0
        while (result == LyricResult.Failed && retries++ < RETRIES) {
            _screen.value = LyricScreen.Failed
            delay(RETRY_MS)
            result = load(track)
        }
        when (result) {
            is LyricResult.Found -> show(item.mediaId, track, result.lyrics)
            LyricResult.None -> _screen.value = LyricScreen.None
            LyricResult.Failed -> _screen.value = LyricScreen.Failed
        }
    }

    /** Chạy tới khi bị hủy hoặc sang bài khác. */
    private suspend fun show(mediaId: String, track: Track, lyrics: Lyrics) {
        val lastRow = lyrics.lines.last { it.text.isNotEmpty() }.text
        while (true) {
            val change = changes.value
            // Sang bài khác thì vòng này có thể thức dậy trước khi bị hủy.
            if (player.currentMediaItem?.mediaId != mediaId) return
            val position = player.currentPosition + LEAD_MS
            val moment = lyrics.at(position)
            if (_isOn.value && openLists.value.isEmpty()) {
                val isOver = moment.current == null && moment.upcoming.isEmpty()
                if (isOver) player.clear() else player.showCover(mediaId, drawCover(track, moment))
            } else {
                val lines = moment.twoLines()?.takeIf { _isOn.value }
                if (lines == null) player.clear() else player.show(mediaId, lines.first, lines.second)
            }
            _screen.value = LyricScreen.Lines(
                (listOfNotNull(moment.current) + moment.upcoming).ifEmpty { listOf(lastRow) }.take(MAX_ROWS),
                singing = moment.current != null,
            )
            val next = moment.nextChangeMs?.takeIf { player.isPlaying }
            if (next == null) {
                changes.first { it != change }
            } else {
                // Đọc lại vị trí: vẽ ảnh bìa ở trên có thể đã mất một lúc.
                val waitMs = ((next - player.currentPosition - LEAD_MS) / player.playbackParameters.speed).toLong().coerceAtLeast(1)
                withTimeoutOrNull(waitMs) { changes.first { it != change } }
            }
        }
    }

    private companion object {
        val TIMING_EVENTS = intArrayOf(
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
        )
    }
}
