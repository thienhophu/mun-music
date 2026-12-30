package com.munmusic.app.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.munmusic.app.loudness.LoudnessRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Đặt âm lượng của [player] theo từng bài. Đây là âm lượng của riêng trình phát, không phải của máy, nên phím âm lượng
 * vẫn như cũ và audio offload vẫn chạy. [player] phải là trình phát trên điện thoại: loa Google có âm lượng riêng.
 *
 * Một bài đang nghe thì không đổi mức giữa chừng, kể cả khi vừa đo xong. Chỉ đổi ngay khi người nghe gạt công tắc.
 */
internal class BalancedVolume(
    private val player: Player,
    private val loudness: LoudnessRepository,
    scope: CoroutineScope,
) : Player.Listener {
    /** Bài hiện tại đã phát ra tiếng. */
    private var isHeard = false

    init {
        player.addListener(this)
        scope.launch(Dispatchers.Main) {
            // Bản lưu đọc xong sau khi service đã có hàng chờ, nên lúc đó cũng phải đặt lại.
            combine(loudness.isOn, loudness.known.map { it != null }.distinctUntilChanged(), ::Pair).collect { apply() }
        }
        scope.launch(Dispatchers.Main) { loudness.known.collect { if (!isHeard) apply() } }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) isHeard = true
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        isHeard = player.isPlaying
        apply()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.containsAny(*UP_NEXT_EVENTS)) return
        val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let(player::getMediaItemAt)
        loudness.prefer(listOfNotNull(player.currentMediaItem, next).map { it.toTrack() })
    }

    private fun apply() {
        player.volume = player.currentMediaItem?.let { loudness.volume(it.toTrack()) } ?: 1f
    }

    private companion object {
        val UP_NEXT_EVENTS = intArrayOf(
            Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_TIMELINE_CHANGED,
            Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            Player.EVENT_REPEAT_MODE_CHANGED,
        )
    }
}
