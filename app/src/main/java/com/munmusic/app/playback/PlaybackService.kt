package com.munmusic.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.MainActivity
import com.munmusic.app.MunMusicApp
import com.munmusic.app.R
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future

private const val MESSAGE = "message"
private const val MESSAGE_ID = "messageId"

/** Thông báo ngắn cho người nghe, gửi qua extras của session. [id] tăng dần để mỗi cái chỉ hiện một lần. */
internal data class PlaybackMessage(val id: Long, val text: String) {
    fun toExtras() = Bundle().apply {
        putLong(MESSAGE_ID, id)
        putString(MESSAGE, text)
    }

    companion object {
        fun from(extras: Bundle): PlaybackMessage? =
            extras.getString(MESSAGE)?.let { PlaybackMessage(extras.getLong(MESSAGE_ID), it) }
    }
}

/**
 * Giao việc giải mã cho chip âm thanh để đỡ tốn pin khi tắt màn hình. Máy hoặc định dạng không hỗ trợ thì
 * Media3 tự phát theo cách thường. Đòi gapless: thà không offload còn hơn chèn khoảng lặng giữa hai bài liền nhau.
 */
@OptIn(UnstableApi::class)
fun offloadPreferences(): AudioOffloadPreferences = AudioOffloadPreferences.Builder()
    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
    .setIsGaplessSupportRequired(true)
    .build()

/** Giữ trình phát chạy khi app không còn trên màn hình. Thông báo và foreground do Media3 lo. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val library = (application as MunMusicApp).container.library
        val exo = ExoPlayer.Builder(this)
            // File AAC và MP3 không có mục lục vẫn tua được, và có tổng thời gian.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        exo.trackSelectionParameters =
            exo.trackSelectionParameters.buildUpon().setAudioOffloadPreferences(offloadPreferences()).build()
        val player = QueuePlayer(exo)

        val skipper = BadTrackSkipper(player) { title, skipped ->
            val text = getString(if (skipped) R.string.track_skipped else R.string.track_failed, title)
            session?.setSessionExtras(PlaybackMessage(SystemClock.elapsedRealtimeNanos(), text).toExtras())
        }
        player.addListener(skipper)
        exo.addAudioOffloadListener(skipper.offloadListener())
        exo.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onAudioPositionAdvancing(
                    eventTime: AnalyticsListener.EventTime,
                    playoutStartSystemTimeMs: Long,
                ) = skipper.onTrackAudible()
            },
        )

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_channel)
                .build()
                .apply { setSmallIcon(R.drawable.ic_note) },
        )
        session = MediaLibrarySession.Builder(this, player, SessionCallback(scope) { library.index.value.track(it) })
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
internal class SessionCallback(private val scope: CoroutineScope, private val findTrack: (Long) -> Track?) :
    MediaLibrarySession.Callback {

    /** Chỉ app này, hệ thống, thông báo phát nhạc và Android Auto được điều khiển. */
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val allowed = controller.uid == Process.myUid() ||
            controller.isTrusted ||
            session.isMediaNotificationController(controller) ||
            session.isAutoCompanionController(controller)
        return if (allowed) super.onConnect(session, controller) else MediaSession.ConnectionResult.reject()
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future { resolve(mediaItems, C.INDEX_UNSET).items }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val queue = resolve(mediaItems, startIndex)
        MediaSession.MediaItemsWithStartPosition(queue.items, queue.startIndex, startPositionMs)
    }

    /** Không còn bài nào hợp lệ thì báo lỗi, để hàng chờ đang phát được giữ nguyên. */
    private fun resolve(items: List<MediaItem>, startIndex: Int): ResolvedQueue {
        val queue = resolveQueue(items, startIndex, findTrack)
        if (queue.items.isEmpty() && items.isNotEmpty()) throw UnsupportedOperationException("Unknown media items")
        return queue
    }
}
