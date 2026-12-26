package com.munmusic.app.ui.library

import com.munmusic.app.ui.formatDuration
import org.junit.Assert.assertEquals
import org.junit.Test

class RowTextTest {
    @Test fun durationShowsHoursOnlyWhenNeeded() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("3:05", formatDuration(185_900))
        assertEquals("59:59", formatDuration(3_599_000))
        assertEquals("1:02:09", formatDuration(3_729_000))
    }

    @Test fun folderIsNamedAfterItsLastPart() {
        assertEquals("MunMusic", folderName("Music/MunMusic/", "Thư mục gốc"))
        assertEquals("Thư mục gốc", folderName("/", "Thư mục gốc"))
        assertEquals("Thư mục gốc", folderName("", "Thư mục gốc"))
    }
}
