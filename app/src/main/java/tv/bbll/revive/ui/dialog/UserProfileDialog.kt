package tv.bbll.revive.ui.dialog

import tv.bbll.revive.util.FormatUtils

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.bbll.revive.AppState
import tv.bbll.revive.R
import tv.bbll.revive.model.user.CheckRelationModel
import tv.bbll.revive.model.user.SignOutModel
import tv.bbll.revive.model.user.UserStatModel
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.NetResultCallback
import tv.bbll.revive.network.NetworkManager
import tv.bbll.revive.network.response.BaseBaseResponse
import tv.bbll.revive.network.response.BaseResponse
import tv.bbll.revive.network.response.UserDynamicResponse
import tv.bbll.revive.ui.adapter.MediaCardItem
import tv.bbll.revive.ui.adapter.MediaCardMapper
import tv.bbll.revive.ui.adapter.VideoGridAdapter
import tv.bbll.revive.ui.dialog.profile.ProfileCollectionAdapter
import tv.bbll.revive.ui.dialog.profile.ProfileDynamicAdapter
import tv.bbll.revive.util.ImageUrlUtils
import tv.bbll.revive.util.ThemePalette
import tv.bbll.revive.util.VideoDateFilter

/**
 * Unified TV profile dialog merging the signed-in user card and UP host space card.
 * Defaults to the 投稿 (Videos) tab, and also provides 动态 (Dynamics) and 合集与系列 (Collections & Series).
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
    private var lastDpadKeyCode: Int = 0
    private var lastDpadTimeMs: Long = 0L
    private var lastRepeatNavTimeMs: Long = 0L
    private var lastListAdapterPos: Int = 0
    private var lastFocusedInActiveList: Boolean = false
    private var pendingScrollTargetPos: Int = RecyclerView.NO_POSITION
    private var displayName: String = initialName
    private var displayFace: String = initialFace
    private var isFollowing = false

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

    // Views
    private lateinit var avatarView: ImageView
    private lateinit var nameView: TextView
    private lateinit var levelBadgeView: TextView
    private lateinit var vipBadgeView: TextView
    private lateinit var uidView: TextView
    private lateinit var subMetaView: TextView
    private lateinit var signView: TextView
    private var btnFollowing: TextView? = null
    private var btnFollowers: TextView? = null
    private var textDynamicStat: TextView? = null
    private var btnFollowToggle: TextView? = null

    private lateinit var tabVideos: TextView
    private lateinit var tabDynamics: TextView
    private lateinit var tabCollections: TextView
    private lateinit var btnTimeFilter: TextView

    private lateinit var contentRow: LinearLayout
    private lateinit var contentArea: FrameLayout
    private lateinit var quickJumpRail: LinearLayout
    private lateinit var quickJumpPosTv: TextView
    private lateinit var btnJumpHeader: TextView
    private lateinit var btnJumpTop: TextView
    private lateinit var btnJumpBottom: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyOrErrorTv: TextView
    private lateinit var videosRecycler: RecyclerView
    private lateinit var dynamicsRecycler: RecyclerView
    private lateinit var collectionsContainer: LinearLayout
    private lateinit var collectionBackRow: LinearLayout
    private lateinit var collectionBackBtn: TextView
    private lateinit var collectionDetailTitle: TextView
    private lateinit var collectionsRecycler: RecyclerView
    private lateinit var collectionVideosRecycler: RecyclerView

    private lateinit var videosAdapter: VideoGridAdapter
    private lateinit var dynamicsAdapter: ProfileDynamicAdapter
    private lateinit var collectionsAdapter: ProfileCollectionAdapter
    private lateinit var collectionVideosAdapter: VideoGridAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val dp = context.resources.displayMetrics.density
        val focusColor = ThemePalette.focusHighlightColor(context)
        val activeColor = ThemePalette.activeHighlightColor(context)

        val root = TvDialogs.createPanel(
            context = context,
            cornerRadiusDp = 16f,
            padHDp = 24f,
            padVDp = 18f
        )

        root.addView(buildHeader(dp, focusColor, activeColor))

        root.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#22FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1f * dp).toInt().coerceAtLeast(1)
            ).apply {
                topMargin = (12f * dp).toInt()
                bottomMargin = (10f * dp).toInt()
            }
        })

        root.addView(buildTabBar(dp, focusColor, activeColor))
        root.addView(buildContentArea(dp, focusColor, activeColor))

        root.viewTreeObserver.addOnGlobalFocusChangeListener { oldFocus, newFocus ->
            if (!isShowing) return@addOnGlobalFocusChangeListener
            if (::quickJumpRail.isInitialized && newFocus != null && isViewDescendant(quickJumpRail, newFocus)) {
                lastFocusedInActiveList = false
                return@addOnGlobalFocusChangeListener
            }
            val rv = currentActiveRecyclerView() ?: return@addOnGlobalFocusChangeListener
            val newInList = newFocus != null && isFocusInsideRecyclerView(rv, newFocus)
            if (newInList) {
                lastFocusedInActiveList = true
                if (newFocus !== rv && pendingScrollTargetPos == RecyclerView.NO_POSITION) {
                    rv.findContainingViewHolder(newFocus!!)?.bindingAdapterPosition
                        ?.takeIf { it != RecyclerView.NO_POSITION }
                        ?.let {
                            lastListAdapterPos = it
                            updateQuickJumpRail()
                        }
                }
                return@addOnGlobalFocusChangeListener
            }

            if (pendingScrollTargetPos != RecyclerView.NO_POSITION) {
                return@addOnGlobalFocusChangeListener
            }

            // Note: when RecyclerView detaches/recycles a focused ViewHolder during fast scroll,
            // oldFocus.parent is already null, so isViewDescendant(rv, oldFocus) returns false.
            // Tracking lastFocusedInActiveList catches that detached-focus escape to header views.
            val wasInList = lastFocusedInActiveList || (oldFocus != null && isFocusInsideRecyclerView(rv, oldFocus))
            if (wasInList) {
                if (oldFocus != null && oldFocus !== rv && isViewDescendant(rv, oldFocus)) {
                    rv.findContainingViewHolder(oldFocus)?.bindingAdapterPosition
                        ?.takeIf { it != RecyclerView.NO_POSITION }
                        ?.let { lastListAdapterPos = it }
                }
                val recentNonUp = lastDpadKeyCode != KeyEvent.KEYCODE_DPAD_UP &&
                    (System.currentTimeMillis() - lastDpadTimeMs) < 800L
                if (recentNonUp) {
                    val count = rv.adapter?.itemCount ?: 0
                    if (count > 0) {
                        val targetPos = lastListAdapterPos.coerceIn(0, count - 1)
                        rv.requestFocus()
                        focusRecyclerPositionAfterLayout(rv, targetPos, attempt = 0)
                    }
                } else {
                    lastFocusedInActiveList = false
                }
            }
        }

        setContentView(root)
        videosRecycler.visibility = if (activeTab == Tab.VIDEOS) View.VISIBLE else View.GONE
        dynamicsRecycler.visibility = if (activeTab == Tab.DYNAMICS) View.VISIBLE else View.GONE
        collectionsContainer.visibility = if (activeTab == Tab.COLLECTIONS) View.VISIBLE else View.GONE
        updateTabStyles(dp, focusColor, activeColor)

        // Load profile metadata + initial tab content
        loadProfileHeaderInfo()
        if (activeTab == Tab.DYNAMICS) {
            loadDynamics(append = false)
        } else {
            loadVideos(append = false)
        }

        if (isSelf) {
            (btnFollowing ?: tabVideos).requestFocus()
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
        val dp = dm.density
        val lp = contentRow.layoutParams as LinearLayout.LayoutParams
        val (targetW, targetH) = when (mode) {
            SizeMode.COMPACT -> {
                lp.height = (108f * dp).toInt()
                lp.weight = 0f
                (dm.widthPixels * 0.60f).toInt().coerceAtLeast((540f * dp).toInt()) to ViewGroup.LayoutParams.WRAP_CONTENT
            }
            SizeMode.MEDIUM -> {
                lp.height = (232f * dp).toInt()
                lp.weight = 0f
                (dm.widthPixels * 0.76f).toInt().coerceAtLeast((660f * dp).toInt()) to ViewGroup.LayoutParams.WRAP_CONTENT
            }
            SizeMode.EXPANDED -> {
                lp.height = 0
                lp.weight = 1f
                (dm.widthPixels * 0.88f).toInt().coerceAtLeast((760f * dp).toInt()) to
                    (dm.heightPixels * 0.88f).toInt().coerceAtLeast((480f * dp).toInt())
            }
        }
        contentRow.layoutParams = lp
        window?.setLayout(targetW, targetH)
    }

    override fun onStop() {
        scope.cancel()
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val now = System.currentTimeMillis()
            val isDpad = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                else -> false
            }
            if (isDpad) {
                lastDpadKeyCode = event.keyCode
                lastDpadTimeMs = now
                if (activeTab == Tab.VIDEOS) {
                    userNavigatedVideos = true
                    pendingAutoLocate = false
                    autoLocateGeneration++
                }
            }
            val rv = currentActiveRecyclerView()
            val focused = currentFocus
            if (::quickJumpRail.isInitialized && focused != null && isViewDescendant(quickJumpRail, focused)) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    returnFocusFromQuickJumpRail()
                    return true
                }
            }
            val focusInList = rv != null && (
                (focused != null && isFocusInsideRecyclerView(rv, focused)) ||
                    (focused == null && lastFocusedInActiveList)
                )
            if (focusInList && rv != null && isDpad) {
                val grid = rv.layoutManager as? GridLayoutManager
                if (grid != null) {
                    return handleGridDpadKey(rv, grid, event, now)
                }
                // LinearLayoutManager (Dynamics tab)
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    triggerLoadMoreForActiveTab()
                }
                if (event.repeatCount > 0 &&
                    (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_UP)
                ) {
                    if (now - lastRepeatNavTimeMs < 90L) {
                        return true
                    }
                    lastRepeatNavTimeMs = now
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Deterministic adapter-position D-pad navigation for GridLayoutManager lists
     * (投稿 / 合集与系列 / 合集内视频). Bypassing Android's geometric FocusFinder guarantees
     * that rapid long-press DPAD_DOWN / LEFT / RIGHT can NEVER escape focus to header views
     * (like 个人介绍 or 已关注).
     */
    private fun handleGridDpadKey(
        rv: RecyclerView,
        grid: GridLayoutManager,
        event: KeyEvent,
        now: Long
    ): Boolean {
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0) {
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                releaseListFocusToTop()
                return true
            }
            return true
        }
        val span = grid.spanCount.coerceAtLeast(1)
        val focused = currentFocus
        val currentPos = if (focused != null && focused !== rv && isViewDescendant(rv, focused)) {
            rv.findContainingViewHolder(focused)?.bindingAdapterPosition
                ?.takeIf { it != RecyclerView.NO_POSITION }
                ?: lastListAdapterPos
        } else {
            lastListAdapterPos
        }.coerceIn(0, count - 1)

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (currentPos % span > 0) {
                    moveGridFocusTo(rv, currentPos - 1)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (currentPos % span < span - 1 && currentPos + 1 < count) {
                    moveGridFocusTo(rv, currentPos + 1)
                } else if (::quickJumpRail.isInitialized && quickJumpRail.visibility == View.VISIBLE) {
                    lastListAdapterPos = currentPos
                    lastFocusedInActiveList = false
                    updateQuickJumpRail()
                    btnJumpTop.requestFocus()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                triggerLoadMoreForActiveTab()
                if (event.repeatCount > 0) {
                    if (now - lastRepeatNavTimeMs < 85L) return true
                    lastRepeatNavTimeMs = now
                }
                val nextPos = when {
                    currentPos + span < count -> currentPos + span
                    currentPos / span < (count - 1) / span -> count - 1
                    else -> currentPos
                }
                if (nextPos != currentPos) {
                    moveGridFocusTo(rv, nextPos)
                } else {
                    // Already at last loaded row: ensure fully scrolled to bottom and keep focus pinned
                    val vh = rv.findViewHolderForAdapterPosition(currentPos)
                    if (vh != null && vh.itemView.bottom > rv.height - rv.paddingBottom) {
                        rv.scrollBy(0, vh.itemView.bottom - (rv.height - rv.paddingBottom))
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (currentPos < span) {
                    if (event.repeatCount == 0) {
                        releaseListFocusToTop()
                    }
                    return true
                }
                if (event.repeatCount > 0) {
                    if (now - lastRepeatNavTimeMs < 85L) return true
                    lastRepeatNavTimeMs = now
                }
                moveGridFocusTo(rv, currentPos - span)
                return true
            }
            else -> return false
        }
    }

    private fun releaseListFocusToTop() {
        lastFocusedInActiveList = false
        val target: View = when (activeTab) {
            Tab.VIDEOS -> tabVideos
            Tab.DYNAMICS -> tabDynamics
            Tab.COLLECTIONS -> if (activeCollection != null) collectionBackBtn else tabCollections
        }
        target.requestFocus()
    }

    private fun moveGridFocusTo(rv: RecyclerView, targetPos: Int) {
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0) return
        val safePos = targetPos.coerceIn(0, count - 1)
        lastListAdapterPos = safePos
        lastFocusedInActiveList = true
        updateQuickJumpRail()

        val vh = rv.findViewHolderForAdapterPosition(safePos)
        if (vh != null) {
            val itemView = vh.itemView
            // Focus the target FIRST while it is attached so scrolling never detaches a focused view!
            itemView.requestFocus()
            val minTop = rv.paddingTop
            val maxBottom = rv.height - rv.paddingBottom
            if (itemView.top < minTop) {
                rv.scrollBy(0, itemView.top - minTop)
            } else if (itemView.bottom > maxBottom) {
                rv.scrollBy(0, itemView.bottom - maxBottom)
            }
            return
        }

        // Target is off-screen and not bound yet: hold focus on `rv` itself (never detached)
        // by temporarily using FOCUS_BEFORE_DESCENDANTS so Android does NOT focus an old visible child.
        pendingScrollTargetPos = safePos
        holdFocusOnRecyclerView(rv)
        if (safePos == count - 1) {
            rv.scrollToPosition(safePos)
        } else {
            scrollRecyclerToCenter(rv, safePos)
        }
        focusRecyclerPositionAfterLayout(
            rv = rv,
            targetPos = safePos,
            attempt = 0,
            alignBottom = (safePos == count - 1),
            onFocused = if (safePos == count - 1) {
                { triggerLoadMoreForActiveTab() }
            } else {
                null
            }
        )
    }

    private fun holdFocusOnRecyclerView(rv: RecyclerView) {
        val prev = rv.descendantFocusability
        rv.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        rv.requestFocus()
        rv.descendantFocusability = prev
    }

    private fun scrollRecyclerToCenter(rv: RecyclerView, targetPos: Int) {
        val lm = rv.layoutManager as? LinearLayoutManager
        if (lm != null && rv.height > 0) {
            val approxItemH = rv.getChildAt(0)?.height?.takeIf { it > 0 } ?: (rv.height / 2)
            val offset = ((rv.height - approxItemH) / 3).coerceAtLeast(0)
            lm.scrollToPositionWithOffset(targetPos, offset)
        } else {
            rv.scrollToPosition(targetPos)
        }
    }

    private fun focusRecyclerPositionAfterLayout(
        rv: RecyclerView,
        targetPos: Int,
        attempt: Int,
        expectedAutoLocateGen: Int? = null,
        alignBottom: Boolean = false,
        onFocused: (() -> Unit)? = null
    ) {
        rv.postOnAnimation {
            if (!isShowing) return@postOnAnimation
            if (expectedAutoLocateGen != null && expectedAutoLocateGen != autoLocateGeneration) return@postOnAnimation
            val count = rv.adapter?.itemCount ?: 0
            if (count <= 0) {
                pendingScrollTargetPos = RecyclerView.NO_POSITION
                return@postOnAnimation
            }
            val safePos = targetPos.coerceIn(0, count - 1)
            val vh = rv.findViewHolderForAdapterPosition(safePos)
            if (vh != null) {
                pendingScrollTargetPos = RecyclerView.NO_POSITION
                lastListAdapterPos = safePos
                lastFocusedInActiveList = true
                updateQuickJumpRail()
                vh.itemView.requestFocus()
                onFocused?.invoke()
            } else if (attempt < 10) {
                if (alignBottom) {
                    rv.scrollToPosition(safePos)
                } else {
                    scrollRecyclerToCenter(rv, safePos)
                }
                focusRecyclerPositionAfterLayout(rv, safePos, attempt + 1, expectedAutoLocateGen, alignBottom, onFocused)
            } else {
                pendingScrollTargetPos = RecyclerView.NO_POSITION
                rv.getChildAt((rv.childCount - 1).takeIf { alignBottom } ?: 0)?.requestFocus()
                onFocused?.invoke()
            }
        }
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab == Tab.COLLECTIONS && activeCollection != null) {
            exitCollectionDetail()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun buildHeader(dp: Float, focusColor: Int, activeColor: Int): View {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val avatarSz = (60f * dp).toInt()
        avatarView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(avatarSz, avatarSz).apply {
                marginEnd = (16f * dp).toInt()
            }
        }
        loadAvatar(displayFace)
        header.addView(avatarView)

        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val nameRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameView = TextView(context).apply {
            text = displayName.ifEmpty { if (isSelf) appState.nickname.ifEmpty { "用户" } else "UP主" }
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        levelBadgeView = TextView(context).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CCFB7299"))
                cornerRadius = 4f * dp
            }
            setPadding((6f * dp).toInt(), (2f * dp).toInt(), (6f * dp).toInt(), (2f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8f * dp).toInt() }
            visibility = View.GONE
        }
        vipBadgeView = TextView(context).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(activeColor)
                cornerRadius = 4f * dp
            }
            setPadding((7f * dp).toInt(), (2f * dp).toInt(), (7f * dp).toInt(), (2f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (6f * dp).toInt() }
            visibility = View.GONE
        }
        uidView = TextView(context).apply {
            text = if (targetMid > 0L) "UID $targetMid" else ""
            textSize = 13f
            setTextColor(Color.parseColor("#AABBCC"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (10f * dp).toInt() }
        }
        if (isSelf) {
            if (appState.userLevel >= 0) {
                levelBadgeView.text = "LV${appState.userLevel}"
                levelBadgeView.visibility = View.VISIBLE
            }
            val vipText = appState.userVip.ifEmpty { if (appState.isVip) "大会员" else "普通会员" }
            vipBadgeView.text = vipText
            vipBadgeView.visibility = View.VISIBLE
        }
        nameRow.addView(nameView)
        nameRow.addView(levelBadgeView)
        nameRow.addView(vipBadgeView)
        nameRow.addView(uidView)
        infoCol.addView(nameRow)

        val statsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6f * dp).toInt() }
        }
        if (isSelf) {
            val followingBtn = makeHeaderChip("关注 --", dp, focusColor) {
                dismiss()
                onOpenFollowing?.invoke()
            }
            val followersBtn = makeHeaderChip("粉丝 --", dp, focusColor) {
                dismiss()
                onOpenFollowers?.invoke()
            }
            btnFollowing = followingBtn
            btnFollowers = followersBtn
            textDynamicStat = TextView(context).apply {
                text = "动态 --   ·   硬币 ${appState.coinMoney}"
                textSize = 13f
                setTextColor(Color.parseColor("#CCFFFFFF"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (10f * dp).toInt() }
            }
            subMetaView = textDynamicStat!!
            statsRow.addView(followingBtn)
            statsRow.addView(followersBtn)
            statsRow.addView(textDynamicStat)
        } else {
            subMetaView = TextView(context).apply {
                text = "加载 UP 主信息中..."
                textSize = 13f
                setTextColor(Color.parseColor("#CCFFFFFF"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            statsRow.addView(subMetaView)
        }
        infoCol.addView(statsRow)

        val signNormalBg = ColorDrawable(Color.TRANSPARENT)
        val signFocusBg = GradientDrawable().apply {
            setColor(focusColor)
            cornerRadius = 6f * dp
        }
        signView = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#B8FFFFFF"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            background = signNormalBg
            setPadding((6f * dp).toInt(), (3f * dp).toInt(), (6f * dp).toInt(), (3f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4f * dp).toInt() }
            setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) signFocusBg else signNormalBg
            }
        }
        infoCol.addView(signView)
        header.addView(infoCol)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (isSelf) {
            val switchBtn = TvDialogs.makeActionButton(
                context = context,
                label = "切换账号",
                normalColor = Color.parseColor("#33FFFFFF"),
                focusColor = focusColor,
                padHDp = 16f,
                padVDp = 8f,
                textSp = 14f
            ) {
                dismiss()
                onSwitchAccount?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (10f * dp).toInt() }
            }
            val signOutBtn = TvDialogs.makeActionButton(
                context = context,
                label = "退出登录",
                normalColor = Color.parseColor("#44E53935"),
                focusColor = Color.parseColor("#FFE53935"),
                padHDp = 16f,
                padVDp = 8f,
                textSp = 14f
            ) {
                networkManager.signOut(object : NetResultCallback<BaseResponse<SignOutModel>> {
                    override fun onResponse(response: BaseResponse<SignOutModel>?) {
                        appState.clearUser()
                        dismiss()
                        onSignedOut?.invoke()
                    }

                    override fun onFailure(th: Throwable?) {
                        appState.clearUser()
                        dismiss()
                        onSignedOut?.invoke()
                    }
                })
            }
            actionsRow.addView(switchBtn)
            actionsRow.addView(signOutBtn)
        } else {
            val followBtn = TvDialogs.makeActionButton(
                context = context,
                label = "+ 关注",
                normalColor = activeColor,
                focusColor = focusColor,
                padHDp = 18f,
                padVDp = 8f,
                textSp = 14f
            ) {
                toggleFollowUp()
            }.apply {
                id = View.generateViewId()
            }.apply {
                setTypeface(null, Typeface.BOLD)
            }
            btnFollowToggle = followBtn
            actionsRow.addView(followBtn)
        }
        header.addView(actionsRow)
        return header
    }

    private fun makeHeaderChip(label: String, dp: Float, focusColor: Int, onClick: () -> Unit): TextView {
        val normalBg = GradientDrawable().apply {
            setColor(Color.parseColor("#2AFFFFFF"))
            cornerRadius = 10f * dp
        }
        val focusBg = GradientDrawable().apply {
            setColor(focusColor)
            cornerRadius = 10f * dp
        }
        return TextView(context).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            isClickable = true
            background = normalBg
            setPadding((12f * dp).toInt(), (4f * dp).toInt(), (12f * dp).toInt(), (4f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8f * dp).toInt() }
            setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) focusBg else normalBg
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildTabBar(dp: Float, focusColor: Int, activeColor: Int): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10f * dp).toInt() }
        }

        fun makeTab(label: String, tab: Tab): TextView = TextView(context).apply {
            id = View.generateViewId()
            text = label
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            isClickable = true
            setPadding((18f * dp).toInt(), (7f * dp).toInt(), (18f * dp).toInt(), (7f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (10f * dp).toInt() }
            setOnFocusChangeListener { _, _ -> updateTabStyles(dp, focusColor, activeColor) }
            setOnClickListener { switchTab(tab, dp, focusColor, activeColor) }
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
            setPadding((14f * dp).toInt(), (7f * dp).toInt(), (14f * dp).toInt(), (7f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnFocusChangeListener { _, _ -> updateTabStyles(dp, focusColor, activeColor) }
            setOnClickListener { openVideoDateFilterDialog(dp, focusColor, activeColor) }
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
        val filterUpTargetId = btnFollowToggle?.id?.takeIf { it != View.NO_ID }
            ?: btnFollowing?.id?.takeIf { it != View.NO_ID }
            ?: btnTimeFilter.id
        btnTimeFilter.nextFocusUpId = filterUpTargetId

        row.addView(tabVideos)
        row.addView(tabDynamics)
        row.addView(tabCollections)
        row.addView(spacer)
        row.addView(btnTimeFilter)
        return row
    }

    private fun updateTabStyles(dp: Float, focusColor: Int, activeColor: Int) {
        fun style(tv: TextView, selected: Boolean) {
            val bgColor = when {
                tv.hasFocus() -> focusColor
                selected -> activeColor
                else -> Color.parseColor("#22FFFFFF")
            }
            tv.background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 14f * dp
            }
            tv.setTextColor(if (tv.hasFocus() || selected) Color.WHITE else Color.parseColor("#CCFFFFFF"))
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
            if (::btnJumpHeader.isInitialized) {
                val fallbackTopId = btnFollowToggle?.id?.takeIf { it != View.NO_ID }
                    ?: btnFollowing?.id?.takeIf { it != View.NO_ID }
                    ?: tabCollections.id
                btnJumpHeader.nextFocusUpId = if (showFilter) btnTimeFilter.id else fallbackTopId
            }
        }
    }

    private fun openVideoDateFilterDialog(dp: Float, focusColor: Int, activeColor: Int) {
        val timestamps = allLoadedVideos.map { it.pubTimestampSec }
        var draftStartYear: Int? = filterStart?.year
        var draftStartMonth: Int? = filterStart?.month
        var draftEndYear: Int? = filterEnd?.year
        var draftEndMonth: Int? = filterEnd?.month

        val dialog = TvDialogs.createDialog(context)
        val panel = TvDialogs.createPanel(
            context = context,
            cornerRadiusDp = 14f,
            bgColor = Color.parseColor("#F51E212B"),
            strokeColor = Color.parseColor("#33FFFFFF"),
            strokeWidthDp = 1f,
            padHDp = 24f,
            padVDp = 20f
        )

        panel.addView(TextView(context).apply {
            text = "按起止时间筛选投稿"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (6f * dp).toInt() }
        })

        val previewTv = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#FFB8C0D4"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16f * dp).toInt() }
        }
        panel.addView(previewTv)

        fun applyChipBg(chip: TextView) {
            val bgColor = when {
                !chip.isEnabled -> Color.parseColor("#14FFFFFF")
                chip.hasFocus() -> focusColor
                else -> Color.parseColor("#2AFFFFFF")
            }
            chip.background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 10f * dp
            }
        }

        fun makeFieldChip(onClick: () -> Unit): TextView = TextView(context).apply {
            id = View.generateViewId()
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding((16f * dp).toInt(), (10f * dp).toInt(), (16f * dp).toInt(), (10f * dp).toInt())
            applyChipBg(this)
            setOnFocusChangeListener { v, _ -> applyChipBg(v as TextView) }
            setOnClickListener { onClick() }
        }

        fun setChipEnabled(chip: TextView, enabled: Boolean) {
            chip.isEnabled = enabled
            chip.isFocusable = enabled
            chip.isClickable = enabled
            chip.setTextColor(if (enabled) Color.WHITE else Color.parseColor("#66FFFFFF"))
            applyChipBg(chip)
        }

        lateinit var startYearBtn: TextView
        lateinit var startMonthBtn: TextView
        lateinit var endYearBtn: TextView
        lateinit var endMonthBtn: TextView
        lateinit var confirmBtn: TextView
        lateinit var resetBtn: TextView
        lateinit var cancelBtn: TextView

        fun updateDraftUi() {
            val sBound = draftStartYear?.let { VideoDateFilter.DateBound(it, draftStartMonth) }
            val eBound = draftEndYear?.let { VideoDateFilter.DateBound(it, draftEndMonth) }

            startYearBtn.text = if (draftStartYear == null) "不限 ▾" else "${draftStartYear}年 ▾"
            if (draftStartYear == null) {
                startMonthBtn.text = "--"
                setChipEnabled(startMonthBtn, false)
            } else {
                startMonthBtn.text = if (draftStartMonth == null) "1月1日 (默认) ▾" else "${draftStartMonth}月 ▾"
                setChipEnabled(startMonthBtn, true)
            }

            endYearBtn.text = if (draftEndYear == null) "现在 ▾" else "${draftEndYear}年 ▾"
            if (draftEndYear == null) {
                endMonthBtn.text = "--"
                setChipEnabled(endMonthBtn, false)
            } else {
                endMonthBtn.text = if (draftEndMonth == null) "12月31日 (默认) ▾" else "${draftEndMonth}月 ▾"
                setChipEnabled(endMonthBtn, true)
            }

            val (normS, normE) = VideoDateFilter.normalizeBounds(sBound, eBound)
            previewTv.text = if (normS == null && normE == null) {
                "当前范围：全部时间（不筛选）"
            } else {
                "当前范围：${VideoDateFilter.formatStartBound(normS)}  ～  ${VideoDateFilter.formatEndBound(normE)}"
            }

            // Explicit 2D focus links
            startYearBtn.nextFocusRightId = if (startMonthBtn.isEnabled) startMonthBtn.id else startYearBtn.id
            startYearBtn.nextFocusDownId = endYearBtn.id
            startMonthBtn.nextFocusLeftId = startYearBtn.id
            startMonthBtn.nextFocusDownId = if (endMonthBtn.isEnabled) endMonthBtn.id else endYearBtn.id

            endYearBtn.nextFocusUpId = startYearBtn.id
            endYearBtn.nextFocusRightId = if (endMonthBtn.isEnabled) endMonthBtn.id else endYearBtn.id
            endYearBtn.nextFocusDownId = confirmBtn.id
            endMonthBtn.nextFocusUpId = if (startMonthBtn.isEnabled) startMonthBtn.id else startYearBtn.id
            endMonthBtn.nextFocusLeftId = endYearBtn.id
            endMonthBtn.nextFocusDownId = resetBtn.id

            confirmBtn.nextFocusUpId = endYearBtn.id
            resetBtn.nextFocusUpId = if (endMonthBtn.isEnabled) endMonthBtn.id else endYearBtn.id
            cancelBtn.nextFocusUpId = if (endMonthBtn.isEnabled) endMonthBtn.id else endYearBtn.id
        }

        fun buildBoundRow(label: String, yearBtn: TextView, monthBtn: TextView): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (12f * dp).toInt() }

                addView(TextView(context).apply {
                    text = label
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#E6FFFFFF"))
                    layoutParams = LinearLayout.LayoutParams((78f * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                yearBtn.layoutParams = LinearLayout.LayoutParams((132f * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (10f * dp).toInt()
                }
                monthBtn.layoutParams = LinearLayout.LayoutParams((152f * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                addView(yearBtn)
                addView(monthBtn)
            }

        startYearBtn = makeFieldChip {
            val yearOpts = VideoDateFilter.buildYearOptions(timestamps, videosHasMore, isEndBound = false)
            val curIdx = yearOpts.indexOfFirst { it.year == draftStartYear }.coerceAtLeast(0)
            TvDialogs.showOptionList(context, "起始年份", yearOpts.map { it.label }, curIdx) { idx ->
                val chosen = yearOpts.getOrNull(idx)?.year
                draftStartYear = chosen
                if (chosen == null) draftStartMonth = null
                updateDraftUi()
                startYearBtn.requestFocus()
            }
        }
        startMonthBtn = makeFieldChip {
            val y = draftStartYear ?: return@makeFieldChip
            val monthOpts = VideoDateFilter.buildMonthOptions(y, timestamps, videosHasMore, isEndBound = false)
            val curIdx = monthOpts.indexOfFirst { it.month == draftStartMonth }.coerceAtLeast(0)
            TvDialogs.showOptionList(context, "起始月份 · ${y}年", monthOpts.map { it.label }, curIdx) { idx ->
                draftStartMonth = monthOpts.getOrNull(idx)?.month
                updateDraftUi()
                startMonthBtn.requestFocus()
            }
        }
        endYearBtn = makeFieldChip {
            val yearOpts = VideoDateFilter.buildYearOptions(timestamps, videosHasMore, isEndBound = true)
            val curIdx = yearOpts.indexOfFirst { it.year == draftEndYear }.coerceAtLeast(0)
            TvDialogs.showOptionList(context, "结束年份", yearOpts.map { it.label }, curIdx) { idx ->
                val chosen = yearOpts.getOrNull(idx)?.year
                draftEndYear = chosen
                if (chosen == null) draftEndMonth = null
                updateDraftUi()
                endYearBtn.requestFocus()
            }
        }
        endMonthBtn = makeFieldChip {
            val y = draftEndYear ?: return@makeFieldChip
            val monthOpts = VideoDateFilter.buildMonthOptions(y, timestamps, videosHasMore, isEndBound = true)
            val curIdx = monthOpts.indexOfFirst { it.month == draftEndMonth }.coerceAtLeast(0)
            TvDialogs.showOptionList(context, "结束月份 · ${y}年", monthOpts.map { it.label }, curIdx) { idx ->
                draftEndMonth = monthOpts.getOrNull(idx)?.month
                updateDraftUi()
                endMonthBtn.requestFocus()
            }
        }

        panel.addView(buildBoundRow("起始时间", startYearBtn, startMonthBtn))
        panel.addView(buildBoundRow("结束时间", endYearBtn, endMonthBtn))

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10f * dp).toInt() }
        }

        confirmBtn = TvDialogs.makeActionButton(
            context = context,
            label = "确认筛选",
            normalColor = activeColor,
            focusColor = focusColor,
            padHDp = 20f,
            padVDp = 10f,
            textSp = 15f
        ) {
            val sBound = draftStartYear?.let { VideoDateFilter.DateBound(it, draftStartMonth) }
            val eBound = draftEndYear?.let { VideoDateFilter.DateBound(it, draftEndMonth) }
            dialog.dismiss()
            applyVideoDateRange(sBound, eBound, dp, focusColor, activeColor)
        }.apply {
            id = View.generateViewId()
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (10f * dp).toInt() }
        }

        resetBtn = TvDialogs.makeActionButton(
            context = context,
            label = "重置全部",
            normalColor = Color.parseColor("#33FFFFFF"),
            focusColor = focusColor,
            padHDp = 18f,
            padVDp = 10f,
            textSp = 15f
        ) {
            dialog.dismiss()
            applyVideoDateRange(null, null, dp, focusColor, activeColor)
        }.apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (10f * dp).toInt() }
        }

        cancelBtn = TvDialogs.makeActionButton(
            context = context,
            label = "取消",
            normalColor = Color.parseColor("#26FFFFFF"),
            focusColor = focusColor,
            padHDp = 18f,
            padVDp = 10f,
            textSp = 15f
        ) {
            dialog.dismiss()
        }.apply {
            id = View.generateViewId()
        }

        confirmBtn.nextFocusRightId = resetBtn.id
        resetBtn.nextFocusLeftId = confirmBtn.id
        resetBtn.nextFocusRightId = cancelBtn.id
        cancelBtn.nextFocusLeftId = resetBtn.id

        actionsRow.addView(confirmBtn)
        actionsRow.addView(resetBtn)
        actionsRow.addView(cancelBtn)
        panel.addView(actionsRow)

        updateDraftUi()
        TvDialogs.showWithWidthRatio(dialog, panel, widthRatio = 0.40f, minWidthDp = 420f)
        startYearBtn.post { startYearBtn.requestFocus() }
    }

    private fun applyVideoDateRange(
        rawStart: VideoDateFilter.DateBound?,
        rawEnd: VideoDateFilter.DateBound?,
        dp: Float,
        focusColor: Int,
        activeColor: Int
    ) {
        val (normStart, normEnd) = VideoDateFilter.normalizeBounds(rawStart, rawEnd)
        filterStart = normStart
        filterEnd = normEnd
        pendingAutoLocate = false
        userNavigatedVideos = true
        autoLocateGeneration++
        lastListAdapterPos = 0
        pendingScrollTargetPos = RecyclerView.NO_POSITION
        updateTabStyles(dp, focusColor, activeColor)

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
        contentArea = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f
            )
        }
        val area = contentArea

        // 1. Videos (投稿)
        videosRecycler = createFocusTrappedRecyclerView().apply {
            val grid = GridLayoutManager(context, 3)
            layoutManager = grid
            clipToPadding = false
            setPadding(0, 0, 0, (16f * dp).toInt())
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
        dynamicsRecycler = createFocusTrappedRecyclerView().apply {
            val lm = LinearLayoutManager(context)
            layoutManager = lm
            visibility = View.GONE
            clipToPadding = false
            setPadding(0, 0, 0, (16f * dp).toInt())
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
            ).apply { bottomMargin = (10f * dp).toInt() }
        }
        collectionBackBtn = TvDialogs.makeActionButton(
            context = context,
            label = "← 返回合集与系列",
            normalColor = Color.parseColor("#33FFFFFF"),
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
                marginStart = (12f * dp).toInt()
            }
        }
        collectionBackRow.addView(collectionBackBtn)
        collectionBackRow.addView(collectionDetailTitle)
        collectionsContainer.addView(collectionBackRow)

        collectionsRecycler = createFocusTrappedRecyclerView().apply {
            val grid = GridLayoutManager(context, 2)
            layoutManager = grid
            clipToPadding = false
            setPadding(0, 0, 0, (16f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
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

        collectionVideosRecycler = createFocusTrappedRecyclerView().apply {
            val grid = GridLayoutManager(context, 3)
            layoutManager = grid
            visibility = View.GONE
            clipToPadding = false
            setPadding(0, 0, 0, (16f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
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
            layoutParams = FrameLayout.LayoutParams(
                (44f * dp).toInt(),
                (44f * dp).toInt(),
                Gravity.CENTER
            )
        }
        area.addView(progressBar)

        emptyOrErrorTv = TextView(context).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#AAB2C0"))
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

        quickJumpRail = buildQuickJumpRail(dp, focusColor)
        contentRow.addView(quickJumpRail)
        return contentRow
    }

    private fun buildQuickJumpRail(dp: Float, focusColor: Int): LinearLayout {
        val rail = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                (68f * dp).toInt(),
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply {
                marginStart = (10f * dp).toInt()
            }
        }

        quickJumpPosTv = TextView(context).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor("#99FFFFFF"))
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10f * dp).toInt()
            }
        }
        rail.addView(quickJumpPosTv)

        fun makeRailButton(label: String, onClick: () -> Unit): TextView {
            val normalBg = GradientDrawable().apply {
                setColor(Color.parseColor("#24FFFFFF"))
                cornerRadius = 10f * dp
            }
            val focusedBg = GradientDrawable().apply {
                setColor(focusColor)
                cornerRadius = 10f * dp
            }
            return TextView(context).apply {
                id = View.generateViewId()
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                background = normalBg
                setPadding((4f * dp).toInt(), (10f * dp).toInt(), (4f * dp).toInt(), (10f * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10f * dp).toInt()
                }
                setOnFocusChangeListener { v, hasFocus ->
                    v.background = if (hasFocus) focusedBg else normalBg
                }
                setOnClickListener { onClick() }
            }
        }

        btnJumpHeader = makeRailButton("↑ 顶栏") { releaseListFocusToTop() }
        btnJumpTop = makeRailButton("▲ 顶部") { jumpActiveListToEdge(toBottom = false) }
        btnJumpBottom = makeRailButton("▼ 底部") { jumpActiveListToEdge(toBottom = true) }

        val topUpTargetId = btnFollowToggle?.id?.takeIf { it != View.NO_ID }
            ?: btnFollowing?.id?.takeIf { it != View.NO_ID }
            ?: tabCollections.id
        btnJumpHeader.nextFocusUpId = topUpTargetId
        btnJumpHeader.nextFocusDownId = btnJumpTop.id
        btnJumpHeader.nextFocusRightId = btnJumpHeader.id

        btnJumpTop.nextFocusUpId = btnJumpHeader.id
        btnJumpTop.nextFocusDownId = btnJumpBottom.id
        btnJumpTop.nextFocusRightId = btnJumpTop.id

        btnJumpBottom.nextFocusUpId = btnJumpTop.id
        btnJumpBottom.nextFocusDownId = btnJumpBottom.id
        btnJumpBottom.nextFocusRightId = btnJumpBottom.id

        rail.addView(btnJumpHeader)
        rail.addView(btnJumpTop)
        rail.addView(btnJumpBottom)
        return rail
    }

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
        if (count <= 0) {
            quickJumpRail.visibility = View.GONE
            return
        }
        quickJumpRail.visibility = View.VISIBLE
        val displayPos = (lastListAdapterPos + 1).coerceIn(1, count)
        quickJumpPosTv.text = "$displayPos/$count${if (hasMore) "+" else ""}"
    }

    private fun returnFocusFromQuickJumpRail() {
        val rv = currentActiveRecyclerView() ?: return
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0) {
            releaseListFocusToTop()
            return
        }
        val targetPos = lastListAdapterPos.coerceIn(0, count - 1)
        if (rv.layoutManager is GridLayoutManager) {
            moveGridFocusTo(rv, targetPos)
        } else {
            lastListAdapterPos = targetPos
            lastFocusedInActiveList = true
            updateQuickJumpRail()
            val vh = rv.findViewHolderForAdapterPosition(targetPos)
            if (vh != null) {
                vh.itemView.requestFocus()
            } else {
                rv.requestFocus()
                rv.scrollToPosition(targetPos)
                focusRecyclerPositionAfterLayout(rv, targetPos, attempt = 0)
            }
        }
    }

    private fun jumpActiveListToEdge(toBottom: Boolean) {
        val rv = currentActiveRecyclerView() ?: return
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0) return
        val targetPos = if (toBottom) count - 1 else 0
        if (rv.layoutManager is GridLayoutManager) {
            moveGridFocusTo(rv, targetPos)
        } else {
            pendingScrollTargetPos = targetPos
            lastListAdapterPos = targetPos
            lastFocusedInActiveList = true
            updateQuickJumpRail()
            holdFocusOnRecyclerView(rv)
            rv.scrollToPosition(targetPos)
            focusRecyclerPositionAfterLayout(
                rv = rv,
                targetPos = targetPos,
                attempt = 0,
                alignBottom = toBottom,
                onFocused = if (toBottom) {
                    { triggerLoadMoreForActiveTab() }
                } else {
                    null
                }
            )
        }
    }

    private fun currentActiveRecyclerView(): RecyclerView? {
        if (!::videosRecycler.isInitialized) return null
        return when (activeTab) {
            Tab.VIDEOS -> videosRecycler
            Tab.DYNAMICS -> dynamicsRecycler
            Tab.COLLECTIONS -> if (activeCollection != null) collectionVideosRecycler else collectionsRecycler
        }
    }

    private fun isFocusInsideRecyclerView(rv: RecyclerView, view: View): Boolean =
        view === rv || isViewDescendant(rv, view)

    private fun isViewDescendant(parent: ViewGroup, child: View): Boolean {
        var cur = child.parent
        while (cur != null) {
            if (cur === parent) return true
            cur = cur.parent
        }
        return false
    }

    /**
     * Prevents DPAD_DOWN/LEFT/RIGHT inside a scrollable RecyclerView from escaping out of the
     * list back up to the dialog header views. Also allows the RecyclerView itself to briefly
     * hold focus while an off-screen ViewHolder is being laid out.
     */
    private fun createFocusTrappedRecyclerView(): RecyclerView = object : RecyclerView(context) {
        init {
            itemAnimator = null
            setItemViewCacheSize(12)
            isFocusable = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        override fun focusSearch(focused: View?, direction: Int): View? {
            val next = super.focusSearch(focused, direction)
            if (focused != null && (direction == View.FOCUS_DOWN || direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT)) {
                if (next == null || !isFocusInsideRecyclerView(this, next)) {
                    if (direction == View.FOCUS_RIGHT && ::quickJumpRail.isInitialized && quickJumpRail.visibility == View.VISIBLE) {
                        findContainingViewHolder(focused)?.bindingAdapterPosition
                            ?.takeIf { it != RecyclerView.NO_POSITION }
                            ?.let { lastListAdapterPos = it }
                        lastFocusedInActiveList = false
                        updateQuickJumpRail()
                        return btnJumpTop
                    }
                    return focused
                }
            }
            return next
        }
    }

    private fun switchTab(tab: Tab, dp: Float, focusColor: Int, activeColor: Int) {
        if (activeTab == tab) return
        activeTab = tab
        lastFocusedInActiveList = false
        lastListAdapterPos = 0
        updateTabStyles(dp, focusColor, activeColor)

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

    private fun loadAvatar(rawUrl: String) {
        val norm = ImageUrlUtils.normalizeHttps(rawUrl)
        if (norm.isNotEmpty()) {
            Glide.with(context)
                .load(norm)
                .apply(RequestOptions.circleCropTransform())
                .placeholder(R.mipmap.default_avatar)
                .error(R.mipmap.default_avatar)
                .into(avatarView)
        } else {
            avatarView.setImageResource(R.mipmap.default_avatar)
        }
    }

    private fun bindUserSign(rawSign: String) {
        val clean = rawSign.replace("\r", "").trim()
        if (clean.isEmpty()) {
            signView.visibility = View.GONE
            signView.isFocusable = false
            signView.isClickable = false
            signView.setOnClickListener(null)
            return
        }
        val compact = clean.replace(Regex("\\s*\n+\\s*"), "  ")
        val isLong = clean.length > 48 || clean.contains('\n')
        signView.text = if (isLong) "$compact  (点击查看完整)" else compact
        signView.visibility = View.VISIBLE
        signView.isFocusable = isLong
        signView.isClickable = isLong
        if (isLong) {
            signView.setOnClickListener {
                TvDialogs.showScrollableText(
                    context = context,
                    title = "${displayName.ifEmpty { "用户" }} 的个人介绍",
                    body = clean
                )
            }
        } else {
            signView.setOnClickListener(null)
        }
    }

    private fun loadProfileHeaderInfo() {
        if (isSelf) {
            networkManager.getUserStat(object : NetResultCallback<BaseResponse<UserStatModel>> {
                override fun onResponse(response: BaseResponse<UserStatModel>?) {
                    val stat = response?.data ?: return
                    if (!isShowing) return
                    btnFollowing?.text = "关注 ${stat.following}"
                    btnFollowers?.text = "粉丝 ${stat.follower}"
                    textDynamicStat?.text = "动态 ${stat.dynamic_count}   ·   硬币 ${appState.coinMoney}"
                }

                override fun onFailure(th: Throwable?) {}
            })
            scope.launch {
                val card = biliExtApi.fetchUserCard(targetMid) ?: return@launch
                if (!isShowing) return@launch
                bindUserSign(card.sign)
            }
        } else {
            if (appState.isLogin && targetMid > 0L) {
                networkManager.checkUserRelation(
                    targetMid.toString(),
                    object : NetResultCallback<BaseResponse<CheckRelationModel>> {
                        override fun onResponse(response: BaseResponse<CheckRelationModel>?) {
                            val attr = response?.data?.attribute ?: 0
                            isFollowing = (attr == 2 || attr == 6)
                            if (isShowing) updateFollowButtonUi()
                        }

                        override fun onFailure(th: Throwable?) {}
                    }
                )
            }
            scope.launch {
                val card = biliExtApi.fetchUserCard(targetMid) ?: return@launch
                if (!isShowing) return@launch
                if (card.name.isNotEmpty()) {
                    displayName = card.name
                    nameView.text = card.name
                }
                if (card.face.isNotEmpty() && displayFace.isEmpty()) {
                    displayFace = card.face
                    loadAvatar(card.face)
                }
                if (card.level >= 0) {
                    levelBadgeView.text = "LV${card.level}"
                    levelBadgeView.visibility = View.VISIBLE
                }
                if (card.vipLabel.isNotEmpty()) {
                    vipBadgeView.text = card.vipLabel
                    vipBadgeView.visibility = View.VISIBLE
                }
                val parts = mutableListOf<String>()
                if (card.following >= 0L) parts.add("关注 ${FormatUtils.formatCount(card.following)}")
                if (card.follower >= 0L) parts.add("粉丝 ${FormatUtils.formatCount(card.follower)}")
                subMetaView.text = parts.joinToString("  ·  ").ifEmpty { "UID $targetMid" }
                bindUserSign(card.sign)
            }
        }
    }

    private fun updateFollowButtonUi() {
        btnFollowToggle?.text = if (isFollowing) "已关注" else "+ 关注"
    }

    private fun toggleFollowUp() {
        if (!appState.isLogin) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        val act = if (isFollowing) 2 else 1
        networkManager.userRelationModify(
            targetMid.toString(),
            act,
            object : NetResultCallback<BaseBaseResponse> {
                override fun onResponse(response: BaseBaseResponse?) {
                    if (!isShowing) return
                    if (response?.code == 0) {
                        isFollowing = (act == 1)
                        updateFollowButtonUi()
                        onFollowChanged?.invoke(isFollowing)
                        Toast.makeText(context, if (isFollowing) "已关注" else "已取消关注", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, response?.message ?: "操作失败", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onFailure(th: Throwable?) {
                    if (isShowing) Toast.makeText(context, "操作失败: ${th?.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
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
                val cards = res.entries.map { v ->
                    MediaCardItem(
                        title = v.title,
                        coverUrl = v.cover,
                        upName = v.author.ifEmpty { displayName },
                        pubTimeText = tv.bbll.revive.util.FormatUtils.formatRelativeTime(v.createdSec),
                        playCountText = FormatUtils.formatCount(v.playCount),
                        danmakuText = FormatUtils.formatCount(v.danmakuCount),
                        durationText = v.durationText,
                        bvid = v.bvid,
                        aid = v.aid,
                        cid = 0L,
                        pubTimestampSec = v.createdSec
                    )
                }
                val startIdx = if (append) videosAdapter.itemCount else 0
                handleVideosPageLoaded(startIdx, cards, append)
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
                        val startIdx = if (append) videosAdapter.itemCount else 0
                        handleVideosPageLoaded(startIdx, cards, append)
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

    private fun handleVideosPageLoaded(
        startIdx: Int,
        cards: List<MediaCardItem>,
        append: Boolean
    ) {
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

        // Silent multi-page auto-locate: do NOT render page 1 (newest videos) until we find the
        // currently playing video (or finish scanning), so there is zero jump from newest -> old!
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
                pendingScrollTargetPos = targetIdx
                scrollRecyclerToCenter(videosRecycler, targetIdx)
                focusRecyclerPositionAfterLayout(
                    rv = videosRecycler,
                    targetPos = targetIdx,
                    attempt = 0,
                    expectedAutoLocateGen = gen,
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
            // Exhausted auto-locate window: reveal loaded videos starting at top
            pendingAutoLocate = false
            didAutoLocateVideo = true
            progressBar.visibility = View.GONE
            videosAdapter.submitList(allLoadedVideos, append = false)
            updateAdaptiveSize()
            if (allLoadedVideos.isEmpty()) {
                showEmpty("暂无投稿视频")
            } else {
                val gen = ++autoLocateGeneration
                focusRecyclerPositionAfterLayout(
                    rv = videosRecycler,
                    targetPos = 0,
                    attempt = 0,
                    expectedAutoLocateGen = gen,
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
            focusRecyclerPositionAfterLayout(
                rv = videosRecycler,
                targetPos = 0,
                attempt = 0,
                expectedAutoLocateGen = gen,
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
            val cards = res.entries.map { v ->
                MediaCardItem(
                    title = v.title,
                    coverUrl = v.cover,
                    upName = displayName,
                    playCountText = FormatUtils.formatCount(v.viewCount),
                    durationText = FormatUtils.formatDuration(v.durationSec),
                    bvid = v.bvid,
                    aid = v.aid,
                    cid = 0L
                )
            }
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
        onSelectVideo(
            MediaCardItem(
                title = v.title,
                coverUrl = v.cover,
                upName = videoAuthor,
                playCountText = v.playText,
                danmakuText = v.danmakuText,
                durationText = v.durationText,
                bvid = v.bvid,
                aid = v.aid,
                cid = 0L
            )
        )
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
