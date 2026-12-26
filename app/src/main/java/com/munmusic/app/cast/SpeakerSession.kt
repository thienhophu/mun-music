package com.munmusic.app.cast

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionTransferCallback
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.munmusic.app.R
import com.munmusic.app.cast.SpeakerPlayer.Leaving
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

/** Tạm dừng lâu hơn mức này thì cho máy ngủ. */
private const val AWAKE_WHILE_PAUSED_MS = 10 * 60_000L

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

    private var sleep: Job? = null
    private val playing = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = stayAwake()
    }

    /** Giữ máy thức khi đang phát và một lúc sau khi tạm dừng. Phát lại, dù từ app, xe hay loa, thì lại giữ. */
    private fun stayAwake() {
        val state = speaker.playbackState
        if (speaker.playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) {
            sleep?.cancel()
            sleep = null
            acquireLocks()
        } else if (sleep == null) {
            sleep = scope.launch(Dispatchers.Main) {
                delay(AWAKE_WHILE_PAUSED_MS)
                releaseLocks()
            }
        }
    }

    fun start() {
        stop()
        acquireLocks()
        speaker.addListener(playing)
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
        speaker.removeListener(playing)
        sleep?.cancel()
        sleep = null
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

    // Không hạn giờ: nghe cả buổi cũng được. Dừng lâu, rời loa hoặc service tắt là thả khóa.
    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock != null) return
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
        speaker.leave(Leaving.GIVE_UP)
        endSession()
        say(reason)
    }

    private var client: RemoteMediaClient? = null

    /** Đăng ký trước trình phát Cast của Media3, nên luôn được gọi trước nó. */
    private val status = object : RemoteMediaClient.Callback() {
        private val reports = SpeakerReports(speaker)

        override fun onMediaError(error: MediaError) {
            // Chỉ hai loại này nói về bài đang mở; gửi bài mới đè lên bài cũ thì bị báo LOAD_CANCELLED. Lỗi không kèm địa
            // chỉ của bài, nên để [SpeakerPlayer] tự đoán.
            if (error.type == MediaError.ERROR_TYPE_ERROR || error.type == MediaError.ERROR_TYPE_LOAD_FAILED) speaker.speakerFailed()
        }

        override fun onStatusUpdated() {
            val client = client ?: return
            reports.onStatus(client.mediaInfo?.contentId, client.playerState, client.idleReason, client.isLoadingNextItem)
        }
    }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, id: String) = connected(session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connected(session)
        override fun onSessionEnding(session: CastSession) = ends(session)
        override fun onSessionEnded(session: CastSession, error: Int) {
            speaker.sessionEnded(error)
            ends(session)
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) = disconnected()
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            speaker.stays()
            if (error != CastStatusCodes.CANCELED) say(R.string.speaker_connect_failed)
        }

        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, id: String) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
    }

    /** Người nghe chọn điện thoại hay Bluetooth trong bảng đầu ra của Android; được báo trước khi phiên kết thúc. */
    private val transfers = object : SessionTransferCallback() {
        override fun onTransferring(type: Int) {
            if (type == TRANSFER_TYPE_FROM_REMOTE_TO_LOCAL) speaker.systemMovesToPhone()
        }

        /** Không chuyển được, nên vẫn ở loa. Lần rời loa sau đó, ví dụ do mất WiFi, không phải là lựa chọn này nữa. */
        override fun onTransferFailed(type: Int, reason: Int) = speaker.stays()
    }

    init {
        speaker.onCasting = { if (it) serving.start() else serving.stop() }
        speaker.onLost = { say(R.string.speaker_lost) }
        speaker.onTaken = { say(R.string.speaker_taken) }
        speakers.onPhoneChosen = {
            speaker.leave(Leaving.PHONE)
            endSession()
        }
        speakers.onSpeakerChosen = { speaker.leave(Leaving.OTHER_SPEAKER) }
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
        val device = session.castDevice
        val name = device?.friendlyName ?: context.getString(R.string.speaker_unnamed)
        speakers.connected.value = Speaker(id = "", name = name, device = device?.deviceId)
    }

    /**
     * Chạy trước khi Media3 đổi trình phát. Đổi loa trong bảng của Android thì nhìn loa đang được chọn: thư viện Cast có gọi
     * onTransferring cho việc đó, nhưng với mã không được công bố, và chỉ từ Android 13.
     */
    private fun ends(session: CastSession) {
        val selected = MediaRouter.getInstance(context).selectedRoute.castDevice?.deviceId
        if (movesOn(session.castDevice?.deviceId, selected)) speaker.leave(Leaving.OTHER_SPEAKER)
        disconnected()
    }

    private fun disconnected() {
        client?.unregisterCallback(status)
        client = null
        speakers.connected.value = null
    }

    /** Tắt luôn trình phát trên loa, trừ khi app khác đang dùng nó. */
    private fun endSession() = cast.sessionManager.endCurrentSession(!speaker.isTaken)

    /** Service sắp tắt: server cũng mất, nên loa phải dừng. Gọi trước khi trình phát được thả. */
    fun close() {
        speaker.onLost = {}
        speaker.onTaken = {}
        speaker.leave(Leaving.GIVE_UP)
        if (speaker.isCasting) endSession()
        serving.stop()
        disconnected()
        speakers.onPhoneChosen = {}
        speakers.onSpeakerChosen = {}
        cast.sessionManager.removeSessionManagerListener(sessions, CastSession::class.java)
        cast.removeSessionTransferCallback(transfers)
    }
}
