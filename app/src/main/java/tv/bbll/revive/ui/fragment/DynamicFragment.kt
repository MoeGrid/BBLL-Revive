package tv.bbll.revive.ui.fragment

import tv.bbll.revive.util.FormatUtils

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.bbll.revive.R
import tv.bbll.revive.data.prefs.AppPreferences
import tv.bbll.revive.model.video.VideoModel
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.NetResultCallback
import tv.bbll.revive.network.NetworkManager
import tv.bbll.revive.network.response.AllDynamicResponse
import tv.bbll.revive.network.response.BaseResponse
import tv.bbll.revive.network.response.FollowingResponse
import tv.bbll.revive.network.response.UserDynamicResponse
import tv.bbll.revive.ui.MainActivity
import tv.bbll.revive.ui.adapter.MediaCardItem
import tv.bbll.revive.ui.adapter.MediaCardMapper
import tv.bbll.revive.ui.adapter.VideoGridAdapter
import tv.bbll.revive.util.UpLatestPubCache
import tv.bbll.revive.util.UpListSorter
import org.koin.android.ext.android.inject
import java.io.File

class DynamicFragment : Fragment(), tv.bbll.revive.ui.view.Refreshable {

    private val networkManager: NetworkManager by inject()
    private val biliExtApi: BiliExtApi by inject()
    private val appState: tv.bbll.revive.AppState by inject()
    private val appPrefs: AppPreferences by inject()

    data class UpEntry(
        val uid: String?, // null means "全部投稿"
        val name: String,
        val avatarUrl: String?
    )

    private lateinit var leftRecycler: RecyclerView
    private lateinit var rightRecycler: RecyclerView
    private lateinit var upAdapter: UpListAdapter
    private lateinit var videoAdapter: VideoGridAdapter

