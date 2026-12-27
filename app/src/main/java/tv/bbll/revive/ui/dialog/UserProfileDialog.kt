package tv.bbll.revive.ui.dialog

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.bbll.revive.AppState
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.NetResultCallback
import tv.bbll.revive.network.NetworkManager
import tv.bbll.revive.network.response.BaseResponse
import tv.bbll.revive.network.response.UserDynamicResponse
import tv.bbll.revive.ui.adapter.MediaCardItem
import tv.bbll.revive.ui.adapter.MediaCardMapper
import tv.bbll.revive.ui.adapter.VideoGridAdapter
import tv.bbll.revive.ui.dialog.profile.ProfileCollectionAdapter
import tv.bbll.revive.ui.dialog.profile.ProfileDynamicAdapter
import tv.bbll.revive.ui.dialog.profile.ProfileFocusCoordinator
import tv.bbll.revive.ui.dialog.profile.ProfileHeaderController
import tv.bbll.revive.ui.dialog.profile.ProfileQuickJumpRail
import tv.bbll.revive.ui.dialog.profile.VideoDateFilterDialog
import tv.bbll.revive.ui.view.GridFocusRecyclerView
import tv.bbll.revive.util.ThemePalette
import tv.bbll.revive.util.VideoDateFilter
import tv.bbll.revive.util.dp
import tv.bbll.revive.util.dpF

/**
 * Unified TV profile dialog merging the signed-in user card and UP host space card.
 * Defaults to the 投稿 (Videos) tab, and also provides 动态 (Dynamics) and 合集与系列 (Collections & Series).
 *
 * Delegates header UI/actions to [ProfileHeaderController], date filtering to [VideoDateFilterDialog],
 * right-side jump controls to [ProfileQuickJumpRail], and TV D-pad focus trapping to
 * [ProfileFocusCoordinator] + [GridFocusRecyclerView].
 */
