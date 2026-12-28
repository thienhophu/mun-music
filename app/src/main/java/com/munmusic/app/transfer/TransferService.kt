package com.munmusic.app.transfer

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.munmusic.app.MunMusicApp
import com.munmusic.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val TAG = "TransferService"
private const val ACTION_START = "com.munmusic.app.transfer.START"
private const val ACTION_STOP = "com.munmusic.app.transfer.STOP"
private const val CHANNEL = "transfer"
private const val NOTIFICATION = 2001

/** Dài hơn hạn 30 giây của một file bị đứng, nên file đang nhận luôn kịp báo tin trước khi hết giờ. */
internal val IDLE_LIMIT = 5.minutes

internal enum class TransferEnd { NoNetwork, NetworkLost, Idle }

/**
 * Chờ tới khi màn hình nhận nhạc đã đóng và trang web không gửi file hay sắp xếp gì trong suốt [limit]. Mở lại màn hình, hoặc [uses] đổi,
 * thì tính lại từ đầu.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitIdle(screenShown: Flow<Boolean>, uses: Flow<Int>, limit: Duration) {
    combine(screenShown, uses) { shown, _ -> shown }
        .mapLatest { shown -> if (shown) awaitCancellation() else delay(limit) }
        .first()
}

/**
 * Một lần bật: chọn địa chỉ trong [networks], chạy server do [prepare] tạo, rồi chờ tới khi địa chỉ đó mất hoặc [idle] trả về.
 * Khi hàm này kết thúc, vì lý do gì, server cũng đã dừng.
 */
internal suspend fun runTransfer(
    networks: Flow<List<Pair<String, String>>>,
    prepare: suspend () -> TransferServer,
    idle: suspend () -> Unit = { awaitCancellation() },
    onRunning: (url: String) -> Unit,
): TransferEnd = coroutineScope {
    // Theo dõi liền một mạch từ lúc chọn, để không lỡ lần mất mạng xảy ra trong lúc server đang mở.
    val current = networks.stateIn(this)
    try {
        val address = pickAddress(current.value) ?: return@coroutineScope TransferEnd.NoNetwork
        val server = prepare()
        try {
            val port = withContext(Dispatchers.IO) { server.start(address) }
            onRunning("http://$address:$port")
            merge(
                current.filter { list -> list.none { it.second == address } }.map { TransferEnd.NetworkLost },
                flow { idle(); emit(TransferEnd.Idle) },
            ).first()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { server.stop() }
        }
    } finally {
        coroutineContext.cancelChildren()
    }
}

/**
 * Chạy [block] khi [previous] đã dọn xong. Bị hủy trong lúc chờ thì vẫn chờ, để lần sau nữa không chạy quá sớm.
 * ATOMIC là để cả lần bị hủy trước khi kịp bắt đầu cũng chờ; block vẫn chỉ chạy sau khi hàm này đã trả Job về.
 */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
