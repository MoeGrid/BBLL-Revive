package tv.bbll.revive.ui.player

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.bbll.revive.R
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.BiliExtApi.CommentEntry
import tv.bbll.revive.ui.adapter.CommentListAdapter
import tv.bbll.revive.ui.dialog.TvImageViewer
import tv.bbll.revive.util.ThemePalette

/**
 * Self-contained controller for the player's frosted-glass comments panel, backed by
 * the shared [CommentListAdapter] (RecyclerView) and [TvImageViewer].
 */
class PlayerCommentsController(
    private val rootView: View,
    private val context: Context,
    private val scope: CoroutineScope,
    private val extApi: BiliExtApi,
    private val userAgentProvider: () -> String,
    private val aidProvider: () -> Long,
    private val isHostAlive: () -> Boolean,
    private val onPanelClosed: () -> Unit
) {
    private var commentSort: Int = 2 // 2=hot, 0=new
    private var commentPage: Int = 1
    private var activeThreadRoot: CommentEntry? = null
    private var threadPage: Int = 1
    private var loadJob: Job? = null

    private val recyclerView: RecyclerView? = rootView.findViewById(R.id.scroll_comments)
    private val statusText: TextView? = rootView.findViewById(R.id.view_comments_list)
    private val adapter: CommentListAdapter

    init {
        val dp = context.resources.displayMetrics.density
        adapter = CommentListAdapter(
            dp = dp,
            focusColor = ThemePalette.focusHighlightColor(context),
            accentColor = ThemePalette.accentTextColor(context),
            userAgentProvider = userAgentProvider,
            cardNormalFill = Color.parseColor("#99282C38"),
            cardFocusedFill = Color.parseColor("#CC34394A"),
            onOpenThread = { entry ->
                if (activeThreadRoot == null && entry.subReplyCount > 0 && entry.rpid > 0L) {
                    threadPage = 1
                    loadCommentThread(entry)
                }
            },
            onViewImages = { pictures, startIdx ->
                TvImageViewer.show(context, scope, pictures, startIdx, userAgentProvider())
            },
            onToggleLike = { entry, pos -> toggleCommentLike(entry, pos) }
        )
        recyclerView?.apply {
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            adapter = this@PlayerCommentsController.adapter
        }

        rootView.findViewById<View>(R.id.button_close_comments)?.setOnClickListener {
            close()
        }
        rootView.findViewById<View>(R.id.button_comment_back_thread)?.setOnClickListener {
            exitCommentThread()
        }
        rootView.findViewById<View>(R.id.button_comment_hot)?.setOnClickListener {
            activeThreadRoot = null
            commentSort = 2
            commentPage = 1
            loadComments()
        }
        rootView.findViewById<View>(R.id.button_comment_new)?.setOnClickListener {
            activeThreadRoot = null
            commentSort = 0
            commentPage = 1
            loadComments()
        }
        rootView.findViewById<View>(R.id.button_comment_prev_page)?.setOnClickListener {
            val threadRoot = activeThreadRoot
            if (threadRoot != null) {
                if (threadPage > 1) {
                    threadPage--
                    loadCommentThread(threadRoot)
                }
            } else if (commentPage > 1) {
                commentPage--
                loadComments()
            }
        }
        rootView.findViewById<View>(R.id.button_comment_next_page)?.setOnClickListener {
            val threadRoot = activeThreadRoot
            if (threadRoot != null) {
                threadPage++
                loadCommentThread(threadRoot)
            } else {
                commentPage++
                loadComments()
            }
        }
    }

    fun isVisible(): Boolean =
        rootView.findViewById<View>(R.id.view_comments_panel)?.visibility == View.VISIBLE

    fun open() {
        val panel = rootView.findViewById<View>(R.id.view_comments_panel) ?: return
        val dp = context.resources.displayMetrics.density
        panel.background = ThemePalette.roundedDrawable(
            fillColor = Color.parseColor("#D9181A22"),
            cornerRadiusPx = 18f * dp,
            strokeWidthPx = (1f * dp).toInt().coerceAtLeast(1),
            strokeColor = Color.parseColor("#33FFFFFF")
        )
        (panel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val m = (16f * dp).toInt()
            lp.setMargins(m, m, m, m)
            panel.layoutParams = lp
        }
        panel.visibility = View.VISIBLE
        activeThreadRoot = null
        commentPage = 1
        rootView.findViewById<View>(R.id.button_comment_back_thread)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.button_comment_hot)?.visibility = View.VISIBLE
        rootView.findViewById<View>(R.id.button_comment_new)?.visibility = View.VISIBLE
        updateCommentTabStyle()
        panel.post {
            rootView.findViewById<View>(R.id.button_comment_hot)?.requestFocus()
        }
        loadComments()
    }

    fun close() {
        activeThreadRoot = null
        loadJob?.cancel()
        rootView.findViewById<View>(R.id.view_comments_panel)?.visibility = View.GONE
    }

    fun handleBackKey(): Boolean {
        if (!isVisible()) return false
        if (activeThreadRoot != null) {
            exitCommentThread()
        } else {
            close()
            onPanelClosed()
        }
        return true
    }

    fun release() {
        loadJob?.cancel()
        loadJob = null
    }

    private fun exitCommentThread() {
        activeThreadRoot = null
        rootView.findViewById<View>(R.id.button_comment_back_thread)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.button_comment_hot)?.visibility = View.VISIBLE
        rootView.findViewById<View>(R.id.button_comment_new)?.visibility = View.VISIBLE
        rootView.findViewById<View>(R.id.button_comment_hot)?.requestFocus()
        loadComments()
    }

    private fun updateCommentTabStyle() {
        val hotBtn = rootView.findViewById<TextView>(R.id.button_comment_hot)
        val newBtn = rootView.findViewById<TextView>(R.id.button_comment_new)
        hotBtn?.setTextColor(if (commentSort == 2) Color.WHITE else ThemePalette.textMutedColor)
        newBtn?.setTextColor(if (commentSort == 0) Color.WHITE else ThemePalette.textMutedColor)
    }

    private fun showStatus(message: String) {
        adapter.submit(emptyList(), isThread = false)
        statusText?.text = message
        statusText?.visibility = View.VISIBLE
        recyclerView?.visibility = View.GONE
    }

    private fun showEntries(entries: List<CommentEntry>, isThread: Boolean) {
        if (entries.isEmpty()) {
            showStatus("暂无评论")
            return
        }
        statusText?.visibility = View.GONE
        recyclerView?.visibility = View.VISIBLE
        adapter.submit(entries, isThread)
        recyclerView?.scrollToPosition(0)
        recyclerView?.post {
            recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    private fun loadComments() {
        val titleTv = rootView.findViewById<TextView>(R.id.text_comments_title)
        val pager = rootView.findViewById<View>(R.id.view_comments_pager)
        val pageInfo = rootView.findViewById<TextView>(R.id.text_comment_page_info)
        updateCommentTabStyle()
        val oid = aidProvider()
        if (oid <= 0L) {
            showStatus("正在加载视频信息，请稍后重试...")
            return
        }
        showStatus("正在加载评论...")

        loadJob?.cancel()
        loadJob = scope.launch {
            val res = extApi.fetchComments(oid, commentSort, commentPage)
            if (!isHostAlive() || activeThreadRoot != null) return@launch
            if (!res.ok) {
                showStatus(res.errorMessage)
                return@launch
            }
            titleTv?.text = "${res.totalCount}条回复"
            showEntries(res.entries, isThread = false)
            pager?.visibility = View.VISIBLE
            pageInfo?.text = "$commentPage / ${res.totalPages}"
        }
    }

    private fun loadCommentThread(rootComment: CommentEntry) {
        val titleTv = rootView.findViewById<TextView>(R.id.text_comments_title)
        val pager = rootView.findViewById<View>(R.id.view_comments_pager)
        val pageInfo = rootView.findViewById<TextView>(R.id.text_comment_page_info)
        val backBtn = rootView.findViewById<View>(R.id.button_comment_back_thread)

        activeThreadRoot = rootComment
        backBtn?.visibility = View.VISIBLE
        rootView.findViewById<View>(R.id.button_comment_hot)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.button_comment_new)?.visibility = View.GONE
        titleTv?.text = "回复详情 (${rootComment.subReplyCount})"
        showStatus("正在加载楼中楼回复...")

        val oid = aidProvider()
        loadJob?.cancel()
        loadJob = scope.launch {
            val res = extApi.fetchCommentThread(oid, rootComment, threadPage)
            if (!isHostAlive() || activeThreadRoot?.rpid != rootComment.rpid) return@launch
            if (!res.ok) {
                showStatus(res.errorMessage)
                return@launch
            }
            titleTv?.text = "回复详情 (${res.totalCount}条)"
            showEntries(res.entries, isThread = true)
            pager?.visibility = View.VISIBLE
            pageInfo?.text = "$threadPage / ${res.totalPages}"
        }
    }

    private fun toggleCommentLike(entry: CommentEntry, pos: Int) {
        val oid = aidProvider()
        if (entry.rpid <= 0L || oid <= 0L) return
        val targetLike = !entry.isLiked
        scope.launch {
            val res = extApi.toggleCommentLike(oid, entry.rpid, targetLike)
            if (!isHostAlive()) return@launch
            if (res.ok) {
                entry.isLiked = targetLike
                entry.likes = (entry.likes + if (targetLike) 1 else -1).coerceAtLeast(0)
                adapter.notifyItemChanged(pos)
                Toast.makeText(
                    context,
                    if (entry.isLiked) "已点赞" else "已取消点赞",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
