package com.munmusic.app.transfer

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * Mở server thật trên PC để thử trang web bằng trình duyệt. Chỉ chạy khi có biến môi trường `MUN_DEV_SERVER=1`.
 *
 * Mọi file nằm trong `app/build`: nhạc nhận được ở `dev-uploads`, tạo file `dev-stop` để tắt, ghi một lệnh vào
 * `dev-command` để giả sự cố:
 * - `normal`, `slow` (ghi chậm), `hang` (ngừng ghi), `refuse` (lỗi lưu), `full` (hết chỗ): cách lưu file từ lúc đó;
 * - `lose-reply`: file kế tiếp được lưu xong nhưng câu trả lời bị mất, `lose-replies`: mọi file cho tới khi `normal`,
 *   `lose-everything`: mất mọi câu trả lời, như rớt WiFi; ba lệnh này chỉ có tác dụng khi mở trang qua cổng "lossy";
 * - `new-songs`: thêm ba bài vào thư viện giả, như lúc file vừa gửi được quét thấy;
 * - `off`: tắt server như bấm dừng trên điện thoại; `on`: bật lại.
 *
 * `on` đọc lại trang web, nên sửa trang xong không cần chạy lại Gradle.
 */
class DevTransferServer {
    private val build = File("build").absoluteFile
    private val stopFile = File(build, "dev-stop")
    private val commandFile = File(build, "dev-command")
    private val sink = DevSink(File(build, "dev-uploads"))
    private val music = FakeMusic(
        listOf("Trốn tìm" to "Đen Vâu", "<img src=x onerror=alert(1)>" to "Tester", "Bài \"ca\" \\ hè" to "Hà Anh Tuấn", "Có hẹn với thanh xuân" to "MONSTAR") +
            (5..3000).map { "Song $it" to "Artist ${it % 40}" },
    ).apply { tracks = tracks.map { it.copy(album = "Album ${it.id % 12}") } }
    private var server: TransferServer? = null
    private lateinit var proxy: LossyProxy

    @Test fun serveUntilStopped() {
        assumeTrue(System.getenv("MUN_DEV_SERVER") == "1")
        stopFile.delete()
        commandFile.delete()
        sink.root.deleteRecursively()
        val started = TimeSource.Monotonic.markNow()
        proxy = LossyProxy()
        try {
            open()
            println("Lossy: http://127.0.0.1:${proxy.port}")
            while (!stopFile.exists() && started.elapsedNow() < 30.minutes) {
                Thread.sleep(100)
                readCommand()?.let(::run)
            }
        } finally {
            sink.mode = "normal"
            proxy.close()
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
            "normal", "slow", "hang", "refuse", "full" -> {
                sink.mode = command
                proxy.repliesToLose = 0
                proxy.losesEverything = false
            }
            "lose-reply" -> proxy.repliesToLose = 1
            "lose-replies" -> proxy.repliesToLose = Int.MAX_VALUE
            "lose-everything" -> proxy.losesEverything = true
            "new-songs" -> music.tracks += List(3) { fakeTrack(100_000L + music.tracks.size + it, "Just sent $it", "Tester") }
            "off" -> close()
            "on" -> { close(); open() }
            else -> println("Unknown command")
        }
    }

    /** Như trong app: tắt rồi bật lại vẫn nhớ các file đã lưu. */
    private val ids = UploadIds()

    private fun open() {
        val page = File("src/main/assets/transfer/index.html").readBytes()
        val opened = TransferServer(sink, music, page, ids) { if (it !is TransferEvent.Progress) println(it) }
        server = opened
        proxy.target = opened.start("127.0.0.1")
        println("Dev server: http://127.0.0.1:${proxy.target}")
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
            println("Sink create: ${target.name}")
            return object : PendingTrack {
                override val output = pausing(target.outputStream())
                override fun commit(): String = target.name.also { println("Sink commit: $it") }
                override fun abort() {
                    target.delete()
                }
                override fun isStillSaved() = target.exists()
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

    /**
     * Đứng giữa trình duyệt và server, chuyển nguyên từng byte. Khi được yêu cầu, bỏ câu trả lời và ngắt kết nối
     * đột ngột (RST), như lúc mất mạng ngay sau khi điện thoại lưu xong.
     */
    private class LossyProxy : AutoCloseable {
        private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = listener.localPort
        @Volatile var target = 0
        @Volatile var repliesToLose = 0
        @Volatile var losesEverything = false

        init {
            thread(isDaemon = true) {
                while (!listener.isClosed) runCatching { connect(listener.accept()) }
            }
        }

        private fun connect(browser: Socket) {
            val phone = try {
                Socket("127.0.0.1", target)
            } catch (_: IOException) {
                return browser.close()
            }
            pump(browser, phone) { false }
            pump(phone, browser, ::shouldLose)
        }

        private fun pump(from: Socket, to: Socket, lose: (String) -> Boolean) = thread(isDaemon = true) {
            runCatching {
                val block = ByteArray(64 * 1024)
                while (true) {
                    val count = from.getInputStream().read(block)
                    if (count == -1) break
                    if (lose(String(block, 0, minOf(count, 12), Charsets.ISO_8859_1))) {
                        println("Reply lost")
                        to.setSoLinger(true, 0)
                        break
                    }
                    to.getOutputStream().write(block, 0, count)
                }
            }
            runCatching { to.close() }
            runCatching { from.close() }
        }

        @Synchronized
        private fun shouldLose(start: String): Boolean {
            if (losesEverything) return true
            if (repliesToLose == 0 || start != "HTTP/1.1 201") return false
            repliesToLose--
            return true
        }

        override fun close() = listener.close()
    }
}