internal fun CoroutineScope.launchAfter(
    previous: Job?,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch(start = CoroutineStart.ATOMIC) {
    withContext(NonCancellable) { previous?.join() }
    ensureActive()
    block()
}

/**
 * Giữ server nhận nhạc chạy khi tắt màn hình. Chỉ bật từ giao diện, qua [start].
 *
 * Mọi hàm của lớp chạy trên luồng chính, trừ các đoạn ghi rõ `Dispatchers.IO`.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START) begin() else end()
        // Bị hệ thống tắt thì thôi, không tự bật lại: người dùng không còn nhìn màn hình.
        return START_NOT_STICKY
    }

    /** Vuốt app khỏi danh sách gần đây nghĩa là muốn tắt. */
    override fun onTaskRemoved(rootIntent: Intent?) = end()

    override fun onDestroy() {
        end()
        super.onDestroy()
    }

    private fun begin() {
        if (session?.isActive == true) return
        val previous = session
        _state.update { TransferState.Starting(it.log) }
        // Lần trước có thể còn đang dọn file dở và giữ cổng 8080.
        session = scope.launchAfter(previous) {
            try {
                val problem = receive()
                _state.update { if (problem == null) TransferState.Off(it.log) else TransferState.Error(problem, it.log) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Transfer stopped", e)
                _state.update { TransferState.Error(explain(e), it.log) }
            } finally {
                releaseLocks()
                // Một lần bật mới có thể đã bắt đầu trong lúc lần này đang dọn.
                if (session === coroutineContext.job) leave()
            }
        }
    }

    private fun end() {
        if (session?.isActive == true) {
            _state.update { TransferState.Off(it.log) }
            session?.cancel()
        }
        // Phần dọn dẹp của session chạy nốt trong vài giây, không cần service nữa.
        leave()
    }

    private fun leave() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Chạy tới khi hết dùng được và trả lý do cho người dùng đọc, hoặc null nếu tự tắt vì không ai dùng. */
    private suspend fun receive(): String? {
        val container = (application as MunMusicApp).container
        val uses = MutableStateFlow(0)
        val end = runTransfer(
            networks = localAddresses(this),
            prepare = {
                // Được bật bằng startService khi app đang hiện, nên không có hạn giờ nào cho bước này.
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                acquireLocks()
                withContext(Dispatchers.IO) {
                    // Không dọn được thì lần sau dọn; không vì thế mà không nhận nhạc.
                    runCatching(container.trackSink::removeLeftovers)
                        .onFailure { Log.w(TAG, "Could not remove unfinished files", it) }
                    val page = assets.open("transfer/index.html").use { it.readBytes() }
                    val music = AppMusic(container.library, container.collection) { uses.update { it + 1 } }
                    TransferServer(container.trackSink, music, page, container.uploadIds) { event ->
                        _state.update { it + event }
                        uses.update { it + 1 }
                    }
                }
            },
            idle = { awaitIdle(screenShown, uses, IDLE_LIMIT) },
            // Danh sách cũ còn tới lúc này, để bật hụt vì chưa có WiFi không làm mất nó.
            onRunning = { url -> _state.value = TransferState.Running(url, TransferLog()) },
        )
        return when (end) {
            TransferEnd.NoNetwork -> getString(R.string.transfer_no_wifi)
            TransferEnd.NetworkLost -> getString(R.string.transfer_wifi_lost)
            TransferEnd.Idle -> null
        }
    }

    /** [TransferServer.start] đã viết sẵn câu dễ hiểu; lỗi khác thì dùng câu chung. */
    private fun explain(e: Exception): String =
        e.message?.takeIf { e is IOException && e !is SocketException } ?: getString(R.string.transfer_not_started)

    // Không hạn giờ: gửi một thư mục lớn có thể mất hàng giờ. Khối finally của session luôn thả khóa.
    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MunMusic:transfer")
            .apply { setReferenceCounted(false); acquire() }
        // Từ Android 14 hệ thống tự đổi loại này sang LOW_LATENCY; máy cũ hơn cần nó để WiFi không chậm khi tắt màn hình.
        @Suppress("DEPRECATION")
        wifiLock = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MunMusic:transfer")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseLocks() {
        wifiLock?.release()
        wifiLock = null
        wakeLock?.release()
        wakeLock = null
    }

    /** Thông báo có thể hiện trên màn hình khóa, nên không ghi địa chỉ hay tên bài. */
    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.transfer_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val stop = PendingIntent.getService(this, 0, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfer)
            .setContentTitle(getString(R.string.transfer_notification))
            .setContentText(getString(R.string.transfer_notification_detail))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.transfer_stop), stop).build())
            .build()
    }

    companion object {
        private val _state = MutableStateFlow<TransferState>(TransferState.Off())

        /**
         * Lần bật gần nhất. Nằm ngoài đối tượng service vì Android tạo service mới cho lần bật sau, và lần đó phải chờ lần
         * trước dọn xong. Chỉ dùng trên luồng chính.
         */
        private var session: Job? = null

        /** Sống cùng app, nên màn hình vẫn đọc được kết quả sau khi service đã tắt. */
        val state: StateFlow<TransferState> = _state.asStateFlow()

        private val screenShown = MutableStateFlow(false)

        /** Màn hình nhận nhạc đang hiện hay không. Không hiện thì phần nhận tự tắt sau [IDLE_LIMIT] không ai dùng. */
        fun onScreen(shown: Boolean) {
            screenShown.value = shown
        }

        /** Chỉ gọi khi người dùng vừa bấm và app đang hiện: Android không cho bật từ nền. */
        fun start(context: Context) {
            try {
                context.startService(intent(context, ACTION_START))
            } catch (e: Exception) {
                Log.w(TAG, "Android refused to start the service", e)
                _state.update { TransferState.Error(context.getString(R.string.transfer_not_started), it.log) }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TransferService::class.java))
        }

        private fun intent(context: Context, action: String) =
            Intent(context, TransferService::class.java).setAction(action)
    }
}
