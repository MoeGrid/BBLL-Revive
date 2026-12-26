package tv.bbll.revive.util

import java.text.Collator
import java.util.Locale

/**
 * Pure-JVM sorting and merging helpers for the followed UP主 sidebar list.
 */
object UpListSorter {

    data class SortableUp(
        val uid: String,
        val name: String,
        val avatarUrl: String?,
        val latestUpdateSec: Long = 0L,
        val followTimeSec: Long = 0L
    )

    /**
     * Merges recently updated UPs (keeping each UP's maximum latestUpdateSec) and sorts them
     * descending by latestUpdateSec, preserving first-seen order on ties.
     */
    fun mergeAndSortByUpdateTime(entries: List<SortableUp>): List<SortableUp> {
        if (entries.isEmpty()) return emptyList()
        val bestByUid = LinkedHashMap<String, SortableUp>(entries.size)
        for (entry in entries) {
            if (entry.uid.isEmpty() || entry.name.isEmpty()) continue
            val existing = bestByUid[entry.uid]
            if (existing == null) {
                bestByUid[entry.uid] = entry
            } else if (entry.latestUpdateSec > existing.latestUpdateSec) {
                bestByUid[entry.uid] = entry.copy(
                    avatarUrl = entry.avatarUrl?.takeIf { it.isNotEmpty() } ?: existing.avatarUrl
                )
            }
        }
        return bestByUid.values.sortedByDescending { it.latestUpdateSec }
    }

    /**
     * Deduplicates by uid and sorts by UP name ascending using Locale.CHINA Collator
     * (Chinese by Pinyin order, Latin case-insensitively).
     */
    fun sortByName(entries: List<SortableUp>): List<SortableUp> {
        if (entries.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<String, SortableUp>(entries.size)
        for (entry in entries) {
            if (entry.uid.isEmpty() || entry.name.isEmpty()) continue
            if (!deduped.containsKey(entry.uid)) {
                deduped[entry.uid] = entry
            }
        }
        val collator = Collator.getInstance(Locale.CHINA).apply {
            strength = Collator.SECONDARY
        }
        return deduped.values.sortedWith { a, b ->
            val cmp = collator.compare(a.name.trim(), b.name.trim())
            if (cmp != 0) cmp else a.name.compareTo(b.name, ignoreCase = true)
        }
    }
}
