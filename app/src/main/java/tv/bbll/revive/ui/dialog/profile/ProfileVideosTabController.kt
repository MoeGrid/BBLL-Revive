package tv.bbll.revive.ui.dialog.profile

import android.content.Context
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.NetworkManager
import tv.bbll.revive.ui.adapter.MediaCardItem
import tv.bbll.revive.ui.adapter.MediaCardMapper
import tv.bbll.revive.ui.adapter.VideoGridAdapter
import tv.bbll.revive.ui.view.GridFocusRecyclerView
import tv.bbll.revive.util.VideoDateFilter
import tv.bbll.revive.util.dp

/**
 * Owns the 投稿 (Videos) tab inside [tv.bbll.revive.ui.dialog.UserProfileDialog]:
 * WBI + `arc/list` fallback pagination, silent multi-page & binary-search auto-locate by pubdate,
 * and start/end date filtering with binary page jump for deep historical archives.
 */
class ProfileVideosTabController(
    context: Context,
    private val scope: CoroutineScope,
    @Suppress("UNUSED_PARAMETER")
    private val networkManager: NetworkManager,
    private val biliExtApi: BiliExtApi,
    private val focusCoordinator: ProfileFocusCoordinator,
    private val targetMid: Long,
    private val isSelf: Boolean,
    private val currentBvid: String,
    private val currentAid: Long,
    private val currentPubDateSec: Long = 0L,
    private val displayNameProvider: () -> String,
    private val isHostShowing: () -> Boolean,
    private val isTabActive: () -> Boolean,
    private val onShowLoading: (Boolean) -> Unit,
    private val onHideEmpty: () -> Unit,
    private val onShowEmpty: (String) -> Unit,
    private val onUpdateAdaptiveSize: () -> Unit,
    private val onUpdateTabStyles: () -> Unit,
    private val onSelectVideo: (MediaCardItem) -> Unit
) {

    val recyclerView: GridFocusRecyclerView
    val adapter: VideoGridAdapter

    val allLoadedVideos = mutableListOf<MediaCardItem>()
    var filterStart: VideoDateFilter.DateBound? = null
        private set
    var filterEnd: VideoDateFilter.DateBound? = null
        private set
    var hasMore: Boolean = true
        private set
    var loadedOnce: Boolean = false
        private set

    private var totalVideosCount = 0
    private var jumpedFromPage1 = false
    private var filterFetchRemainingPages = 0
    private var page = 1
    private var loading = false
    private var didAutoLocateVideo = false
    private var pendingAutoLocate = !isSelf && (currentBvid.isNotEmpty() || currentAid > 0L)
    private var userNavigated = false
    private var autoLocateGeneration = 0

    val itemCount: Int
        get() = adapter.itemCount

    init {
        recyclerView = GridFocusRecyclerView(context).apply {
            focusCoordinator.configureRecyclerView(this)
            layoutManager = GridLayoutManager(context, 3)
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(16f))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0) maybeLoadMore()
                }
            })
        }
        adapter = VideoGridAdapter { item -> onSelectVideo(item) }
        recyclerView.adapter = adapter
    }

    fun onUserDpadInteraction() {
        userNavigated = true
        pendingAutoLocate = false
        autoLocateGeneration++
    }

    fun onTabSelected() {
        if (!loadedOnce) {
            load(append = false)
        } else if (adapter.itemCount == 0) {
            onShowEmpty("暂无投稿视频")
        }
    }

    fun maybeLoadMore() {
        if (loading || !hasMore) return
        val fs = filterStart
        if (fs != null) {
            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            if (VideoDateFilter.hasPassedRange(oldestSec, fs)) return
        }
        val grid = recyclerView.layoutManager as? GridLayoutManager ?: return
        val last = grid.findLastVisibleItemPosition()
        if (last >= adapter.itemCount - 9 || last == RecyclerView.NO_POSITION) {
            page++
            load(append = true)
        }
    }

    fun applyDateRange(
        rawStart: VideoDateFilter.DateBound?,
        rawEnd: VideoDateFilter.DateBound?
    ) {
        val (normStart, normEnd) = VideoDateFilter.normalizeBounds(rawStart, rawEnd)
        filterStart = normStart
        filterEnd = normEnd
        pendingAutoLocate = false
        userNavigated = true
        autoLocateGeneration++
        focusCoordinator.resetForFilterChange()
        onUpdateTabStyles()

        if (filterStart == null && filterEnd == null && jumpedFromPage1) {
            jumpedFromPage1 = false
            filterFetchRemainingPages = 0
            page = 1
            hasMore = true
            allLoadedVideos.clear()
            adapter.submitList(emptyList(), append = false)
            load(append = false)
            return
        }

        val filtered = allLoadedVideos.filter {
            VideoDateFilter.matchesRange(it.pubTimestampSec, filterStart, filterEnd)
        }
        adapter.submitList(filtered, append = false)
        recyclerView.scrollToPosition(0)
        onHideEmpty()
        onShowLoading(false)
        onUpdateAdaptiveSize()

        if (filterStart != null || filterEnd != null) {
            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            val passed = VideoDateFilter.hasPassedRange(oldestSec, filterStart)
            val endSec = VideoDateFilter.endSecOf(filterEnd)
            val totalPages = computeTotalPages()
            if (filtered.isEmpty() && endSec != null && oldestSec > endSec && totalPages > page && !loading) {
                filterFetchRemainingPages = MAX_FILTER_AUTO_FETCH_PAGES
                onShowLoading(true)
                binaryJumpToDateRange(filterStart, filterEnd, endSec, totalPages)
                return
            }
            if (hasMore && !passed) {
                filterFetchRemainingPages = MAX_FILTER_AUTO_FETCH_PAGES
                if (filtered.isEmpty()) {
                    onShowLoading(true)
                }
                if (!loading) {
                    page++
                    load(append = true)
                }
            } else {
                filterFetchRemainingPages = 0
                if (filtered.isEmpty()) {
                    onShowEmpty(VideoDateFilter.emptyMessage(filterStart, filterEnd))
                }
            }
        } else {
            filterFetchRemainingPages = 0
            if (filtered.isEmpty() && loadedOnce) {
                onShowEmpty("暂无投稿视频")
            }
        }
    }

    fun load(append: Boolean) {
        if (targetMid <= 0L || loading) return
        loading = true
        if (!append && isTabActive()) {
            onShowLoading(true)
            onHideEmpty()
        }
        scope.launch {
            val res = biliExtApi.fetchUserVideos(targetMid, page, PAGE_SIZE)
            loading = false
            loadedOnce = true
            if (!isHostShowing()) return@launch
            if (res.ok) {
                if (res.total > totalVideosCount) {
                    totalVideosCount = res.total
                }
                if (isTabActive()) onShowLoading(false)
                hasMore = res.hasMore
                val cards = res.entries.map {
                    MediaCardMapper.fromUserVideo(it, fallbackAuthor = displayNameProvider())
                }
                handlePageLoaded(cards, append)
            } else {
                if (append && page > 1) page--
                if (isTabActive()) {
                    onShowLoading(false)
                    onUpdateAdaptiveSize()
                    if (!append && adapter.itemCount == 0) {
                        onShowEmpty(res.errorMessage.ifEmpty { "暂无投稿视频" })
                    }
                }
            }
        }
    }

    private fun computeTotalPages(): Int =
        if (totalVideosCount > 0) ((totalVideosCount + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1) else 0

    private fun isTargetVideo(item: MediaCardItem): Boolean =
        (currentBvid.isNotEmpty() && item.bvid == currentBvid) ||
            (currentAid > 0L && item.aid == currentAid)

    private fun binaryLocateByPubDate(targetPubSec: Long, totalPages: Int) {
        loading = true
        onShowLoading(true)
        onHideEmpty()
        val gen = ++autoLocateGeneration
        scope.launch {
            var lo = 2
            var hi = totalPages
            var hitPage = -1
            var hitCards: List<MediaCardItem>? = null
            var hitHasMore = false
            var straddlePage = -1
            var probes = 0

            suspend fun fetchCards(pn: Int): Pair<List<MediaCardItem>, Boolean>? {
                val res = biliExtApi.fetchUserVideos(targetMid, pn, PAGE_SIZE)
                if (!res.ok || res.entries.isEmpty()) return null
                if (res.total > totalVideosCount) totalVideosCount = res.total
                val cards = res.entries.map {
                    MediaCardMapper.fromUserVideo(it, fallbackAuthor = displayNameProvider())
                }
                return cards to res.hasMore
            }

            while (lo <= hi && probes < MAX_BINARY_PROBES) {
                if (!isHostShowing() || userNavigated || autoLocateGeneration != gen) {
                    loading = false
                    return@launch
                }
                probes++
                val midPn = (lo + hi) / 2
                val fetched = fetchCards(midPn) ?: break
                val (cards, more) = fetched
                if (cards.any { isTargetVideo(it) }) {
                    hitPage = midPn
                    hitCards = cards
                    hitHasMore = more
                    break
                }
                val firstSec = cards.firstOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
                val lastSec = cards.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
                if (firstSec == 0L || lastSec == 0L) break
                if (firstSec >= targetPubSec && targetPubSec >= lastSec) {
                    straddlePage = midPn
                    break
                } else if (targetPubSec > firstSec) {
                    hi = midPn - 1
                } else {
                    lo = midPn + 1
                }
            }

            // Check immediate neighbors in case identical timestamps straddle a page boundary
            if (hitPage < 0 && straddlePage > 0) {
                for (neighbor in listOf(straddlePage - 1, straddlePage + 1)) {
                    if (neighbor < 2 || neighbor > totalPages) continue
                    if (!isHostShowing() || userNavigated || autoLocateGeneration != gen) {
                        loading = false
                        return@launch
                    }
                    val fetched = fetchCards(neighbor) ?: continue
                    if (fetched.first.any { isTargetVideo(it) }) {
                        hitPage = neighbor
                        hitCards = fetched.first
                        hitHasMore = fetched.second
                        break
                    }
                }
            }

            loading = false
            if (!isHostShowing() || userNavigated || autoLocateGeneration != gen) return@launch
            pendingAutoLocate = false
            didAutoLocateVideo = true
            onShowLoading(false)

            val resolvedCards = hitCards
            if (hitPage > 0 && resolvedCards != null) {
                val targetIdx = resolvedCards.indexOfFirst { isTargetVideo(it) }.coerceAtLeast(0)
                allLoadedVideos.clear()
                allLoadedVideos.addAll(resolvedCards)
                page = hitPage
                hasMore = hitHasMore
                jumpedFromPage1 = hitPage > 1
                adapter.submitList(allLoadedVideos, append = false)
                onUpdateAdaptiveSize()
                focusCoordinator.pendingScrollTargetPos = targetIdx
                recyclerView.scrollPositionToCenter(targetIdx)
                focusCoordinator.focusRecyclerPositionAfterLayout(
                    rv = recyclerView,
                    targetPos = targetIdx,
                    shouldContinue = { autoLocateGeneration == gen },
                    onFocused = { maybeLoadMore() }
                )
            } else {
                // Fall back cleanly to page 1 already in allLoadedVideos
                adapter.submitList(allLoadedVideos, append = false)
                onUpdateAdaptiveSize()
                if (allLoadedVideos.isEmpty()) {
                    onShowEmpty("暂无投稿视频")
                } else {
                    focusCoordinator.focusRecyclerPositionAfterLayout(
                        rv = recyclerView,
                        targetPos = 0,
                        shouldContinue = { autoLocateGeneration == gen },
                        onFocused = { maybeLoadMore() }
                    )
                }
            }
        }
    }

    private fun binaryJumpToDateRange(
        startSnap: VideoDateFilter.DateBound?,
        endSnap: VideoDateFilter.DateBound?,
        endSec: Long,
        totalPages: Int
    ) {
        loading = true
        scope.launch {
            var lo = (page + 1).coerceAtMost(totalPages)
            var hi = totalPages
            var bestPage = -1
            var bestCards: List<MediaCardItem>? = null
            var bestHasMore = false
            var probes = 0

            while (lo <= hi && probes < MAX_BINARY_PROBES) {
                if (!isHostShowing() || filterStart != startSnap || filterEnd != endSnap) {
                    loading = false
                    return@launch
                }
                probes++
                val midPn = (lo + hi) / 2
                val res = biliExtApi.fetchUserVideos(targetMid, midPn, PAGE_SIZE)
                if (!res.ok || res.entries.isEmpty()) break
                if (res.total > totalVideosCount) totalVideosCount = res.total
                val cards = res.entries.map {
                    MediaCardMapper.fromUserVideo(it, fallbackAuthor = displayNameProvider())
                }
                val lastSec = cards.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
                if (lastSec == 0L) break
                if (lastSec <= endSec) {
                    bestPage = midPn
                    bestCards = cards
                    bestHasMore = res.hasMore
                    hi = midPn - 1
                } else {
                    lo = midPn + 1
                }
            }

            loading = false
            if (!isHostShowing() || filterStart != startSnap || filterEnd != endSnap) return@launch

            val resolved = bestCards
            if (bestPage > 0 && resolved != null) {
                page = bestPage
                hasMore = bestHasMore
                jumpedFromPage1 = bestPage > 1
                handlePageLoaded(resolved, append = false)
            } else {
                onShowLoading(false)
                onShowEmpty(VideoDateFilter.emptyMessage(filterStart, filterEnd))
            }
        }
    }

    private fun handlePageLoaded(cards: List<MediaCardItem>, append: Boolean) {
        if (!append) {
            allLoadedVideos.clear()
        }
        allLoadedVideos.addAll(cards)

        val hasRangeFilter = filterStart != null || filterEnd != null
        if (hasRangeFilter) {
            val matching = cards.filter { VideoDateFilter.matchesRange(it.pubTimestampSec, filterStart, filterEnd) }
            if (!append) {
                adapter.submitList(matching, append = false)
            } else if (matching.isNotEmpty()) {
                adapter.submitList(matching, append = true)
            }
            onUpdateAdaptiveSize()
            if (!isTabActive()) return

            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            val passed = VideoDateFilter.hasPassedRange(oldestSec, filterStart)
            if (!passed && hasMore && filterFetchRemainingPages > 0) {
                filterFetchRemainingPages--
                if (adapter.itemCount == 0) {
                    onShowLoading(true)
                    onHideEmpty()
                } else {
                    onShowLoading(false)
                }
                val startSnap = filterStart
                val endSnap = filterEnd
                scope.launch {
                    delay(100L)
                    if (isHostShowing() && filterStart == startSnap && filterEnd == endSnap && !loading && hasMore) {
                        page++
                        load(append = true)
                    }
                }
            } else {
                onShowLoading(false)
                if (adapter.itemCount == 0) {
                    if (!passed && hasMore) {
                        val label = VideoDateFilter.rangeButtonLabel(filterStart, filterEnd).removeSuffix(" ▾")
                        onShowEmpty("已翻找 ${allLoadedVideos.size} 个视频，暂未到达 $label，请再次点击筛选继续加载")
                    } else {
                        onShowEmpty(VideoDateFilter.emptyMessage(filterStart, filterEnd))
                    }
                }
            }
            return
        }

        // Silent auto-locate: check page 1 first, then binary-search by pubdate if deep in history
        if (pendingAutoLocate && !userNavigated && isTabActive()) {
            val targetIdx = allLoadedVideos.indexOfFirst { isTargetVideo(it) }
            if (targetIdx >= 0) {
                pendingAutoLocate = false
                didAutoLocateVideo = true
                onShowLoading(false)
                adapter.submitList(allLoadedVideos, append = false)
                onUpdateAdaptiveSize()
                val gen = ++autoLocateGeneration
                focusCoordinator.pendingScrollTargetPos = targetIdx
                recyclerView.scrollPositionToCenter(targetIdx)
                focusCoordinator.focusRecyclerPositionAfterLayout(
                    rv = recyclerView,
                    targetPos = targetIdx,
                    shouldContinue = { autoLocateGeneration == gen },
                    onFocused = { maybeLoadMore() }
                )
                return
            }

            val totalPages = computeTotalPages()
            val oldestOnPage1 = cards.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            if (!append && currentPubDateSec > 0L && oldestOnPage1 > currentPubDateSec && totalPages > 1) {
                binaryLocateByPubDate(currentPubDateSec, totalPages)
                return
            }

            if (hasMore && page < MAX_AUTO_LOCATE_PAGES) {
                onShowLoading(true)
                onHideEmpty()
                page++
                load(append = true)
                return
            }
            pendingAutoLocate = false
            didAutoLocateVideo = true
            onShowLoading(false)
            adapter.submitList(allLoadedVideos, append = false)
            onUpdateAdaptiveSize()
            if (allLoadedVideos.isEmpty()) {
                onShowEmpty("暂无投稿视频")
            } else {
                val gen = ++autoLocateGeneration
                focusCoordinator.focusRecyclerPositionAfterLayout(
                    rv = recyclerView,
                    targetPos = 0,
                    shouldContinue = { autoLocateGeneration == gen },
                    onFocused = { maybeLoadMore() }
                )
            }
            return
        }

        val submitFull = append && adapter.itemCount == 0 && allLoadedVideos.size > cards.size
        if (submitFull) {
            adapter.submitList(allLoadedVideos, append = false)
        } else {
            adapter.submitList(cards, append)
        }
        onUpdateAdaptiveSize()
        if (!append && adapter.itemCount == 0 && isTabActive()) {
            onShowEmpty("暂无投稿视频")
            return
        }
        if (!isTabActive()) return

        if (!append && !isSelf && !didAutoLocateVideo && cards.isNotEmpty()) {
            didAutoLocateVideo = true
            val gen = ++autoLocateGeneration
            focusCoordinator.focusRecyclerPositionAfterLayout(
                rv = recyclerView,
                targetPos = 0,
                shouldContinue = { autoLocateGeneration == gen },
                onFocused = { maybeLoadMore() }
            )
        } else {
            recyclerView.post { maybeLoadMore() }
        }
    }

    companion object {
        private const val PAGE_SIZE = 30
        private const val MAX_AUTO_LOCATE_PAGES = 6
        private const val MAX_FILTER_AUTO_FETCH_PAGES = 15
        private const val MAX_BINARY_PROBES = 12
    }
}
