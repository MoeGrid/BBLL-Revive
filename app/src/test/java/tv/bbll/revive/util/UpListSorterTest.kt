package tv.bbll.revive.util

import org.junit.Assert.assertEquals
import org.junit.Test

class UpListSorterTest {

    @Test
    fun mergeAndSortByUpdateTime_keepsLatestTimestampPerUpAndSortsDescending() {
        val input = listOf(
            UpListSorter.SortableUp("2", "UP-B", "https://b.jpg", latestUpdateSec = 100L),
            UpListSorter.SortableUp("1", "UP-A", "https://a1.jpg", latestUpdateSec = 200L),
            UpListSorter.SortableUp("2", "UP-B", "https://b2.jpg", latestUpdateSec = 300L),
            UpListSorter.SortableUp("1", "UP-A", "https://a2.jpg", latestUpdateSec = 150L),
            UpListSorter.SortableUp("3", "UP-C", "https://c.jpg", latestUpdateSec = 200L),
            UpListSorter.SortableUp("", "无效", null, latestUpdateSec = 999L)
        )
        val sorted = UpListSorter.mergeAndSortByUpdateTime(input)
        assertEquals(listOf("2", "1", "3"), sorted.map { it.uid })
        assertEquals(300L, sorted[0].latestUpdateSec)
        assertEquals("https://b2.jpg", sorted[0].avatarUrl)
        assertEquals(200L, sorted[1].latestUpdateSec)
        assertEquals("https://a1.jpg", sorted[1].avatarUrl)
    }

    @Test
    fun sortByName_deduplicatesAndSortsAlphabeticallyAndByPinyin() {
        val input = listOf(
            UpListSorter.SortableUp("3", "张大仙", null),
            UpListSorter.SortableUp("1", "B站老番茄", null),
            UpListSorter.SortableUp("2", "影视飓风", null),
            UpListSorter.SortableUp("4", "alpha", null),
            UpListSorter.SortableUp("2", "影视飓风重复", null),
            UpListSorter.SortableUp("5", "阿B", null)
        )
        val sorted = UpListSorter.sortByName(input)
        assertEquals(5, sorted.size)
        // English comes before Chinese in Locale.CHINA Collator; Chinese sorted by Pinyin: 阿(a) < 影(y) < 张(z)
        assertEquals(listOf("4", "1", "5", "2", "3"), sorted.map { it.uid })
    }
}
