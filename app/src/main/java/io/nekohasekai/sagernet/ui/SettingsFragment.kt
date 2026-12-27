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
import android.view.View
import androidx.activity.OnBackPressedCallback
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R

class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings) {

    /**
     * Round 17: back from an appearance sub page (外观自定义 / 动态背景 / 界面缩放) returns to the
     * settings; added after MainActivity's callback, so it is asked first.
     */
    private val pageBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closePage()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, pageBackCallback)

        // round 53: 搜索设置
        toolbar.inflateMenu(R.menu.settings_menu)
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.action_search_settings) {
                openSearch()
                true
            } else false
        }

        // an appearance change recreates the activity: a sub page that was open is restored with it
        val restoredPage = if (savedInstanceState != null) {
            when (val page = childFragmentManager.findFragmentById(R.id.settings)) {
                is AppearanceSettingsFragment -> page.page
                is WallpaperFragment -> Key.UI_PAGE_BACKGROUND // round 42
                else -> null
            }
        } else null
        if (restoredPage != null) {
            showChrome(restoredPage)
        } else {
            // round 35: opened from a row of 我的 straight on its sub page (皮肤, 外观自定义).
            // Round 55: the page's rows are in this page's own fragment manager (they were in the
            // activity's, added after the page had been drawn: the page showed its top bar over an
            // empty screen for a frame), added only once (not the settings first, then the sub page)
            val startPage = arguments?.getString(ARG_OPEN_PAGE)
            arguments?.remove(ARG_OPEN_PAGE)
            if (startPage != null) {
                openPage(startPage)
            } else {
                showChrome(null)
                childFragmentManager.beginTransaction()
                    .replace(R.id.settings, SettingsPreferenceFragment())
                    .commitAllowingStateLoss()
            }
        }

        (requireActivity() as? MainActivity)?.onBackPressedCallback?.isEnabled = true
    }

    /** round 17: shows the sub page of an entry row of the settings */
    fun openPage(page: String) {
        if (!isAdded || view == null) return
        childFragmentManager.beginTransaction()
            .replace(
                R.id.settings,
                // round 42: 个性背景 has its own page (round 51: the old 皮肤 page key is gone)
                if (page == Key.UI_PAGE_BACKGROUND) WallpaperFragment()
                else AppearanceSettingsFragment.newInstance(page),
            )
            .commitAllowingStateLoss()
        showChrome(page)
    }

    /** round 53: 搜索设置 over the rows of the settings and its appearance pages */
    private fun openSearch() {
        val current = childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment ?: return
        val screen = current.preferenceScreen ?: return
        SettingsSearch.show(requireContext(), SettingsSearch.collect(requireContext(), screen)) {
            openSearchResult(it)
        }
    }

    /** round 53: shows the page of a search result and scrolls to its row */
    private fun openSearchResult(entry: SettingsSearch.Entry) {
        if (!isAdded || view == null) return
        val page = entry.page
        if (page == null) {
            val current = childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment ?: return
            val preference = entry.preference
            if (preference != null) current.scrollToPreference(preference)
            else entry.key?.let { current.scrollToPreference(it) }
            return
        }
        val fragment = AppearanceSettingsFragment.newInstance(page)
        childFragmentManager.beginTransaction()
            .replace(R.id.settings, fragment)
            .commitNowAllowingStateLoss()
        showChrome(page)
        // before the list exists the scroll waits for it (PreferenceFragmentCompat)
        entry.key?.let { fragment.scrollToPreference(it) }
    }

    /** round 44: a page opened from 我的 goes back to 我的, not to the settings */
    private val direct get() = arguments?.getBoolean(ARG_DIRECT) == true

    private fun closePage() {
        if (!isAdded || view == null) return
        if (direct) {
            (activity as? MainActivity)?.displayFragmentWithId(R.id.nav_me)
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.settings, SettingsPreferenceFragment())
            .commitAllowingStateLoss()
        showChrome(null)
    }

    /** title and navigation button of the settings ([page] null) or of a sub page (back arrow) */
    private fun showChrome(page: String?) {
        pageBackCallback.isEnabled = page != null
        // round 53: the search covers the settings page, shown there only
        toolbar.menu.findItem(R.id.action_search_settings)?.isVisible = page == null
        if (page == null) {
            toolbar.setTitle(R.string.settings)
            setupNavigationButton() // round 35: back to 我的
        } else {
            toolbar.setTitle(AppearanceSettingsFragment.titleRes(page))
            toolbar.setNavigationIcon(R.drawable.ic_round_arrow_back)
            toolbar.setNavigationOnClickListener { closePage() }
        }
    }


    companion object {
        private const val ARG_OPEN_PAGE = "openPage"
        private const val ARG_DIRECT = "direct"

        /** round 35: the settings opened on [page] (Key.UI_PAGE_*) */
        fun newInstance(page: String) = SettingsFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_OPEN_PAGE, page)
                putBoolean(ARG_DIRECT, true)
            }
        }
    }
}
