package tv.bbll.revive.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * TV-friendly Grid RecyclerView that navigates deterministically by adapter position on
 * DPAD_DOWN / DPAD_RIGHT (and inner DPAD_UP / DPAD_LEFT) so rapid scrolling never escapes
 * focus sideways into sibling panels (such as DynamicFragment's left UP主 sidebar).
 */
class GridFocusRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var onRequestLoadMore: (() -> Unit)? = null

    private var lastAdapterPos: Int = 0
    private var lastRepeatNavMs: Long = 0L

    init {
        itemAnimator = null
        isFocusable = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val grid = layoutManager as? GridLayoutManager
        if (grid != null && event.action == KeyEvent.ACTION_DOWN) {
            val count = adapter?.itemCount ?: 0
            if (count > 0) {
                val span = grid.spanCount.coerceAtLeast(1)
                val focused = findFocus()
                val currentPos = if (focused != null && focused !== this) {
                    findContainingViewHolder(focused)?.bindingAdapterPosition
                        ?.takeIf { it != NO_POSITION }
                        ?: lastAdapterPos
                } else {
                    lastAdapterPos
                }.coerceIn(0, count - 1)
                val now = System.currentTimeMillis()

                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (currentPos >= count - span * 3) {
                            onRequestLoadMore?.invoke()
                        }
                        if (event.repeatCount > 0) {
                            if (now - lastRepeatNavMs < 85L) return true
                            lastRepeatNavMs = now
                        }
                        val nextPos = when {
                            currentPos + span < count -> currentPos + span
                            currentPos / span < (count - 1) / span -> count - 1
                            else -> currentPos
                        }
                        if (nextPos != currentPos) {
                            moveFocusTo(nextPos)
                        } else {
                            onRequestLoadMore?.invoke()
                            val vh = findViewHolderForAdapterPosition(currentPos)
                            if (vh != null && vh.itemView.bottom > height - paddingBottom) {
                                scrollBy(0, vh.itemView.bottom - (height - paddingBottom))
                            }
                        }
                        return true
                    }

                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (currentPos < span) {
                            // Stop at row 0 when holding UP; allow clean single-press UP to exit to top tab bar
                            return event.repeatCount > 0
                        }
                        if (event.repeatCount > 0) {
                            if (now - lastRepeatNavMs < 85L) return true
                            lastRepeatNavMs = now
                        }
                        moveFocusTo(currentPos - span)
                        return true
                    }

                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (currentPos % span < span - 1 && currentPos + 1 < count) {
                            moveFocusTo(currentPos + 1)
                        }
                        return true
                    }

                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (currentPos % span > 0) {
                            moveFocusTo(currentPos - 1)
                            return true
                        }
                        // Allow column 0 to move left into the UP主 sidebar
                        return false
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun focusSearch(focused: View?, direction: Int): View? {
        val next = super.focusSearch(focused, direction)
        if (focused != null && (direction == View.FOCUS_DOWN || direction == View.FOCUS_RIGHT)) {
            if (next == null || !isInsideSelf(next)) {
                return focused
            }
        }
        return next
    }

    private fun isInsideSelf(view: View): Boolean {
        if (view === this) return true
        var cur = view.parent
        while (cur != null) {
            if (cur === this) return true
            cur = cur.parent
        }
        return false
    }

    private fun moveFocusTo(targetPos: Int) {
        val count = adapter?.itemCount ?: 0
        if (count <= 0) return
        val safePos = targetPos.coerceIn(0, count - 1)
        lastAdapterPos = safePos

        val vh = findViewHolderForAdapterPosition(safePos)
        if (vh != null) {
            val itemView = vh.itemView
            itemView.requestFocus()
            val minTop = paddingTop
            val maxBottom = height - paddingBottom
            if (itemView.top < minTop) {
                scrollBy(0, itemView.top - minTop)
            } else if (itemView.bottom > maxBottom) {
                scrollBy(0, itemView.bottom - maxBottom)
            }
            return
        }

        val prev = descendantFocusability
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        requestFocus()
        descendantFocusability = prev

        val lm = layoutManager as? LinearLayoutManager
        if (lm != null && height > 0) {
            val approxH = getChildAt(0)?.height?.takeIf { it > 0 } ?: (height / 2)
            lm.scrollToPositionWithOffset(safePos, ((height - approxH) / 3).coerceAtLeast(0))
        } else {
            scrollToPosition(safePos)
        }
        focusAfterLayout(safePos, 0)
    }

    private fun focusAfterLayout(targetPos: Int, attempt: Int) {
        postOnAnimation {
            val vh = findViewHolderForAdapterPosition(targetPos)
            if (vh != null) {
                vh.itemView.requestFocus()
            } else if (attempt < 8) {
                scrollToPosition(targetPos)
                focusAfterLayout(targetPos, attempt + 1)
            }
        }
    }
}
