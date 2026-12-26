package com.munmusic.app.cast

import android.content.ContentResolver
import androidx.core.net.toUri
import com.munmusic.app.library.Track
import com.munmusic.app.playback.MAX_ART_PX
import com.munmusic.app.playback.writeJpeg
import com.munmusic.app.ui.CoverLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/** Nhạc và ảnh bìa đọc qua MediaStore; [inQueue] quyết định bài nào được đưa ra. */
internal class PhoneFiles(private val resolver: ContentResolver, private val inQueue: (Long) -> Track?) : SpeakerFiles {
    private val covers = CoverLoader(resolver)

    override fun audio(id: Long): SpeakerAudio? {
        val track = inQueue(id) ?: return null
        val file = try {
            resolver.openAssetFileDescriptor(track.uri.toUri(), "r")
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SecurityException) {
            // Người dùng vừa tắt quyền đọc nhạc.
            null
        } ?: return null
        if (file.length < 0) {
            file.close()
            return null
        }
        return object : SpeakerAudio {
            override val length = file.length
            override val mime = speakerMime(track.displayName)
            override fun from(position: Long): InputStream =
                FileInputStream(file.fileDescriptor).also { it.channel.position(file.startOffset + position) }

            override fun close() = file.close()
        }
    }

    override suspend fun cover(id: Long): ByteArray? {
        val track = inQueue(id) ?: return null
        val cover = covers.load(track.uri, MAX_ART_PX, track.fileVersion) ?: return null
        return withContext(Dispatchers.Default) { ByteArrayOutputStream().also(cover::writeJpeg).toByteArray() }
    }
}
