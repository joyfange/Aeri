/******************************************************************************
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify       *
 * it under the terms of the GNU General Public License as published by       *
 * the Free Software Foundation, either version 3 of the License, or          *
 *  (at your option) any later version.                                       *
 *                                                                            *
 * This program is distributed in the hope that it will be useful,            *
 * but WITHOUT ANY WARRANTY; without even the implied warranty of             *
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the              *
 * GNU General Public License for more details.                               *
 *                                                                            *
 * You should have received a copy of the GNU General Public License          *
 * along with this program. If not, see <http://www.gnu.org/licenses/>.       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.appearance.Glass
import kotlin.math.abs

/**
 * Round 34: one glass capsule holding 40dp pill tabs 6dp apart; only the selected tab is filled
 * (primaryContainer glass), the others are onSurfaceVariant text.
 *
 * Round 14: tabs drawn like Re-NekoBox's group selector, a Material 3 Expressive connected button
 * group: tabs 2dp apart on surfaceContainer, the outer ends fully rounded, 8dp corners between
 * tabs, the selected tab a fully rounded primaryContainer pill (with bold onPrimaryContainer text
 * from the layout's text attributes). Only the tab backgrounds and spacing change; selection,
 * swiping and the ViewPager link are the normal TabLayout's.
 */
class SegmentedTabLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.tabStyle,
) : TabLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    // round 35: independent 40dp chips, 8dp apart (round 34: inside one glass capsule)
    private val spacing = (8 * density).toInt()
    private val normalColor = context.getColorAttr(R.attr.segmentColor)
    private val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
    private val rippleColor = context.getColorAttr(com.google.android.material.R.attr.tabRippleColor).let {
        ColorStateList.valueOf(Color.argb(0x1F, Color.red(it), Color.green(it), Color.blue(it)))
    }

    // TabLayout's constructor may add tabs (TabItem children) before this class is initialised
    private var ready = false

    init {
        ready = true
        // round 34: unselected tabs are text on the capsule (onSurfaceVariant), the selected one a
        // primaryContainer glass pill; a fading edge while the row can scroll
        // round 35: the selected chip primary with onPrimary text, the others glass chips
        // round 43: no fading edge (over the wallpaper it showed as a blurred band at the row's ends)
        restyle()
    }

    override fun addTab(tab: TabLayout.Tab, position: Int, setSelected: Boolean) {
        super.addTab(tab, position, setSelected)
        tab.view.setOnClickListener { io.nekohasekai.sagernet.ui.appearance.Appearance.haptic(it) } // round 16: 触感反馈
        restyle()
    }

    override fun removeTabAt(position: Int) {
        super.removeTabAt(position)
        restyle()
    }

    /**
     * Round 16: one drawable per tab that morphs between its position shape (full outer ends, 8dp
     * corners between tabs) and the selected pill, and fades between the two colors. The old
     * StateListDrawable swapped two shapes and its ripple mask was the near-rectangular position
     * shape, so while a tab turned into a pill the old corners (and the ripple's square corners)
     * showed around it. The ripple now has no mask: it is clipped to what the tab draws.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun background(index: Int, count: Int): Drawable {
        // round 34 (统一玻璃): the segments take the card alpha of the screen and the highlight outline
        // round 43: over 个性背景 the selected chip is glass tinted with primary (the solid primary
        // pill covered the wallpaper), its text primary
        val fill = Glass.fill(context, normalColor)
        val selected = if (glass) {
            androidx.core.graphics.ColorUtils.compositeColors(
                androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 0x4D),
                fill,
            )
        } else primary
        val content = SegmentDrawable(
            fill, selected,
            startCorner = -1f,
            endCorner = -1f,
            outlineColor = Glass.highlight(context),
            outlineWidth = Glass.strokeWidth(context),
        )
        return RippleDrawable(rippleColor, content, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // the card alpha is the screen's, known once the screen has set up its background
        restyle()
    }

    private val glass get() = io.nekohasekai.sagernet.ui.appearance.Appearance.cardAlpha(context) < 255

    private fun restyle() {
        if (!ready) return
        setTabTextColors(
            context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant),
            context.getColorAttr(if (glass) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnPrimary),
        )
        background = null
        val count = tabCount
        for (i in 0 until count) {
            val view = getTabAt(i)?.view ?: continue
            view.background = background(i, count)
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                val end = if (i == count - 1) 0 else spacing
                if (lp.marginEnd != end || lp.rightMargin != end) {
                    lp.marginEnd = end
                    lp.rightMargin = end
                    view.layoutParams = lp
                }
            }
        }
    }
}

/**
 * Round 15: keeps the selected tab in step with [pager], next to a TabLayoutMediator. The mediator
 * follows the pager's callbacks only; a swipe that ends without them (for example cut short by the
 * system back gesture at the screen edge, which cancels the touch) left the page changed and the old
 * tab selected. Once the pager is idle, the page actually on screen decides: the pager is put on it
 * when its current item disagrees, a page left between two positions is settled on the nearer one,
 * and the tab of that page is selected and drawn selected.
 */
