package com.munmusic.app.loudness

import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/** Tăng khi đổi cách ghi file hoặc cách đo; file của phiên bản khác bị bỏ và mọi bài được đo lại. */
private const val FORMAT = 1

/**
 * Độ to đã đo của từng bài, trong một file riêng của app. Mỗi kết quả được ghi nối vào cuối, vì có thể có hàng nghìn bài
 * và app có thể bị tắt giữa chừng. Mất file thì chỉ phải đo lại.
 *
 * Không gọi từ hai luồng cùng lúc.
 */
internal class LoudnessStore(private val file: File) {
    fun load(): Map<String, Float> {
        val found = LinkedHashMap<String, Float>()
        val isWhole = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != FORMAT) throw IOException("Another format")
                while (true) {
                    // Hết file ở đúng ranh giới giữa hai kết quả thì file còn nguyên.
                    input.mark(1)
                    if (input.read() < 0) break
                    input.reset()
                    found[input.readUTF()] = input.readFloat()
                }
            }
            true
        } catch (_: FileNotFoundException) {
            false
        } catch (e: IOException) {
            if (e !is EOFException) Log.w("LoudnessStore", "Ignored part of the file", e)
            false
        }
        // Ghi nối sau phần dở dang thì mọi kết quả sau đó không đọc được.
        if (!isWhole) write(append = false) { found.forEach { (song, loudness) -> writeResult(song, loudness) } }
        return found
    }

    fun add(song: String, loudness: Float) = write(append = true) { writeResult(song, loudness) }

    private fun DataOutputStream.writeResult(song: String, loudness: Float) {
        writeUTF(song)
        writeFloat(loudness)
    }

    private fun write(append: Boolean, block: DataOutputStream.() -> Unit) = try {
        DataOutputStream(FileOutputStream(file, append).buffered()).use {
            if (!append) it.writeInt(FORMAT)
            it.block()
        }
    } catch (e: IOException) {
        Log.w("LoudnessStore", "Could not save", e)
        Unit
    }
}
