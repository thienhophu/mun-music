package com.munmusic.app.transfer

/** Một dòng trong danh sách file. [size] là null khi file bị từ chối trước khi nhận byte nào. */
data class TransferRow(val id: Long, val event: TransferEvent, val size: Long?)

/** Các file của lần bật gần nhất, mới nhất đứng đầu. [saved] đếm mọi file đã lưu, kể cả file không còn trong [rows]. */
data class TransferLog(val rows: List<TransferRow> = emptyList(), val saved: Int = 0) {
    val items: List<TransferEvent> get() = rows.map { it.event }
    val failed: Int get() = rows.count { it.event is TransferEvent.Failed }

    /**
     * Mỗi file một dòng, giữ trạng thái mới nhất: file hỏng được gửi lại thì dòng cũ bị thay. Sự kiện chỉ có tên file,
     * nên dùng thêm kích thước để phân biệt các bài trùng tên ở thư mục khác nhau.
     */
    operator fun plus(event: TransferEvent): TransferLog {
        val size = (event as? TransferEvent.Progress)?.total
        fun TransferRow.fits() = this.event.name == event.name && (size == null || this.size == null || this.size == size)
        val old = rows.find { it.event is TransferEvent.Progress && it.fits() }
            ?: rows.find { it.event is TransferEvent.Failed && it.fits() }
        val saved = if (event is TransferEvent.Done) saved + 1 else saved

        // Tiến độ đổi vài lần mỗi giây: giữ nguyên chỗ để danh sách không nhảy.
        if (old != null && old.event is TransferEvent.Progress) {
            return TransferLog(rows.map { if (it === old) it.copy(event = event) else it }, saved)
        }
        val id = (rows.maxOfOrNull { it.id } ?: 0) + 1
        val all = listOf(TransferRow(id, event, size ?: old?.size)) + rows.filter { it !== old }
        // Quá dài thì bỏ dòng cũ nhất đã xong; file đang nhận luôn được giữ.
        val extra = if (all.size > MAX_ROWS) all.findLast { it.event !is TransferEvent.Progress } else null
        return TransferLog(if (extra == null) all else all.filter { it !== extra }, saved)
    }

    companion object {
        const val MAX_ROWS = 100
    }
}

/** Trạng thái phần nhận nhạc. Danh sách file vẫn còn sau khi tắt. */
sealed interface TransferState {
    val log: TransferLog
    val items: List<TransferEvent> get() = log.items

    data class Off(override val log: TransferLog = TransferLog()) : TransferState
    data class Starting(override val log: TransferLog = TransferLog()) : TransferState

    data class Running(val url: String, val pin: String, override val log: TransferLog) : TransferState {
        /** Không để PIN lọt vào log. */
        override fun toString() = "Running($url)"
    }

    data class Error(val message: String, override val log: TransferLog = TransferLog()) : TransferState
}

/** Server có thể báo kết quả cuối của file đang nhận cả sau khi đã tắt, nên trạng thái nào cũng nhận sự kiện. */
internal operator fun TransferState.plus(event: TransferEvent): TransferState = when (this) {
    is TransferState.Off -> copy(log = log + event)
    is TransferState.Starting -> copy(log = log + event)
    is TransferState.Running -> copy(log = log + event)
    is TransferState.Error -> copy(log = log + event)
}
