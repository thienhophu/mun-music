package com.munmusic.app.loudness

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LoudnessStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "loudness") }

    private fun load() = LoudnessStore(file).load()

    @Test fun resultsAreKept() {
        val store = LoudnessStore(file)
        assertEquals(emptyMap<String, Float>(), store.load())
        store.add("Nơi này có anh", -9.5f)
        store.add("silent", Float.NEGATIVE_INFINITY)
        store.add("Nơi này có anh", -8f)
        assertEquals(mapOf("Nơi này có anh" to -8f, "silent" to Float.NEGATIVE_INFINITY), load())
    }

    /** App bị tắt giữa lúc ghi: chỉ mất bài đó, và các bài đo sau vẫn lưu được. */
    @Test fun aHalfWrittenResultIsDropped() {
        LoudnessStore(file).apply { load(); add("a", -9f); add("b", -10f) }
        file.writeBytes(file.readBytes().dropLast(2).toByteArray())
        val store = LoudnessStore(file)
        assertEquals(mapOf("a" to -9f), store.load())
        store.add("c", -11f)
        assertEquals(mapOf("a" to -9f, "c" to -11f), load())
    }

    @Test fun anUnknownFileIsReplaced() {
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(0, 0, 0, 99, 1, 2, 3))) {
            file.writeBytes(bytes)
            val store = LoudnessStore(file)
            assertEquals(emptyMap<String, Float>(), store.load())
            store.add("a", -9f)
            assertEquals(mapOf("a" to -9f), load())
        }
    }
}
