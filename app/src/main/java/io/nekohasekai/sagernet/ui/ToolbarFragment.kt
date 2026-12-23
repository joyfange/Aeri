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
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import io.nekohasekai.sagernet.R

open class ToolbarFragment : Fragment {

    constructor() : super()
    constructor(contentLayoutId: Int) : super(contentLayoutId)

    lateinit var toolbar: Toolbar

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar = view.findViewById(R.id.toolbar)
        setupNavigationButton()
        // round 16: the animated background shows through the top bar area (the pills stay opaque)
        (activity as? ThemedActivity)?.clearBarBackground(view.findViewById(R.id.appbar))
        // round 18: this page's own bar pads for the status bar (see ThemedActivity.applyTopBarInsets)
        view.findViewById<View>(R.id.appbar)?.let { ThemedActivity.applyTopBarInsets(it) }
    }

    /**
     * Round 35: no drawer. A tab page (节点 / 分组 / 路由 / 我的) has no navigation button; a page
     * opened from 我的 has a back arrow to 我的.
     */
    fun setupNavigationButton() {
        val main = activity as? MainActivity
        if (main != null && main.isSubPage(this)) {
            toolbar.setNavigationIcon(R.drawable.ic_round_arrow_back)
            toolbar.setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
            toolbar.setNavigationOnClickListener { main.displayFragmentWithId(R.id.nav_me) }
        } else {
            toolbar.navigationIcon = null
            toolbar.setNavigationOnClickListener(null)
        }
    }

    open fun onKeyDown(ketCode: Int, event: KeyEvent) = false
}

/**
 * Round 35: the room a page leaves under its content on the main screen: the bottom navigation
 * (64dp) and some air, plus the connect area on 节点 (its group pages); elsewhere the 108dp the
 * floating dock used to need.
 */
fun Fragment.bottomReserve(): Int {
    val density = resources.displayMetrics.density
    val nodePage = parentFragment is ConfigurationFragment || this is ConfigurationFragment
    return ((when {
        activity !is MainActivity -> 108
        nodePage -> 64 + 8 + 72 + 12 // 完整方案: the 72dp connect bar 8dp above the navigation, 12dp air
        else -> 64 + 16
    }) * density).toInt()
}
