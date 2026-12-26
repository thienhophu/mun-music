package com.munmusic.app.ui.collection

import androidx.annotation.StringRes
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
import com.munmusic.app.R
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

    /** Hàng đang kéo bị gỡ khỏi danh sách (quét lại): nó không còn nhận sự kiện thả tay, nên bỏ lần kéo ở đây. */
    fun dropIfGone() {
        val key = draggedKey ?: return
        if (saved().none { it.rowId == key }) cancel()
    }

    /** Bỏ thứ tự chưa lưu được. */
    fun discard() {
        local = null
    }

    private fun dragged(): LazyListItemInfo? =
        draggedKey?.let { key -> list.layoutInfo.visibleItemsInfo.find { it.key == key } }

    /** Đổi chỗ trên màn hình theo [swapFor]. */
    private fun settle() {
        val me = dragged() ?: return
        val rows = order
        val from = rows.indexOfFirst { it.rowId == me.key }
        // Vừa đổi chỗ mà danh sách chưa vẽ lại: số liệu còn cũ, đợi lượt sau.
        if (from < 0 || me.index != from + headerCount) return
        val visible = list.layoutInfo.visibleItemsInfo
        val swap = swapFor(me.box(), offset, visible.map { it.box() }, headerCount) ?: return
        if (swap.to !in rows.indices) return

        offset = swap.offset
        // Đổi chỗ với mục đầu đang thấy thì LazyColumn sẽ cuộn theo khóa của nó; giữ nguyên chỗ đang xem.
        val first = list.firstVisibleItemIndex
        if (me.index == first || swap.to + headerCount == first) {
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        }
        local = saved() to rows.toMutableList().apply { add(swap.to, removeAt(from)) }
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
                val bottomEdge = info.viewportEndOffset - info.afterContentPadding
                val step = scrollFor(me.offset + offset, me.size, bottomEdge)
                if (step != 0f) {
                    offset += list.scrollBy(step)
                    settle()
                }
            }
        }
    }
}

private fun LazyListItemInfo.box() = RowBox(index, offset, size)

/** Chỗ của một mục trong LazyColumn, tính bằng pixel. */
internal data class RowBox(val index: Int, val offset: Int, val size: Int)

/** [to] là vị trí bài mới trong playlist; [offset] là độ lệch mới để hàng vẫn nằm dưới ngón tay. */
internal data class Swap(val to: Int, val offset: Float)

/**
 * Hàng [me] đang kéo lệch [offset]: tâm của nó lấn sang hàng nào thì hai bên đổi chỗ. null khi chưa lấn sang hàng nào,
 * hoặc chỗ đó là mục đầu trang.
 */
internal fun swapFor(me: RowBox, offset: Float, visible: List<RowBox>, headerCount: Int): Swap? {
    val center = me.offset + offset + me.size / 2
    val other = visible.firstOrNull {
        it.index != me.index && it.index >= headerCount && center >= it.offset && center < it.offset + it.size
    } ?: return null
    val newTop = if (other.index > me.index) other.offset + other.size - me.size else other.offset
    return Swap(to = other.index - headerCount, offset = offset - (newTop - me.offset))
}

/** Hàng đang kéo vượt mép trên (0) hay [bottomEdge] thì danh sách cuộn bấy nhiêu, mỗi khung hình tối đa 1/4 hàng. */
internal fun scrollFor(top: Float, size: Int, bottomEdge: Int): Float {
    val past = when {
        top < 0 -> top
        top + size > bottomEdge -> top + size - bottomEdge
        else -> 0f
    }
    return past.coerceIn(-size / 4f, size / 4f)
}

internal enum class Direction(@StringRes val label: Int, val by: Int) {
    Up(R.string.move_up, -1),
    Down(R.string.move_down, 1),
}

/** Những cách đổi chỗ không cần kéo của bài ở vị trí [position] trong playlist có [count] bài. */
internal fun stepsFor(position: Int, count: Int): List<Direction> = buildList {
    if (position > 0) add(Direction.Up)
    if (position < count - 1) add(Direction.Down)
}
