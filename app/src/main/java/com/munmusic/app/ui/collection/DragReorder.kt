package com.munmusic.app.ui.collection

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.munmusic.app.collection.PlaylistEntry

/**
 * Kéo một hàng của playlist tới chỗ khác. Trong lúc kéo chỉ danh sách trên màn hình đổi; thả tay mới ghi vào
 * database, bằng cặp vị trí mà [end] trả về.
 *
 * [headerCount] là số mục của LazyColumn đứng trước bài đầu tiên. Khóa của mỗi bài là [PlaylistEntry.rowId].
 */
@Stable
internal class DragReorder(
    private val list: LazyListState,
    private val headerCount: Int,
    private val saved: () -> List<PlaylistEntry>,
) {
    /** Thứ tự đang kéo dở, chỉ còn đúng khi danh sách đã lưu chưa đổi. */
    private var local by mutableStateOf<Pair<List<PlaylistEntry>, List<PlaylistEntry>>?>(null)

    val order: List<PlaylistEntry>
        get() {
            val current = saved()
            return local?.takeIf { it.first === current }?.second ?: current
        }

    var draggedKey by mutableStateOf<Long?>(null)
        private set

    /** Hàng đang kéo lệch bao nhiêu pixel so với chỗ của nó trong danh sách. */
    var offset by mutableFloatStateOf(0f)
        private set

    fun start(rowId: Long) {
        draggedKey = rowId
        offset = 0f
    }

    fun drag(pixels: Float) {
        offset += pixels
        settle()
    }

    /** Vị trí cũ và mới của hàng vừa thả; null khi nó không đổi chỗ. */
    fun end(): Pair<Int, Int>? {
        val key = draggedKey
        val from = saved().indexOfFirst { it.rowId == key }
        val to = order.indexOfFirst { it.rowId == key }
        draggedKey = null
        offset = 0f
        return if (from >= 0 && to >= 0 && from != to) from to to else null
    }

    fun cancel() {
        draggedKey = null
        offset = 0f
        discard()
    }

    /** Bỏ thứ tự chưa lưu được. */
    fun discard() {
        local = null
    }

    private fun dragged(): LazyListItemInfo? =
        draggedKey?.let { key -> list.layoutInfo.visibleItemsInfo.find { it.key == key } }

    /** Tâm hàng đang kéo lấn sang hàng nào thì hai bên đổi chỗ. */
    private fun settle() {
        val me = dragged() ?: return
        val rows = order
        val from = rows.indexOfFirst { it.rowId == me.key }
        // Vừa đổi chỗ mà danh sách chưa vẽ lại: số liệu còn cũ, đợi lượt sau.
        if (from < 0 || me.index != from + headerCount) return
        val center = me.offset + offset + me.size / 2
        val other = list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != me.key && it.index >= headerCount && center >= it.offset && center < it.offset + it.size
        } ?: return
        val to = other.index - headerCount
        if (to !in rows.indices) return

        val newTop = if (to > from) other.offset + other.size - me.size else other.offset
        offset -= newTop - me.offset
        // Đổi chỗ với mục đầu đang thấy thì LazyColumn sẽ cuộn theo khóa của nó; giữ nguyên chỗ đang xem.
        if (me.index == list.firstVisibleItemIndex || other.index == list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        local = saved() to rows.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Kéo tới mép trên hoặc dưới thì danh sách tự cuộn. */
    @Composable
    fun AutoScroll() {
        val dragging = draggedKey != null
        LaunchedEffect(this, dragging) {
            while (dragging) {
                withFrameNanos {}
                val me = dragged() ?: continue
                val info = list.layoutInfo
                val top = me.offset + offset
                val bottom = top + me.size
                val bottomEdge = info.viewportEndOffset - info.afterContentPadding
                val past = when {
                    top < 0 -> top
                    bottom > bottomEdge -> bottom - bottomEdge
                    else -> 0f
                }
                if (past != 0f) {
                    offset += list.scrollBy(past.coerceIn(-me.size / 4f, me.size / 4f))
                    settle()
                }
            }
        }
    }
}
