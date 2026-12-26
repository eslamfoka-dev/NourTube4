package com.nourtube.app.feature.downloads.ytdlp.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** تيستات منطق الوقت واللقطات — تتشغّل عند المدير وقت الدمج (لا كومبايل عندي). */
class DownloaderToolLogicTest {

    @Test
    fun `parse plain seconds`() {
        assertEquals(90_000L, parseTimestampMs("90"))
        assertEquals(12_500L, parseTimestampMs("12.5"))
        assertEquals(0L, parseTimestampMs("0"))
    }

    @Test
    fun `parse minutes and hours`() {
        assertEquals(90_000L, parseTimestampMs("1:30"))
        assertEquals(3_723_500L, parseTimestampMs("01:02:03.500"))
    }

    @Test
    fun `reject invalid timestamps`() {
        assertNull(parseTimestampMs(""))
        assertNull(parseTimestampMs("-5"))
        assertNull(parseTimestampMs("1:75"))
        assertNull(parseTimestampMs("abc"))
        assertNull(parseTimestampMs("1:2:3:4"))
    }

    @Test
    fun `format timestamps`() {
        assertEquals("1:30", formatTimestampMs(90_000))
        assertEquals("1:02:03", formatTimestampMs(3_723_000))
    }

    @Test
    fun `valid clips are sorted`() {
        val result = validateClips(
            listOf(ClipRangeInput("2:00", "2:10"), ClipRangeInput("0:10", "0:20")),
            durationMs = 600_000,
        )
        assertTrue(result is ClipValidation.Ok)
        val ranges = (result as ClipValidation.Ok).ranges
        assertEquals(10_000L, ranges[0].startMs)
        assertEquals(120_000L, ranges[1].startMs)
    }

    @Test
    fun `reject empty reversed overlapping and over-duration clips`() {
        assertTrue(validateClips(emptyList(), null) is ClipValidation.Error)
        assertTrue(
            validateClips(listOf(ClipRangeInput("0:20", "0:10")), null)
                is ClipValidation.Error
        )
        assertTrue(
            validateClips(
                listOf(ClipRangeInput("0:10", "0:30"), ClipRangeInput("0:20", "0:40")),
                null,
            ) is ClipValidation.Error
        )
        assertTrue(
            validateClips(listOf(ClipRangeInput("9:50", "10:10")), 600_000)
                is ClipValidation.Error
        )
    }
}
