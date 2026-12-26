package com.munmusic.app.cast

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.cast.CastPlayer
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.munmusic.app.library.Track
import com.munmusic.app.playback.toTrack

/** Số bài gửi sang loa mỗi lần. Một lệnh Cast chứa tối đa 64 KB, nên không gửi được cả hàng chờ. */
internal const val SPEAKER_WINDOW = 20

/** Loa còn ít bài hơn mức này phía sau bài đang phát thì gửi thêm. */
private const val TOP_UP_BELOW = 10

/** Loa im lặng lâu hơn mức này thì coi như bài không phát được. Lúc tạm dừng thì không đếm. */
internal const val SPEAKER_TIMEOUT_MS = 20_000L

/** Loa đã báo là đang tải bài: chờ lâu hơn, vì WiFi yếu vẫn có thể phát được. */
private const val LOADING_TIMEOUT_MS = 60_000L

/** Lựa chọn của người nghe chỉ có giá trị cho lần rời loa trong khoảng này. */
private const val LEAVING_MS = 10_000L

/** Thời gian để loa thứ hai kết nối xong mà vẫn phát tiếp. */
private const val NEXT_SPEAKER_MS = 30_000L

/** Một bài hỏng thường được loa báo vài lần liền nhau; lần sau không được tính cho bài kế tiếp vừa gửi. */
private const val REPEATED_ERROR_MS = 500L

/** Bị báo hỏng sát bài trước, nên chưa rõ là lỗi của bài nào: chờ thêm chừng này. */
private const val DOUBT_MS = 5_000L

/**
 * Trình phát của cả app: chạy trên điện thoại ([phone]) hoặc trên loa Google, mà nơi điều khiển không phải biết đang ở đâu.
 *
 * [phone] luôn giữ hàng chờ, thứ tự trộn và chế độ lặp, kể cả khi loa đang phát. Loa chỉ nhận [SPEAKER_WINDOW] bài kế
 * tiếp theo đúng thứ tự sẽ phát, và được gửi thêm khi gần hết. Lý do: một lệnh Cast không chứa nổi hàng nghìn bài, và
 * trình phát Cast của Media3 không trộn bài được. Nhờ vậy hàng chờ đã lưu không bao giờ bị thay bằng phần nằm trên loa.
 *
 * Trước [attach] thì chỉ có điện thoại. Mọi hàm gọi trên luồng chính, trừ [track].
 */