fun TabLayout.followPager(pager: ViewPager2) {
    val tabs = this
    fun sync(position: Int) {
        if (position !in 0 until tabs.tabCount) return
        if (tabs.selectedTabPosition != position) tabs.getTabAt(position)?.select()
        if (tabs.getTabAt(position)?.view?.isSelected != true) tabs.setScrollPosition(position, 0f, true)
    }
    pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            // programmatic page changes; drags are followed by the mediator and settled below
            if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) sync(position)
        }

        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_IDLE) sync(pager.currentItem)
        }
    })
    (pager.getChildAt(0) as? RecyclerView)?.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) return
            val center = recyclerView.width / 2
            var page: View? = null
            var distance = Int.MAX_VALUE
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                val d = abs((child.left + child.right) / 2 - center)
                if (d < distance) {
                    distance = d
                    page = child
                }
            }
            val child = page ?: return
            val position = recyclerView.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION) return
            if (child.left != 0) {
                // stopped between two pages
                recyclerView.smoothScrollToPosition(position)
                return
            }
            if (pager.currentItem != position) pager.setCurrentItem(position, false)
            sync(position)
        }
    })
}

/**
 * Round 16: a connected-button-group segment (Re-NekoBox ExpressiveConnectedButtonGroup): a rounded
 * rect whose corners animate to a full pill and whose color animates to the selected color while the
 * view is selected. A corner of -1 is a full (height / 2) corner.
 */
class SegmentDrawable(
    @androidx.annotation.ColorInt private val normalColor: Int,
    @androidx.annotation.ColorInt private val selectedColor: Int,
    private val startCorner: Float,
    private val endCorner: Float,
    /** round 34: the glass highlight outline (0 = none) */
    @androidx.annotation.ColorInt private val outlineColor: Int = 0,
    private val outlineWidth: Float = 0f,
) : Drawable() {

    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = outlineWidth
        color = outlineColor
    }
    private val outlinePath = android.graphics.Path()
    private val outlineRect = android.graphics.RectF()
    private val path = android.graphics.Path()
    private val rect = android.graphics.RectF()
    private val radii = FloatArray(8)
    private var progress = 0f
    private var target = false
    private var animator: android.animation.ValueAnimator? = null
    private var alphaValue = 255

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val selected = state.contains(android.R.attr.state_selected)
        if (selected == target) return false
        target = selected
        animator?.cancel()
        val to = if (selected) 1f else 0f
        if (!isVisible || bounds.isEmpty || callback == null) {
            progress = to
            invalidateSelf()
            return true
        }
        animator = android.animation.ValueAnimator.ofFloat(progress, to).apply {
            duration = 220L
            interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
        return true
    }

    override fun jumpToCurrentState() {
        animator?.cancel()
        animator = null
        progress = if (target) 1f else 0f
        invalidateSelf()
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)
        val full = rect.height() / 2f
        fun corner(base: Float): Float {
            val from = if (base < 0f) full else minOf(base, full)
            return from + (full - from) * progress
        }
        val start = corner(startCorner)
        val end = corner(endCorner)
        val rtl = androidx.core.graphics.drawable.DrawableCompat.getLayoutDirection(this) ==
            android.view.View.LAYOUT_DIRECTION_RTL
        val left = if (rtl) end else start
        val right = if (rtl) start else end
        radii[0] = left; radii[1] = left // top left
        radii[2] = right; radii[3] = right // top right
        radii[4] = right; radii[5] = right // bottom right
        radii[6] = left; radii[7] = left // bottom left
        path.rewind()
        path.addRoundRect(rect, radii, android.graphics.Path.Direction.CW)
        val color = androidx.core.graphics.ColorUtils.blendARGB(normalColor, selectedColor, progress)
        paint.color = color
        paint.alpha = android.graphics.Color.alpha(color) * alphaValue / 255
        canvas.drawPath(path, paint)
        if (outlineWidth > 0f && android.graphics.Color.alpha(outlineColor) > 0) {
            val half = outlineWidth / 2f
            outlineRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
            val inner = FloatArray(8) { (radii[it] - half).coerceAtLeast(0f) }
            outlinePath.rewind()
            outlinePath.addRoundRect(outlineRect, inner, android.graphics.Path.Direction.CW)
            outlinePaint.alpha = android.graphics.Color.alpha(outlineColor) * alphaValue / 255
            canvas.drawPath(outlinePath, outlinePaint)
        }
    }

    override fun getOutline(outline: android.graphics.Outline) {
        val b = bounds
        if (b.isEmpty) return
        // the ripple is clipped to the drawn shape; the outline only matters for elevation
        outline.setRoundRect(b, b.height() / 2f * progress)
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
