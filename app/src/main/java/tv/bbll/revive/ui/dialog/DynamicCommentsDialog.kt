package tv.bbll.revive.ui.dialog

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tv.bbll.revive.network.BiliExtApi
import tv.bbll.revive.network.BiliExtApi.CommentEntry
import tv.bbll.revive.ui.adapter.CommentListAdapter
import tv.bbll.revive.util.ThemePalette

/**
 * TV-friendly comments dialog for user dynamics, matching the player comments experience
 * (hot/new sort, pagination, sub-reply threads, and long-press comment like).
 */
class DynamicCommentsDialog(
    context: Context,
    private val biliExtApi: BiliExtApi,
    private val oid: Long,
    private val replyType: Int,
    private val userAgent: String = ""
) : Dialog(context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var sortMode = 2 // 2=hot, 0=new
    private var page = 1
    private var totalPages = 1
    private var activeThreadRoot: CommentEntry? = null
    private var threadPage = 1

    private lateinit var titleTv: TextView
    private lateinit var hotBtn: TextView
    private lateinit var newBtn: TextView
    private lateinit var backThreadBtn: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyTv: TextView
    private lateinit var prevBtn: TextView
    private lateinit var pageInfoTv: TextView
    private lateinit var nextBtn: TextView
    private lateinit var adapter: CommentListAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val dp = context.resources.displayMetrics.density
        val focusColor = ThemePalette.focusHighlightColor(context)
        val activeColor = ThemePalette.activeHighlightColor(context)
        val accentColor = ThemePalette.accentTextColor(context)

        val root = TvDialogs.createPanel(context, cornerRadiusDp = 16f, padHDp = 24f, padVDp = 18f)

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12f * dp).toInt() }
        }
        titleTv = TextView(context).apply {
            text = "动态评论"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        backThreadBtn = TvDialogs.makeActionButton(
            context, "← 返回主评", Color.parseColor("#33FFFFFF"), focusColor, 14f, 6f, 13f
        ) { exitThread() }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8f * dp).toInt() }
        }
        hotBtn = TvDialogs.makeActionButton(
            context, "最热", activeColor, focusColor, 14f, 6f, 13f
        ) {
            activeThreadRoot = null
            sortMode = 2
            page = 1
            updateSortStyles(activeColor)
            loadMainComments()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8f * dp).toInt() }
        }
        newBtn = TvDialogs.makeActionButton(
            context, "最新", Color.parseColor("#2AFFFFFF"), focusColor, 14f, 6f, 13f
        ) {
            activeThreadRoot = null
            sortMode = 0
            page = 1
            updateSortStyles(activeColor)
            loadMainComments()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8f * dp).toInt() }
        }
        val closeBtn = TvDialogs.makeActionButton(
            context, "关闭", Color.parseColor("#2AFFFFFF"), focusColor, 16f, 6f, 13f
        ) { dismiss() }

        headerRow.addView(titleTv)
        headerRow.addView(backThreadBtn)
        headerRow.addView(hotBtn)
        headerRow.addView(newBtn)
        headerRow.addView(closeBtn)
        root.addView(headerRow)

        val contentArea = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            clipToPadding = false
            setPadding(0, 0, 0, (12f * dp).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        adapter = CommentListAdapter(
            dp = dp,
            focusColor = focusColor,
            accentColor = accentColor,
            userAgentProvider = { userAgent },
            onOpenThread = { entry ->
                if (activeThreadRoot == null && entry.subReplyCount > 0 && entry.rpid > 0L) {
                    activeThreadRoot = entry
                    threadPage = 1
                    loadThreadComments(entry)
                }
            },
            onViewImages = { pictures, startIdx ->
                TvImageViewer.show(context, scope, pictures, startIdx, userAgent)
            },
            onToggleLike = { entry, pos -> toggleLike(entry, pos) }
        )
        recyclerView.adapter = adapter
        contentArea.addView(recyclerView)

        progressBar = ProgressBar(context).apply {
            indeterminateTintList = ColorStateList.valueOf(ThemePalette.spinnerTintColor(context))
            layoutParams = FrameLayout.LayoutParams((42f * dp).toInt(), (42f * dp).toInt(), Gravity.CENTER)
        }
        contentArea.addView(progressBar)

        emptyTv = TextView(context).apply {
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
        contentArea.addView(emptyTv)
        root.addView(contentArea)

        val pagerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10f * dp).toInt() }
        }
        prevBtn = TvDialogs.makeActionButton(
            context, "上一页", Color.parseColor("#2AFFFFFF"), focusColor, 18f, 7f, 13f
        ) {
            val rootEntry = activeThreadRoot
            if (rootEntry != null) {
                if (threadPage > 1) {
                    threadPage--
                    loadThreadComments(rootEntry)
                }
            } else if (page > 1) {
                page--
                loadMainComments()
            }
        }
        pageInfoTv = TextView(context).apply {
            text = "1 / 1"
            textSize = 14f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setPadding((18f * dp).toInt(), 0, (18f * dp).toInt(), 0)
        }
        nextBtn = TvDialogs.makeActionButton(
            context, "下一页", Color.parseColor("#2AFFFFFF"), focusColor, 18f, 7f, 13f
        ) {
            val rootEntry = activeThreadRoot
            if (rootEntry != null) {
                if (threadPage < totalPages) {
                    threadPage++
                    loadThreadComments(rootEntry)
                }
            } else if (page < totalPages) {
                page++
                loadMainComments()
            }
        }
        pagerRow.addView(prevBtn)
        pagerRow.addView(pageInfoTv)
        pagerRow.addView(nextBtn)
        root.addView(pagerRow)

        setContentView(root)
        hotBtn.requestFocus()
        loadMainComments()
    }

    override fun onStart() {
        super.onStart()
        val dm = context.resources.displayMetrics
        val targetW = (dm.widthPixels * 0.68f).toInt().coerceAtLeast((620f * dm.density).toInt())
        val targetH = (dm.heightPixels * 0.84f).toInt().coerceAtLeast((460f * dm.density).toInt())
        window?.setLayout(targetW, targetH)
    }

    override fun onStop() {
        scope.cancel()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && activeThreadRoot != null) {
            exitThread()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun updateSortStyles(activeColor: Int) {
        val dp = context.resources.displayMetrics.density
        val focusColor = ThemePalette.focusHighlightColor(context)
        val inactiveColor = Color.parseColor("#2AFFFFFF")
        fun applyBtn(btn: TextView, selected: Boolean) {
            val normalBg = GradientDrawable().apply {
                setColor(if (selected) activeColor else inactiveColor)
                cornerRadius = 8f * dp
            }
            val focusBg = GradientDrawable().apply {
                setColor(focusColor)
                cornerRadius = 8f * dp
            }
            btn.background = if (btn.hasFocus()) focusBg else normalBg
            btn.setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) focusBg else normalBg
            }
            btn.setTextColor(if (selected) Color.WHITE else Color.parseColor("#AAFFFFFF"))
        }
        applyBtn(hotBtn, sortMode == 2)
        applyBtn(newBtn, sortMode == 0)
    }

    private fun exitThread() {
        activeThreadRoot = null
        backThreadBtn.visibility = View.GONE
        hotBtn.visibility = View.VISIBLE
        newBtn.visibility = View.VISIBLE
        loadMainComments()
    }

    private fun loadMainComments() {
        progressBar.visibility = View.VISIBLE
        emptyTv.visibility = View.GONE
        scope.launch {
            val res = biliExtApi.fetchComments(oid, sortMode, page, replyType)
            if (!isShowing || activeThreadRoot != null) return@launch
            progressBar.visibility = View.GONE
            if (!res.ok) {
                emptyTv.text = res.errorMessage.ifEmpty { "评论加载失败" }
                emptyTv.visibility = View.VISIBLE
                adapter.submit(emptyList(), isThread = false)
                return@launch
            }
            titleTv.text = "动态评论 (${res.totalCount})"
            totalPages = res.totalPages
            pageInfoTv.text = "$page / $totalPages"
            adapter.submit(res.entries, isThread = false)
            if (res.entries.isEmpty()) {
                emptyTv.text = "暂无评论"
                emptyTv.visibility = View.VISIBLE
            } else {
                recyclerView.scrollToPosition(0)
                recyclerView.post {
                    recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun loadThreadComments(rootEntry: CommentEntry) {
        backThreadBtn.visibility = View.VISIBLE
        hotBtn.visibility = View.GONE
        newBtn.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        emptyTv.visibility = View.GONE
        scope.launch {
            val res = biliExtApi.fetchCommentThread(oid, rootEntry, threadPage, replyType)
            if (!isShowing || activeThreadRoot?.rpid != rootEntry.rpid) return@launch
            progressBar.visibility = View.GONE
            if (!res.ok) {
                emptyTv.text = res.errorMessage.ifEmpty { "楼中楼加载失败" }
                emptyTv.visibility = View.VISIBLE
                return@launch
            }
            titleTv.text = "回复详情 (${res.totalCount})"
            totalPages = res.totalPages
            pageInfoTv.text = "$threadPage / $totalPages"
            adapter.submit(res.entries, isThread = true)
            recyclerView.scrollToPosition(0)
            recyclerView.post {
                recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
    }

    private fun toggleLike(entry: CommentEntry, pos: Int) {
        val targetLike = !entry.isLiked
        scope.launch {
            val res = biliExtApi.toggleCommentLike(oid, entry.rpid, targetLike, replyType)
            if (!isShowing) return@launch
            if (res.ok) {
                entry.isLiked = targetLike
                entry.likes = (entry.likes + if (targetLike) 1 else -1).coerceAtLeast(0)
                adapter.notifyItemChanged(pos)
                Toast.makeText(context, if (targetLike) "已点赞" else "已取消点赞", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
