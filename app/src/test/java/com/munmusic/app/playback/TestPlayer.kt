package com.munmusic.app.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.room.Room
import com.munmusic.app.collection.CollectionDb
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

internal fun track(id: Long, title: String = "Song $id") = Track(
    id = id, uri = "content://media/external/audio/media/$id", title = title, artist = "Artist", album = "Album",
    albumId = 7, trackNumber = 3, durationMs = 180_000, relativePath = "Music/", displayName = "$id.mp3",
)

internal fun tracks(ids: LongRange) = ids.map { track(it) }

/** Không phát tiếng, nên ExoPlayer tự đếm thời gian. Âm thanh giả của Robolectric thì "phát" hết bài trong chớp mắt. */
@UnstableApi
private class NoSound : NoSampleRenderer() {
    override fun getName() = "NoSound"
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
}

/** ExoPlayer thật, nhưng mỗi bài là khoảng lặng; bài nào [isMissing] thì trỏ tới file không tồn tại. */
@UnstableApi
internal fun testExoPlayer(isMissing: (MediaItem) -> Boolean = { false }): ExoPlayer {
    val real = DefaultMediaSourceFactory(RuntimeEnvironment.getApplication())
    val factory = object : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = this
        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = this
        override fun getSupportedTypes() = real.supportedTypes
        override fun createMediaSource(item: MediaItem): MediaSource =
            if (isMissing(item)) {
                real.createMediaSource(item.buildUpon().setUri(Uri.parse("file:///missing/${item.mediaId}.mp3")).build())
            } else {
                SilenceMediaSource.Factory().setDurationUs(180_000_000).createMediaSource()
                    .also { it.updateMediaItem(item) }
            }
    }
    return ExoPlayer.Builder(RuntimeEnvironment.getApplication())
        .setMediaSourceFactory(factory)
        .setRenderersFactory { _, _, _, _, _ -> arrayOf(NoSound()) }
        .build()
}

/** Playlist và yêu thích nằm trong [db], mặc định là trống. */
internal fun testCarLibrary(
    library: StateFlow<LibraryIndex>,
    db: CollectionDb = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), CollectionDb::class.java).build(),
) = CarLibrary({ library.value }, CollectionRepository(db, library), RuntimeEnvironment.getApplication(), library)

internal fun testCollection(library: StateFlow<LibraryIndex>) = CollectionRepository(
    Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), CollectionDb::class.java).build(), library,
)

/** Không có bản lưu nào, và những gì lưu trong test thì mất theo test. */
@UnstableApi
internal fun testQueueKeeper(player: QueuePlayer, library: StateFlow<LibraryIndex>, scope: CoroutineScope) =
    QueueKeeper(player, QueueStore(File.createTempFile("queue", null).apply { delete(); deleteOnExit() }, scope), library, scope)

/** Chạy việc trên luồng chính tới khi [condition] đúng, vì trình phát làm việc ở luồng riêng. */
internal fun waitUntil(what: String, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!condition() && System.currentTimeMillis() < deadline) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        Thread.sleep(5)
    }
    assertTrue("timed out waiting for: $what", condition())
}