class UserProfileDialog(
    context: Context,
    private val networkManager: NetworkManager,
    private val biliExtApi: BiliExtApi,
    private val appState: AppState,
    private val targetMid: Long,
    private val initialName: String = "",
    private val initialFace: String = "",
    private val isSelf: Boolean = false,
    private val currentBvid: String = "",
    private val currentAid: Long = 0L,
    private val onSelectVideo: (MediaCardItem) -> Unit,
    private val onOpenFollowing: (() -> Unit)? = null,
    private val onOpenFollowers: (() -> Unit)? = null,
    private val onSwitchAccount: (() -> Unit)? = null,
    private val onSignedOut: (() -> Unit)? = null,
    private val onFollowChanged: ((Boolean) -> Unit)? = null,
    private val defaultToDynamics: Boolean = false
) : Dialog(context) {

    private enum class Tab { VIDEOS, DYNAMICS, COLLECTIONS }
    private enum class SizeMode { COMPACT, MEDIUM, EXPANDED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeTab: Tab = if (defaultToDynamics) Tab.DYNAMICS else Tab.VIDEOS
    private var currentSizeMode: SizeMode? = null

    // Videos tab state
    private val allLoadedVideos = mutableListOf<MediaCardItem>()
    private var filterStart: VideoDateFilter.DateBound? = null
    private var filterEnd: VideoDateFilter.DateBound? = null
    private var filterFetchRemainingPages = 0
    private var videosPage = 1
    private var videosHasMore = true
    private var videosLoading = false
    private var videosLoadedOnce = false
    private var didAutoLocateVideo = false
    private var pendingAutoLocate = !isSelf && (currentBvid.isNotEmpty() || currentAid > 0L)
    private var userNavigatedVideos = false
    private var autoLocateGeneration = 0

    // Dynamics tab state
    private var dynamicsOffset = ""
    private var dynamicsHasMore = true
    private var dynamicsLoading = false
    private var dynamicsLoadedOnce = false

    // Collections tab state
    private var collectionsPage = 1
    private var collectionsHasMore = true
    private var collectionsLoading = false
    private var collectionsLoadedOnce = false
    private var activeCollection: BiliExtApi.CollectionEntry? = null
    private var colVideosPage = 1
    private var colVideosHasMore = true
    private var colVideosLoading = false

    // Controllers & views
    private lateinit var headerController: ProfileHeaderController
    private lateinit var quickJumpRail: ProfileQuickJumpRail
    private lateinit var focusCoordinator: ProfileFocusCoordinator

    private lateinit var tabVideos: TextView
    private lateinit var tabDynamics: TextView
    private lateinit var tabCollections: TextView
    private lateinit var btnTimeFilter: TextView

    private lateinit var contentRow: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyOrErrorTv: TextView
    private lateinit var videosRecycler: GridFocusRecyclerView
    private lateinit var dynamicsRecycler: GridFocusRecyclerView
    private lateinit var collectionsContainer: LinearLayout
    private lateinit var collectionBackRow: LinearLayout
    private lateinit var collectionBackBtn: TextView
    private lateinit var collectionDetailTitle: TextView
    private lateinit var collectionsRecycler: GridFocusRecyclerView
    private lateinit var collectionVideosRecycler: GridFocusRecyclerView

    private lateinit var videosAdapter: VideoGridAdapter
    private lateinit var dynamicsAdapter: ProfileDynamicAdapter
    private lateinit var collectionsAdapter: ProfileCollectionAdapter
    private lateinit var collectionVideosAdapter: VideoGridAdapter

    private val displayName: String
        get() = if (::headerController.isInitialized) headerController.displayName else initialName

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val dp = context.resources.displayMetrics.density
        val focusColor = ThemePalette.focusHighlightColor(context)
        val activeColor = ThemePalette.activeHighlightColor(context)

        focusCoordinator = ProfileFocusCoordinator(
            isHostShowing = { isShowing },
            activeRecyclerProvider = { currentActiveRecyclerView() },
            quickJumpRailProvider = { if (::quickJumpRail.isInitialized) quickJumpRail else null },
            onReleaseFocusToTop = { releaseListFocusToTop() },
            onTriggerLoadMore = { triggerLoadMoreForActiveTab() },
            onUpdateQuickJumpRail = { updateQuickJumpRail() },
            onUserDpadInteraction = {
                if (activeTab == Tab.VIDEOS) {
                    userNavigatedVideos = true
                    pendingAutoLocate = false
                    autoLocateGeneration++
                }
            }
        )

        headerController = ProfileHeaderController(
            context = context,
            scope = scope,
            networkManager = networkManager,
            biliExtApi = biliExtApi,
            appState = appState,
            targetMid = targetMid,
            initialName = initialName,
            initialFace = initialFace,
            isSelf = isSelf,
            isHostShowing = { isShowing },
            onDismissDialog = { dismiss() },
            onOpenFollowing = onOpenFollowing,
            onOpenFollowers = onOpenFollowers,
            onSwitchAccount = onSwitchAccount,
            onSignedOut = onSignedOut,
            onFollowChanged = onFollowChanged
        )

        val root = TvDialogs.createPanel(
            context = context,
            cornerRadiusDp = 16f,
            padHDp = 24f,
            padVDp = 18f
        )

        root.addView(headerController.rootView)

        root.addView(View(context).apply {
            setBackgroundColor(ThemePalette.dividerSubtleColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(1f).coerceAtLeast(1)
            ).apply {
                topMargin = context.dp(12f)
                bottomMargin = context.dp(10f)
            }
        })

        root.addView(buildTabBar(focusColor, activeColor))
        root.addView(buildContentArea(dp, focusColor, activeColor))
        focusCoordinator.attachGlobalFocusGuard(root)

        setContentView(root)
        videosRecycler.visibility = if (activeTab == Tab.VIDEOS) View.VISIBLE else View.GONE
        dynamicsRecycler.visibility = if (activeTab == Tab.DYNAMICS) View.VISIBLE else View.GONE
        collectionsContainer.visibility = if (activeTab == Tab.COLLECTIONS) View.VISIBLE else View.GONE
        updateTabStyles(focusColor, activeColor)

        headerController.loadProfileInfo()
        if (activeTab == Tab.DYNAMICS) {
            loadDynamics(append = false)
        } else {
            loadVideos(append = false)
        }

        if (isSelf) {
            (headerController.btnFollowing ?: tabVideos).requestFocus()
        } else if (activeTab == Tab.DYNAMICS) {
            tabDynamics.requestFocus()
        } else {
            tabVideos.requestFocus()
        }
    }

    override fun onStart() {
        super.onStart()
        updateAdaptiveSize(force = true)
    }

    override fun onStop() {
        scope.cancel()
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::focusCoordinator.isInitialized && focusCoordinator.handleDispatchKeyEvent(event, currentFocus)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab == Tab.COLLECTIONS && activeCollection != null) {
            exitCollectionDetail()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun computeDesiredSizeMode(): SizeMode {
        return when (activeTab) {
            Tab.VIDEOS -> when {
                !videosLoadedOnce -> if (isSelf) SizeMode.COMPACT else SizeMode.EXPANDED
                videosAdapter.itemCount == 0 -> SizeMode.COMPACT
                videosAdapter.itemCount <= 3 -> SizeMode.MEDIUM
                else -> SizeMode.EXPANDED
            }
            Tab.DYNAMICS -> when {
                !dynamicsLoadedOnce -> currentSizeMode ?: if (isSelf) SizeMode.COMPACT else SizeMode.EXPANDED
                dynamicsAdapter.itemCount == 0 -> SizeMode.COMPACT
                dynamicsAdapter.itemCount == 1 -> SizeMode.MEDIUM
                else -> SizeMode.EXPANDED
            }
            Tab.COLLECTIONS -> when {
                activeCollection != null -> SizeMode.EXPANDED
                !collectionsLoadedOnce -> currentSizeMode ?: SizeMode.COMPACT
                collectionsAdapter.itemCount == 0 -> SizeMode.COMPACT
                collectionsAdapter.itemCount <= 2 -> SizeMode.MEDIUM
                else -> SizeMode.EXPANDED
            }
        }
    }

    private fun updateAdaptiveSize(force: Boolean = false) {
        if (!::contentRow.isInitialized) return
        updateQuickJumpRail()
        val mode = computeDesiredSizeMode()
        if (!force && mode == currentSizeMode) return
        currentSizeMode = mode

        val dm = context.resources.displayMetrics
        val lp = contentRow.layoutParams as LinearLayout.LayoutParams
        val (targetW, targetH) = when (mode) {
            SizeMode.COMPACT -> {
                lp.height = context.dp(108f)
                lp.weight = 0f
                (dm.widthPixels * 0.60f).toInt().coerceAtLeast(context.dp(540f)) to ViewGroup.LayoutParams.WRAP_CONTENT
            }
            SizeMode.MEDIUM -> {
                lp.height = context.dp(232f)
                lp.weight = 0f
                (dm.widthPixels * 0.76f).toInt().coerceAtLeast(context.dp(660f)) to ViewGroup.LayoutParams.WRAP_CONTENT
            }
            SizeMode.EXPANDED -> {
                lp.height = 0
                lp.weight = 1f
                (dm.widthPixels * 0.88f).toInt().coerceAtLeast(context.dp(760f)) to
                    (dm.heightPixels * 0.88f).toInt().coerceAtLeast(context.dp(480f))
            }
        }
        contentRow.layoutParams = lp
        window?.setLayout(targetW, targetH)
    }

    private fun releaseListFocusToTop() {
        val target: View = when (activeTab) {
            Tab.VIDEOS -> tabVideos
            Tab.DYNAMICS -> tabDynamics
            Tab.COLLECTIONS -> if (activeCollection != null) collectionBackBtn else tabCollections
        }
        target.requestFocus()
    }

    private fun triggerLoadMoreForActiveTab() {
        when (activeTab) {
            Tab.VIDEOS -> maybeLoadMoreVideos()
            Tab.DYNAMICS -> maybeLoadMoreDynamics()
            Tab.COLLECTIONS -> {
                val col = activeCollection
                if (col != null) {
                    val grid = collectionVideosRecycler.layoutManager as? GridLayoutManager ?: return
                    val last = grid.findLastVisibleItemPosition()
                    if (!colVideosLoading && colVideosHasMore && (last >= collectionVideosAdapter.itemCount - 9 || last == RecyclerView.NO_POSITION)) {
                        colVideosPage++
                        loadCollectionVideos(col, append = true)
                    }
                } else {
                    val grid = collectionsRecycler.layoutManager as? GridLayoutManager ?: return
                    val last = grid.findLastVisibleItemPosition()
                    if (!collectionsLoading && collectionsHasMore && (last >= collectionsAdapter.itemCount - 4 || last == RecyclerView.NO_POSITION)) {
                        collectionsPage++
                        loadCollections(append = true)
                    }
                }
            }
        }
    }

    private fun maybeLoadMoreVideos() {
        if (videosLoading || !videosHasMore) return
        val fs = filterStart
        if (fs != null) {
            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            if (VideoDateFilter.hasPassedRange(oldestSec, fs)) return
        }
        val grid = videosRecycler.layoutManager as? GridLayoutManager ?: return
        val last = grid.findLastVisibleItemPosition()
        if (last >= videosAdapter.itemCount - 9 || last == RecyclerView.NO_POSITION) {
            videosPage++
            loadVideos(append = true)
        }
    }

    private fun maybeLoadMoreDynamics() {
        if (dynamicsLoading || !dynamicsHasMore) return
        val lm = dynamicsRecycler.layoutManager as? LinearLayoutManager ?: return
        val last = lm.findLastVisibleItemPosition()
        if (last >= dynamicsAdapter.itemCount - 5 || last == RecyclerView.NO_POSITION) {
            loadDynamics(append = true)
        }
    }

    private fun buildTabBar(focusColor: Int, activeColor: Int): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10f) }
        }

        fun makeTab(label: String, tab: Tab): TextView = TextView(context).apply {
            id = View.generateViewId()
            text = label
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            isClickable = true
            setPadding(context.dp(18f), context.dp(7f), context.dp(18f), context.dp(7f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(10f) }
            setOnFocusChangeListener { _, _ -> updateTabStyles(focusColor, activeColor) }
            setOnClickListener { switchTab(tab, focusColor, activeColor) }
        }

        tabVideos = makeTab("投稿", Tab.VIDEOS)
        tabDynamics = makeTab("动态", Tab.DYNAMICS)
        tabCollections = makeTab("合集与系列", Tab.COLLECTIONS)

        btnTimeFilter = TextView(context).apply {
            id = View.generateViewId()
            text = VideoDateFilter.rangeButtonLabel(filterStart, filterEnd)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(context.dp(14f), context.dp(7f), context.dp(14f), context.dp(7f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnFocusChangeListener { _, _ -> updateTabStyles(focusColor, activeColor) }
            setOnClickListener {
                VideoDateFilterDialog.show(
                    context = context,
                    timestamps = allLoadedVideos.map { it.pubTimestampSec },
                    videosHasMore = videosHasMore,
                    initialStart = filterStart,
                    initialEnd = filterEnd
                ) { start, end ->
                    applyVideoDateRange(start, end, focusColor, activeColor)
                }
            }
        }

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        tabVideos.nextFocusLeftId = tabVideos.id
        tabVideos.nextFocusRightId = tabDynamics.id
        tabDynamics.nextFocusLeftId = tabVideos.id
        tabDynamics.nextFocusRightId = tabCollections.id
        tabCollections.nextFocusLeftId = tabDynamics.id

        btnTimeFilter.nextFocusLeftId = tabCollections.id
        btnTimeFilter.nextFocusRightId = btnTimeFilter.id
        btnTimeFilter.nextFocusUpId = headerController.topFocusTargetId(btnTimeFilter.id)

        row.addView(tabVideos)
        row.addView(tabDynamics)
        row.addView(tabCollections)
        row.addView(spacer)
        row.addView(btnTimeFilter)
        return row
    }

    private fun updateTabStyles(focusColor: Int, activeColor: Int) {
        val radius = context.dpF(14f)
        fun style(tv: TextView, selected: Boolean) {
            val bgColor = when {
                tv.hasFocus() -> focusColor
                selected -> activeColor
                else -> ThemePalette.surfaceButtonMutedColor
            }
            tv.background = ThemePalette.roundedDrawable(bgColor, radius)
            tv.setTextColor(if (tv.hasFocus() || selected) Color.WHITE else ThemePalette.textSecondaryColor)
        }
        style(tabVideos, activeTab == Tab.VIDEOS)
        style(tabDynamics, activeTab == Tab.DYNAMICS)
        style(tabCollections, activeTab == Tab.COLLECTIONS)
        if (::btnTimeFilter.isInitialized) {
            val showFilter = activeTab == Tab.VIDEOS
            btnTimeFilter.visibility = if (showFilter) View.VISIBLE else View.GONE
            tabCollections.nextFocusRightId = if (showFilter) btnTimeFilter.id else tabCollections.id
            if (showFilter) {
                btnTimeFilter.text = VideoDateFilter.rangeButtonLabel(filterStart, filterEnd)
                style(btnTimeFilter, filterStart != null || filterEnd != null)
            }
            if (::quickJumpRail.isInitialized) {
                val topTarget = if (showFilter) btnTimeFilter.id else headerController.topFocusTargetId(tabCollections.id)
                quickJumpRail.updateTopFocusTarget(topTarget)
            }
        }
    }

    private fun applyVideoDateRange(
        rawStart: VideoDateFilter.DateBound?,
        rawEnd: VideoDateFilter.DateBound?,
        focusColor: Int,
        activeColor: Int
    ) {
        val (normStart, normEnd) = VideoDateFilter.normalizeBounds(rawStart, rawEnd)
        filterStart = normStart
        filterEnd = normEnd
        pendingAutoLocate = false
        userNavigatedVideos = true
        autoLocateGeneration++
        focusCoordinator.resetForFilterChange()
        updateTabStyles(focusColor, activeColor)

        val filtered = allLoadedVideos.filter {
            VideoDateFilter.matchesRange(it.pubTimestampSec, filterStart, filterEnd)
        }
        videosAdapter.submitList(filtered, append = false)
        videosRecycler.scrollToPosition(0)
        emptyOrErrorTv.visibility = View.GONE
        progressBar.visibility = View.GONE
        updateAdaptiveSize()

        if (filterStart != null || filterEnd != null) {
            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            val passed = VideoDateFilter.hasPassedRange(oldestSec, filterStart)
            if (videosHasMore && !passed) {
                filterFetchRemainingPages = MAX_FILTER_AUTO_FETCH_PAGES
                if (filtered.isEmpty()) {
                    progressBar.visibility = View.VISIBLE
                }
                if (!videosLoading) {
                    videosPage++
                    loadVideos(append = true)
                }
            } else {
                filterFetchRemainingPages = 0
                if (filtered.isEmpty()) {
                    showEmpty(VideoDateFilter.emptyMessage(filterStart, filterEnd))
                }
            }
        } else {
            filterFetchRemainingPages = 0
            if (filtered.isEmpty() && videosLoadedOnce) {
                showEmpty("暂无投稿视频")
            }
        }
    }

    private fun buildContentArea(dp: Float, focusColor: Int, activeColor: Int): View {
        contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val area = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f
            )
        }

        // 1. Videos (投稿)
        videosRecycler = createProfileRecyclerView().apply {
            layoutManager = GridLayoutManager(context, 3)
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(16f))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0) maybeLoadMoreVideos()
                }
            })
        }
        videosAdapter = VideoGridAdapter { item ->
            dismiss()
            onSelectVideo(item)
        }
        videosRecycler.adapter = videosAdapter
        area.addView(videosRecycler)

        // 2. Dynamics (动态)
        dynamicsRecycler = createProfileRecyclerView().apply {
            layoutManager = LinearLayoutManager(context)
            visibility = View.GONE
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(16f))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0) maybeLoadMoreDynamics()
                }
            })
        }
        dynamicsAdapter = ProfileDynamicAdapter(
            dp = dp,
            focusColor = focusColor,
            activeColor = activeColor,
            accentColor = ThemePalette.accentTextColor(context),
            onOpenComments = { entry -> openDynamicComments(entry) },
            onPlayVideo = { entry, video -> playDynamicVideo(entry, video) },
            onViewImages = { images, startIdx ->
                TvImageViewer.show(
                    context = context,
                    scope = scope,
                    pictures = images,
                    startIndex = startIdx,
                    userAgent = networkManager.currentUA
                )
            },
            onLongClickDynamic = { entry, pos -> toggleDynamicLike(entry, pos) }
        )
        dynamicsRecycler.adapter = dynamicsAdapter
        area.addView(dynamicsRecycler)

        // 3. Collections & Series (合集与系列)
        collectionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        collectionBackRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10f) }
        }
        collectionBackBtn = TvDialogs.makeActionButton(
            context = context,
            label = "← 返回合集与系列",
            normalColor = ThemePalette.surfaceCardFocusedColor,
            focusColor = focusColor,
            padHDp = 14f,
            padVDp = 6f,
            textSp = 13f
        ) {
            exitCollectionDetail()
        }
        collectionDetailTitle = TextView(context).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(12f)
            }
        }
        collectionBackRow.addView(collectionBackBtn)
        collectionBackRow.addView(collectionDetailTitle)
        collectionsContainer.addView(collectionBackRow)

        collectionsRecycler = createProfileRecyclerView().apply {
            val grid = GridLayoutManager(context, 2)
            layoutManager = grid
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(16f))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0 && !collectionsLoading && collectionsHasMore) {
                        val last = grid.findLastVisibleItemPosition()
                        if (last >= collectionsAdapter.itemCount - 4) {
                            collectionsPage++
                            loadCollections(append = true)
                        }
                    }
                }
            })
        }
        collectionsAdapter = ProfileCollectionAdapter(dp, focusColor, activeColor) { entry ->
            openCollectionDetail(entry)
        }
        collectionsRecycler.adapter = collectionsAdapter
        collectionsContainer.addView(collectionsRecycler)

        collectionVideosRecycler = createProfileRecyclerView().apply {
            val grid = GridLayoutManager(context, 3)
            layoutManager = grid
            visibility = View.GONE
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(16f))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val col = activeCollection ?: return
                    if (dy > 0 && !colVideosLoading && colVideosHasMore) {
                        val last = grid.findLastVisibleItemPosition()
                        if (last >= collectionVideosAdapter.itemCount - 6) {
                            colVideosPage++
                            loadCollectionVideos(col, append = true)
                        }
                    }
                }
            })
        }
        collectionVideosAdapter = VideoGridAdapter { item ->
            dismiss()
            onSelectVideo(item)
        }
        collectionVideosRecycler.adapter = collectionVideosAdapter
        collectionsContainer.addView(collectionVideosRecycler)
        area.addView(collectionsContainer)

        progressBar = ProgressBar(context).apply {
            indeterminateTintList = ColorStateList.valueOf(ThemePalette.spinnerTintColor(context))
            layoutParams = FrameLayout.LayoutParams(context.dp(44f), context.dp(44f), Gravity.CENTER)
        }
        area.addView(progressBar)

        emptyOrErrorTv = TextView(context).apply {
            textSize = 15f
            setTextColor(ThemePalette.textEmptyColor)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        area.addView(emptyOrErrorTv)
        contentRow.addView(area)

        quickJumpRail = ProfileQuickJumpRail(
            context = context,
            topUpTargetId = headerController.topFocusTargetId(tabCollections.id),
            onJumpHeader = {
                focusCoordinator.lastFocusedInActiveList = false
                releaseListFocusToTop()
            },
            onJumpTop = { focusCoordinator.jumpActiveListToEdge(toBottom = false) },
            onJumpBottom = { focusCoordinator.jumpActiveListToEdge(toBottom = true) }
        )
        contentRow.addView(quickJumpRail.rootView)
        return contentRow
    }

    private fun createProfileRecyclerView(): GridFocusRecyclerView =
        GridFocusRecyclerView(context).also { focusCoordinator.configureRecyclerView(it) }

    private fun updateQuickJumpRail() {
        if (!::quickJumpRail.isInitialized) return
        val (count, hasMore) = when (activeTab) {
            Tab.VIDEOS -> videosAdapter.itemCount to videosHasMore
            Tab.DYNAMICS -> dynamicsAdapter.itemCount to dynamicsHasMore
            Tab.COLLECTIONS -> if (activeCollection != null) {
                collectionVideosAdapter.itemCount to colVideosHasMore
            } else {
                collectionsAdapter.itemCount to collectionsHasMore
            }
        }
        quickJumpRail.update(focusCoordinator.lastListAdapterPos, count, hasMore)
    }

    private fun currentActiveRecyclerView(): GridFocusRecyclerView? {
        if (!::videosRecycler.isInitialized) return null
        return when (activeTab) {
            Tab.VIDEOS -> videosRecycler
            Tab.DYNAMICS -> dynamicsRecycler
            Tab.COLLECTIONS -> if (activeCollection != null) collectionVideosRecycler else collectionsRecycler
        }
    }

    private fun switchTab(tab: Tab, focusColor: Int, activeColor: Int) {
        if (activeTab == tab) return
        activeTab = tab
        focusCoordinator.resetForTabSwitch()
        updateTabStyles(focusColor, activeColor)

        videosRecycler.visibility = if (tab == Tab.VIDEOS) View.VISIBLE else View.GONE
        dynamicsRecycler.visibility = if (tab == Tab.DYNAMICS) View.VISIBLE else View.GONE
        collectionsContainer.visibility = if (tab == Tab.COLLECTIONS) View.VISIBLE else View.GONE
        emptyOrErrorTv.visibility = View.GONE
        progressBar.visibility = View.GONE

        when (tab) {
            Tab.VIDEOS -> {
                if (!videosLoadedOnce) loadVideos(append = false)
                else if (videosAdapter.itemCount == 0) showEmpty("暂无投稿视频")
            }
            Tab.DYNAMICS -> {
                if (!dynamicsLoadedOnce) loadDynamics(append = false)
                else if (dynamicsAdapter.itemCount == 0) showEmpty("暂无动态")
            }
            Tab.COLLECTIONS -> {
                if (!collectionsLoadedOnce) loadCollections(append = false)
                else if (activeCollection == null && collectionsAdapter.itemCount == 0) showEmpty("暂无合集与系列")
            }
        }
        updateAdaptiveSize()
    }

    private fun showEmpty(msg: String) {
        progressBar.visibility = View.GONE
        emptyOrErrorTv.text = msg
        emptyOrErrorTv.visibility = View.VISIBLE
    }

    private fun loadVideos(append: Boolean) {
        if (targetMid <= 0L || videosLoading) return
        videosLoading = true
        if (!append && activeTab == Tab.VIDEOS) {
            progressBar.visibility = View.VISIBLE
            emptyOrErrorTv.visibility = View.GONE
        }
        scope.launch {
            val res = biliExtApi.fetchUserVideos(targetMid, videosPage, 30)
            if (!isShowing) {
                videosLoading = false
                return@launch
            }
            if (res.ok) {
                videosLoading = false
                videosLoadedOnce = true
                if (activeTab == Tab.VIDEOS) progressBar.visibility = View.GONE
                videosHasMore = res.hasMore
                val cards = res.entries.map { MediaCardMapper.fromUserVideo(it, fallbackAuthor = displayName) }
                handleVideosPageLoaded(cards, append)
                return@launch
            }

            // Fallback to legacy x/space/arc/list if WBI search is temporarily unavailable
            networkManager.getUserDynamic(
                targetMid.toString(),
                videosPage,
                20,
                object : NetResultCallback<BaseResponse<UserDynamicResponse>> {
                    override fun onResponse(response: BaseResponse<UserDynamicResponse>?) {
                        videosLoading = false
                        videosLoadedOnce = true
                        if (!isShowing) return
                        if (activeTab == Tab.VIDEOS) progressBar.visibility = View.GONE
                        val data = response?.data
                        if (data == null) {
                            if (append && videosPage > 1) videosPage--
                            updateAdaptiveSize()
                            if (!append && videosAdapter.itemCount == 0 && activeTab == Tab.VIDEOS) {
                                showEmpty(res.errorMessage.ifEmpty { "暂无投稿视频" })
                            }
                            return
                        }
                        videosHasMore = data.has_more
                        val cards = data.archives.orEmpty().map { v ->
                            MediaCardMapper.fromVideo(v, fallbackUpName = displayName)
                        }
                        handleVideosPageLoaded(cards, append)
                    }

                    override fun onFailure(th: Throwable?) {
                        videosLoading = false
                        videosLoadedOnce = true
                        if (append && videosPage > 1) videosPage--
                        if (isShowing && activeTab == Tab.VIDEOS) {
                            progressBar.visibility = View.GONE
                            updateAdaptiveSize()
                            if (!append && videosAdapter.itemCount == 0) {
                                showEmpty("加载投稿视频失败: ${th?.message ?: "网络异常"}")
                            }
                        }
                    }
                }
            )
        }
    }

    private fun handleVideosPageLoaded(cards: List<MediaCardItem>, append: Boolean) {
        if (!append) {
            allLoadedVideos.clear()
        }
        allLoadedVideos.addAll(cards)

        val hasRangeFilter = filterStart != null || filterEnd != null
        if (hasRangeFilter) {
            val matching = cards.filter { VideoDateFilter.matchesRange(it.pubTimestampSec, filterStart, filterEnd) }
            if (!append) {
                videosAdapter.submitList(matching, append = false)
            } else if (matching.isNotEmpty()) {
                videosAdapter.submitList(matching, append = true)
            }
            updateAdaptiveSize()
            if (activeTab != Tab.VIDEOS) return

            val oldestSec = allLoadedVideos.lastOrNull { it.pubTimestampSec > 0L }?.pubTimestampSec ?: 0L
            val passed = VideoDateFilter.hasPassedRange(oldestSec, filterStart)
            if (!passed && videosHasMore && filterFetchRemainingPages > 0) {
                filterFetchRemainingPages--
                if (videosAdapter.itemCount == 0) {
                    progressBar.visibility = View.VISIBLE
                    emptyOrErrorTv.visibility = View.GONE
                } else {
                    progressBar.visibility = View.GONE
                }
                val startSnap = filterStart
                val endSnap = filterEnd
                scope.launch {
                    delay(100L)
                    if (isShowing && filterStart == startSnap && filterEnd == endSnap && !videosLoading && videosHasMore) {
                        videosPage++
                        loadVideos(append = true)
                    }
                }
            } else {
                progressBar.visibility = View.GONE
                if (videosAdapter.itemCount == 0) {
                    if (!passed && videosHasMore) {
                        val label = VideoDateFilter.rangeButtonLabel(filterStart, filterEnd).removeSuffix(" ▾")
                        showEmpty("已翻找 ${allLoadedVideos.size} 个视频，暂未到达 $label，请再次点击筛选继续加载")
                    } else {
                        showEmpty(VideoDateFilter.emptyMessage(filterStart, filterEnd))
                    }
                }
            }
            return
        }

        // Silent multi-page auto-locate: hold off rendering until target video is found or window exhausted
        if (pendingAutoLocate && !userNavigatedVideos && activeTab == Tab.VIDEOS) {
            val targetIdx = allLoadedVideos.indexOfFirst {
                (currentBvid.isNotEmpty() && it.bvid == currentBvid) ||
                    (currentAid > 0L && it.aid == currentAid)
            }
            if (targetIdx >= 0) {
                pendingAutoLocate = false
                didAutoLocateVideo = true
                progressBar.visibility = View.GONE
                videosAdapter.submitList(allLoadedVideos, append = false)
                updateAdaptiveSize()
                val gen = ++autoLocateGeneration
                focusCoordinator.pendingScrollTargetPos = targetIdx
                videosRecycler.scrollPositionToCenter(targetIdx)
                focusCoordinator.focusRecyclerPositionAfterLayout(
                    rv = videosRecycler,
                    targetPos = targetIdx,
                    shouldContinue = { autoLocateGeneration == gen },
                    onFocused = { maybeLoadMoreVideos() }
                )
                return
            }
            if (videosHasMore && videosPage < MAX_AUTO_LOCATE_PAGES) {
                progressBar.visibility = View.VISIBLE
                emptyOrErrorTv.visibility = View.GONE
                videosPage++
                loadVideos(append = true)
                return
            }
            pendingAutoLocate = false
            didAutoLocateVideo = true
            progressBar.visibility = View.GONE
            videosAdapter.submitList(allLoadedVideos, append = false)
            updateAdaptiveSize()
            if (allLoadedVideos.isEmpty()) {
                showEmpty("暂无投稿视频")
            } else {
                val gen = ++autoLocateGeneration
                focusCoordinator.focusRecyclerPositionAfterLayout(
                    rv = videosRecycler,
                    targetPos = 0,
                    shouldContinue = { autoLocateGeneration == gen },
                    onFocused = { maybeLoadMoreVideos() }
                )
            }
            return
        }

        val submitFull = append && videosAdapter.itemCount == 0 && allLoadedVideos.size > cards.size
        if (submitFull) {
            videosAdapter.submitList(allLoadedVideos, append = false)
        } else {
            videosAdapter.submitList(cards, append)
        }
        updateAdaptiveSize()
        if (!append && videosAdapter.itemCount == 0 && activeTab == Tab.VIDEOS) {
            showEmpty("暂无投稿视频")
            return
        }
        if (activeTab != Tab.VIDEOS) return

        if (!append && !isSelf && !didAutoLocateVideo && cards.isNotEmpty()) {
            didAutoLocateVideo = true
            val gen = ++autoLocateGeneration
            focusCoordinator.focusRecyclerPositionAfterLayout(
                rv = videosRecycler,
                targetPos = 0,
                shouldContinue = { autoLocateGeneration == gen },
                onFocused = { maybeLoadMoreVideos() }
            )
        } else {
            videosRecycler.post { maybeLoadMoreVideos() }
        }
    }

    private fun loadDynamics(append: Boolean) {
        if (targetMid <= 0L || dynamicsLoading) return
        dynamicsLoading = true
        if (!append && activeTab == Tab.DYNAMICS) {
            progressBar.visibility = View.VISIBLE
            emptyOrErrorTv.visibility = View.GONE
        }
        scope.launch {
            val res = biliExtApi.fetchUserSpaceDynamics(targetMid, if (append) dynamicsOffset else "")
            dynamicsLoading = false
            dynamicsLoadedOnce = true
            if (!isShowing) return@launch
            if (activeTab == Tab.DYNAMICS) progressBar.visibility = View.GONE
            if (!res.ok) {
                if (!append && dynamicsAdapter.itemCount == 0 && activeTab == Tab.DYNAMICS) {
                    showEmpty(res.errorMessage.ifEmpty { "加载动态失败" })
                }
                return@launch
            }
            dynamicsHasMore = res.hasMore
            dynamicsOffset = res.nextOffset
            dynamicsAdapter.submit(res.entries, append)
            updateAdaptiveSize()
            if (!append && dynamicsAdapter.itemCount == 0 && activeTab == Tab.DYNAMICS) {
                showEmpty("暂无动态")
            }
        }
    }

    private fun loadCollections(append: Boolean) {
        if (targetMid <= 0L || collectionsLoading) return
        collectionsLoading = true
        if (!append && activeTab == Tab.COLLECTIONS && activeCollection == null) {
            progressBar.visibility = View.VISIBLE
            emptyOrErrorTv.visibility = View.GONE
        }
        scope.launch {
            val res = biliExtApi.fetchUserSeasonsAndSeries(targetMid, collectionsPage, 20)
            collectionsLoading = false
            collectionsLoadedOnce = true
            if (!isShowing) return@launch
            if (activeTab == Tab.COLLECTIONS && activeCollection == null) progressBar.visibility = View.GONE
            if (!res.ok) {
                if (!append && collectionsAdapter.itemCount == 0 && activeTab == Tab.COLLECTIONS) {
                    showEmpty(res.errorMessage.ifEmpty { "加载合集与系列失败" })
                }
                return@launch
            }
            collectionsHasMore = res.hasMore
            collectionsAdapter.submit(res.entries, append)
            updateAdaptiveSize()
            if (!append && collectionsAdapter.itemCount == 0 && activeTab == Tab.COLLECTIONS) {
                showEmpty("暂无合集与系列")
            }
        }
    }

    private fun openCollectionDetail(col: BiliExtApi.CollectionEntry) {
        activeCollection = col
        colVideosPage = 1
        colVideosHasMore = true
        collectionDetailTitle.text = "${if (col.isSeason) "合集" else "系列"} · ${col.title} (${col.total})"
        collectionBackRow.visibility = View.VISIBLE
        collectionsRecycler.visibility = View.GONE
        collectionVideosRecycler.visibility = View.VISIBLE
        collectionVideosAdapter.submitList(emptyList(), false)
        updateAdaptiveSize()
        loadCollectionVideos(col, append = false)
    }

    private fun exitCollectionDetail() {
        activeCollection = null
        collectionBackRow.visibility = View.GONE
        collectionVideosRecycler.visibility = View.GONE
        collectionsRecycler.visibility = View.VISIBLE
        emptyOrErrorTv.visibility = View.GONE
        progressBar.visibility = View.GONE
        updateAdaptiveSize()
        collectionsRecycler.post {
            collectionsRecycler.getChildAt(0)?.requestFocus() ?: tabCollections.requestFocus()
        }
    }

    private fun loadCollectionVideos(col: BiliExtApi.CollectionEntry, append: Boolean) {
        if (colVideosLoading) return
        colVideosLoading = true
        if (!append) {
            progressBar.visibility = View.VISIBLE
            emptyOrErrorTv.visibility = View.GONE
        }
        scope.launch {
            val res = biliExtApi.fetchCollectionVideos(targetMid, col.id, col.isSeason, colVideosPage, 20)
            colVideosLoading = false
            if (!isShowing || activeCollection?.id != col.id) return@launch
            progressBar.visibility = View.GONE
            if (!res.ok) {
                if (!append && collectionVideosAdapter.itemCount == 0) {
                    showEmpty(res.errorMessage.ifEmpty { "加载合集视频失败" })
                }
                return@launch
            }
            colVideosHasMore = res.hasMore
            val cards = res.entries.map { MediaCardMapper.fromCollectionVideo(it, displayName) }
            collectionVideosAdapter.submitList(cards, append)
            if (!append && collectionVideosAdapter.itemCount == 0) {
                showEmpty("该合集暂无视频")
            } else if (!append) {
                collectionVideosRecycler.post {
                    collectionVideosRecycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                        ?: collectionBackBtn.requestFocus()
                }
            }
        }
    }

    private fun openDynamicComments(entry: BiliExtApi.SpaceDynamicEntry) {
        if (entry.commentId > 0L) {
            DynamicCommentsDialog(
                context = context,
                biliExtApi = biliExtApi,
                oid = entry.commentId,
                replyType = entry.commentType,
                userAgent = networkManager.currentUA
            ).show()
            return
        }
        val dynVideo = entry.video ?: entry.origVideo
        val allImages = (entry.images + entry.origImages).distinct()
        when {
            dynVideo != null -> playDynamicVideo(entry, dynVideo)
            allImages.isNotEmpty() -> TvImageViewer.show(
                context = context,
                scope = scope,
                pictures = allImages,
                startIndex = 0,
                userAgent = networkManager.currentUA
            )
            else -> Toast.makeText(context, "该动态暂不支持查看评论", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playDynamicVideo(entry: BiliExtApi.SpaceDynamicEntry, v: BiliExtApi.SpaceDynamicVideo) {
        val isForwardedVideo = (entry.video == null && entry.origVideo != null)
        val videoAuthor = if (isForwardedVideo) entry.origAuthorName.ifEmpty { displayName } else displayName
        dismiss()
        onSelectVideo(MediaCardMapper.fromSpaceDynamicVideo(v, videoAuthor))
    }

    private fun toggleDynamicLike(entry: BiliExtApi.SpaceDynamicEntry, pos: Int) {
        if (!appState.isLogin || appState.userMid <= 0L) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        if (entry.id.isEmpty()) return
        val targetLike = !entry.isLiked
        scope.launch {
            val res = biliExtApi.toggleDynamicLike(entry.id, appState.userMid, targetLike)
            if (!isShowing) return@launch
            if (res.ok) {
                entry.isLiked = targetLike
                entry.likeCount = (entry.likeCount + if (targetLike) 1 else -1).coerceAtLeast(0)
                dynamicsAdapter.notifyItemChanged(pos)
                Toast.makeText(context, if (targetLike) "已点赞" else "已取消点赞", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        private const val MAX_AUTO_LOCATE_PAGES = 6
        private const val MAX_FILTER_AUTO_FETCH_PAGES = 15
    }
}
