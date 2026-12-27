package tv.bbll.revive.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class VideoDateFilterTest {

    private fun cnEpochSec(year: Int, month: Int, day: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"))
        cal.set(year, month - 1, day, 12, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000L
    }

    @Test
    fun matchesAndHasPassedFilter_respectsYearAndMonthBoundaries() {
        val dec2025 = cnEpochSec(2025, 12, 10)
        val may2025 = cnEpochSec(2025, 5, 29)
        val nov2024 = cnEpochSec(2024, 11, 21)

        assertTrue(VideoDateFilter.matches(may2025, null, null))
        assertTrue(VideoDateFilter.matches(may2025, 2025, null))
        assertTrue(VideoDateFilter.matches(may2025, 2025, 5))
        assertFalse(VideoDateFilter.matches(may2025, 2025, 6))
        assertFalse(VideoDateFilter.matches(nov2024, 2025, null))

        // Pagination goes newest -> oldest:
        assertFalse(VideoDateFilter.hasPassedFilter(dec2025, 2025, 5))
        assertFalse(VideoDateFilter.hasPassedFilter(may2025, 2025, 5))
        assertTrue(VideoDateFilter.hasPassedFilter(nov2024, 2025, 5))
        assertTrue(VideoDateFilter.hasPassedFilter(nov2024, 2025, null))
        assertFalse(VideoDateFilter.hasPassedFilter(nov2024, 2024, null))
        assertFalse(VideoDateFilter.hasPassedFilter(nov2024, 2024, 11))
        assertTrue(VideoDateFilter.hasPassedFilter(nov2024, 2024, 12))
    }

    @Test
    fun buildYearAndMonthOptions_formatsCountsAndLabels() {
        val loaded = listOf(
            cnEpochSec(2026, 3, 1),
            cnEpochSec(2025, 5, 29),
            cnEpochSec(2025, 5, 10)
        )
        val yearsNoMore = VideoDateFilter.buildYearOptions(loaded, hasMore = false, currentYear = 2026)
        assertEquals(listOf(null, 2026, 2025), yearsNoMore.map { it.year })
        assertEquals("全部时间", yearsNoMore[0].label)
        assertEquals("2025年  (已加载 2)", yearsNoMore[2].label)

        val monthsNoMore = VideoDateFilter.buildMonthOptions(
            year = 2025,
            loadedTimestamps = loaded,
            hasMore = false,
            nowYm = VideoDateFilter.YearMonth(2026, 12)
        )
        assertEquals(listOf(null, 5), monthsNoMore.map { it.month })
        assertEquals("5月  (已加载 2)", monthsNoMore[1].label)

        assertEquals("全部时间 ▾", VideoDateFilter.filterLabel(null, null))
        assertEquals("2025年 ▾", VideoDateFilter.filterLabel(2025, null))
        assertEquals("2025年5月 ▾", VideoDateFilter.filterLabel(2025, 5))
    }
}