@UnstableApi
internal class SpeakerPlayer(
    private val phone: ExoPlayer,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : ForwardingSimpleBasePlayer(phone) {
    private enum class Phase {
        /** Đang gửi bài, hoặc loa đang mở nó. */
        LOADING,

        /** Loa đang giữ bài hiện tại; trạng thái phát lấy từ loa. */
        LOADED,

        /** Hết hàng chờ. */
        ENDED,

        /** Chưa có gì trên loa; chờ prepare. */
        STOPPED,
        FAILED,
    }

    /** Vì sao sắp rời loa. */
    enum class Leaving {
        /** Người nghe chọn điện thoại: lý do duy nhất làm điện thoại tự phát. */
        PHONE,

        /** Người nghe chọn loa khác. */
        OTHER_SPEAKER,

        /** App tự ngắt, ví dụ vì mất WiFi. */
        GIVE_UP,
    }

    /** Một bài đã gửi. [uid] là chỗ của nó trong hàng chờ của [phone]; [address] là của riêng lần gửi này. */
    private class Sent(val address: String, val uid: Any)

    /** Gọi khi bắt đầu hoặc thôi phát ra loa. */
    var onCasting: (Boolean) -> Unit = {}

    /** Gọi sau [onCasting] khi rời loa mà không ai chọn điều đó. */
    var onLost: () -> Unit = {}

    /** Gọi khi loa thật sự đang phát một bài. */
    var onAudible: () -> Unit = {}

    /** Gọi khi app khác giành trình phát trên loa. */
    var onTaken: () -> Unit = {}

    var isCasting = false
        private set

    /** App khác đang dùng trình phát trên loa. Từ đó tới khi người nghe bấm phát, không gửi gì cho loa. */
    var isTaken = false
        private set

    /**
     * Không có nó thì mọi lần rời loa đều tạm dừng: không bao giờ tự phát ra loa ngoài. Nó không phải một công tắc bật rồi
     * chờ tắt: tự hết hạn sau [LEAVING_MS], chỉ đặt được khi đang ở loa, và mất đi ở mỗi lần nối hoặc rời loa.
     */
    private var leaving: Leaving? = null
    private var leavingAtMs = 0L

    /** Tới lúc này, loa kế tiếp vừa nối thì phát tiếp luôn. */
    private var goesOnUntilMs = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val scratch = Timeline.Window()

    private var phase = Phase.STOPPED
    private var error: PlaybackException? = null
    private var wantsToPlay = false

    /** Vị trí trong bài hiện tại khi loa chưa cho biết gì. */
    private var positionMs = 0L

    /** Lúc ghi [positionMs] nếu khi đó loa đang phát, để biết giờ đã tới đâu mà không cần hỏi loa. */
    private var playingSinceMs: Long? = null

    /** Các địa chỉ gốc đã dùng trong lần nối này. Địa chỉ khác là nhạc của app khác. */
    private val bases = mutableSetOf<String>()

    /** Địa chỉ loa đang giữ theo báo cáo mới nhất, null khi rảnh. */
    private var held: String? = null

    /** Địa chỉ gốc của [SpeakerServer], null khi server chưa chạy. */
    private var base: String? = null

    private var sent = emptyList<Sent>()

    /** Bài trong [sent] mà loa đang phát. */
    private var at = 0
    private var isSent = false
    private var failedAtMs = -REPEATED_ERROR_MS
    private var lastSerial = 0L

    /** Chỗ của bài hiện tại, để biết nó vừa bị thay hoặc bị bỏ khỏi hàng chờ. */
    private var currentUid: Any? = null

    @Volatile private var inQueue = emptyMap<String, MediaItem>()

    private val sendLater = Runnable(::send)
    private val giveUp = Runnable(::timeOut)

    /** Hạn của [giveUp] đang chờ, 0 khi không chờ. */
    private var limitMs = 0L
    private var isAttaching = false

    init {
        phone.addListener(
            object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (isCasting && reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) queueEdited()
                }

                override fun onRepeatModeChanged(repeatMode: Int) = orderChanged()
                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = orderChanged()
            },
        )
    }

    /** Dùng [cast] từ đây: một [CastPlayer] dựng trên [phone], với [transfer] là nơi chuyển trạng thái. */
    fun attach(cast: Player) {
        isAttaching = true
        setPlayer(cast)
        isAttaching = false
        cast.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = follow()
            },
        )
        // Đã có phiên Cast từ trước: Media3 bắt đầu ngay ở loa mà không gọi [transfer].
        if (cast.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE && !isCasting) {
            toSpeaker()
            phone.stop()
            invalidateState()
        }
    }

    /** Sắp rời loa vì [how]. */
    fun leave(how: Leaving) {
        if (!isCasting) return
        leaving = how
        leavingAtMs = clock()
    }

    /** Hệ thống đang chuyển về điện thoại. Có thể là do chính app ngắt loa, và khi đó không phải người nghe chọn. */
    fun systemMovesToPhone() {
        if (leaving != Leaving.GIVE_UP) leave(Leaving.PHONE)
    }

    /**
     * Phiên đã kết thúc với mã [error]. Người nghe chọn thì mã luôn là 0; mã khác nghĩa là loa tự mất, và khi đó không được
     * phát trên điện thoại dù hệ thống vừa chuyển về đó.
     */
    fun sessionEnded(error: Int) {
        if (error != 0 && leaving == Leaving.PHONE) leaving = null
    }

    /** Việc chuyển đi không thành. */
    fun stays() {
        leaving = null
        goesOnUntilMs = 0
    }

    /** Gọi khi phiên Cast vừa có hoặc vừa mất, trước khi [CastPlayer] đổi trình phát. */
    val transfer = CastPlayer.TransferCallback { _, to -> if (to === phone) toPhone() else toSpeaker() }

    /** Bài [id] nếu nó đang trong hàng chờ; loa chỉ được tải những bài này. Gọi từ luồng nào cũng được. */
    fun track(id: Long): Track? = inQueue[id.toString()]?.toTrack()

    /** Server vừa chạy ở [base], có thể là địa chỉ mới; null khi vừa dừng. */
    fun serverChanged(base: String?) {
        this.base = base
        if (!isCasting || base == null) return
        bases += base
        if (phase == Phase.LOADED) remember(player.currentPosition)
        if (phase == Phase.LOADED || phase == Phase.LOADING) load()
        invalidateState()
    }

    /** Loa đang giữ bài ở [address], của ta hoặc của app khác; null khi rảnh. Gọi trước khi [player] biết. */
    fun speakerHolds(address: String?) {
        if (!isCasting) return
        val wasOurs = held?.let { old -> sent.any { it.address == old } } == true
        held = address
        when {
            !isTheirs(address) -> return
            // Lúc vừa nối, loa có thể còn giữ nhạc của app khác; ta đang thay nó. Chỉ khi đã thấy bài của ta mới là bị giành.
            phase == Phase.LOADED || phase == Phase.LOADING && isSent && wasOurs -> taken()
            !isActive -> {
                isTaken = true
                wantsToPlay = false
                invalidateState()
            }
        }
    }

    private fun isTheirs(address: String?) = address != null && bases.none { address.startsWith("$it/") }

    /** App khác đã giành loa: dừng ở chỗ đang nghe, và không đụng tới nhạc của họ. */
    private fun taken() {
        remember(lastPlace())
        phase = Phase.STOPPED
        isTaken = true
        wantsToPlay = false
        watch()
        invalidateState()
        onTaken()
    }

    /** Chỗ đang nghe. Không hỏi loa, vì lúc này loa có thể đã trả lời về nhạc của app khác. */
    private fun lastPlace(): Long {
        val since = playingSinceMs ?: return positionMs
        val length = phone.currentMediaItem?.mediaMetadata?.durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE
        return (positionMs + clock() - since).coerceAtMost(length)
    }

    /**
     * Loa báo về bài ở [address]: sang bài đó nếu chưa sang. false khi báo cáo không nói về những bài đang gửi, ví dụ bài
     * vừa bị thay, hay nhạc của app khác.
     */
    private fun settle(address: String?): Boolean {
        if (address == null) return true
        if (isTheirs(address)) {
            if (phase == Phase.LOADED) taken()
            return false
        }
        val slot = sent.indexOfFirst { it.address == address }
        return slot >= 0 && (slot == at || goTo(slot))
    }

    /** Loa báo không phát được bài ở [address], null khi không rõ là bài nào. */
    fun speakerFailed(address: String? = null) {
        if (!isCasting || phase != Phase.LOADED && !(phase == Phase.LOADING && isSent) || !settle(address)) return
        if (address != null || phase == Phase.LOADED || clock() - failedAtMs > REPEATED_ERROR_MS) return fail()
        giveUpAfter(DOUBT_MS)
    }

    /** Loa đã phát hết những bài nó có. */
    fun speakerFinished(address: String? = null) {
        if (phase != Phase.LOADED || !settle(address)) return
        val next = upcoming(1).firstOrNull()
        if (next != null) {
            phone.seekToDefaultPosition(next)
            remember(0)
            load()
        } else {
            phase = Phase.ENDED
            remember(phone.currentMediaItem?.mediaMetadata?.durationMs ?: 0)
            watch()
        }
        invalidateState()
    }

    /** Có người bảo loa dừng hẳn, ví dụ bằng giọng nói. Phiên vẫn còn; bấm phát thì gửi lại từ [positionMs]. */
    fun speakerStopped(address: String? = null) {
        if (phase != Phase.LOADED || !settle(address)) return
        remember(lastPlace())
        phase = Phase.STOPPED
        wantsToPlay = false
        watch()
        invalidateState()
    }

    private val isActive get() = phase == Phase.LOADED || phase == Phase.LOADING

    private fun toSpeaker() {
        val idle = phone.playbackState == Player.STATE_IDLE
        val ended = phone.playbackState == Player.STATE_ENDED
        wantsToPlay = phone.playWhenReady && !idle && !ended || clock() < goesOnUntilMs
        forgetConnection()
        phone.pause()
        isCasting = true
        listQueue()
        remember(phone.currentPosition)
        when {
            phone.mediaItemCount == 0 -> phase = Phase.STOPPED
            ended -> phase = Phase.ENDED
            else -> load()
        }
        onCasting(true)
    }

    private fun toPhone() {
        val position = when (phase) {
            Phase.LOADED -> player.currentPosition
            Phase.ENDED -> 0
            else -> positionMs
        }
        if (phone.mediaItemCount > 0) phone.seekTo(phone.currentMediaItemIndex, position)
        val reason = leaving?.takeIf { clock() - leavingAtMs <= LEAVING_MS }
        val wasPlaying = wantsToPlay && isActive
        val resume = reason == Leaving.PHONE && wasPlaying
        forgetConnection()
        if (reason == Leaving.OTHER_SPEAKER && wasPlaying) goesOnUntilMs = clock() + NEXT_SPEAKER_MS
        phone.playWhenReady = resume
        isCasting = false
        // Tới khi CastPlayer đổi xong, trạng thái vẫn lấy từ đây, không lấy phần hàng chờ còn trên loa.
        wantsToPlay = resume
        remember(position)
        phase = if (phone.mediaItemCount > 0) Phase.LOADING else Phase.STOPPED
        error = null
        base = null
        sent = emptyList()
        isSent = false
        inQueue = emptyMap()
        handler.removeCallbacksAndMessages(null)
        limitMs = 0
        onCasting(false)
        if (reason == null) onLost()
    }

    /** Mọi thứ chỉ có nghĩa trong một lần nối. */
    private fun forgetConnection() {
        leaving = null
        goesOnUntilMs = 0
        isTaken = false
        held = null
        bases.clear()
        base?.let(bases::add)
    }

    /** Ghi nhớ bài hiện tại của [phone] và vị trí trong nó. */
    private fun remember(positionMs: Long) {
        this.positionMs = positionMs
        playingSinceMs = null
        currentUid = if (phone.mediaItemCount == 0) null else uidAt(phone.currentMediaItemIndex)
    }

    private fun listQueue() {
        inQueue = (0 until phone.mediaItemCount).map(phone::getMediaItemAt).associateBy { it.mediaId }
    }

    private fun queueEdited() {
        listQueue()
        val wasEmpty = currentUid == null
        val uid = if (phone.mediaItemCount == 0) null else uidAt(phone.currentMediaItemIndex)
        when {
            uid == null -> {
                if (isActive) {
                    phase = Phase.ENDED
                    player.stop()
                }
                sent = emptyList()
                remember(0)
                watch()
            }
            uid != currentUid -> {
                remember(phone.currentPosition)
                if (isActive || wasEmpty && phase == Phase.ENDED) load()
            }
            else -> orderChanged()
        }
        invalidateState()
    }

    private fun orderChanged() {
        if (isCasting && phase == Phase.LOADED) postSend()
    }

    /** Gửi bài hiện tại từ [positionMs]. Gửi ở lượt sau, vì một thao tác có thể đổi hàng chờ rồi mới đổi thứ tự trộn. */
    private fun load() {
        error = null
        isSent = false
        sent = emptyList()
        giveUpAfter(0)
        if (isTaken && !wantsToPlay) {
            // Loa đang phát nhạc của app khác: chỉ giành lại khi người nghe bấm phát.
            phase = Phase.STOPPED
            return
        }
        isTaken = false
        phase = Phase.LOADING
        watch()
        postSend()
    }

    private fun postSend() {
        handler.removeCallbacks(sendLater)
        handler.post(sendLater)
    }

    private fun send() {
        val base = base ?: return
        if (!isCasting) return
        if (phase == Phase.LOADED) return fixTail(base)
        if (phase != Phase.LOADING || isSent || phone.mediaItemCount == 0) return
        val songs = listOf(phone.currentMediaItemIndex) + upcoming(SPEAKER_WINDOW - 1)
        val items = songs.map { speakerItem(it, base) }
        sent = songs.zip(items, ::sentAs)
        at = 0
        isSent = true
        // Trước khi gửi: Media3 lấy giá trị này để biết loa có phát ngay không.
        player.playWhenReady = wantsToPlay
        player.setMediaItems(items, 0, positionMs)
    }

    private fun speakerItem(index: Int, base: String) = phone.getMediaItemAt(index).toTrack().toSpeakerItem(base, ++lastSerial)

    private fun sentAs(index: Int, item: MediaItem) = Sent(checkNotNull(addressOf(item)), uidAt(index))

    private fun addressOf(item: MediaItem?) = item?.localConfiguration?.uri?.toString()

    /**
     * Làm cho phần phía sau bài đang phát trên loa khớp với hàng chờ, không động tới bài đang phát. Danh sách bài của loa
     * về trễ; chưa khớp số bài thì để lần sau, và [follow] vẫn chặn được nếu loa kịp sang nhầm bài.
     */
    private fun fixTail(base: String) {
        val wanted = upcoming(SPEAKER_WINDOW - 1)
        val tail = sent.drop(at + 1)
        val same = tail.zip(wanted).takeWhile { (slot, song) -> slot.uid == uidAt(song) }.size
        val isWrong = same < tail.size
        if (!isWrong && same >= minOf(TOP_UP_BELOW, wanted.size)) return
        if (player.mediaItemCount - player.currentMediaItemIndex - 1 != tail.size) return
        if (isWrong) {
            val first = player.currentMediaItemIndex + 1 + same
            player.removeMediaItems(first, player.mediaItemCount)
        }
        val more = wanted.drop(same)
        val items = more.map { speakerItem(it, base) }
        sent = sent.take(at + 1 + same) + more.zip(items, ::sentAs)
        if (items.isNotEmpty()) player.addMediaItems(items)
    }

    /** Loa vừa báo gì đó: theo nó sang bài mới, và gửi thêm bài. */
    private fun follow() {
        if (!isCasting) return
        if (!isActive) return silence()
        if (phase == Phase.LOADING && !isSent) return
        val slot = slotOnSpeaker()
        if (slot == null || phase == Phase.LOADING && player.playbackState != Player.STATE_READY) return watch()
        if (phase == Phase.LOADING) {
            phase = Phase.LOADED
            // Vừa bấm phát hoặc dừng trong lúc loa còn đang mở bài.
            if (player.playWhenReady != wantsToPlay) player.playWhenReady = wantsToPlay
        } else if (player.playbackState == Player.STATE_READY) {
            // Chỉ tin lúc này: khi loa tải thêm, ví dụ vừa tua, Media3 báo là đang phát dù đang tạm dừng.
            wantsToPlay = player.playWhenReady
        }
        if (slot != at && !goTo(slot)) return
        val isPlaying = player.playbackState == Player.STATE_READY && player.playWhenReady
        remember(player.currentPosition)
        if (isPlaying) {
            playingSinceMs = clock()
            onAudible()
        }
        watch()
        // Chỉ gửi thêm khi loa mở được bài, để cả hàng chờ hỏng thì không chạy mãi.
        if (player.playbackState == Player.STATE_READY) postSend()
        invalidateState()
    }

    /** Loa đã sang bài ở [slot]. false khi bài đó không còn đúng: hàng chờ đổi mà chưa kịp báo cho loa, nên gửi lại. */
    private fun goTo(slot: Int): Boolean {
        val expected = upcoming(1).firstOrNull()
        val index = indexOf(sent[slot].uid)
        val isRight = index != null && (slot != at + 1 || index == expected)
        val next = if (isRight) index else expected
        next?.let(phone::seekToDefaultPosition)
        remember(0)
        if (isRight) at = slot else load()
        invalidateState()
        return isRight
    }

    /**
     * Đã thôi phát mà loa còn phát bài của ta: bảo nó dừng. Không chỉ một lần, vì lệnh dừng tới lúc loa còn đang mở bài thì
     * bị bỏ qua. Nhạc của app khác thì để yên.
     */
    private fun silence() {
        if (!isCasting || isActive || isTheirs(held)) return
        val address = addressOf(player.currentMediaItem) ?: return
        if (!isTheirs(address) && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED) player.stop()
    }

    /** Hẹn giờ bỏ cuộc trong lúc chờ loa; loa phát được, hoặc đang tạm dừng, thì hủy. */
    private fun watch() {
        val isWaiting = isCasting && isActive && wantsToPlay &&
            (phase == Phase.LOADING || player.playbackState != Player.STATE_READY)
        val isSeenLoading = isSent && player.playbackState == Player.STATE_BUFFERING && slotOnSpeaker() != null
        val limit = if (!isWaiting) 0 else if (isSeenLoading) LOADING_TIMEOUT_MS else SPEAKER_TIMEOUT_MS
        if (limit != limitMs) giveUpAfter(limit)
    }

    private fun giveUpAfter(ms: Long) {
        limitMs = ms
        handler.removeCallbacks(giveUp)
        if (ms > 0) handler.postDelayed(giveUp, ms)
    }

    private fun timeOut() {
        limitMs = 0
        if (isTheirs(held)) taken() else fail()
    }

    private fun fail() {
        if (!isCasting) return
        giveUpAfter(0)
        phase = Phase.FAILED
        failedAtMs = clock()
        remember(0)
        error = PlaybackException("The speaker could not play this song", null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
        invalidateState()
        // Tới đây nơi nghe lỗi đã sang bài khác, hoặc đã quyết định dừng. Dừng thì loa cũng phải im.
        handler.post { if (isCasting && phase == Phase.FAILED && !isTheirs(held)) player.stop() }
    }

    /** Các bài kế tiếp theo thứ tự sẽ phát, gồm cả lặp lại, tối đa [count]. */
    private fun upcoming(count: Int): List<Int> = buildList {
        val timeline = phone.currentTimeline
        if (timeline.isEmpty) return@buildList
        var index = phone.currentMediaItemIndex
        while (size < count) {
            index = timeline.getNextWindowIndex(index, phone.repeatMode, phone.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) break
            add(index)
        }
    }

    private fun uidAt(index: Int): Any = phone.currentTimeline.getWindow(index, scratch).uid

    private fun indexOf(uid: Any): Int? {
        val current = phone.currentMediaItemIndex
        if (current < phone.mediaItemCount && uidAt(current) == uid) return current
        return (0 until phone.mediaItemCount).firstOrNull { uidAt(it) == uid }
    }

    private fun slotOnSpeaker(): Int? {
        val address = addressOf(player.currentMediaItem) ?: return null
        return sent.indexOfFirst { it.address == address }.takeIf { it >= 0 }
    }

    private var lengths: KnownLengths? = null

    /** Dùng lại khi hàng chờ không đổi: SimpleBasePlayer so cả hàng chờ khi thấy một đối tượng khác. */
    private fun queue(): Timeline {
        val timeline = phone.currentTimeline
        if (timeline.isEmpty) return timeline
        return lengths?.takeIf { it.of === timeline } ?: KnownLengths(timeline).also { lengths = it }
    }

    override fun getState(): State {
        val state = super.getState()
        val onSpeaker = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        // Media3 báo một lần nhảy vị trí mỗi khi đổi trình phát bên dưới, dù ở đây vẫn là trình phát của điện thoại.
        if (!isCasting && !onSpeaker) return if (isAttaching) state.buildUpon().clearPositionDiscontinuity().build() else state

        val queue = queue()
        val slot = if (phase == Phase.LOADED) slotOnSpeaker() else null
        val index = slot?.let { indexOf(sent[it].uid) } ?: phone.currentMediaItemIndex
        val position = if (slot != null) state.contentPositionMsSupplier else PositionSupplier.getConstant(positionMs)
        val isLive = slot != null && state.playbackState != Player.STATE_IDLE
        return state.buildUpon()
            .setPlaylist(queue, Tracks.EMPTY, if (queue.isEmpty) null else phone.getMediaItemAt(index).mediaMetadata)
            .setCurrentMediaItemIndex(if (queue.isEmpty) C.INDEX_UNSET else index)
            .setPlaybackState(
                when (phase) {
                    Phase.LOADED -> if (isLive) state.playbackState else Player.STATE_BUFFERING
                    Phase.LOADING -> Player.STATE_BUFFERING
                    Phase.ENDED -> Player.STATE_ENDED
                    Phase.STOPPED, Phase.FAILED -> Player.STATE_IDLE
                },
            )
            .setPlayWhenReady(
                // Xem [follow]: chỉ khi loa đã sẵn sàng thì giá trị này mới đúng.
                if (isLive && state.playbackState == Player.STATE_READY) state.playWhenReady else wantsToPlay,
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            .setPlayerError(error)
            .setIsLoading(false)
            .setRepeatMode(phone.repeatMode)
            .setShuffleModeEnabled(phone.shuffleModeEnabled)
            .setTrackSelectionParameters(phone.trackSelectionParameters)
            .setContentPositionMs(position)
            .setContentBufferedPositionMs(position)
            .setTotalBufferedDurationMs(PositionSupplier.ZERO)
            // Media3 tính vị trí nhảy theo danh sách của loa; ở đây tính theo hàng chờ của điện thoại.
            .clearPositionDiscontinuity()
            .setAvailableCommands(commands(state.availableCommands))
            .build()
    }

    /** Mọi việc với hàng chờ làm được như trên điện thoại; âm lượng là của loa. */
    private fun commands(speaker: Player.Commands): Player.Commands {
        val all = phone.availableCommands.buildUpon().removeAll(*NOT_ON_SPEAKER)
            .addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, phone.mediaItemCount > 0)
        for (command in VOLUME) all.addIf(command, speaker.contains(command))
        return all.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!isCasting) return super.handleSetPlayWhenReady(playWhenReady)
        wantsToPlay = playWhenReady
        if (playWhenReady && isTaken && phone.mediaItemCount > 0) {
            load()
            return done()
        }
        if (phase == Phase.LOADED || phase == Phase.LOADING && isSent) player.playWhenReady = playWhenReady
        watch()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (!isCasting) return super.handlePrepare()
        if (phase == Phase.STOPPED || phase == Phase.FAILED) {
            error = null
            if (phone.mediaItemCount > 0) load() else phase = Phase.ENDED
        }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        if (!isCasting) return super.handleStop()
        if (phase == Phase.LOADED) remember(player.currentPosition)
        if (isActive) player.stop()
        phase = Phase.STOPPED
        error = null
        watch()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex >= phone.mediaItemCount) return done()
        val position = if (positionMs == C.TIME_UNSET) 0 else positionMs
        val isSameSong = mediaItemIndex == phone.currentMediaItemIndex
        phone.seekTo(mediaItemIndex, position)
        remember(position)
        if (phase == Phase.LOADED && isSameSong && slotOnSpeaker() != null) {
            player.seekTo(position)
        } else if (isActive || phase == Phase.ENDED) {
            load()
        }
        return done()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        if (!isCasting) return super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
        if (startIndex == C.INDEX_UNSET) phone.setMediaItems(mediaItems) else phone.setMediaItems(mediaItems, startIndex, startPositionMs)
        if (phase == Phase.ENDED && mediaItems.isNotEmpty()) load()
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (!isCasting) return super.handleAddMediaItems(index, mediaItems)
        phone.addMediaItems(index, mediaItems)
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
        phone.moveMediaItems(fromIndex, toIndex, newIndex)
        return done()
    }

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (!isCasting) return super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems)
        phone.replaceMediaItems(fromIndex, toIndex, mediaItems)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleRemoveMediaItems(fromIndex, toIndex)
        phone.removeMediaItems(fromIndex, toIndex)
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (!isCasting) return super.handleSetRepeatMode(repeatMode)
        phone.repeatMode = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (!isCasting) return super.handleSetShuffleModeEnabled(shuffleModeEnabled)
        phone.shuffleModeEnabled = shuffleModeEnabled
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacksAndMessages(null)
        return super.handleRelease()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private companion object {
        val VOLUME = intArrayOf(
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
        val NOT_ON_SPEAKER = VOLUME + intArrayOf(
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SET_VOLUME,
        )
    }
}

/** Hàng chờ của [of] với độ dài lấy từ thư viện: khi loa phát, ExoPlayer không mở file nên không biết. */
@UnstableApi
private class KnownLengths(val of: Timeline) : ForwardingTimeline(of) {
    private val window = Window()

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        super.getWindow(windowIndex, window, defaultPositionProjectionUs)
        val lengthMs = window.mediaItem.mediaMetadata.durationMs ?: 0
        if (lengthMs > 0) window.durationUs = Util.msToUs(lengthMs)
        window.isSeekable = true
        window.isDynamic = false
        window.isPlaceholder = false
        return window
    }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        super.getPeriod(periodIndex, period, setIds)
        period.durationUs = getWindow(period.windowIndex, window).durationUs
        period.isPlaceholder = false
        return period
    }
}
