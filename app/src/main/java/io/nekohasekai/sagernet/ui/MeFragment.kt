/******************************************************************************
 *                                                                            *
 * Copyright (C) 2021 by nekohasekai <contact-sagernet@sekai.icu>             *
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

package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass

/**
 * Round 35 (界面重构): 我的, the fourth tab. Everything the drawer held besides the three other tabs:
 * 设置, 日志, 流量, 工具, 关于, as rows of grouped glass cards (icon in a round container, title,
 * subtitle, chevron). Each row opens its page with a back arrow to here.
 */
class MeFragment : ToolbarFragment(R.layout.layout_me) {

    private class Row(@IdRes val page: Int, @DrawableRes val icon: Int, @StringRes val title: Int, val subtitle: CharSequence?)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar.setTitle(R.string.nav_me)
        val scroll = view.findViewById<View>(R.id.me_scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom + bottomReserve())
            insets
        }
        val content = view.findViewById<LinearLayout>(R.id.me_content)
        build(content)
    }

    /** the rows, grouped; [build] may be overridden by later rounds' sections */
    private fun sections(): List<Pair<Int, List<Row>>> = listOf(
        R.string.me_section_app to listOf(
            Row(R.id.nav_settings, R.drawable.ic_action_settings, R.string.settings, null),
        ),
        R.string.me_section_tools to listOf(
            Row(R.id.nav_logcat, R.drawable.ic_baseline_bug_report_24, R.string.menu_log, null),
            Row(R.id.nav_traffic, R.drawable.ic_baseline_transform_24, R.string.menu_traffic, null),
            Row(R.id.nav_tools, R.drawable.baseline_construction_24, R.string.menu_tools, null),
            Row(R.id.nav_about, R.drawable.ic_baseline_info_24, R.string.menu_about, null),
        ),
    )

    private fun build(content: LinearLayout) {
        val context = content.context
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val onSurface = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val surface = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)
        val hairline = context.getColorAttr(com.google.android.material.R.attr.colorOutlineVariant)
        for ((header, rows) in sections()) {
            content.addView(TextView(context).apply {
                setText(header)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(primary)
                setPadding(dp(4), dp(16), dp(4), dp(8))
            })
            val card = MaterialCardView(context).apply {
                radius = Glass.RADIUS_CARD * density
                cardElevation = 0f
                setCardBackgroundColor(Glass.fill(context, surface))
                strokeColor = Glass.highlight(context)
                strokeWidth = dp(1)
            }
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            rows.forEachIndexed { index, row ->
                if (index > 0) list.addView(View(context).apply { setBackgroundColor(hairline) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(72) })
                list.addView(rowView(row, onSurface, onSurfaceVariant, primary, ::dp))
            }
            card.addView(list)
            content.addView(card)
        }
    }

    private fun rowView(row: Row, onSurface: Int, onSurfaceVariant: Int, primary: Int, dp: (Int) -> Int): View {
        val context = requireContext()
        val outValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(10), dp(12), dp(10))
            setBackgroundResource(outValue.resourceId)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                Appearance.haptic(it)
                (activity as? MainActivity)?.displayFragmentWithId(row.page)
            }
            addView(ImageView(context).apply {
                setImageResource(row.icon)
                imageTintList = android.content.res.ColorStateList.valueOf(primary)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Glass.tint(primary, 12))
                }
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, dp(8), 0)
                addView(TextView(context).apply {
                    setText(row.title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(onSurface)
                })
                row.subtitle?.let { text ->
                    addView(TextView(context).apply {
                        this.text = text
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(onSurfaceVariant)
                    })
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_round_chevron_right)
                imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
    }
}
