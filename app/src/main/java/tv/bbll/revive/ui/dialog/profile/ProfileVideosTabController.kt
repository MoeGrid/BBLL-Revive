package tv.bbll.revive.ui.dialog.profile

import android.content.Context
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.NetResultCallback
import tv.bbll.revive.network.NetworkManager
import tv.bbll.revive.network.response.BaseResponse
import tv.bbll.revive.network.response.UserDynamicResponse
import tv.bbll.revive.ui.adapter.MediaCardItem
import tv.bbll.revive.ui.adapter.MediaCardMapper
import tv.bbll.revive.ui.adapter.VideoGridAdapter
import tv.bbll.revive.ui.view.GridFocusRecyclerView
import tv.bbll.revive.util.VideoDateFilter
import tv.bbll.revive.util.dp

/**
 * Owns the 投稿 (Videos) tab inside [tv.bbll.revive.ui.dialog.UserProfileDialog]:
 * WBI + fallback pagination, silent jump-free multi-page auto-locate, and start/end date filtering.
 */
class ProfileVideosTabController(
    context: Context,
    private val scope: CoroutineScope,
    private val networkManager: NetworkManager,
    private val biliExtApi: BiliExtApi,
    private val focusCoordinator: ProfileFocusCoordinator,
    private val targetMid: Long,
    private val isSelf: Boolean,
    private val currentBvid: String,
    private val currentAid: Long,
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
            val res = biliExtApi.fetchUserVideos(targetMid, page, 30)
            if (!isHostShowing()) {
                loading = false
                return@launch
            }
            if (res.ok) {
                loading = false
                loadedOnce = true
                if (isTabActive()) onShowLoading(false)
                hasMore = res.hasMore
                val cards = res.entries.map {
                    MediaCardMapper.fromUserVideo(it, fallbackAuthor = displayNameProvider())
                }
                handlePageLoaded(cards, append)
                return@launch
            }

            // Fallback to legacy x/space/arc/list if WBI search is temporarily unavailable
            networkManager.getUserDynamic(
                targetMid.toString(),
                page,
                20,
                object : NetResultCallback<BaseResponse<UserDynamicResponse>> {
                    override fun onResponse(response: BaseResponse<UserDynamicResponse>?) {
                        loading = false
                        loadedOnce = true
                        if (!isHostShowing()) return
                        if (isTabActive()) onShowLoading(false)
                        val data = response?.data
                        if (data == null) {
                            if (append && page > 1) page--
                            onUpdateAdaptiveSize()
                            if (!append && adapter.itemCount == 0 && isTabActive()) {
                                onShowEmpty(res.errorMessage.ifEmpty { "暂无投稿视频" })
                            }
                            return
                        }
                        hasMore = data.has_more
                        val cards = data.archives.orEmpty().map { v ->
                            MediaCardMapper.fromVideo(v, fallbackUpName = displayNameProvider())
                        }
                        handlePageLoaded(cards, append)
                    }

                    override fun onFailure(th: Throwable?) {
                        loading = false
                        loadedOnce = true
                        if (append && page > 1) page--
                        if (isHostShowing() && isTabActive()) {
                            onShowLoading(false)
                            onUpdateAdaptiveSize()
                            if (!append && adapter.itemCount == 0) {
                                onShowEmpty("加载投稿视频失败: ${th?.message ?: "网络异常"}")
                            }
                        }
                    }
                }
            )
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

        // Silent multi-page auto-locate: hold off rendering until target video is found or window exhausted
        if (pendingAutoLocate && !userNavigated && isTabActive()) {
            val targetIdx = allLoadedVideos.indexOfFirst {
                (currentBvid.isNotEmpty() && it.bvid == currentBvid) ||
                    (currentAid > 0L && it.aid == currentAid)
            }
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
        private const val MAX_AUTO_LOCATE_PAGES = 6
        private const val MAX_FILTER_AUTO_FETCH_PAGES = 15
    }
}
