package com.munmusic.app.cast

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionTransferCallback
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.munmusic.app.R
import com.munmusic.app.transfer.localAddresses
import com.munmusic.app.transfer.pickAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Đổi WiFi có vài giây không có địa chỉ nào. */
private const val NO_ADDRESS_MS = 5_000L

/** Các việc cần làm trong lúc đang nối với loa: chạy server nhạc, giữ WiFi và máy không ngủ. Không phụ thuộc thư viện Cast. */
@UnstableApi
internal class SpeakerServing(
    private val context: Context,
    private val scope: CoroutineScope,
    private val speaker: SpeakerPlayer,
    /** Địa chỉ WiFi lúc này, null khi không có. */
    private val addresses: Flow<String?> = localAddresses(context).map(::pickAddress),
    /** Không gửi nhạc cho loa được nữa, vì lý do này. */
    private val giveUp: (reason: Int) -> Unit,
) {
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun start() {
        stop()
        acquireLocks()
        job = scope.launch(Dispatchers.Main) {
            addresses.distinctUntilChanged().collectLatest { address ->
                if (address != null) serve(address) else delay(NO_ADDRESS_MS)
                // Chỉ tới đây khi đã chờ đủ hoặc server không chạy được; có địa chỉ mới thì collectLatest hủy trước đó.
                giveUp(if (address == null) R.string.speaker_no_wifi else R.string.speaker_failed)
            }
        }
    }

    /** Server tự dừng ở luồng nền, kể cả khi [scope] đã bị hủy. */
    fun stop() {
        job?.cancel()
        job = null
        releaseLocks()
    }

    /** Chạy tới khi bị hủy; trả về nghĩa là không mở được server. */
    private suspend fun serve(address: String) {
        val server = SpeakerServer(PhoneFiles(context.contentResolver, speaker::track))
        try {
            speaker.serverChanged(withContext(Dispatchers.IO) { server.start(address) })
            awaitCancellation()
        } catch (e: IOException) {
            Log.w("SpeakerServing", "Could not start the music server", e)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { server.stop() }
        }
    }

    // Không hạn giờ: nghe cả buổi cũng được. Rời loa hoặc service tắt là thả khóa.
    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MunMusic:speaker")
            .apply { setReferenceCounted(false); acquire() }
        // Từ Android 14 hệ thống tự đổi loại này sang LOW_LATENCY; máy cũ hơn cần nó để WiFi không chậm khi tắt màn hình.
        @Suppress("DEPRECATION")
        wifiLock = context.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MunMusic:speaker")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseLocks() {
        wifiLock?.release()
        wifiLock = null
        wakeLock?.release()
        wakeLock = null
    }
}

/**
 * Nối [speaker] với thư viện Cast trong lúc service sống: dựng [CastPlayer], chuyển lỗi của loa về, và chạy
 * [SpeakerServing] đúng trong lúc có loa.
 */
@UnstableApi
internal class SpeakerSession(
    private val context: Context,
    scope: CoroutineScope,
    private val cast: CastContext,
    private val speakers: Speakers,
    private val speaker: SpeakerPlayer,
    phone: ExoPlayer,
    /** Báo cho người nghe. */
    private val say: (Int) -> Unit,
) {
    private val serving = SpeakerServing(context, scope, speaker) { reason ->
        // Rời loa trước: câu báo sau cùng là câu được hiện.
        endSession()
        say(reason)
    }

    private var client: RemoteMediaClient? = null

    /** Trình phát Cast của Media3 không báo lỗi, nên phải nghe riêng. */
    private val status = object : RemoteMediaClient.Callback() {
        private var lastReason = MediaStatus.IDLE_REASON_NONE

        override fun onMediaError(error: MediaError) {
            // Chỉ hai loại này nói về bài đang mở; gửi bài mới đè lên bài cũ thì bị báo LOAD_CANCELLED.
            if (error.type == MediaError.ERROR_TYPE_ERROR || error.type == MediaError.ERROR_TYPE_LOAD_FAILED) speaker.speakerFailed()
        }

        /** Loa gửi lại cùng một trạng thái nhiều lần; chỉ lần đổi mới đáng nghe. */
        override fun onStatusUpdated() {
            val client = client ?: return
            val reason = if (client.playerState == MediaStatus.PLAYER_STATE_IDLE) client.idleReason else MediaStatus.IDLE_REASON_NONE
            if (reason == lastReason) return
            lastReason = reason
            when (reason) {
                MediaStatus.IDLE_REASON_ERROR -> speaker.speakerFailed()
                MediaStatus.IDLE_REASON_FINISHED -> speaker.speakerFinished()
                MediaStatus.IDLE_REASON_CANCELED -> speaker.speakerStopped()
            }
        }
    }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, id: String) = connected(session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connected(session)
        override fun onSessionEnding(session: CastSession) = disconnected()
        override fun onSessionEnded(session: CastSession, error: Int) = disconnected()
        override fun onSessionSuspended(session: CastSession, reason: Int) = disconnected()
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            speaker.anotherSpeakerChosen = false
            if (error != CastStatusCodes.CANCELED) say(R.string.speaker_connect_failed)
        }

        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, id: String) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
    }

    /** Người nghe chọn điện thoại hay Bluetooth trong bảng đầu ra của Android; được báo trước khi phiên kết thúc. */
    private val transfers = object : SessionTransferCallback() {
        override fun onTransferring(type: Int) {
            if (type == TRANSFER_TYPE_FROM_REMOTE_TO_LOCAL) speaker.phoneChosen = true
        }
    }

    init {
        speaker.onCasting = { if (it) serving.start() else serving.stop() }
        speaker.onLost = { say(R.string.speaker_lost) }
        speakers.onPhoneChosen = { speaker.phoneChosen = speaker.isCasting }
        speakers.onSpeakerChosen = { speaker.anotherSpeakerChosen = speaker.isCasting }
        cast.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        cast.addSessionTransferCallback(transfers)
        val remote = RemoteCastPlayer.Builder(context).setMediaItemConverter(SpeakerItemConverter()).build()
        speaker.attach(
            CastPlayer.Builder(context).setLocalPlayer(phone).setRemotePlayer(remote).setTransferCallback(speaker.transfer).build(),
        )
        cast.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let(::connected)
    }

    private fun connected(session: CastSession) {
        client?.unregisterCallback(status)
        client = session.remoteMediaClient?.also { it.registerCallback(status) }
        speakers.connected.value = session.castDevice?.friendlyName ?: context.getString(R.string.speaker_unnamed)
    }

    private fun disconnected() {
        client?.unregisterCallback(status)
        client = null
        speakers.connected.value = null
    }

    private fun endSession() = cast.sessionManager.endCurrentSession(true)

    /** Service sắp tắt: server cũng mất, nên loa phải dừng. Gọi trước khi trình phát được thả. */
    fun close() {
        speaker.onLost = {}
        if (speaker.isCasting) endSession()
        serving.stop()
        disconnected()
        speakers.onPhoneChosen = {}
        speakers.onSpeakerChosen = {}
        cast.sessionManager.removeSessionManagerListener(sessions, CastSession::class.java)
        cast.removeSessionTransferCallback(transfers)
    }
}
