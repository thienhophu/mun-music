package com.munmusic.app.playback

import android.net.Uri
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Trình phát báo ra hai dòng chữ khác với tên bài và ca sĩ, hoặc ảnh bìa khác, để xe hiện lyric ở đó. Chỉ metadata báo ra là khác: hàng chờ,
 * và mọi nơi đọc bài từ hàng chờ, vẫn thấy tên thật.
 */
@UnstableApi
class LyricPlayer(private val player: Player) : ForwardingPlayer(player) {
    private class Shown(val mediaId: String, val change: MediaMetadata.Builder.() -> Unit)

    private var shown: Shown? = null

    /** Lần cuối đã báo cho nơi nghe, để không báo lại điều cũ. */
    private var reported: MediaMetadata = player.mediaMetadata
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    /** Trình phát bên trong báo tên thật. Đứng sau cùng để báo lại cho đúng. */
    private val corrector = object : Player.Listener {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            reported = mediaMetadata
            report()
        }
    }

    init {
        player.addListener(corrector)
    }

    /** Chỉ có tác dụng khi bài đang phát là [mediaId]: lyric tới muộn không hiện trên bài khác. */
    fun show(mediaId: String, title: String, artist: String) {
        shown = Shown(mediaId) { setTitle(title).setArtist(artist) }
        report()
    }

    /** Như [show], nhưng giữ tên thật và chỉ đổi ảnh bìa. */
    fun showCover(mediaId: String, cover: Uri) {
        shown = Shown(mediaId) { setArtworkUri(cover) }
        report()
    }

    fun clear() {
        shown = null
        report()
    }

    private fun report() {
        val now = mediaMetadata
        if (now == reported) return
        reported = now
        listeners.forEach { it.onMediaMetadataChanged(now) }
    }

    override fun getMediaMetadata(): MediaMetadata {
        val real = super.getMediaMetadata()
        val lines = shown?.takeIf { it.mediaId == currentMediaItem?.mediaId } ?: return real
        return real.buildUpon().apply(lines.change).build()
    }

    override fun addListener(listener: Player.Listener) {
        player.removeListener(corrector)
        super.addListener(listener)
        listeners += listener
        player.addListener(corrector)
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners -= listener
    }
}
