package com.munmusic.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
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
import com.google.common.util.concurrent.MoreExecutors
import com.munmusic.app.MainActivity
import com.munmusic.app.MunMusicApp
import com.munmusic.app.R
import com.munmusic.app.cast.SpeakerPlayer
import com.munmusic.app.cast.SpeakerSession
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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

/**
 * Số bài hỏng liên tiếp trên loa trước khi dừng. Ít hơn trên điện thoại, vì khi loa không tới được điện thoại thì bài nào
 * cũng hỏng, và mỗi bài mất tới 20 giây.
 */
private const val SPEAKER_SKIPS = 5

/** Thời gian Media3 cần để tự lên foreground sau khi đã có hàng chờ, gồm cả lúc nó chờ xem nút phát có được bấm đúp. */
private const val SETTLE_MS = 1_000L

/** Giữ trình phát chạy khi app không còn trên màn hình. Thông báo và foreground do Media3 lo. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var session: MediaLibrarySession? = null
    private var queue: QueueKeeper? = null
    private var callback: SessionCallback? = null
    private var phone: ExoPlayer? = null
    private var speaker: SpeakerPlayer? = null
    private var speakerSession: SpeakerSession? = null
    private var lyrics: CarLyrics? = null

    /** [com.munmusic.app.library.Track.key] của các bài yêu thích; null khi database chưa trả lời hoặc đọc không được. */
    private var favorites: Set<String>? = null
    private var buttons = emptyList<CommandButton>()

    /** Đang giữ foreground thay cho Media3, xem [startEarly]. */
    private var early: Job? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as MunMusicApp).container
        val library = container.library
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
        val speaker = SpeakerPlayer(exo)
        val queuePlayer = QueuePlayer(speaker, exo)
        // Ngoài cùng, để chỉ phiên nhạc thấy lyric; hàng chờ và bản lưu của nó luôn giữ tên thật.
        val player = LyricPlayer(queuePlayer)
        phone = exo
        this.speaker = speaker
        waitForSpeakers()
        BalancedVolume(exo, container.loudness, scope)

        val skipper = BadTrackSkipper(queuePlayer, limit = { if (speaker.isCasting) SPEAKER_SKIPS else Int.MAX_VALUE }) { title, skipped ->
            val text = getString(if (skipped) R.string.track_skipped else R.string.track_failed, title)
            say(text)
            // Để xe cũng thấy. Chờ sang bài kế xong đã: khi trình phát còn lỗi thì Media3 chỉ gửi lỗi của trình phát.
            if (skipped) Handler(Looper.getMainLooper()).post { session?.sendError(SessionError(SessionError.ERROR_IO, text)) }
        }
        queuePlayer.addListener(skipper)
        speaker.onAudible = skipper::onTrackAudible
        exo.addAudioOffloadListener(skipper.offloadListener())
        exo.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onAudioPositionAdvancing(
                    eventTime: AnalyticsListener.EventTime,
                    playoutStartSystemTimeMs: Long,
                ) = skipper.onTrackAudible()
            },
        )

        val keeper = QueueKeeper(queuePlayer, container.savedQueue, library.index, scope)
        queue = keeper

        val settings = getSharedPreferences(CAR_SETTINGS, MODE_PRIVATE)
        val lyrics = CarLyrics(
            player, container.lyrics::load, carConnected(this),
            wasOn = settings.getBoolean(LYRICS_ON, false),
            saveOn = { settings.edit { putBoolean(LYRICS_ON, it) } },
            container.lyricCovers::draw,
            scope,
        )
        this.lyrics = lyrics
        val car = CarLibrary(library::awaitLoaded, container.collection, this, library.index, lyrics = lyrics.screen)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_channel)
                .build()
                .apply { setSmallIcon(R.drawable.ic_note) },
        )
        val sessionCallback = SessionCallback(scope, car, keeper, container.collection, lyrics)
        callback = sessionCallback
        buttons = controlButtons(this, player, favorites)
        session = MediaLibrarySession.Builder(this, player, sessionCallback)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setMediaButtonPreferences(buttons)
            .setBitmapLoader(RealCoverLoader(CacheBitmapLoader(DataSourceBitmapLoader.Builder(this).build())))
            .build()
        player.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.containsAny(*BUTTON_EVENTS)) showButtons(player)
                }
            },
        )
        scope.launch(Dispatchers.Main) {
            container.collection.knownFavoriteKeys.collect {
                favorites = it
                showButtons(player)
            }
        }
        scope.launch(Dispatchers.Main) {
            combine(lyrics.inCar, lyrics.isOn, ::Pair).collect { showButtons(player) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // Người dùng có thể bật quyền rồi lên xe luôn, không mở app.
        (application as MunMusicApp).container.checkAudioAccess()
        return session
    }

    /**
     * Service không tự nạp thư viện Cast, chỉ chờ: nó được nạp khi người nghe mở bảng chọn thiết bị, thường là giữa lúc đang
     * phát. Phiên điều khiển và nhạc đang phát không đổi khi nó tới.
     */
    private fun waitForSpeakers() {
        scope.launch(Dispatchers.Main) {
            val speakers = (application as MunMusicApp).container.speakers
            val cast = speakers.ready.filterNotNull().first()
            val speaker = speaker ?: return@launch
            speakerSession = SpeakerSession(this@PlaybackService, scope, cast, speakers, speaker, phone ?: return@launch) { say(getString(it)) }
        }
    }

    /** Hiện một câu trong app. */
    private fun say(text: String) {
        session?.setSessionExtras(PlaybackMessage(SystemClock.elapsedRealtimeNanos(), text).toExtras())
    }

    /** Mỗi lần gửi là cả thông báo và màn hình xe vẽ lại, nên chỉ gửi khi có gì đổi. */
    private fun showButtons(player: Player) {
        val now = controlButtons(this, player, favorites, lyrics?.run { isOn.value.takeIf { inCar.value } })
        if (now == buttons) return
        buttons = now
        session?.setMediaButtonPreferences(now)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Không hỏi isPlaybackOngoing: Media3 không bao giờ đổi nó về false, kể cả khi service đã rời foreground.
        if (intent != null && isPlayButton(intent)) startEarly()
        return super.onStartCommand(intent, flags, startId)
    }

    /**
     * Nút phát từ xe hay tai nghe khởi động service với lời hứa sẽ lên foreground trong vài giây, không thì Android làm
     * văng app. Media3 chỉ lên foreground khi nhạc bắt đầu, mà thư viện có thể cần tới 10 giây, hoặc không có gì để
     * phát. Nên lên foreground ngay; Media3 dùng cùng số thông báo nên sẽ thay thông báo này bằng của nó.
     */
    private fun startEarly() {
        try {
            startForeground(
                DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                loadingNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } catch (e: IllegalStateException) {
            // Không phải khởi động từ nền theo lối được phép, nên cũng không có lời hứa nào.
            Log.w("PlaybackService", "Could not start in the foreground", e)
            return
        }
        early?.cancel()
        early = scope.launch(Dispatchers.Main) {
            delay(SETTLE_MS)
            callback?.resuming?.first { it == 0 }
            delay(SETTLE_MS)
            while (session?.player?.isStartedByUser() == true) {
                triggerNotificationUpdate()
                delay(SETTLE_MS)
            }
            early = null
            leaveForeground()
        }
        // Media3 đang giữ foreground sẵn thì trả lại ngay thông báo của bài đang phát.
        triggerNotificationUpdate()
    }

    /**
     * Khi [startEarly] đang giữ foreground thì bỏ qua các lần cập nhật không cần foreground: Media3 sẽ rời foreground vì
     * chưa thấy hàng chờ, rồi phải xin lại từ nền, và Android 12 trở lên có thể từ chối. Lần đầu nó cần foreground là nó
     * nhận lấy việc này. Không dùng onUpdateNotification: sau lần gọi super đầu tiên Media3 luôn tự cập nhật.
     */
    override fun onUpdateNotificationAsync(session: MediaSession, startInForegroundRequired: Boolean): ListenableFuture<Void?> {
        // Đang nối loa thì giữ foreground cả khi tạm dừng: mất service là mất server mà loa đang tải nhạc.
        val required = startInForegroundRequired || speaker?.isCasting == true
        if (early != null) {
            if (!required || session.player.mediaItemCount == 0) return Futures.immediateVoidFuture()
            early?.cancel()
            early = null
        }
        return super.onUpdateNotificationAsync(session, required)
    }

    /** Không phát được: không có bài nào, hoặc đang có cuộc gọi. */
    private fun leaveForeground() {
        val player = session?.player ?: return
        if (player.mediaItemCount == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            // Media3 vẫn để lại ý định phát; bài thêm vào sau này không được tự phát.
            player.pause()
            stopSelf()
        } else {
            // Media3 thay "Loading" bằng bài đang tạm dừng và tự rời foreground.
            triggerNotificationUpdate()
        }
    }

    private fun loadingNotification(): Notification {
        val channel = NotificationChannel(
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return Notification.Builder(this, channel.id)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(getString(R.string.loading))
            .build()
    }

    override fun onDestroy() {
        queue?.save()
        queue = null
        callback = null
        speakerSession?.close()
        speakerSession = null
        lyrics = null
        speaker = null
        phone = null
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/** Đang phát hoặc sắp phát: lúc Media3 cần foreground. */
private fun Player.isStartedByUser() =
    playWhenReady && (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)

/** Các nút mà [androidx.media3.session.MediaButtonReceiver] khởi động service vì chúng. */
private val PLAY_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)

private fun isPlayButton(intent: Intent): Boolean =
    intent.action == Intent.ACTION_MEDIA_BUTTON &&
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)?.keyCode in PLAY_KEYS

private val BUTTON_EVENTS = intArrayOf(
    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
    Player.EVENT_REPEAT_MODE_CHANGED,
    Player.EVENT_MEDIA_ITEM_TRANSITION,
    Player.EVENT_TIMELINE_CHANGED,
)

private const val CAR_SETTINGS = "car"
private const val LYRICS_ON = "lyrics"

private const val LYRICS = "com.munmusic.app.LYRICS"
private const val SHUFFLE = "com.munmusic.app.SHUFFLE"
private const val REPEAT = "com.munmusic.app.REPEAT"
private const val FAVORITE = "com.munmusic.app.FAVORITE"

/** Lệnh riêng, không dùng lệnh có sẵn của trình phát: màn hình xe chỉ hiện nút mang lệnh riêng. */
private val BUTTON_COMMANDS = listOf(LYRICS, SHUFFLE, FAVORITE, REPEAT).associateWith { SessionCommand(it, Bundle.EMPTY) }

/**
 * Nút trên xe và trong thông báo, vẽ theo trạng thái lúc này của [player]. Thông báo của Android 13 trở lên chỉ có chỗ cho
 * hai nút đầu; trên xe các nút sau có thể nằm trong menu. Không có trái tim khi [favorites] là null: nút phải nói đúng sự thật.
 * [lyrics] null khi không nối xe: không có nút Lyrics.
 */
@OptIn(UnstableApi::class)
internal fun controlButtons(context: Context, player: Player, favorites: Set<String>?, lyrics: Boolean? = null): List<CommandButton> {
    fun button(command: String, icon: Int, name: Int, slot: Int, drawable: Int? = null) = CommandButton.Builder(icon)
        .apply { drawable?.let(::setCustomIconResId) }
        .setSessionCommand(BUTTON_COMMANDS.getValue(command))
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
    val current = player.currentMediaItem?.toTrack()
    val favorite = if (favorites != null && current?.key in favorites) {
        CommandButton.ICON_HEART_FILLED to R.string.favorite_on
    } else {
        CommandButton.ICON_HEART_UNFILLED to R.string.favorite_off
    }
    val heart = current?.takeIf { favorites != null }
        ?.let { button(FAVORITE, favorite.first, favorite.second, CommandButton.SLOT_FORWARD_SECONDARY) }
    val loop = button(REPEAT, repeat.first, repeat.second, CommandButton.SLOT_OVERFLOW)
    if (lyrics == null) {
        return listOfNotNull(button(SHUFFLE, shuffle.first, shuffle.second, CommandButton.SLOT_BACK_SECONDARY), heart, loop)
    }
    val (drawable, name) = if (lyrics) R.drawable.ic_lyrics to R.string.lyrics_on else R.drawable.ic_lyrics_off to R.string.lyrics_off
    return listOfNotNull(
        button(LYRICS, CommandButton.ICON_UNDEFINED, name, CommandButton.SLOT_BACK_SECONDARY, drawable),
        heart,
        button(SHUFFLE, shuffle.first, shuffle.second, CommandButton.SLOT_OVERFLOW),
        loop,
    )
}

/** Mọi thứ controller gửi tới đều không tin được. Yêu cầu sai thì trả lỗi, không ném ra ngoài và không đổi hàng chờ. */
@OptIn(UnstableApi::class)
internal class SessionCallback(
    private val scope: CoroutineScope,
    private val car: CarLibrary,
    private val queue: QueueKeeper,
    private val collection: CollectionRepository,
    private val lyrics: CarLyrics? = null,
    private val sendError: (MediaSession, ControllerInfo, SessionError) -> Unit = MediaSession::sendError,
) : MediaLibrarySession.Callback {

    private val _resuming = MutableStateFlow(0)

    /** Số yêu cầu phát tiếp chưa trả lời xong. */
    val resuming: StateFlow<Int> = _resuming.asStateFlow()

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
            .apply { BUTTON_COMMANDS.values.forEach(::add) }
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
            LYRICS -> lyrics?.toggle()
            FAVORITE -> return toggleFavorite(session, controller)
            else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun toggleFavorite(session: MediaSession, controller: ControllerInfo): ListenableFuture<SessionResult> {
        val track = session.player.currentMediaItem?.toTrack()
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        return scope.future {
            try {
                collection.toggleFavorite(track)
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PlaybackService", "Could not change a favorite", e)
                val error = car.changeFailed()
                sendError(session, controller, error)
                SessionResult(error)
            }
        }
    }

    /** Chạm một bài trong hàng chờ trên xe là muốn nghe nó, như trong app; Media3 chỉ chuyển bài, đang dừng thì vẫn dừng. */
    override fun onPlayerInteractionFinished(session: MediaSession, controllerInfo: ControllerInfo, playerCommands: Player.Commands) {
        if (playerCommands.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM) && isAndroidAuto(session, controllerInfo)) {
            Util.handlePlayButtonAction(session.player)
        }
    }

    /**
     * Trả ngay, không chờ thư viện: Media3 giữ luồng chính tới khi có câu trả lời này. Android Auto hỏi câu này khi nối
     * vào, nên đây là lúc đưa bài đang nghe dở lên màn hình xe.
     */
    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        if (isAndroidAuto(session, browser)) queue.showInCar()
        return Futures.immediateFuture(LibraryResult.ofItem(car.root, LIST_STYLE))
    }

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
        if (parentId != ROOT && isAndroidAuto(session, browser)) lyrics?.listOpened(parentId)
        watch(session, parentId)
        return super.onSubscribe(session, browser, parentId, params)
    }

    override fun onUnsubscribe(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
    ): ListenableFuture<LibraryResult<Void>> {
        if (isAndroidAuto(session, browser)) lyrics?.listClosed(parentId)
        return super.onUnsubscribe(session, browser, parentId)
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
        // Chạm một câu trong tab Lyrics: không đổi gì, và không phải lỗi để báo cho người lái.
        if (only != null && isLyricLine(only.mediaId)) throw UnsupportedOperationException("A lyric line")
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
    ): ListenableFuture<MediaItemsWithStartPosition> = resume(mediaSession, controller, isForPlayback).also {
        if (isForPlayback) {
            _resuming.update { n -> n + 1 }
            it.addListener({ _resuming.update { n -> n - 1 } }, MoreExecutors.directExecutor())
        }
    }

    private fun resume(session: MediaSession, controller: ControllerInfo, isForPlayback: Boolean) = scope.future {
        val index = car.index() ?: refuse(session, controller, explain = isForPlayback)
        val saved = queue.saved(index)
        if (!isForPlayback) {
            // Chỉ là hỏi bài nào sẽ phát, người dùng chưa bấm gì nên không báo lỗi.
            val next = saved?.let { it.items[it.index] }
                ?: allSongs(session, controller, explain = false).first().toMediaItem()
            return@future MediaItemsWithStartPosition(listOf(next), 0, saved?.positionMs ?: C.TIME_UNSET)
        }
        val items = saved?.items ?: allSongs(session, controller, explain = true).map { it.toMediaItem() }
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
        /** Mọi danh sách là hàng, không phải lưới. Tab, playlist và thư mục có icon vẽ nét nên cần chừa lề. */
        val LIST_STYLE: LibraryParams = LibraryParams.Builder().setExtras(
            Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM)
            },
        ).build()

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
