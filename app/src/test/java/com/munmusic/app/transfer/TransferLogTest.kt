package com.munmusic.app.transfer

import com.munmusic.app.transfer.TransferEvent.Done
import com.munmusic.app.transfer.TransferEvent.Failed
import com.munmusic.app.transfer.TransferEvent.Progress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferLogTest {
    private fun log(vararg events: TransferEvent) = events.fold(TransferLog(), TransferLog::plus)

    @Test fun oneRowFollowsAFileToTheEnd() {
        val log = log(Progress("a.mp3", 1, 10), Progress("a.mp3", 9, 10), Done("a.mp3"))
        assertEquals(listOf(Done("a.mp3")), log.items)
        assertEquals(1, log.saved)
        assertEquals(1, log(Progress("a.mp3", 1, 10), Progress("a.mp3", 9, 10)).items.size)
    }

    @Test fun theNewestFileIsFirst() =
        assertEquals(listOf(Progress("b.mp3", 1, 5), Done("a.mp3")), log(Progress("a.mp3", 1, 10), Done("a.mp3"), Progress("b.mp3", 1, 5)).items)

    @Test fun aFileSentAgainShowsOnlyItsLatestState() {
        val failed = log(Progress("a.mp3", 1, 10), Failed("a.mp3", "Lost"), Done("b.mp3"))
        assertEquals(1, failed.failed)
        val again = failed + Progress("a.mp3", 2, 10)
        assertEquals(listOf(Progress("a.mp3", 2, 10), Done("b.mp3")), again.items)
        assertEquals(0, again.failed)
        assertEquals(listOf(Done("a.mp3"), Done("b.mp3")), (again + Done("a.mp3")).items)
        assertEquals(2, (again + Done("a.mp3")).saved)
    }

    /** Bị từ chối ngay (hết chỗ) thì không có sự kiện tiến độ nào. */
    @Test fun aFileRefusedTwiceIsOneRow() {
        val log = log(Failed("a.mp3", "Full"), Failed("a.mp3", "Still full"))
        assertEquals(listOf(Failed("a.mp3", "Still full")), log.items)
        assertEquals(listOf(Progress("a.mp3", 1, 10)), (log + Progress("a.mp3", 1, 10)).items)
    }

    @Test fun filesWithTheSameNameInOtherFoldersKeepTheirOwnRow() {
        assertEquals(2, log(Progress("01.mp3", 1, 10), Done("01.mp3"), Progress("01.mp3", 1, 20)).items.size)
        assertEquals(
            listOf(Progress("01.mp3", 1, 20), Failed("01.mp3", "Lost")),
            log(Progress("01.mp3", 1, 10), Failed("01.mp3", "Lost"), Progress("01.mp3", 1, 20)).items,
        )
        assertEquals(2, log(Progress("01.mp3", 1, 10), Progress("01.mp3", 1, 20)).items.size)
    }

    @Test fun theListIsBoundedButTheCountIsNot() {
        val running = log(Progress("slow.wav", 1, 10))
        val log = (1..500).fold(running) { log, n -> log + Done("$n.mp3") }
        assertEquals(TransferLog.MAX_ROWS, log.rows.size)
        assertEquals(500, log.saved)
        assertEquals(Done("500.mp3"), log.items.first())
        assertTrue("still receiving", Progress("slow.wav", 1, 10) in log.items)
        assertEquals("keys are unique", log.rows.size, log.rows.map { it.id }.toSet().size)
    }

    @Test fun theLogSurvivesTurningOffAndErrors() {
        val running = TransferState.Running("http://x", "123456", log(Done("a.mp3")))
        assertEquals(listOf(Done("a.mp3")), TransferState.Off(running.log).items)
        val late = TransferState.Error("Gone", running.log).plus(Failed("b.mp3", "Lost"))
        assertEquals(listOf(Failed("b.mp3", "Lost"), Done("a.mp3")), late.items)
        assertEquals("Gone", (late as TransferState.Error).message)
    }

    @Test fun thePinStaysOutOfLogs() =
        assertFalse(TransferState.Running("http://x", "123456", TransferLog()).toString().contains("123456"))
}
