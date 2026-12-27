package tv.bbll.revive.ui.dialog.profile

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import tv.bbll.revive.ui.dialog.TvDialogs
import tv.bbll.revive.util.ThemePalette
import tv.bbll.revive.util.VideoDateFilter
import tv.bbll.revive.util.dp
import tv.bbll.revive.util.dpF

/**
 * Unified TV start/end Year+Month range filter dialog for a UP host's video archive.
 * Extracted from [tv.bbll.revive.ui.dialog.UserProfileDialog] with explicit 2D D-pad focus links.
 */
object VideoDateFilterDialog {

    fun show(
        context: Context,
        timestamps: List<Long>,
        videosHasMore: Boolean,
        initialStart: VideoDateFilter.DateBound?,
        initialEnd: VideoDateFilter.DateBound?,
        onApply: (start: VideoDateFilter.DateBound?, end: VideoDateFilter.DateBound?) -> Unit
    ) {
        val focusColor = ThemePalette.focusHighlightColor(context)
        val activeColor = ThemePalette.activeHighlightColor(context)

        var draftStartYear: Int? = initialStart?.year
        var draftStartMonth: Int? = initialStart?.month
        var draftEndYear: Int? = initialEnd?.year
        var draftEndMonth: Int? = initialEnd?.month

        val dialog = TvDialogs.createDialog(context)
        val panel = TvDialogs.createPanel(
            context = context,
            cornerRadiusDp = 14f,
            bgColor = ThemePalette.surfacePanelColor,
            strokeColor = ThemePalette.borderSubtleColor,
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
            ).apply { bottomMargin = context.dp(6f) }
        })

        val previewTv = TextView(context).apply {
            textSize = 13f
            setTextColor(ThemePalette.textHintColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(16f) }
        }
        panel.addView(previewTv)

        fun applyChipBg(chip: TextView) {
            val bgColor = when {
                !chip.isEnabled -> ThemePalette.surfaceChipDisabledColor
                chip.hasFocus() -> focusColor
                else -> ThemePalette.surfaceChipColor
            }
            chip.background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = context.dpF(10f)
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
            setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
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
                ).apply { bottomMargin = context.dp(12f) }

                addView(TextView(context).apply {
                    text = label
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#E6FFFFFF"))
                    layoutParams = LinearLayout.LayoutParams(context.dp(78f), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                yearBtn.layoutParams = LinearLayout.LayoutParams(context.dp(132f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.dp(10f)
                }
                monthBtn.layoutParams = LinearLayout.LayoutParams(context.dp(152f), LinearLayout.LayoutParams.WRAP_CONTENT)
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
            ).apply { topMargin = context.dp(10f) }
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
            onApply(sBound, eBound)
        }.apply {
            id = View.generateViewId()
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(10f) }
        }

        resetBtn = TvDialogs.makeActionButton(
            context = context,
            label = "重置全部",
            normalColor = ThemePalette.surfaceCardFocusedColor,
            focusColor = focusColor,
            padHDp = 18f,
            padVDp = 10f,
            textSp = 15f
        ) {
            dialog.dismiss()
            onApply(null, null)
        }.apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(10f) }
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
}
