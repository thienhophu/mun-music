package com.munmusic.app.cast

import android.os.Looper
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaStatus
import com.munmusic.app.cast.SpeakerPlayer.Leaving
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.playback.BadTrackSkipper
import com.munmusic.app.playback.QueueKeeper
import com.munmusic.app.playback.QueuePlayer
import com.munmusic.app.playback.QueueStore
import com.munmusic.app.playback.playOrder
import com.munmusic.app.playback.prepareIfStopped
import com.munmusic.app.playback.testExoPlayer
import com.munmusic.app.playback.toMediaItem
import com.munmusic.app.playback.tracks
import com.munmusic.app.playback.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration
import kotlin.random.Random

private const val BASE = "http://10.0.0.5:4000/abc"

/** Trình phát thật từ [QueuePlayer] xuống; chỉ loa là giả. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SpeakerPlayerTest {
    private val phone = testExoPlayer()
    private val layer = SpeakerPlayer(phone)
    private val cast = FakeCast(phone, layer.transfer)
    private val speaker = cast.speaker
    private val player = QueuePlayer(layer, phone, Random(1))
    private val messages = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val store = QueueStore(File.createTempFile("queue", null).apply { delete(); deleteOnExit() }, scope)

    init {
        layer.attach(cast)
        val skipper = BadTrackSkipper(player, limit = { if (layer.isCasting) 5 else Int.MAX_VALUE }) { title, skipped ->
            messages += if (skipped) "skipped $title" else "stopped at $title"
        }
        player.addListener(skipper)
        layer.onAudible = skipper::onTrackAudible
        player.addListener(QueueKeeper(player, store, MutableStateFlow(LibraryIndex(emptyList())), scope))
    }

    @After fun release() {
        player.release()
        scope.cancel()
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun queue(songs: List<Track>, index: Int = 0, positionMs: Long = 0, play: Boolean = true) {
        player.setMediaItems(songs.map { it.toMediaItem() }, index, positionMs)
        player.prepare()
        player.playWhenReady = play
        waitUntil("the phone is ready") { player.playbackState == Player.STATE_READY }
    }

    private fun connect() {
        cast.connect()
        layer.serverChanged(BASE)
        idle()
    }

    /** Nối, và loa mở được bài đầu. */
    private fun connectAndOpen() {
        connect()
        speaker.opens()
        idle()
    }

    private val current get() = player.currentMediaItem?.mediaId?.toLong()
    private val lastLoad get() = speaker.loads.last().items.map(::songId)
    private fun queueIds() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toLong() }
    private fun saved() = runBlocking { store.load() }

    @Test fun theSpeakerContinuesWhereThePhoneWas() {
        queue(tracks(1L..5L), index = 2, positionMs = 60_000)
        player.repeatMode = Player.REPEAT_MODE_ALL
        connect()
        assertEquals(listOf(3L, 4L, 5L, 1L, 2L, 3L), lastLoad.take(6))
        val load = speaker.loads.single()
        assertTrue("near 60 s but ${load.positionMs}", load.positionMs in 60_000..65_000)
        assertTrue(load.play)
        assertTrue("still going, for the service", player.playWhenReady)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertFalse("the phone is silent", phone.playWhenReady)
        assertEquals(Player.STATE_IDLE, phone.playbackState)

        speaker.opens()
        idle()
        assertTrue(player.isPlaying)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
        assertEquals((1L..5L).toList(), queueIds())
        assertEquals(3L, current)
        assertEquals("library ids stay", "content://com.munmusic.app.art/track/3", player.mediaMetadata.artworkUri.toString())
        assertEquals(180_000, player.duration)
        assertTrue(player.isCurrentMediaItemSeekable)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
    }

    @Test fun pausedStaysPaused() {
        queue(tracks(1L..3L), positionMs = 9_000, play = false)
        connect()
        assertFalse(speaker.loads.single().play)
        speaker.opens()
        idle()
        assertFalse(player.playWhenReady)
        assertEquals(9_000, player.currentPosition)
        layer.leave(Leaving.PHONE)
        cast.disconnect()
        idle()
        assertFalse(player.playWhenReady)
        assertEquals(9_000, player.currentPosition)
    }

    /** Loa không trộn bài: bài được gửi theo đúng thứ tự trộn của điện thoại, và thứ tự đó còn nguyên khi về. */
    @Test fun shuffleKeepsItsOrder() {
        player.shuffleModeEnabled = true
        queue(tracks(1L..8L))
        val order = player.currentTimeline.playOrder(shuffle = true).map { it + 1L }
        connect()
        assertEquals(order, lastLoad)
        speaker.opens()
        speaker.nextSong()
        idle()
        assertEquals(order[1], current)
        assertTrue(player.shuffleModeEnabled)
        layer.leave(Leaving.PHONE)
        cast.disconnect()
        idle()
        assertEquals(order, player.currentTimeline.playOrder(shuffle = true).map { it + 1L })
        assertEquals(order[1], current)
        assertTrue(player.shuffleModeEnabled)
    }

    @Test fun choosingThePhoneGoesOnPlayingThere() {
        queue(tracks(1L..3L))
        connectAndOpen()
        speaker.nextSong()
        speaker.playsTo(70_000)
        idle()
        layer.leave(Leaving.PHONE)
        cast.disconnect()
        idle()
        assertTrue(player.playWhenReady)
        assertEquals(2L, current)
        assertTrue("${player.currentPosition}", player.currentPosition in 70_000..75_000)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.deviceInfo.playbackType)
        waitUntil("the phone plays") { player.isPlaying }
    }

    /** Mất WiFi hoặc loa bị tắt: không bao giờ tự phát ra loa ngoài của điện thoại. */
    @Test fun losingTheSpeakerPausesOnTheSameSpot() {
        queue(tracks(1L..3L))
        connectAndOpen()
        speaker.nextSong()
        speaker.playsTo(70_000)
        idle()
        cast.disconnect()
        idle()
        assertFalse(player.playWhenReady)
        assertFalse(phone.playWhenReady)
        assertEquals(2L, current)
        assertEquals(70_000, player.currentPosition)
        assertEquals((1L..3L).toList(), queueIds())
        saved()!!.let {
            assertEquals(listOf(1L, 2L, 3L), it.songs.map { song -> song.id })
            assertEquals(1, it.index)
            assertEquals(70_000, it.positionMs)
        }
        assertNull("nothing more for the speaker", layer.track(2))
    }

    @Test fun losingTheSpeakerWhileItIsStillOpeningPausesToo() {
        queue(tracks(1L..3L), index = 1, positionMs = 50_000)
        cast.connect()
        idle()
        assertTrue("no server yet, so nothing is sent", speaker.loads.isEmpty())
        cast.disconnect()
        idle(60_000)
        assertFalse(phone.playWhenReady)
        assertEquals(2L, current)
        assertTrue(player.currentPosition in 50_000..55_000)
        assertTrue(messages.isEmpty())
    }

    /** Cả nghìn bài thì loa chỉ có vài bài, nhưng xe, app và bản lưu luôn thấy đủ. */
    @Test fun aLongQueueGoesInParts() {
        queue(tracks(1L..300L), index = 99)
        connectAndOpen()
        assertEquals((100L..119L).toList(), speaker.songs)
        assertEquals(300, player.mediaItemCount)
        assertEquals(99, player.currentMediaItemIndex)
        repeat(12) {
            speaker.nextSong()
            idle()
        }
        assertEquals(112L, current)
        assertEquals(1, speaker.loads.size)
        assertEquals("topped up", (100L..129L).toList(), speaker.songs)
        assertEquals(300, saved()!!.songs.size)
        assertEquals(111, saved()!!.index)
    }

    @Test fun choosingAnotherSongLoadsIt() {
        queue(tracks(1L..5L))
        connectAndOpen()
        player.seekToDefaultPosition(3)
        idle()
        assertEquals(listOf(4L, 5L), lastLoad)
        assertEquals(4L, current)
        // Loa vẫn còn báo bài cũ cho tới khi mở xong bài mới.
        speaker.playsTo(99_000)
        idle()
        assertEquals(4L, current)
        assertEquals(0, player.currentPosition)
        speaker.opens()
        idle()
        player.seekToPrevious()
        idle()
        assertEquals(3L, lastLoad.first())
        speaker.opens()
        idle()
        player.seekTo(40_000)
        idle()
        assertEquals("seeking needs no new load", 3, speaker.loads.size)
        assertEquals(40_000, player.currentPosition)
    }

    @Test fun pauseWhileTheSpeakerIsOpeningIsKept() {
        queue(tracks(1L..3L))
        connect()
        player.pause()
        idle()
        // Lệnh dừng tới trước bài nên loa bỏ qua nó.
        speaker.opens()
        idle()
        assertFalse(player.playWhenReady)
        assertFalse(speaker.playWhenReady)
    }

    @Test fun editsReachTheSpeakerWithoutTouchingTheSong() {
        queue(tracks(1L..4L))
        connectAndOpen()
        player.addMediaItem(1, tracks(9L..9L).single().toMediaItem())
        idle()
        assertEquals(listOf(1L, 9L, 2L, 3L, 4L), speaker.songs)
        player.removeMediaItem(2)
        idle()
        assertEquals(listOf(1L, 9L, 3L, 4L), speaker.songs)
        player.repeatMode = Player.REPEAT_MODE_ONE
        idle()
        assertEquals(setOf(1L), speaker.songs.toSet())
        player.repeatMode = Player.REPEAT_MODE_OFF
        idle()
        assertEquals(listOf(1L, 9L, 3L, 4L), speaker.songs)
        assertEquals(1, speaker.loads.size)
        player.removeMediaItem(0)
        idle()
        assertEquals("the playing song was removed", listOf(9L, 3L, 4L), lastLoad)
        assertNull(layer.track(1))
        assertNotNull(layer.track(9))
    }

    @Test fun turningShuffleOnReordersWhatComesNext() {
        queue(tracks(1L..8L))
        connectAndOpen()
        player.shuffleModeEnabled = true
        idle()
        assertEquals(player.currentTimeline.playOrder(shuffle = true).map { it + 1L }, speaker.songs)
        assertEquals(1L, speaker.songs.first())
        assertEquals(1, speaker.loads.size)
    }

    @Test fun aNewQueueReplacesTheOldOne() {
        queue(tracks(1L..3L))
        connectAndOpen()
        player.setMediaItems(tracks(20L..22L).map { it.toMediaItem() }, 1, 0)
        player.prepare()
        player.play()
        idle()
        assertEquals(listOf(21L, 22L), lastLoad)
        assertTrue(speaker.loads.last().play)
        assertEquals(listOf(20L, 21L, 22L), queueIds())
    }

    @Test fun clearingTheQueueStopsTheSpeaker() {
        queue(tracks(1L..2L))
        connectAndOpen()
        player.clearMediaItems()
        idle()
        assertEquals(1, speaker.stops)
        assertEquals(0, player.mediaItemCount)
        assertFalse(player.isPlaying)
    }

    @Test fun theEndOfTheQueueIsTheEnd() {
        queue(tracks(1L..2L))
        connectAndOpen()
        speaker.nextSong()
        idle()
        speaker.report(Player.STATE_IDLE)
        layer.speakerFinished()
        idle(60_000)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertEquals(2L, current)
        assertTrue(messages.isEmpty())
        // Như trên điện thoại: bấm phát thì nghe lại bài cuối.
        player.seekToDefaultPosition()
        idle()
        assertEquals(listOf(2L), lastLoad)
    }

    @Test fun aSongTheSpeakerRefusesIsSkipped() {
        queue(tracks(1L..4L))
        connectAndOpen()
        speaker.nextSong(Player.STATE_BUFFERING)
        idle()
        layer.speakerFailed()
        // Loa hay báo cùng một lỗi hai lần; bài kế tiếp không được bị bỏ oan.
        layer.speakerFailed()
        idle()
        assertEquals(listOf("skipped Song 2"), messages)
        assertEquals(listOf(3L, 4L), lastLoad)
        speaker.opens()
        idle()
        assertEquals(3L, current)
        assertTrue(player.isPlaying)
        assertNull(player.playerError)
    }

    @Test fun aSilentSpeakerCountsAsAFailure() {
        queue(tracks(1L..2L))
        connect()
        idle(SPEAKER_TIMEOUT_MS + 100)
        assertEquals(listOf("skipped Song 1"), messages)
        assertEquals(listOf(2L), lastLoad)
    }

    /** Kể cả lặp lại một hàng chờ dài: loa không tới được điện thoại thì bài nào cũng hỏng. */
    @Test fun skippingEndsWhenEverythingFails() {
        queue(tracks(1L..300L))
        player.repeatMode = Player.REPEAT_MODE_ALL
        connect()
        idle(60 * SPEAKER_TIMEOUT_MS)
        assertEquals(5, messages.size)
        assertEquals("stopped at Song 5", messages.last())
        assertEquals(5, speaker.loads.size)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        // Bấm phát thì thử lại từ đầu.
        player.prepareIfStopped()
        player.play()
        idle()
        assertEquals(6, speaker.loads.size)
        speaker.opens()
        idle()
        assertTrue(player.isPlaying)
    }

    /** Loa tự nhảy qua các bài hỏng: danh sách trên loa có hạn, và không được gửi thêm khi chưa phát được bài nào. */
    @Test fun aSpeakerRacingThroughBadSongsRunsOut() {
        queue(tracks(1L..300L))
        connectAndOpen()
        repeat(SPEAKER_WINDOW - 1) {
            speaker.nextSong(Player.STATE_BUFFERING)
            idle()
        }
        assertEquals(SPEAKER_WINDOW, speaker.songs.size)
    }

    @Test fun stoppingBySpeakerVoiceIsAPause() {
        queue(tracks(1L..2L))
        connectAndOpen()
        speaker.playsTo(30_000)
        idle()
        speaker.report(Player.STATE_IDLE)
        layer.speakerStopped()
        idle(60_000)
        assertFalse(player.playWhenReady)
        assertEquals(30_000, player.currentPosition)
        player.prepareIfStopped()
        player.play()
        idle()
        assertEquals(30_000, speaker.loads.last().positionMs)
        assertTrue(speaker.loads.last().play)
    }

    @Test fun aNewServerAddressSendsTheSongAgain() {
        queue(tracks(1L..2L))
        connectAndOpen()
        speaker.playsTo(30_000)
        idle()
        layer.serverChanged("http://10.0.0.9:5000/def")
        idle()
        speaker.loads.last().let {
            assertEquals(30_000, it.positionMs)
            assertEquals("10.0.0.9", it.items.first().localConfiguration!!.uri.host)
        }
    }

    @Test fun theVolumeIsTheSpeakers() {
        queue(tracks(1L..2L))
        assertFalse(player.deviceInfo.maxVolume == 20)
        connectAndOpen()
        player.increaseDeviceVolume(0)
        assertEquals(6, speaker.deviceVolume)
        assertEquals(6, player.deviceVolume)
    }

    /** Hàng chờ được nạp lại lúc đang nối loa: hiện ra, không tự phát. */
    @Test fun aRestoredQueueWaitsForPlay() {
        connect()
        player.pause()
        player.setMediaItems(tracks(1L..3L).map { it.toMediaItem() }, 1, 5_000)
        idle()
        assertTrue(speaker.loads.isEmpty())
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(5_000, player.currentPosition)
        player.prepare()
        player.play()
        idle()
        assertEquals(listOf(2L, 3L), lastLoad)
        assertEquals(5_000, speaker.loads.single().positionMs)
    }

    @Test fun movingToAnotherSpeakerGoesOnPlaying() {
        queue(tracks(1L..3L))
        connectAndOpen()
        speaker.playsTo(30_000)
        idle()
        var lost = 0
        layer.onLost = { lost++ }
        layer.leave(Leaving.OTHER_SPEAKER)
        cast.disconnect()
        idle()
        assertFalse("not through the phone in between", phone.playWhenReady)
        connect()
        assertTrue(speaker.loads.last().play)
        assertEquals(30_000, speaker.loads.last().positionMs)
        assertEquals(0, lost)
        speaker.opens()
        idle()
        cast.disconnect()
        idle()
        assertEquals("the next time is a loss again", 1, lost)
        connect()
        assertFalse(speaker.loads.last().play)
    }

    /** Lỗi thứ hai sát lỗi đầu có thể vẫn là của bài cũ; nếu bài mới mở được thì không sao, không thì vẫn bị bỏ qua. */
    @Test fun quickFailuresAreAllSkippedInTheEnd() {
        queue(tracks(1L..4L))
        connect()
        layer.speakerFailed()
        idle(300)
        layer.speakerFailed()
        idle()
        assertEquals(listOf("skipped Song 1"), messages)
        idle(5_100)
        assertEquals(listOf("skipped Song 1", "skipped Song 2"), messages)
        idle(1_000)
        layer.speakerFailed()
        assertEquals(3, messages.size)
    }

    // Trạng thái của loa đi theo hai đường như trong thư viện Cast: SpeakerReports nghe trước, trình phát Cast đổi theo sau.
    private val reports = SpeakerReports(layer)

    private fun address(slot: Int) = speaker.address(slot)

    private fun goesIdle(reason: Int, slot: Int, loadingNext: Boolean = false) =
        reports.onStatus(address(slot), MediaStatus.PLAYER_STATE_IDLE, reason, loadingNext)

    private fun plays(address: String) = reports.onStatus(address, MediaStatus.PLAYER_STATE_PLAYING, 0, false)

    private val theirs = "https://example.com/announcement/2"

    @Test fun movingToTheNextSongIsNotTheEnd() {
        queue(tracks(1L..3L))
        connectAndOpen()
        goesIdle(MediaStatus.IDLE_REASON_FINISHED, slot = 0, loadingNext = true)
        idle()
        assertEquals("the speaker goes on by itself", 1, speaker.loads.size)
        plays(address(1))
        speaker.nextSong()
        idle()
        assertEquals(2L, current)
        assertEquals(1, speaker.loads.size)
        // Bài cuối của loa hết thật, dù trước đó đã có một lần FINISHED khác.
        plays(address(2))
        speaker.nextSong()
        idle()
        goesIdle(MediaStatus.IDLE_REASON_FINISHED, slot = 2)
        idle()
        assertEquals(Player.STATE_ENDED, player.playbackState)
    }

    /** Loa báo lỗi của bài 2 trước khi trình phát Cast kịp chuyển sang bài đó. */
    @Test fun theRightSongIsBlamed() {
        queue(tracks(1L..4L))
        connectAndOpen()
        goesIdle(MediaStatus.IDLE_REASON_ERROR, slot = 1, loadingNext = true)
        goesIdle(MediaStatus.IDLE_REASON_ERROR, slot = 1)
        idle()
        assertEquals(listOf("skipped Song 2"), messages)
        assertEquals(listOf(3L, 4L), lastLoad)
    }

    @Test fun givingUpSilencesTheSpeaker() {
        queue(tracks(1L..1L))
        connect()
        idle(SPEAKER_TIMEOUT_MS + 100)
        assertEquals(listOf("stopped at Song 1"), messages)
        assertEquals(1, speaker.stops)
        // Lệnh dừng tới lúc loa chưa có gì để dừng, rồi loa mới mở xong bài.
        speaker.opens()
        idle()
        assertEquals(2, speaker.stops)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        player.prepareIfStopped()
        player.play()
        idle()
        speaker.opens()
        idle()
        assertTrue(player.isPlaying)
        assertEquals(2, speaker.stops)
    }

    @Test fun anotherAppOnTheSpeakerPausesUs() {
        queue(tracks(1L..5L), index = 1)
        connectAndOpen()
        speaker.playsTo(30_000)
        idle()
        idle(10_000)
        var told = 0
        layer.onTaken = { told++ }
        plays(theirs)
        speaker.takenBy(theirs)
        idle()
        assertEquals(1, told)
        assertFalse(player.playWhenReady)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(2L, current)
        assertTrue("${player.currentPosition}", player.currentPosition in 30_000..45_000)

        // Các nút của ta không đụng tới nhạc của họ, và nhạc của họ hết thì cũng không giành lại loa.
        player.pause()
        player.seekToNext()
        player.addMediaItem(tracks(9L..9L).single().toMediaItem())
        idle()
        assertTrue("theirs still plays", speaker.isPlaying)
        reports.onStatus(theirs, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED, false)
        speaker.report(Player.STATE_IDLE)
        idle(60_000)
        assertEquals(0, speaker.stops)
        assertEquals(1, speaker.loads.size)
        assertTrue(messages.isEmpty())

        // Chỉ khi người nghe bấm phát.
        player.prepareIfStopped()
        player.play()
        idle()
        assertEquals(2, speaker.loads.size)
        assertEquals(3L, lastLoad.first())
        assertTrue(speaker.loads.last().play)
    }

    /** Loa đang phát nhạc của app khác lúc ta nối vào: người nghe đã chọn loa này, nên nhạc của ta thay vào. */
    @Test fun connectingOverAnotherAppIsNotBeingTaken() {
        queue(tracks(1L..2L))
        connect()
        plays(theirs)
        idle()
        plays(address(0))
        speaker.opens()
        idle()
        assertTrue(player.isPlaying)
        assertEquals(1L, current)
    }

    /** Bị giành loa trước khi bài của ta kịp hiện ra: hết giờ thì dừng, không gửi bài kế tiếp đè lên. */
    @Test fun timingOutUnderAnotherAppDoesNotTakeTheSpeakerBack() {
        queue(tracks(1L..3L))
        connect()
        plays(theirs)
        speaker.takenBy(theirs)
        idle(5 * SPEAKER_TIMEOUT_MS)
        assertEquals(1, speaker.loads.size)
        assertEquals(0, speaker.stops)
        assertFalse(player.playWhenReady)
        assertEquals(1L, current)
    }

    private fun loseTheSpeaker() {
        cast.disconnect()
        idle()
        assertFalse("the phone must stay silent", phone.playWhenReady)
        assertFalse(player.playWhenReady)
    }

    /** Chọn điện thoại chỉ có giá trị cho lần rời loa ngay sau đó; mọi lần khác đều im lặng. */
    @Test fun aFailedMoveToThePhoneIsForgotten() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.systemMovesToPhone()
        layer.stays()
        loseTheSpeaker()
    }

    /** Loa tự mất, và hệ thống về điện thoại trước khi báo là phiên đã hỏng: đó không phải người nghe chọn. */
    @Test fun aSessionThatBrokeIsNotAChoice() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.systemMovesToPhone()
        layer.sessionEnded(CastStatusCodes.APPLICATION_NOT_RUNNING)
        loseTheSpeaker()
    }

    @Test fun aSessionTheUserEndedStillGoesOnOnThePhone() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.leave(Leaving.PHONE)
        layer.sessionEnded(CastStatusCodes.SUCCESS)
        cast.disconnect()
        idle()
        assertTrue(phone.playWhenReady)
    }

    @Test fun aBrokenSessionDoesNotStopAMoveToAnotherSpeaker() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.leave(Leaving.OTHER_SPEAKER)
        layer.sessionEnded(CastStatusCodes.APPLICATION_NOT_RUNNING)
        loseTheSpeaker()
        layer.sessionEnded(CastStatusCodes.APPLICATION_NOT_RUNNING)
        connect()
        assertTrue(speaker.loads.last().play)
    }

    @Test fun aChoiceNobodyFollowedUpExpires() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.leave(Leaving.PHONE)
        idle(60_000)
        loseTheSpeaker()
    }

    @Test fun givingUpIsNeverAChoice() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.leave(Leaving.GIVE_UP)
        layer.systemMovesToPhone()
        loseTheSpeaker()
    }

    @Test fun aChoiceMadeOnThePhoneIsNotKeptForLater() {
        queue(tracks(1L..3L))
        layer.leave(Leaving.PHONE)
        layer.systemMovesToPhone()
        connectAndOpen()
        loseTheSpeaker()
    }

    @Test fun aSecondSpeakerThatNeverAnswersIsForgotten() {
        queue(tracks(1L..3L))
        connectAndOpen()
        layer.leave(Leaving.OTHER_SPEAKER)
        loseTheSpeaker()
        idle(10 * 60_000)
        connect()
        assertFalse(speaker.loads.last().play)
    }

    @Test fun aPausedSpeakerHasAllTheTimeItNeeds() {
        queue(tracks(1L..2L), play = false)
        connect()
        idle(10 * SPEAKER_TIMEOUT_MS)
        assertTrue(messages.isEmpty())
        player.play()
        idle(SPEAKER_TIMEOUT_MS + 100)
        assertEquals("counting starts at play", listOf("skipped Song 1"), messages)
    }

    @Test fun aSpeakerSeenLoadingGetsMoreTime() {
        queue(tracks(1L..2L))
        connect()
        speaker.opens()
        speaker.buffers()
        idle(2 * SPEAKER_TIMEOUT_MS)
        assertTrue(messages.isEmpty())
        idle(SPEAKER_TIMEOUT_MS + 5_000)
        assertEquals("but not forever", listOf("skipped Song 1"), messages)
    }

    @Test fun seekingWhilePausedStaysPaused() {
        queue(tracks(1L..2L), play = false)
        connectAndOpen()
        val shown = mutableListOf<Boolean>()
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                shown += playWhenReady
            }
        })
        player.seekTo(40_000)
        speaker.buffers()
        idle()
        speaker.report(Player.STATE_READY, playing = false)
        idle()
        assertTrue("$shown", shown.isEmpty())
        assertFalse(player.playWhenReady)
    }

    /** Thư viện Cast chỉ được nạp khi mở bảng chọn, thường là giữa lúc đang phát. */
    @Test fun castArrivesInTheMiddleOfASong() {
        val phone = testExoPlayer()
        val layer = SpeakerPlayer(phone)
        layer.setMediaItems(tracks(1L..3L).map { it.toMediaItem() }, 1, 20_000)
        layer.prepare()
        layer.play()
        waitUntil("playing") { layer.isPlaying }
        // ExoPlayer nạp trước bài kế tiếp và báo hàng chờ đổi khi biết độ dài của nó; việc đó không phải do loa.
        waitUntil("next song loaded") { !phone.currentTimeline.getWindow(2, androidx.media3.common.Timeline.Window()).isPlaceholder }
        val before = layer.currentPosition
        val changes = mutableListOf<String>()
        layer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { changes += "playing $isPlaying" }
            override fun onPlaybackStateChanged(playbackState: Int) { changes += "state $playbackState" }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) { changes += "item" }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { changes += "queue" }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { changes += "jump $reason ${old.positionMs} ${new.positionMs}" }
        })
        val cast = FakeCast(phone, layer.transfer)
        layer.attach(cast)
        idle()
        assertEquals(emptyList<String>(), changes)
        assertTrue(phone.isPlaying)
        assertTrue(layer.currentPosition in before..before + 5_000)
        cast.connect()
        layer.serverChanged(BASE)
        idle()
        assertEquals("and the speaker works", listOf(2L, 3L), cast.speaker.loads.single().items.map(::songId))
        layer.release()
    }

    @Test fun aSpeakerConnectedBeforeUsTakesOverToo() {
        val phone = testExoPlayer()
        val layer = SpeakerPlayer(phone)
        layer.setMediaItems(tracks(1L..3L).map { it.toMediaItem() }, 1, 20_000)
        layer.prepare()
        waitUntil("ready") { layer.playbackState == Player.STATE_READY }
        layer.play()
        val cast = FakeCast(phone, layer.transfer, startsOnSpeaker = true)
        layer.attach(cast)
        layer.serverChanged(BASE)
        idle()
        assertTrue(layer.isCasting)
        assertFalse(phone.playWhenReady)
        val load = cast.speaker.loads.single()
        assertEquals(listOf(2L, 3L), load.items.map(::songId))
        assertTrue(load.play)
        layer.release()
    }
}
