package com.munmusic.app.lyrics

import android.util.Log
import androidx.media3.common.Player
import com.munmusic.app.library.Track
import com.munmusic.app.playback.toTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** Không hỏi được thì thử lại sau chừng này: xe qua hầm rồi lại có mạng. */
private const val RETRY_MS = 30_000L

/** Đồng hồ của trình phát và của máy lệch nhau dần, nên câu dài thì xem lại giữa chừng. */
private const val CHECK_MS = 5_000L

/** Lời của bài hiện tại lúc này. */
sealed interface LyricsNow {
    /** Không có bài nào, hoặc không nối xe. */
    data object NoSong : LyricsNow
    data object Loading : LyricsNow

    /** Không hỏi được, đang chờ thử lại. */
    data object Failed : LyricsNow
    data object Missing : LyricsNow

    /** [index] là câu đang hát, -1 khi chưa tới câu đầu. */
    data class Following(val lyrics: Lyrics, val index: Int) : LyricsNow
}

/** Hai dòng hiện thay tên bài và ca sĩ; [next] là null ở câu cuối. */
data class ShownLyric(val line: String, val next: String?)

/** null khi phải hiện tên bài và ca sĩ: không có lời, chưa tới câu đầu, hoặc đang dạo nhạc. */
fun LyricsNow.shown(): ShownLyric? {
    if (this !is LyricsNow.Following) return null
    val line = lyrics.lines.getOrNull(index)?.text?.ifEmpty { null } ?: return null
    return ShownLyric(line, lyrics.sungFrom(index + 1, 1).firstOrNull()?.value?.text)
}

/**
 * Theo câu đang hát của [player] khi [active], tức là khi đang nối xe; lúc khác thì không tải lời và không chạy gì.
 * Mọi việc với [player] ở luồng chính.
 */
class LyricsFollower(
    private val player: Player,
    private val scope: CoroutineScope,
    active: Flow<Boolean>,
    private val load: suspend (Track) -> Lyrics?,
) : Player.Listener {
    private val _now = MutableStateFlow<LyricsNow>(LyricsNow.NoSong)
    val now: StateFlow<LyricsNow> = _now.asStateFlow()

    private var isActive = false
    private var track: Track? = null
    private var lyrics: Lyrics? = null
    private var loading: Job? = null
    private var following: Job? = null

    init {
        player.addListener(this)
        scope.launch(Dispatchers.Main) {
            active.collect {
                isActive = it
                showSong()
            }
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) showSong()
        if (events.containsAny(*POSITION_EVENTS)) follow()
    }

    private fun showSong() {
        val current = if (isActive) player.currentMediaItem?.toTrack() else null
        if (current == track) return
        track = current
        lyrics = null
        loading?.cancel()
        following?.cancel()
        if (current == null) {
            _now.value = LyricsNow.NoSong
            return
        }
        _now.value = LyricsNow.Loading
        loading = scope.launch(Dispatchers.Main) {
            val found = loadUntilAnswered(current)
            lyrics = found
            if (found == null) _now.value = LyricsNow.Missing else follow()
        }
    }

    private suspend fun loadUntilAnswered(track: Track): Lyrics? {
        while (true) {
            try {
                return load(track)
            } catch (e: IOException) {
                // Không ghi tên bài vào log.
                Log.i("LyricsFollower", "Could not get lyrics: ${e.javaClass.simpleName}")
                _now.value = LyricsNow.Failed
                delay(RETRY_MS)
            }
        }
    }

    private fun follow() {
        val lyrics = lyrics ?: return
        following?.cancel()
        following = scope.launch(Dispatchers.Main) {
            while (true) {
                val position = player.currentPosition
                val index = lyrics.indexAt(position)
                _now.value = LyricsNow.Following(lyrics, index)
                val next = lyrics.lines.getOrNull(index + 1)
                if (next == null || !player.isPlaying) break
                delay(((next.startMs - position) / player.playbackParameters.speed).toLong().coerceIn(20, CHECK_MS))
            }
        }
    }

    private companion object {
        val POSITION_EVENTS = intArrayOf(
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
        )
    }
}
