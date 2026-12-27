package tv.bbll.revive.util

import java.util.Calendar
import java.util.TimeZone

/**
 * Pure-JVM helpers for filtering UP主 videos by Year and optional Month (Asia/Shanghai timezone).
 */
object VideoDateFilter {

    private val cnTimeZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    data class YearMonth(val year: Int, val month: Int) // month: 1..12

    data class YearOption(
        val year: Int?, // null means "全部时间"
        val loadedCount: Int,
        val label: String
    )

    data class MonthOption(
        val month: Int?, // null means "全年"
        val loadedCount: Int,
        val label: String
    )

    fun extractYearMonth(pubSec: Long): YearMonth? {
        if (pubSec <= 0L) return null
        val cal = Calendar.getInstance(cnTimeZone)
        cal.timeInMillis = pubSec * 1000L
        return YearMonth(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1
        )
    }

    fun currentYearMonth(nowMs: Long = System.currentTimeMillis()): YearMonth {
        val cal = Calendar.getInstance(cnTimeZone)
        cal.timeInMillis = nowMs
        return YearMonth(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1
        )
    }

    fun matches(pubSec: Long, filterYear: Int?, filterMonth: Int?): Boolean {
        if (filterYear == null) return true
        val ym = extractYearMonth(pubSec) ?: return false
        if (ym.year != filterYear) return false
        return filterMonth == null || ym.month == filterMonth
    }

    /**
     * Returns true when [oldestLoadedPubSec] is already strictly earlier than the target
     * (filterYear, filterMonth), meaning newer-to-older pagination has passed all possible matches.
     */
    fun hasPassedFilter(oldestLoadedPubSec: Long, filterYear: Int, filterMonth: Int?): Boolean {
        if (oldestLoadedPubSec <= 0L) return false
        val ym = extractYearMonth(oldestLoadedPubSec) ?: return false
        if (ym.year < filterYear) return true
        if (ym.year > filterYear) return false
        return filterMonth != null && ym.month < filterMonth
    }

    fun filterLabel(filterYear: Int?, filterMonth: Int?): String = when {
        filterYear == null -> "全部时间 ▾"
        filterMonth == null -> "${filterYear}年 ▾"
        else -> "${filterYear}年${filterMonth}月 ▾"
    }

    fun emptyMessage(filterYear: Int?, filterMonth: Int?): String = when {
        filterYear == null -> "暂无投稿视频"
        filterMonth == null -> "${filterYear}年 暂无投稿视频"
        else -> "${filterYear}年${filterMonth}月 暂无投稿视频"
    }

    fun buildYearOptions(
        loadedTimestamps: List<Long>,
        hasMore: Boolean,
        currentYear: Int = currentYearMonth().year
    ): List<YearOption> {
        val countsByYear = LinkedHashMap<Int, Int>()
        var minYear = currentYear
        var maxYear = currentYear
        var anyValid = false
        for (ts in loadedTimestamps) {
            val ym = extractYearMonth(ts) ?: continue
            countsByYear[ym.year] = (countsByYear[ym.year] ?: 0) + 1
            if (!anyValid) {
                minYear = ym.year
                maxYear = ym.year
                anyValid = true
            } else {
                if (ym.year < minYear) minYear = ym.year
                if (ym.year > maxYear) maxYear = ym.year
            }
        }
        val floorYear = if (hasMore) {
            minOf(minYear, currentYear - 8).coerceAtLeast(2009)
        } else {
            minYear
        }
        val topYear = maxOf(maxYear, currentYear)

        val options = mutableListOf(YearOption(year = null, loadedCount = loadedTimestamps.size, label = "全部时间"))
        for (y in topYear downTo floorYear) {
            val cnt = countsByYear[y] ?: 0
            if (!hasMore && cnt == 0) continue
            val label = if (cnt > 0) "${y}年  (已加载 $cnt)" else "${y}年"
            options.add(YearOption(year = y, loadedCount = cnt, label = label))
        }
        return options
    }

    fun buildMonthOptions(
        year: Int,
        loadedTimestamps: List<Long>,
        hasMore: Boolean,
        nowYm: YearMonth = currentYearMonth()
    ): List<MonthOption> {
        val countsByMonth = HashMap<Int, Int>()
        var yearTotal = 0
        for (ts in loadedTimestamps) {
            val ym = extractYearMonth(ts) ?: continue
            if (ym.year == year) {
                countsByMonth[ym.month] = (countsByMonth[ym.month] ?: 0) + 1
                yearTotal++
            }
        }
        val maxMonth = if (year >= nowYm.year) nowYm.month.coerceIn(1, 12) else 12
        val allLabel = if (yearTotal > 0) "${year}年 全部月份  (已加载 $yearTotal)" else "${year}年 全部月份"
        val options = mutableListOf(MonthOption(month = null, loadedCount = yearTotal, label = allLabel))
        for (m in maxMonth downTo 1) {
            val cnt = countsByMonth[m] ?: 0
            if (!hasMore && cnt == 0) continue
            val label = if (cnt > 0) "${m}月  (已加载 $cnt)" else "${m}月"
            options.add(MonthOption(month = m, loadedCount = cnt, label = label))
        }
        return options
    }
}
