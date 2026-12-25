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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.annotation.SuppressLint
import android.util.AttributeSet
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.view.menu.ActionMenuItemView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.ActionMenuView
import androidx.appcompat.widget.Toolbar
import com.google.android.material.appbar.MaterialToolbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.utils.Theme

/**
 * Round 14: Re-NekoBox's FloatingTopBar on a plain Toolbar. Only drawing changes: behind the
 * navigation button a 56dp circle, behind the title (or an expanded action view such as the search
 * box) a pill, behind the action icons another pill, all in surfaceContainer with 8dp between them
 * and a rim light on their top and bottom edges (round 19, Re-NekoBox glassStroke). Layout, menus and
 * clicks are the normal Toolbar's.
 *
 * Round 24: a bar with a title is one capsule: the navigation button, the title (right after it) and
 * the action icons share a single surfaceContainer bar, like a search bar. The separate title pill
 * (round 19: filling the width, round 16: wrapping the title) left a big empty oval or a stray gap
 * next to a short title such as 分组 / 设置. The navigation and action icons stay exactly where they
 * were, so moving between pages only merges or splits the backgrounds. Bars without a title (the
 * node page) and an expanded search box keep the separate circle and pills. The action sub menus
 * (+) and the overflow menu open through [MenuPopups], below the bar and inside the screen.
 */
class FloatingToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.toolbarStyle,
) : MaterialToolbar(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    // round 35: 44dp icon circles; round 36: 12dp apart (48dp buttons with 4dp margins)
    private val circleRadius = 22 * density
    // round 47: ActionMenuView.onMeasure sets its children's margins back to 0, so the 4dp margins
    // never held: the buttons sat 44dp apart and the circles shrank to 36dp with 8dp between them.
    // Each action button is now at least 56dp wide instead: a 44dp touch target and circle plus
    // 12dp to its neighbour
    private val buttonSlot = (56 * density).toInt()
    private val gap = resources.getDimension(R.dimen.floating_bar_gap)
    private val menuPadding = 4 * density
    private val baseFill = context.getColorAttr(R.attr.topBarPillColor)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = baseFill
    }

    // round 34 (统一玻璃): the same 1dp highlight outline as the tabs, the dock and the cards (white
    // 40 % by day, 18 % at night), all around each pill; the pills take the card alpha of the screen
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Glass.strokeWidth(context)
        color = Glass.highlight(context)
    }
    private val rect = RectF()
    private val edge = RectF()

    init {
        setWillNotDraw(false)
        // round 34: 20sp semibold title
        setTitleTextAppearance(context, R.style.TextAppearance_SagerNet_TopBarTitle)
        // round 35: the large page title (28sp bold) with a 13sp subtitle
        setSubtitleTextAppearance(context, R.style.TextAppearance_SagerNet_TopBarSubtitle)
    }

    override fun inflateMenu(resId: Int) {
        super.inflateMenu(resId)
        menu.showIcons() // round 16: icons on every overflow / sub menu row (Re-NekoBox)
    }

    // round 24: 触感反馈 for overflow and sub menu items too (the tap on an action icon itself is
    // already seen by the window hook; Appearance.haptic drops the second tick)
    override fun setOnMenuItemClickListener(listener: Toolbar.OnMenuItemClickListener?) {
        if (listener == null) {
            super.setOnMenuItemClickListener(null)
            return
        }
        super.setOnMenuItemClickListener { item: MenuItem ->
            Appearance.haptic(this)
            listener.onMenuItemClick(item)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        hookMenuButtons()
    }

    override fun onDetachedFromWindow() {
        MenuPopups.dismiss()
        super.onDetachedFromWindow()
    }

    /** the context the toolbar's own popups use */
    private fun popupContext() = if (popupTheme != 0) ContextThemeWrapper(context, popupTheme) else context

    /**
     * Round 24: the + (an action with a sub menu) and ⋮ menus open through [MenuPopups]. AppCompat
     * opened an action's sub menu from the icon's start edge over the bar, so the + menu ran into the
     * screen's right edge, and nested sub menus opened against that edge.
     */
    // 完整方案: the action icons at 22dp
    private val iconSize = (22 * density).toInt()

    private fun sizeMenuIcons() {
        val menu = menu
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            val icon = item.icon ?: continue
            if (icon !is SizedDrawable) item.icon = SizedDrawable(icon, iconSize)
        }
        overflowIcon?.let { if (it !is SizedDrawable) overflowIcon = SizedDrawable(it, iconSize) }
    }

    @SuppressLint("RestrictedApi")
    private fun hookMenuButtons() {
        sizeMenuIcons()
        for (i in 0 until childCount) {
            val menuView = getChildAt(i) as? ActionMenuView ?: continue
            for (j in 0 until menuView.childCount) {
                val button = menuView.getChildAt(j)
                if (button.minimumWidth != buttonSlot) {
                    button.minimumWidth = buttonSlot
                    button.post { button.requestLayout() }
                }
                if (button is ActionMenuItemView) {
                    // a long press shows the tooltip instead of dragging the old sub menu open
                    button.isLongClickable = button.itemData?.hasSubMenu() == true
                    if (button.getTag(R.id.floating_menu_hooked) == true) continue
                    button.setTag(R.id.floating_menu_hooked, true)
                    button.setOnClickListener { view ->
                        val itemView = view as ActionMenuItemView
                        val item = itemView.itemData
                        val subMenu = item?.subMenu
                        if (item != null && item.hasSubMenu() && subMenu != null && item.isEnabled) {
                            Appearance.haptic(view)
                            item.invoke() // the listeners see the + item as before
                            MenuPopups.show(this, subMenu, Gravity.END, popupContext(), R.style.Widget_SagerNet_PopupMenu_TopBar)
                        } else {
                            itemView.onClick(itemView) // ActionMenuItemView's own click: runs the item
                        }
                    }
                } else if ((button.layoutParams as? ActionMenuView.LayoutParams)?.isOverflowButton == true) {
                    // round 39: the ⋮ in the middle of its circle: the overflow button's style pads
                    // one side (and pushes the icon off its center); the circle is drawn on the
                    // button's center, so the icon is centered with no padding
                    if (button.paddingLeft != 0 || button.paddingRight != 0 || button.paddingTop != 0 || button.paddingBottom != 0) {
                        button.setPadding(0, 0, 0, 0)
                    }
                    (button as? android.widget.ImageView)?.let {
                        if (it.scaleType != android.widget.ImageView.ScaleType.CENTER) it.scaleType = android.widget.ImageView.ScaleType.CENTER
                    }
                    if (button.getTag(R.id.floating_menu_hooked) == true) continue
                    button.setTag(R.id.floating_menu_hooked, true)
                    button.setOnTouchListener(null) // the drag-open of the old overflow popup
                    button.setOnClickListener { view ->
                        val root = menu as? MenuBuilder ?: return@setOnClickListener
                        Appearance.haptic(view)
                        MenuPopups.showItems(
                            this, root, root.nonActionItems.filter { it.isVisible },
                            Gravity.END, popupContext(), R.style.Widget_SagerNet_PopupMenu_TopBar
                        )
                    }
                }
            }
        }
    }

    private fun pill(canvas: Canvas, left: Float, right: Float) {
        val h = height.toFloat()
        if (right - left < 1f || h <= 0f) return
        rect.set(left, 0f, right, h)
        val r = h / 2f
        canvas.drawRoundRect(rect, r, r, fill)
        val half = outline.strokeWidth / 2f
        edge.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
        canvas.drawRoundRect(edge, r - half, r - half, outline)
    }

    /** round 37b: the one radius every circle of the bar gets this frame */
    private var barRadius = 0f
    private val minGap = 12 * density // round 47: 12dp between the circles (was 8dp)

    /** round 35: one 44dp glass circle centered on [child] (an icon button) */
    private fun circle(canvas: Canvas, child: View, offsetX: Float = 0f) {
        val cx = offsetX + (child.left + child.right) / 2f
        val cy = height / 2f
        val r = barRadius
        canvas.drawCircle(cx, cy, r, fill)
        canvas.drawCircle(cx, cy, r - outline.strokeWidth / 2f, outline)
    }

    /**
     * Round 35 (界面重构): every function is its own button. The navigation button and each action
     * icon get their own 44dp glass circle, 10dp apart; the title stands on the page with no capsule
     * behind it; an expanded action view (the search box) keeps its pill between them.
     */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fill.color = Glass.chrome(context, baseFill) // round 40: never see-through
        // round 37b: one size for every button, small enough that neighbours keep 12dp between their
        // circles. The action buttons sat 44dp apart (their margins are not kept by ActionMenuView),
        // so the circles touched, and capping each by its own width made the narrower ⋮ smaller.
        val centers = ArrayList<Float>()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE || child.width == 0) continue
            if (child is ActionMenuView) {
                for (j in 0 until child.childCount) {
                    val button = child.getChildAt(j)
                    if (button.visibility == View.VISIBLE && button.width > 0) centers.add(child.left + (button.left + button.right) / 2f)
                }
            }
        }
        centers.sort()
        var spacing = Float.MAX_VALUE
        for (k in 1 until centers.size) spacing = minOf(spacing, centers[k] - centers[k - 1])
        barRadius = minOf(circleRadius, height / 2f, (spacing - minGap) / 2f).coerceAtLeast(16 * density)
        val w = width.toFloat()
        var leadEnd = -1f
        var menuStart = -1f
        var customContent = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE || child.width == 0) continue
            when {
                child is ActionMenuView -> {
                    for (j in 0 until child.childCount) {
                        val button = child.getChildAt(j)
                        if (button.visibility != View.VISIBLE || button.width == 0) continue
                        circle(canvas, button, child.left.toFloat())
                    }
                    if (child.childCount > 0) menuStart = child.left.toFloat()
                }
                child is ImageButton -> {
                    circle(canvas, child)
                    if (child.left < w / 2) leadEnd = maxOf(leadEnd, child.right.toFloat())
                }
                child is TextView -> Unit // title / subtitle: on the page itself
                else -> customContent = true // expanded action view (search) or custom view
            }
        }
        if (customContent) {
            val start = if (leadEnd >= 0f) leadEnd + gap else 0f
            val end = if (menuStart >= 0f) menuStart - gap else w
            if (end - start >= height) pill(canvas, start, end)
        }
    }
}
