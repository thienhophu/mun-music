package com.munmusic.app.ui.collection

import androidx.compose.foundation.lazy.LazyListState
import com.munmusic.app.collection.PlaylistEntry
import com.munmusic.app.playback.track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ba bài cao 100 px, đứng sau một mục đầu trang (index 0). */
class DragReorderTest {
    private val header = RowBox(index = 0, offset = 0, size = 150)
    private val rows = listOf(header, RowBox(1, 150, 100), RowBox(2, 250, 100), RowBox(3, 350, 100))

    private fun swap(index: Int, offset: Float) = swapFor(rows[index], offset, rows, headerCount = 1)

    @Test fun aSmallDragChangesNothing() {
        assertNull(swap(1, 0f))
        assertNull(swap(1, 49f))
        assertNull(swap(2, -49f))
    }

    @Test fun crossingIntoTheNextRowSwapsAndKeepsTheRowUnderTheFinger() {
        // Hàng đang ở 150, kéo xuống 60 px: sang chỗ mới ở 250 thì chỉ còn lệch -40 px.
        assertEquals(Swap(to = 1, offset = -40f), swap(1, 60f))
        assertEquals(Swap(to = 0, offset = 40f), swap(2, -60f))
    }

    @Test fun aLongDragJumpsSeveralRows() = assertEquals(Swap(to = 2, offset = 0f), swap(1, 200f))

    @Test fun theHeaderIsNeverATarget() = assertNull(swap(1, -100f))

    @Test fun draggingPastTheLastRowChangesNothing() = assertNull(swap(3, 500f))

    @Test fun rowsOfDifferentHeightsKeepTheRowUnderTheFinger() {
        val tall = listOf(header, RowBox(1, 150, 100), RowBox(2, 250, 160))
        // Xuống dưới hàng cao: chỗ mới bắt đầu ở 250 + 160 - 100 = 310.
        assertEquals(Swap(to = 1, offset = -40f), swapFor(tall[1], 120f, tall, headerCount = 1))
    }

    @Test fun theListScrollsOnlyWhenTheRowPassesAnEdge() {
        assertEquals(0f, scrollFor(top = 0f, size = 100, bottomEdge = 800))
        assertEquals(0f, scrollFor(top = 700f, size = 100, bottomEdge = 800))
        assertEquals(-10f, scrollFor(top = -10f, size = 100, bottomEdge = 800))
        assertEquals(10f, scrollFor(top = 710f, size = 100, bottomEdge = 800))
    }

    @Test fun oneScrollStepIsAtMostAQuarterOfTheRow() {
        assertEquals(-25f, scrollFor(top = -300f, size = 100, bottomEdge = 800))
        assertEquals(25f, scrollFor(top = 1500f, size = 100, bottomEdge = 800))
    }

    @Test fun eachRowOffersOnlyTheMovesThatExist() {
        assertEquals(emptyList<Direction>(), stepsFor(0, count = 1))
        assertEquals(listOf(Direction.Down), stepsFor(0, count = 3))
        assertEquals(listOf(Direction.Up, Direction.Down), stepsFor(1, count = 3))
        assertEquals(listOf(Direction.Up), stepsFor(2, count = 3))
    }

    private var saved = listOf(PlaylistEntry(1, track(1)), PlaylistEntry(2, track(2)))
    private val reorder = DragReorder(LazyListState(), headerCount = 1) { saved }

    @Test fun aDragEndsWhenItsRowLeavesTheList() {
        reorder.start(2)
        reorder.drag(30f)
        saved = saved.take(1)
        reorder.dropIfGone()
        assertNull(reorder.draggedKey)
        assertEquals(0f, reorder.offset, 0f)
    }

    @Test fun aDragGoesOnWhileItsRowIsStillThere() {
        reorder.start(2)
        saved = saved.reversed()
        reorder.dropIfGone()
        assertEquals(2L, reorder.draggedKey)
    }
}