    private var selectedUid: String? = null
    private var currentPage = 1
    private var currentOffset: Long? = null
    private var hasMore = true
    private var loading = false
    private var pendingFocusFollowingList = false
    private val loadedUpUids = linkedSetOf<String>()
    private var followingPage = 1
    private var followingHasMore = false
    private var followingLoading = false
    private var followingLoadGeneration = 0
    private val upLatestPubCache by lazy {
        UpLatestPubCache(File(requireContext().applicationContext.cacheDir, UpLatestPubCache.CACHE_FILE_NAME))
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_dynamic, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        leftRecycler = view.findViewById(R.id.recyclerViewLeft)
        rightRecycler = view.findViewById(R.id.recyclerViewRight)

        val leftLayoutManager = LinearLayoutManager(requireContext())
        leftRecycler.layoutManager = leftLayoutManager
        upAdapter = UpListAdapter(
            recyclerView = leftRecycler,
            onNearEnd = { loadNextFollowingPage() },
            onLongSelect = { entry ->
                val uidStr = entry.uid
                val mid = uidStr?.toLongOrNull() ?: 0L
                if (uidStr == null || mid <= 0L) {
                    false
                } else {
                    (activity as? MainActivity)?.showUpProfileDialog(
                        mid = mid,
                        name = entry.name,
                        face = entry.avatarUrl.orEmpty(),
                        defaultToDynamics = true,
                        onFollowChanged = { isNowFollowing ->
                            if (!isAdded) return@showUpProfileDialog
                            if (!isNowFollowing) {
                                loadedUpUids.remove(uidStr)
                                val removedIdx = upAdapter.removeByUid(uidStr)
                                if (selectedUid == uidStr) {
                                    selectedUid = null
                                    currentPage = 1
                                    currentOffset = null
                                    hasMore = true
                                    upAdapter.setSelectedUid(null)
                                    rightRecycler.scrollToPosition(0)
                                    loadVideos(append = false)
                                }
                                if (removedIdx >= 0) {
                                    val nextFocus = removedIdx.coerceAtMost(upAdapter.itemCount - 1).coerceAtLeast(0)
                                    focusLeftItem(nextFocus)
                                }
                            } else if (uidStr !in loadedUpUids) {
                                loadFollowingUps()
                            }
                        }
                    )
                    true
                }
            }
        ) { entry ->
            selectedUid = entry.uid
            currentPage = 1
            currentOffset = null
            hasMore = true
            tv.bbll.revive.ui.view.RefreshSpinnerOverlay.show(view)
            rightRecycler.scrollToPosition(0)
            if (entry.uid == null) {
                loadFollowingUps()
            }
            loadVideos(append = false)
        }
        leftRecycler.adapter = upAdapter
        leftRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !followingLoading && followingHasMore) {
                    val last = leftLayoutManager.findLastVisibleItemPosition()
                    if (last >= upAdapter.itemCount - 10) {
                        loadNextFollowingPage()
                    }
                }
            }
        })

        val grid = GridLayoutManager(requireContext(), 3)
        rightRecycler.layoutManager = grid
        rightRecycler.setHasFixedSize(true)
        rightRecycler.setItemViewCacheSize(16)
        videoAdapter = VideoGridAdapter { item ->
            (activity as? MainActivity)?.openVideoPlayer(
                item.bvid,
                item.aid,
                item.cid,
                item.title,
                item.upName
            )
        }
        rightRecycler.adapter = videoAdapter

        rightRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !loading && hasMore) {
                    val last = grid.findLastVisibleItemPosition()
                    if (last >= videoAdapter.itemCount - 6) {
                        currentPage++
                        loadVideos(append = true)
                    }
                }
            }
        })
        (rightRecycler as? tv.bbll.revive.ui.view.GridFocusRecyclerView)?.onRequestLoadMore = {
            if (!loading && hasMore) {
                currentPage++
                loadVideos(append = true)
            }
        }

        // Initial entry: "全部投稿"
        pendingFocusFollowingList = arguments?.getBoolean(ARG_FOCUS_FOLLOWING_LIST, false) == true
        upAdapter.submitList(listOf(UpEntry(null, ALL_UPLOADS_LABEL, null)), selectedUid)
        if (pendingFocusFollowingList) {
            focusLeftItem(0)
        }
        tv.bbll.revive.ui.view.RefreshSpinnerOverlay.show(view)
        loadFollowingUps()
        loadVideos(append = false)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        tv.bbll.revive.ui.view.RefreshSpinnerOverlay.hide(view)
    }

    override fun refreshCurrentPage() {
        if (!isAdded || !::rightRecycler.isInitialized) return
        currentPage = 1
        currentOffset = null
        hasMore = true
        tv.bbll.revive.ui.view.RefreshSpinnerOverlay.show(view)
        rightRecycler.scrollToPosition(0)
        loadFollowingUps()
        loadVideos(append = false)
    }

    private fun loadFollowingUps() {
        val gen = ++followingLoadGeneration
        loadedUpUids.clear()
        followingPage = 1
        followingLoading = false
        followingHasMore = appState.userMid > 0L

        when (appPrefs.upListSortOrder) {
            AppPreferences.UP_LIST_SORT_DEFAULT -> loadUpsDefault(gen)
            AppPreferences.UP_LIST_SORT_FOLLOW_TIME -> loadUpsByFollowTime(gen)
            AppPreferences.UP_LIST_SORT_NAME -> loadUpsByName(gen)
            else -> loadUpsByUpdateTime(gen)
        }
    }

    private fun loadUpsDefault(gen: Int) {
        networkManager.getFollowing(object : NetResultCallback<BaseResponse<FollowingResponse>> {
            override fun onResponse(response: BaseResponse<FollowingResponse>?) {
                if (!isAdded || gen != followingLoadGeneration) return
                val list = mutableListOf(UpEntry(null, ALL_UPLOADS_LABEL, null))
                response?.data?.items.orEmpty().forEach { wrapper ->
                    val info = wrapper.user_profile?.info ?: return@forEach
                    val uid = info.uid
                    val name = info.uname
                    if (!uid.isNullOrEmpty() && !name.isNullOrEmpty() && loadedUpUids.add(uid)) {
                        list.add(UpEntry(uid, name, info.face))
                    }
                }
                upAdapter.submitList(list, selectedUid)
                if (pendingFocusFollowingList && list.size > 1) {
                    pendingFocusFollowingList = false
                    focusLeftItem(1)
                }
                loadNextFollowingPage(gen)
            }

            override fun onFailure(th: Throwable?) {
                if (!isAdded || gen != followingLoadGeneration) return
                loadNextFollowingPage(gen)
            }
        })
    }

    private fun loadUpsByFollowTime(gen: Int) {
        upAdapter.submitList(listOf(UpEntry(null, ALL_UPLOADS_LABEL, null)), selectedUid)
        loadNextFollowingPage(gen)
    }

    private fun loadUpsByUpdateTime(gen: Int) {
        followingHasMore = false
        followingLoading = true
        upAdapter.submitList(listOf(UpEntry(null, ALL_UPLOADS_LABEL, null)), selectedUid)
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { upLatestPubCache.loadIfNeeded() }
            if (!isAdded || gen != followingLoadGeneration) {
                followingLoading = false
                return@launch
            }

            // Phase 1: Scan recent video dynamic feed pages to get exact fresh timestamps for active UPs.
            val recentRaw = mutableListOf<UpListSorter.SortableUp>()
            val seenInFeed = HashSet<String>()
            var feedPage = 1
            var feedOffset: Long? = null
            var feedHasMore = true
            var didInitialSubmit = false

            while (feedHasMore && feedPage <= MAX_UPDATE_FEED_PAGES) {
                val res = biliExtApi.fetchDynamicVideoFeedUps(page = feedPage, offset = feedOffset)
                if (!isAdded || gen != followingLoadGeneration) {
                    followingLoading = false
                    return@launch
                }
                if (!res.ok) break
                for (entry in res.entries) {
                    val uidStr = entry.mid.toString()
                    seenInFeed.add(uidStr)
                    if (entry.latestPubTime > 0L) {
                        upLatestPubCache.putIfNewer(uidStr, entry.latestPubTime)
                    }
                    recentRaw.add(
                        UpListSorter.SortableUp(
                            uid = uidStr,
                            name = entry.uname,
                            avatarUrl = entry.face,
                            latestUpdateSec = entry.latestPubTime
                        )
                    )
                }
                if (!didInitialSubmit && seenInFeed.size >= MIN_INITIAL_UP_DISPLAY_COUNT) {
                    didInitialSubmit = true
                    val sorted = UpListSorter.mergeAndSortByUpdateTime(recentRaw)
                    submitSortedUps(sorted)
                }
                feedHasMore = res.hasMore && res.offset > 0L
                feedOffset = res.offset
                feedPage++
            }

            if (!isAdded || gen != followingLoadGeneration) {
                followingLoading = false
                return@launch
            }

            // Phase 2: Load all followed UPs so the entire list can be sorted globally by update time.
            val myMid = appState.userMid
            val allFollowings = mutableListOf<UpListSorter.SortableUp>()
            if (myMid > 0L) {
                var page = 1
                var more = true
                while (more && page <= MAX_FOLLOWING_PAGES) {
                    val res = biliExtApi.fetchFollowings(vmid = myMid, page = page, pageSize = 50)
                    if (!isAdded || gen != followingLoadGeneration) {
                        followingLoading = false
                        return@launch
                    }
                    if (!res.ok) break
                    for (entry in res.entries) {
                        allFollowings.add(
                            UpListSorter.SortableUp(
                                uid = entry.mid.toString(),
                                name = entry.uname,
                                avatarUrl = entry.face,
                                followTimeSec = entry.mtime
                            )
                        )
                    }
                    more = res.hasMore
                    page++
                }
            }

            if (!isAdded || gen != followingLoadGeneration) {
                followingLoading = false
                return@launch
            }
            followingLoading = false

            val globalSorted = UpListSorter.sortAllByUpdateTime(
                recentUps = recentRaw,
                followedUps = allFollowings,
                knownUpdateSecByUid = upLatestPubCache.snapshotTimestamps()
            )
            submitSortedUps(globalSorted)
            withContext(Dispatchers.IO) { upLatestPubCache.flush() }

            // Phase 3: Gently backfill exact latest upload timestamps for inactive UPs not in feed or cache.
            val nowMs = System.currentTimeMillis()
            val toBackfill = allFollowings.filter { up ->
                up.uid !in seenInFeed && !upLatestPubCache.isFresh(up.uid, nowMs)
            }
            if (toBackfill.isEmpty()) return@launch

            var consecutiveFailures = 0
            var updatedSinceLastApply = 0
            for (up in toBackfill) {
                if (!isAdded || gen != followingLoadGeneration) return@launch
                val midLong = up.uid.toLongOrNull() ?: continue
                val res = biliExtApi.fetchUserVideos(mid = midLong, page = 1, pageSize = 1)
                if (!isAdded || gen != followingLoadGeneration) return@launch
                if (res.ok) {
                    consecutiveFailures = 0
                    val latestSec = res.entries.firstOrNull()?.createdSec ?: 0L
                    upLatestPubCache.put(up.uid, latestSec)
                    updatedSinceLastApply++
                    if (updatedSinceLastApply >= BACKFILL_BATCH_APPLY_SIZE) {
                        updatedSinceLastApply = 0
                        val resorted = UpListSorter.sortAllByUpdateTime(
                            recentUps = recentRaw,
                            followedUps = allFollowings,
                            knownUpdateSecByUid = upLatestPubCache.snapshotTimestamps()
                        )
                        submitSortedUps(resorted)
                        withContext(Dispatchers.IO) { upLatestPubCache.flush() }
                    }
                } else {
                    consecutiveFailures++
                    if (consecutiveFailures >= MAX_BACKFILL_CONSECUTIVE_FAILURES) break
                }
                delay(BACKFILL_REQUEST_DELAY_MS)
            }

            if (updatedSinceLastApply > 0 && isAdded && gen == followingLoadGeneration) {
                val resorted = UpListSorter.sortAllByUpdateTime(
                    recentUps = recentRaw,
                    followedUps = allFollowings,
                    knownUpdateSecByUid = upLatestPubCache.snapshotTimestamps()
                )
                submitSortedUps(resorted)
                withContext(Dispatchers.IO) { upLatestPubCache.flush() }
            }
        }
    }

    private fun submitSortedUps(sorted: List<UpListSorter.SortableUp>) {
        loadedUpUids.clear()
        val list = ArrayList<UpEntry>(sorted.size + 1)
        list.add(UpEntry(null, ALL_UPLOADS_LABEL, null))
        for (up in sorted) {
            if (loadedUpUids.add(up.uid)) {
                list.add(UpEntry(up.uid, up.name, up.avatarUrl))
            }
        }
        upAdapter.submitList(list, selectedUid)
        if (pendingFocusFollowingList && list.size > 1) {
            pendingFocusFollowingList = false
            focusLeftItem(1)
        }
    }

    private fun loadUpsByName(gen: Int) {
        followingHasMore = false
        upAdapter.submitList(listOf(UpEntry(null, ALL_UPLOADS_LABEL, null)), selectedUid)
        val myMid = appState.userMid
        if (myMid <= 0L) {
            if (pendingFocusFollowingList) {
                pendingFocusFollowingList = false
                focusLeftItem(0)
            }
            return
        }
        followingLoading = true
        viewLifecycleOwner.lifecycleScope.launch {
            val allFollowings = mutableListOf<UpListSorter.SortableUp>()
            var page = 1
            var more = true
            while (more && page <= MAX_FOLLOWING_PAGES) {
                val res = biliExtApi.fetchFollowings(vmid = myMid, page = page, pageSize = 50)
                if (!isAdded || gen != followingLoadGeneration) {
                    followingLoading = false
                    return@launch
                }
                if (!res.ok) break
                for (entry in res.entries) {
                    allFollowings.add(
                        UpListSorter.SortableUp(
                            uid = entry.mid.toString(),
                            name = entry.uname,
                            avatarUrl = entry.face,
                            followTimeSec = entry.mtime
                        )
                    )
                }
                more = res.hasMore
                page++
            }
            if (!isAdded || gen != followingLoadGeneration) {
                followingLoading = false
                return@launch
            }
            followingLoading = false
            val sorted = UpListSorter.sortByName(allFollowings)
            submitSortedUps(sorted)
            if (pendingFocusFollowingList) {
                pendingFocusFollowingList = false
                focusLeftItem(if (sorted.isNotEmpty()) 1 else 0)
            }
        }
    }

    private fun loadNextFollowingPage(gen: Int = followingLoadGeneration) {
        if (followingLoading || !followingHasMore || gen != followingLoadGeneration) return
        val myMid = appState.userMid
        if (myMid <= 0L) {
            followingHasMore = false
            return
        }
        followingLoading = true
        val pageToFetch = followingPage
        viewLifecycleOwner.lifecycleScope.launch {
            val res = biliExtApi.fetchFollowings(vmid = myMid, page = pageToFetch, pageSize = 50)
            if (!isAdded || gen != followingLoadGeneration) {
                followingLoading = false
                return@launch
            }
            followingLoading = false
            if (!res.ok) {
                followingHasMore = false
                if (pendingFocusFollowingList) {
                    pendingFocusFollowingList = false
                    focusLeftItem(if (upAdapter.itemCount > 1) 1 else 0)
                }
                return@launch
            }
            followingPage = pageToFetch + 1
            followingHasMore = res.hasMore
            val appended = mutableListOf<UpEntry>()
            for (entry in res.entries) {
                val uidStr = entry.mid.toString()
                if (loadedUpUids.add(uidStr)) {
                    appended.add(UpEntry(uidStr, entry.uname, entry.face))
                }
            }
            if (appended.isNotEmpty()) {
                upAdapter.appendItems(appended)
                if (pendingFocusFollowingList) {
                    pendingFocusFollowingList = false
                    focusLeftItem(if (upAdapter.itemCount > 1) 1 else 0)
                }
            } else if (followingHasMore) {
                loadNextFollowingPage(gen)
            } else if (pendingFocusFollowingList) {
                pendingFocusFollowingList = false
                focusLeftItem(if (upAdapter.itemCount > 1) 1 else 0)
            }
        }
    }

    private fun loadVideos(append: Boolean) {
        loading = true
        val uid = selectedUid
        if (uid == null) {
            networkManager.getAllDynamic(currentPage, currentOffset, object : NetResultCallback<BaseResponse<AllDynamicResponse>> {
                override fun onResponse(response: BaseResponse<AllDynamicResponse>?) {
                    loading = false
                    if (!isAdded) return
                    val data = response?.data
                    if (data != null) {
                        hasMore = data.has_more
                        if (data.offset > 0L) {
                            currentOffset = data.offset
                        }
                        val cards = data.items.orEmpty().map { it.toCard() }
                        videoAdapter.submitList(cards, append)
                    } else if (!append) {
                        videoAdapter.submitList(emptyList(), false)
                    }
                    if (!append) animateRightIn()
                }

                override fun onFailure(th: Throwable?) {
                    loading = false
                    if (isAdded) {
                        rightRecycler.animate().alpha(1f).translationY(0f).setDuration(150L).start()
                        Toast.makeText(requireContext(), "加载动态失败: ${th?.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } else {
            val uidLong = uid.toLongOrNull() ?: 0L
            viewLifecycleOwner.lifecycleScope.launch {
                val res = if (uidLong > 0L) biliExtApi.fetchUserVideos(uidLong, currentPage, 30) else null
                if (!isAdded || selectedUid != uid) {
                    loading = false
                    return@launch
                }
                if (res != null && res.ok) {
                    loading = false
                    hasMore = res.hasMore
                    val cards = res.entries.map { v ->
                        MediaCardItem(
                            title = v.title,
                            coverUrl = v.cover,
                            upName = v.author,
                            pubTimeText = tv.bbll.revive.util.FormatUtils.formatRelativeTime(v.createdSec),
                            playCountText = FormatUtils.formatCount(v.playCount),
                            danmakuText = FormatUtils.formatCount(v.danmakuCount),
                            durationText = v.durationText,
                            bvid = v.bvid,
                            aid = v.aid,
                            cid = 0L
                        )
                    }
                    videoAdapter.submitList(cards, append)
                    if (!append) animateRightIn()
                    return@launch
                }
                networkManager.getUserDynamic(uid, currentPage, 20, object : NetResultCallback<BaseResponse<UserDynamicResponse>> {
                    override fun onResponse(response: BaseResponse<UserDynamicResponse>?) {
                        loading = false
                        if (!isAdded) return
                        val data = response?.data
                        if (data != null) {
                            hasMore = data.has_more
                            val cards = data.archives.orEmpty().map { it.toCard() }
                            videoAdapter.submitList(cards, append)
                        } else if (!append) {
                            videoAdapter.submitList(emptyList(), false)
                        }
                        if (!append) animateRightIn()
                    }

                    override fun onFailure(th: Throwable?) {
                        loading = false
                        if (isAdded) {
                            rightRecycler.animate().alpha(1f).translationY(0f).setDuration(150L).start()
                            Toast.makeText(requireContext(), "加载 UP 动态失败: ${th?.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
        }
    }

    fun focusFollowingList() {
        if (!isAdded || !::leftRecycler.isInitialized) return
        if (upAdapter.itemCount > 1) {
            focusLeftItem(1)
        } else {
            pendingFocusFollowingList = true
            focusLeftItem(0)
        }
    }

    private fun focusLeftItem(targetPos: Int) {
        if (!::leftRecycler.isInitialized) return
        leftRecycler.scrollToPosition(targetPos)
        leftRecycler.post {
            if (!isAdded) return@post
            leftRecycler.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                ?: leftRecycler.getChildAt(0)?.requestFocus()
        }
    }

    private fun animateRightIn() {
        tv.bbll.revive.ui.view.RefreshSpinnerOverlay.hide(view)
    }

    private fun VideoModel.toCard(): MediaCardItem = MediaCardMapper.fromVideo(this)

    private class UpListAdapter(
        private val recyclerView: RecyclerView,
        private val onNearEnd: () -> Unit,
        private val onLongSelect: (UpEntry) -> Boolean,
        private val onSelect: (UpEntry) -> Unit
    ) : RecyclerView.Adapter<UpListAdapter.VH>() {

        private val items = mutableListOf<UpEntry>()
        private var selectedPos = 0

        fun removeByUid(uid: String): Int {
            val idx = items.indexOfFirst { it.uid == uid }
            if (idx < 0) return -1
            items.removeAt(idx)
            if (selectedPos == idx) {
                selectedPos = 0
                if (items.isNotEmpty()) notifyItemChanged(0)
            } else if (selectedPos > idx) {
                selectedPos--
            }
            notifyItemRemoved(idx)
            return idx
        }

        fun setSelectedUid(uid: String?) {
            val old = selectedPos
            val next = if (uid == null) 0 else items.indexOfFirst { it.uid == uid }.takeIf { it >= 0 } ?: 0
            if (old != next) {
                selectedPos = next
                if (old in items.indices) notifyItemChanged(old)
                if (next in items.indices) notifyItemChanged(next)
            }
        }

        fun submitList(newItems: List<UpEntry>, keepSelectedUid: String? = null) {
            val oldSelectedPos = selectedPos
            val newSelectedPos = if (keepSelectedUid == null) {
                0
            } else {
                newItems.indexOfFirst { it.uid == keepSelectedUid }.takeIf { it >= 0 } ?: 0
            }
            if (items == newItems) {
                if (oldSelectedPos != newSelectedPos) {
                    selectedPos = newSelectedPos
                    if (oldSelectedPos in items.indices) notifyItemChanged(oldSelectedPos)
                    if (newSelectedPos in items.indices) notifyItemChanged(newSelectedPos)
                }
                return
            }
            val oldItems = ArrayList(items)
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldItems[oldItemPosition].uid == newItems[newItemPosition].uid
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldItems[oldItemPosition] == newItems[newItemPosition] &&
                        (oldItemPosition == oldSelectedPos) == (newItemPosition == newSelectedPos)
            })
            items.clear()
            items.addAll(newItems)
            selectedPos = newSelectedPos
            diff.dispatchUpdatesTo(this)
        }

        fun appendItems(moreItems: List<UpEntry>) {
            if (moreItems.isEmpty()) return
            val start = items.size
            items.addAll(moreItems)
            notifyItemRangeInserted(start, moreItems.size)
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val clickView: View = view.findViewById(R.id.click_view)
            val indicator: View = view.findViewById(R.id.indicator)
            val avatar: AppCompatImageView = view.findViewById(R.id.image_avatar)
            val name: AppCompatTextView = view.findViewById(R.id.text_name)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.cell_following, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = items[position]
            val isActive = (position == selectedPos)
            holder.name.text = entry.name
            holder.indicator.visibility = if (entry.uid == null) View.VISIBLE else View.INVISIBLE
            holder.clickView.isSelected = isActive
            holder.name.setTextColor(Color.WHITE)

            if (entry.uid == null) {
                holder.avatar.setImageResource(R.drawable.tab_dynamic)
                holder.avatar.setColorFilter(Color.WHITE)
            } else {
                holder.avatar.clearColorFilter()
                val url = tv.bbll.revive.util.ImageUrlUtils.normalizeHttps(entry.avatarUrl)
                if (url.isNotEmpty()) {
                    Glide.with(holder.avatar.context)
                        .load(url)
                        .apply(RequestOptions.circleCropTransform())
                        .placeholder(R.mipmap.default_avatar)
                        .error(R.mipmap.default_avatar)
                        .into(holder.avatar)
                } else {
                    holder.avatar.setImageResource(R.mipmap.default_avatar)
                }
            }

            holder.clickView.setOnKeyListener { view, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val nextPos = pos + 1
                        if (nextPos >= items.size - 10) {
                            onNearEnd()
                        }
                        if (nextPos < items.size) {
                            view.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                            focusPosition(nextPos)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        val prevPos = pos - 1
                        if (prevPos >= 0) {
                            view.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                            focusPosition(prevPos)
                        }
                        true
                    }
                    else -> false
                }
            }

            holder.clickView.setOnClickListener {
                val old = selectedPos
                val now = holder.bindingAdapterPosition
                if (now != RecyclerView.NO_POSITION) {
                    selectedPos = now
                    notifyItemChanged(old)
                    notifyItemChanged(now)
                    onSelect(items[now])
                }
            }

            val canLongClick = entry.uid != null
            holder.clickView.isLongClickable = canLongClick
            if (canLongClick) {
                holder.clickView.setOnLongClickListener {
                    val now = holder.bindingAdapterPosition
                    if (now != RecyclerView.NO_POSITION) onLongSelect(items[now]) else false
                }
            } else {
                holder.clickView.setOnLongClickListener(null)
            }
        }

        private fun focusPosition(targetPos: Int) {
            val vh = recyclerView.findViewHolderForAdapterPosition(targetPos)
            if (vh != null) {
                vh.itemView.requestFocus()
                recyclerView.scrollToPosition(targetPos)
            } else {
                recyclerView.scrollToPosition(targetPos)
                recyclerView.post {
                    recyclerView.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        private const val ARG_FOCUS_FOLLOWING_LIST = "focus_following_list"
        private const val ALL_UPLOADS_LABEL = "全部投稿"
        private const val MAX_UPDATE_FEED_PAGES = 15
        private const val MIN_INITIAL_UP_DISPLAY_COUNT = 20
        private const val MAX_FOLLOWING_PAGES = 60
        private const val BACKFILL_BATCH_APPLY_SIZE = 5
        private const val BACKFILL_REQUEST_DELAY_MS = 120L
        private const val MAX_BACKFILL_CONSECUTIVE_FAILURES = 3

        fun newInstance(focusFollowingList: Boolean = false): DynamicFragment =
            DynamicFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_FOCUS_FOLLOWING_LIST, focusFollowingList)
                }
            }
    }
}
