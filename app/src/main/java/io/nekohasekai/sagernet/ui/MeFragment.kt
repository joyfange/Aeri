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
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass

/**
 * Round 35 (界面重构): 我的, the fourth tab. Everything the drawer held besides the three other tabs:
 * 设置, 日志, 流量, 工具, 关于, as rows of grouped glass cards (icon in a round container, title,
 * subtitle, chevron) under a brand card. Each row opens its page with a back arrow to here.
 */
class MeFragment : ToolbarFragment(R.layout.layout_me) {

    private class Row(@DrawableRes val icon: Int, @StringRes val title: Int, val subtitle: CharSequence?, val open: (MainActivity) -> Unit)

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

    /**
     * Round 35: the rows, grouped: 外观 (皮肤 with the current skin's name, 外观自定义), 连接 (设置),
     * 工具 (日志, 流量, 工具 with 备份 / 网络), 关于
     */
    private fun sections(): List<Pair<Int, List<Row>>> {
        val context = requireContext()
        return listOf(
            // round 44: 外观 has every look page (opened straight, back returns here); 常规 the settings;
            // 工具 the pages of the app's data
            R.string.me_section_look to listOf(
                Row(R.drawable.ic_round_image, R.string.wallpaper_title, WallpaperFragment.summary(context)) {
                    it.openSettingsPage(Key.UI_PAGE_BACKGROUND)
                },
                Row(R.drawable.ic_round_palette, R.string.ui_customization, getString(R.string.me_look_summary)) {
                    it.openSettingsPage(Key.UI_PAGE_CUSTOMIZATION)
                },
                Row(R.drawable.ic_round_zoom_in, R.string.ui_scale_group, scaleSummary()) {
                    it.openSettingsPage(Key.UI_PAGE_SCALE)
                },
            ),
            R.string.me_section_general to listOf(
                Row(R.drawable.ic_action_settings, R.string.settings, getString(R.string.me_settings_summary)) {
                    it.displayFragmentWithId(R.id.nav_settings)
                },
            ),
            R.string.me_section_tools to listOf(
                Row(R.drawable.ic_baseline_bug_report_24, R.string.menu_log, getString(R.string.me_log_summary)) {
                    it.displayFragmentWithId(R.id.nav_logcat)
                },
                Row(R.drawable.ic_baseline_transform_24, R.string.menu_traffic, getString(R.string.me_traffic_summary)) {
                    it.displayFragmentWithId(R.id.nav_traffic)
                },
                Row(R.drawable.baseline_construction_24, R.string.menu_tools, getString(R.string.me_tools_summary)) {
                    it.displayFragmentWithId(R.id.nav_tools)
                },
                Row(R.drawable.ic_round_restore, R.string.backup, getString(R.string.me_backup_summary)) {
                    it.displayFragment(ToolsFragment.backup())
                },
            ),
            R.string.me_section_about to listOf(
                Row(R.drawable.ic_baseline_info_24, R.string.menu_about, BuildConfig.VERSION_NAME) {
                    it.displayFragmentWithId(R.id.nav_about)
                },
            ),
        )
    }

    private fun scaleSummary(): String = if (io.nekohasekai.sagernet.database.DataStore.uiAutoScale) {
        getString(R.string.ui_auto_scale)
    } else {
        getString(
            R.string.ui_scale_entry_desc,
            io.nekohasekai.sagernet.ui.appearance.Appearance.displayScalePercent,
            io.nekohasekai.sagernet.ui.appearance.Appearance.fontScalePercent,
        )
    }

    /** the brand card: the app icon, Exclave and the version */
    private fun brandCard(content: LinearLayout, dp: (Int) -> Int) {
        val context = content.context
        val density = resources.displayMetrics.density
        val card = MaterialCardView(context).apply {
            radius = Glass.RADIUS_LARGE * density
        }
        Glass.styleCard(card, Glass.RADIUS_LARGE)
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            addView(ImageView(context).apply {
                setImageResource(R.mipmap.ic_launcher_round)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, 0, 0)
                addView(TextView(context).apply {
                    setText(R.string.app_name)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
                })
                addView(TextView(context).apply {
                    text = BuildConfig.VERSION_NAME
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                })
            })
        })
        content.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
    }

    private fun build(content: LinearLayout) {
        val context = content.context
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val onSurface = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val hairline = Glass.tint(context.getColorAttr(com.google.android.material.R.attr.colorOutlineVariant), 60)
        brandCard(content, ::dp)
        for ((header, rows) in sections()) {
            // round 36: the section title on a line of its own (36dp, text at its bottom), the
            // cards 12dp apart, so a title never sits on a card
            content.addView(TextView(context).apply {
                setText(header)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(primary)
                gravity = Gravity.BOTTOM
                minHeight = dp(36)
                setPadding(dp(4), 0, dp(4), dp(8))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val card = MaterialCardView(context)
            Glass.styleCard(card, Glass.RADIUS_CARD)
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            rows.forEachIndexed { index, row ->
                if (index > 0) list.addView(View(context).apply { setBackgroundColor(hairline) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(72) })
                list.addView(rowView(row, onSurface, onSurfaceVariant, primary, ::dp),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            card.addView(list, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
            content.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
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
                (activity as? MainActivity)?.let(row.open)
            }
            addView(ImageView(context).apply {
                setImageResource(row.icon)
                imageTintList = android.content.res.ColorStateList.valueOf(primary)
                // 完整方案: a 36dp rounded square, primary 12 %, the icon in primary
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10 * resources.displayMetrics.density
                    setColor(Glass.tint(primary, 12))
                }
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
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
