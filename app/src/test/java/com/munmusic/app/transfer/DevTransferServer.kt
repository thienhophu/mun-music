package com.munmusic.app.transfer

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * Mở server thật trên PC để thử trang web bằng trình duyệt. Chỉ chạy khi có biến môi trường `MUN_DEV_SERVER=1`.
 *
 * Mọi file nằm trong `app/build`: nhạc nhận được ở `dev-uploads`, tạo file `dev-stop` để tắt, ghi một lệnh vào
 * `dev-command` để giả sự cố:
 * - `normal`, `slow` (ghi chậm), `hang` (ngừng ghi), `refuse` (lỗi lưu), `full` (hết chỗ): cách lưu file từ lúc đó;
 * - `off`: tắt server như bấm dừng trên điện thoại; `on`: bật lại với PIN và phiên cũ; `new-pin`: bật lại với PIN mới.
 *
 * `on` và `new-pin` đọc lại trang web, nên sửa trang xong không cần chạy lại Gradle.
 */
class DevTransferServer {
    private val build = File("build").absoluteFile
    private val stopFile = File(build, "dev-stop")
    private val commandFile = File(build, "dev-command")
    private val sink = DevSink(File(build, "dev-uploads"))
    private var auth = newAuth()
    private var server: TransferServer? = null

    @Test fun serveUntilStopped() {
        assumeTrue(System.getenv("MUN_DEV_SERVER") == "1")
        stopFile.delete()
        commandFile.delete()
        sink.root.deleteRecursively()
        val started = TimeSource.Monotonic.markNow()
        try {
            open()
            while (!stopFile.exists() && started.elapsedNow() < 30.minutes) {
                Thread.sleep(100)
                readCommand()?.let(::run)
            }
        } finally {
            sink.mode = "normal"
            server?.stop()
            stopFile.delete()
            println("Dev server stopped")
        }
    }

    private fun readCommand(): String? {
        val command = runCatching { commandFile.readText().trim() }.getOrNull().orEmpty()
        return command.takeIf { it.isNotEmpty() && commandFile.delete() }
    }

    private fun run(command: String) {
        println("Dev command: $command")
        when (command) {
            "normal", "slow", "hang", "refuse", "full" -> sink.mode = command
            "off" -> close()
            "on" -> { close(); open() }
            "new-pin" -> { close(); auth = newAuth(); open() }
            else -> println("Unknown command")
        }
    }

    private fun newAuth() = PinAuth({ System.nanoTime() / 1_000_000 }, SecureRandom())

    private fun open() {
        val page = File("src/main/assets/transfer/index.html").readBytes()
        val opened = TransferServer(sink, auth, page) { if (it !is TransferEvent.Progress) println(it) }
        server = opened
        println("Dev server: http://127.0.0.1:${opened.start("127.0.0.1")}  PIN: ${auth.pin}")
    }

    private fun close() {
        server?.stop()
        server = null
    }

    /** Lưu vào thư mục trên PC. File trùng tên được đánh số, như MediaStore. */
    private class DevSink(val root: File) : TrackSink {
        @Volatile var mode = "normal"

        override fun freeBytes() = if (mode == "full") 0L else root.apply { mkdirs() }.usableSpace

        @Synchronized
        override fun create(path: UploadPath): PendingTrack {
            if (mode == "refuse") throw IOException("Refused by dev-command")
            val folder = path.folders.fold(root, ::File).apply { mkdirs() }
            val stem = path.fileName.substringBeforeLast('.')
            val target = generateSequence(0) { it + 1 }
                .map { if (it == 0) path.fileName else "$stem ($it).${path.extension}" }
                .map { File(folder, it) }
                .first { it.createNewFile() }
            return object : PendingTrack {
                override val output = pausing(target.outputStream())
                override fun commit(): String = target.name
                override fun abort() {
                    target.delete()
                }
            }
        }

        private fun pausing(file: OutputStream) = object : FilterOutputStream(file) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (mode == "slow") Thread.sleep(100)
                while (mode == "hang") Thread.sleep(100)
                out.write(bytes, offset, length)
            }
        }
    }
}
