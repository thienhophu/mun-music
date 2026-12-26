package com.munmusic.app.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.MainActivity
import com.munmusic.app.MunMusicApp
import com.munmusic.app.R
import com.munmusic.app.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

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
    private var queue: QueueKeeper? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as MunMusicApp).container
        val library = container.library
        val car = CarLibrary(library::awaitLoaded, container.collection, this, library.index)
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

        val keeper = QueueKeeper(player, container.savedQueue, library.index, scope)
        queue = keeper

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_channel)
                .build()
                .apply { setSmallIcon(R.drawable.ic_note) },
        )
        session = MediaLibrarySession.Builder(this, player, SessionCallback(scope, car, keeper))
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setMediaButtonPreferences(modeButtons(this, player))
            .build()
        player.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) {
                        session?.setMediaButtonPreferences(modeButtons(this@PlaybackService, player))
                    }
                }
            },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // Người dùng có thể bật quyền rồi lên xe luôn, không mở app.
        (application as MunMusicApp).container.checkAudioAccess()
        return session
    }

    override fun onDestroy() {
        queue?.save()
        queue = null
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

private const val SHUFFLE = "com.munmusic.app.SHUFFLE"
private const val REPEAT = "com.munmusic.app.REPEAT"

/** Lệnh riêng, không dùng lệnh có sẵn của trình phát: màn hình xe chỉ hiện nút mang lệnh riêng. */
private val MODE_COMMANDS = listOf(SHUFFLE, REPEAT).map { SessionCommand(it, Bundle.EMPTY) }

/** Nút trộn bài và lặp lại trên xe và trong thông báo, vẽ theo trạng thái lúc này của [player]. */
@OptIn(UnstableApi::class)
internal fun modeButtons(context: Context, player: Player): List<CommandButton> {
    fun button(command: SessionCommand, icon: Int, name: Int, slot: Int) = CommandButton.Builder(icon)
        .setSessionCommand(command)
        .setDisplayName(context.getString(name))
        .setSlots(slot, CommandButton.SLOT_OVERFLOW)
        .build()

    val shuffle = if (player.shuffleModeEnabled) {
        CommandButton.ICON_SHUFFLE_ON to R.string.shuffle_on
    } else {
        CommandButton.ICON_SHUFFLE_OFF to R.string.shuffle_off
    }
    val repeat = when (player.repeatMode) {
        Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL to R.string.repeat_mode_all
        Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE to R.string.repeat_mode_one
        else -> CommandButton.ICON_REPEAT_OFF to R.string.repeat_mode_off
    }
    return listOf(
        button(MODE_COMMANDS[0], shuffle.first, shuffle.second, CommandButton.SLOT_BACK_SECONDARY),
        button(MODE_COMMANDS[1], repeat.first, repeat.second, CommandButton.SLOT_FORWARD_SECONDARY),
    )
}

/** Mọi thứ controller gửi tới đều không tin được. Yêu cầu sai thì trả lỗi, không ném ra ngoài và không đổi hàng chờ. */
@OptIn(UnstableApi::class)
internal class SessionCallback(
    private val scope: CoroutineScope,
    private val car: CarLibrary,
    private val queue: QueueKeeper,
    private val sendError: (MediaSession, ControllerInfo, SessionError) -> Unit = MediaSession::sendError,
) : MediaLibrarySession.Callback {

    /** Mỗi danh sách đang có người theo dõi một job, để báo khi nội dung đổi. */
    private val watches = ConcurrentHashMap<String, Job>()

    /**
     * Chỉ app này, nơi được hệ thống tin cậy (giao diện hệ thống, Bluetooth, app có quyền đọc thông báo) và Android
     * Auto được nối. Phía ngoài app không được đổi những thứ xe và tai nghe không cần, ví dụ cách chọn track,
     * vì nó tắt được audio offload.
     */
    override fun onConnect(session: MediaSession, controller: ControllerInfo): MediaSession.ConnectionResult {
        val own = controller.uid == Process.myUid()
        if (!own && !controller.isTrusted && !isAndroidAuto(session, controller)) {
            return MediaSession.ConnectionResult.reject()
        }
        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .apply { MODE_COMMANDS.forEach(::add) }
            .build()
        val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(
                if (own) playerCommands else playerCommands.buildUpon().removeAll(*NOT_FOR_OTHER_APPS).build(),
            )
            .build()
    }

    /**
     * Media3 chỉ so tên gói, nên phải xem tên đó đã được đối chiếu với uid chưa. Trước Android 13 Media3 không đối
     * chiếu được trên đường điều khiển kiểu cũ; nơi đó chỉ app đã qua được lúc mở thư viện mới tới được.
     */
    private fun isAndroidAuto(session: MediaSession, controller: ControllerInfo): Boolean {
        val cannotVerify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            controller.controllerVersion == ControllerInfo.LEGACY_CONTROLLER_VERSION
        return session.isAutoCompanionController(controller) && (controller.isPackageNameVerified || cannotVerify)
    }

    /** Mở app mà trình phát đang trống thì đưa hàng chờ lần trước về. Thông báo của Media3 cũng nối bằng uid của app này. */
    override fun onPostConnect(session: MediaSession, controller: ControllerInfo) {
        val app = controller.uid == Process.myUid() && !session.isMediaNotificationController(controller)
        if (app) queue.restoreIfEmpty()
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val player = session.player
        when (customCommand.customAction) {
            SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
            REPEAT -> player.repeatMode = nextRepeatMode(player.repeatMode)
            else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    /** Trả ngay, không chờ thư viện: Media3 giữ luồng chính tới khi có câu trả lời này. */
    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(car.root, null))

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        answer { car.item(mediaId)?.let { LibraryResult.ofItem(it, null) } }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        answer {
            val rows = if (browser.wantsOneParcel(pageSize)) car.childrenInOneParcel(parentId) else car.children(parentId, page, pageSize)
            rows?.let { LibraryResult.ofItemList(it, params) }
        }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = answer {
        car.searchCount(query)?.let {
            session.notifySearchResultChanged(browser, query, it, params)
            LibraryResult.ofVoid(params)
        }
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        answer {
            val rows = if (browser.wantsOneParcel(pageSize)) car.searchResultsInOneParcel(query) else car.searchResults(query, page, pageSize)
            rows?.let { LibraryResult.ofItemList(it, params) }
        }

    override fun onSubscribe(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        watch(session, parentId)
        return super.onSubscribe(session, browser, parentId, params)
    }

    /**
     * Báo cho nơi đang mở [parentId] mỗi khi nội dung của nó đổi; hết người mở thì thôi. Mọi thay đổi của [watches]
     * đi qua compute, để người vừa mở không bị gắn vào một job sắp dừng.
     */
    private fun watch(session: MediaLibrarySession, parentId: String) {
        val job = watches.compute(parentId) { _, running ->
            running?.takeIf { it.isActive } ?: scope.launch(start = CoroutineStart.LAZY) {
                try {
                    car.changesOf(parentId).collect { count ->
                        val watched = watches.computeIfPresent(parentId) { _, job ->
                            job.takeIf { session.getSubscribedControllers(parentId).isNotEmpty() }
                        }
                        if (watched == null) cancel() else session.notifyChildrenChanged(parentId, count, null)
                    }
                    watches.remove(parentId, coroutineContext.job)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("PlaybackService", "Stopped watching a list", e)
                }
            }
        }
        job?.start()
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future { resolve(mediaSession, controller, mediaItems, C.INDEX_UNSET).items }

    /** Một bài chọn trên xe, hoặc một câu nói, thì thành cả danh sách; hàng chờ do app gửi thì giữ nguyên. */
    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        val only = mediaItems.singleOrNull()
        val query = only?.requestMetadata?.searchQuery
        val picked = when {
            only == null || only.mediaId.toLongOrNull() != null -> null
            query != null -> car.queueForSearch(query) ?: refuse(mediaSession, controller)
            else -> car.queueFor(only.mediaId) ?: refuse(mediaSession, controller, only.mediaId)
        }
        if (picked != null) {
            MediaItemsWithStartPosition(picked.tracks.map { it.toMediaItem() }, picked.startIndex, startPositionMs)
        } else {
            val queue = resolve(mediaSession, controller, mediaItems, startIndex)
            MediaItemsWithStartPosition(queue.items, queue.startIndex, startPositionMs)
        }
    }

    /**
     * Bấm phát khi hàng chờ còn trống, ví dụ vừa lên xe: hàng chờ lần trước, đúng chỗ đang nghe. Không có thì mọi bài, từ
     * bài đầu. Thư viện chưa đọc xong thì từ chối: chưa biết hàng chờ cũ còn gì, mà phát mọi bài sẽ ghi đè lên nó.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        val index = car.index() ?: refuse(mediaSession, controller, explain = isForPlayback)
        val saved = queue.saved(index)
        if (!isForPlayback) {
            // Chỉ là hỏi bài nào sẽ phát, người dùng chưa bấm gì nên không báo lỗi.
            val next = saved?.let { it.items[it.index] }
                ?: allSongs(mediaSession, controller, explain = false).first().toMediaItem()
            return@future MediaItemsWithStartPosition(listOf(next), 0, saved?.positionMs ?: C.TIME_UNSET)
        }
        val items = saved?.items ?: allSongs(mediaSession, controller, explain = true).map { it.toMediaItem() }
        withContext(Dispatchers.Main) { queue.resuming(saved) }
        MediaItemsWithStartPosition(items, saved?.index ?: 0, saved?.positionMs ?: C.TIME_UNSET)
    }

    private suspend fun allSongs(session: MediaSession, controller: ControllerInfo, explain: Boolean): List<Track> =
        car.queueForSearch("")?.tracks ?: refuse(session, controller, explain = explain)

    /** Không còn bài nào hợp lệ thì báo lỗi, để hàng chờ đang phát được giữ nguyên. */
    private suspend fun resolve(
        session: MediaSession,
        controller: ControllerInfo,
        items: List<MediaItem>,
        startIndex: Int,
    ): ResolvedQueue {
        val index = car.index() ?: refuse(session, controller)
        val queue = resolveQueue(items, startIndex, index::track)
        if (queue.items.isEmpty() && items.isNotEmpty()) refuse(session, controller, items.first().mediaId)
        return queue
    }

    /**
     * Từ chối và nói lý do trên màn hình xe: Media3 bỏ qua lỗi của future trên đường nối kiểu cũ, người lái sẽ không
     * thấy gì. Lỗi này không làm bài đang phát bị coi là hỏng. App này tự báo lỗi của mình. Log không ghi câu nói hay
     * tên bài.
     */
    private suspend fun refuse(
        session: MediaSession,
        controller: ControllerInfo,
        mediaId: String? = null,
        explain: Boolean = true,
    ): Nothing {
        val reason = car.whyNothingPlays(mediaId)
        Log.i("PlaybackService", "Refused a request: ${reason.message}")
        if (explain && controller.uid != Process.myUid()) sendError(session, controller, reason)
        throw UnsupportedOperationException(reason.message)
    }

    /** null từ [block] nghĩa là id, câu tìm hay số trang không hợp lệ. */
    private fun <T : Any> answer(block: suspend () -> LibraryResult<T>?): ListenableFuture<LibraryResult<T>> =
        scope.future {
            try {
                block() ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PlaybackService", "Could not answer a browser", e)
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }

    /** Nối kiểu cũ và không xin theo trang, như Android Auto: cả danh sách đi trong một gói. */
    private fun ControllerInfo.wantsOneParcel(pageSize: Int) =
        controllerVersion == ControllerInfo.LEGACY_CONTROLLER_VERSION && pageSize == Int.MAX_VALUE

    private companion object {
        val NOT_FOR_OTHER_APPS = intArrayOf(
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_PLAYLIST_METADATA,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
    }
}
