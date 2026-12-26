package com.munmusic.app.cast

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.mediarouter.app.SystemOutputSwitcherDialogController
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.munmusic.app.transfer.localAddresses
import com.munmusic.app.transfer.pickAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Một loa, nhóm loa, TV hay Chromecast trong cùng WiFi. */
data class Speaker(val id: String, val name: String, val connecting: Boolean = false)

/** Những gì bảng chọn thiết bị hiện ra. */
sealed interface SpeakerList {
    data object Searching : SpeakerList
    data object NoPlayServices : SpeakerList
    data object NoWifi : SpeakerList
    data class Found(val speakers: List<Speaker>) : SpeakerList
}

/** Loa trả lời dần trong vài giây; trước đó chưa được nói là không có loa nào. */
private const val FIRST_LOOK_MS = 6_000L

internal fun speakerList(wifi: Boolean, speakers: List<Speaker>, firstLook: Boolean): SpeakerList = when {
    !wifi -> SpeakerList.NoWifi
    speakers.isEmpty() && firstLook -> SpeakerList.Searching
    else -> SpeakerList.Found(speakers)
}

/**
 * Tìm và chọn loa Google. Sống cùng app; giao diện chọn ở đây, còn [SpeakerSession] trong service lo việc phát.
 *
 * Thư viện Cast chỉ được nạp ở lần [cast] đầu tiên. Mọi hàm gọi trên luồng chính.
 */
class Speakers internal constructor(
    private val context: Context,
    scope: CoroutineScope,
    load: suspend (Context) -> CastContext?,
) {
    constructor(context: Context, scope: CoroutineScope) : this(context, scope, ::loadCast)

    /** Không thuộc về nơi gọi: đóng bảng chọn giữa chừng không làm hỏng lần nạp mà service cũng đang chờ. */
    private val loading = scope.async(Dispatchers.Main, CoroutineStart.LAZY) {
        try {
            load(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Speakers", "Google Cast is not available", e)
            null
        }
    }

    /** Tên loa đang nối, null khi phát trên điện thoại. */
    val connected = MutableStateFlow<String?>(null)

    /** Do [SpeakerSession] đặt. */
    internal var onPhoneChosen: () -> Unit = {}

    /** Do [SpeakerSession] đặt. */
    internal var onSpeakerChosen: () -> Unit = {}

    /** null khi máy không có Google Play services, hoặc bản của nó không dùng được. */
    internal suspend fun cast(): CastContext? = loading.await()

    /** Tìm loa trong lúc có người nghe flow này; thôi nghe là thôi tìm. */
    fun list(): Flow<SpeakerList> = flow {
        emit(SpeakerList.Searching)
        val cast = cast()
        if (cast == null) {
            emit(SpeakerList.NoPlayServices)
        } else {
            val hasWifi = localAddresses(context).map { pickAddress(it) != null }.distinctUntilChanged()
            val firstLook = flow {
                emit(true)
                delay(FIRST_LOOK_MS)
                emit(false)
            }
            emitAll(combine(hasWifi, routes(cast), firstLook, ::speakerList).distinctUntilChanged())
        }
    }

    private fun routes(cast: CastContext): Flow<List<Speaker>> = callbackFlow {
        val router = MediaRouter.getInstance(context)
        val selector = cast.mergedSelector
        fun publish() {
            val found = router.routes.filter {
                it.isEnabled && !it.isDefault && !it.isBluetooth && selector != null && it.matchesSelector(selector)
            }
            trySend(found.map { Speaker(it.id, it.name, it.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING) })
        }
        val callback = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
            override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = publish()
        }
        if (selector != null) router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        publish()
        awaitClose { router.removeCallback(callback) }
    }.flowOn(Dispatchers.Main)

    /** Nối tới loa; nhạc chuyển sang khi loa sẵn sàng. */
    fun choose(speaker: Speaker) {
        val router = MediaRouter.getInstance(context)
        val route = router.routes.find { it.id == speaker.id } ?: return
        onSpeakerChosen()
        router.selectRoute(route)
    }

    /** Ngắt loa và nghe tiếp trên điện thoại, ở loa ngoài, tai nghe hay Bluetooth đang nối. */
    suspend fun usePhone() {
        val cast = cast() ?: return
        onPhoneChosen()
        cast.sessionManager.endCurrentSession(true)
    }
}

/**
 * Bảng chọn đầu ra của Android: loa ngoài, tai nghe, Bluetooth, và loa Cast trên máy hỗ trợ. Android 10 không có bảng
 * này, và vài hãng bỏ nó đi; khi đó mở cài đặt Bluetooth.
 */
fun openSystemOutputs(context: Context) {
    val shown = runCatching { SystemOutputSwitcherDialogController.showDialog(context) }.getOrDefault(false)
    if (!shown) runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
}

/**
 * Chờ luồng chính rảnh rồi mới bắt đầu, để lúc mở app không chậm hơn; phần nặng (nạp mã từ Google Play services) chạy ở
 * luồng nền.
 */
private suspend fun loadCast(context: Context): CastContext? {
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { waiting ->
            Looper.myQueue().addIdleHandler {
                if (waiting.isActive) waiting.resume(Unit)
                false
            }
        }
    }
    val status = withContext(Dispatchers.IO) { GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) }
    if (status != ConnectionResult.SUCCESS) return null
    return withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { waiting ->
            CastContext.getSharedInstance(context, Dispatchers.IO.asExecutor()).addOnCompleteListener { task ->
                if (!task.isSuccessful) Log.w("Speakers", "Google Cast did not start", task.exception)
                if (waiting.isActive) waiting.resume(if (task.isSuccessful) task.result else null)
            }
        }
    }
}
