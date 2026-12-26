package androidx.media3.session

import android.media.session.MediaSession as PlatformSession
import android.media.session.MediaSessionManager.RemoteUserInfo
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.legacy.MediaMetadataCompat
import androidx.media3.session.legacy.PlaybackStateCompat
import java.lang.reflect.Field

/**
 * Những gì Android Auto thấy và gửi: phiên kiểu cũ của Android, không phải MediaController của Media3. Robolectric không
 * nối hai đầu của phiên kiểu cũ, nên lệnh được đưa thẳng vào chỗ Android đưa cho Media3. Nằm trong package này vì Media3
 * không mở các lớp đó ra ngoài.
 */
@UnstableApi
internal class CarSide(session: MediaSession, packageName: String, uid: Int) {
    private val stub = session.impl.mediaSessionLegacyStub

    init {
        val platform = stub.sessionCompat.mediaSession as PlatformSession
        val handler = field(PlatformSession::class.java, "mCallback").get(platform)!!
        field(handler.javaClass, "mCurrentControllerInfo").set(handler, RemoteUserInfo(packageName, 1, uid))
    }

    val state: PlaybackStateCompat? get() = stub.sessionCompat.controller.playbackState
    /** Robolectric không trả lại metadata đã đưa cho Android, nên đọc bản Media3 giữ. */
    val metadata: MediaMetadataCompat?
        get() {
            val impl = field(stub.sessionCompat.javaClass, "impl").get(stub.sessionCompat)!!
            val base = generateSequence<Class<*>>(impl.javaClass) { it.superclass }.first { it.simpleName.endsWith("Api23") }
            return field(base, "metadata").get(impl) as MediaMetadataCompat?
        }
    val extras: Bundle? get() = stub.sessionCompat.controller.extras
    val buttons get() = state?.customActions.orEmpty().map { it.name.toString() }

    fun can(action: Long) = state!!.actions and action != 0L
    fun play() = stub.onPlay()
    fun next() = stub.onSkipToNext()
    fun previous() = stub.onSkipToPrevious()
    fun pickFromQueue(id: Long) = stub.onSkipToQueueItem(id)
    fun pick(mediaId: String) = stub.onPlayFromMediaId(mediaId, null)
    fun press(button: String) = stub.onCustomAction(state!!.customActions.first { it.name.toString() == button }.action, null)

    private fun field(type: Class<*>, name: String): Field = type.getDeclaredField(name).apply { isAccessible = true }
}
