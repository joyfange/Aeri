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

import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.widget.showWithIcons
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import android.content.res.ColorStateList
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.widget.Segmented
import io.nekohasekai.sagernet.widget.applyFloatingSearchStyle
import io.nekohasekai.sagernet.widget.followPager
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import io.nekohasekai.sagernet.widget.HapticItemTouchCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.aidl.TrafficStats
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.test.V2RayTestInstance
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.databinding.LayoutProfileBinding
import io.nekohasekai.sagernet.databinding.LayoutProfileListBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressListBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.exportBackup
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.wireguard.toConf
import io.nekohasekai.sagernet.group.FullConfigApplier
import io.nekohasekai.sagernet.group.FullConfigImporter
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.Protocols
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.ui.profile.*
import io.nekohasekai.sagernet.widget.DangerConfirm
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipInputStream
import kotlin.concurrent.timerTask
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.BalancerBean
import io.nekohasekai.sagernet.fmt.internal.BalancerMembers
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.utils.FormatFileSizeCompat

@android.annotation.SuppressLint("ClickableViewAccessibility")
fun View.suppressDragWhilePressed(setPressed: (Boolean) -> Unit) {
    setOnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> setPressed(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setPressed(false)
        }
        false
    }
}

class ConfigurationFragment @JvmOverloads constructor(
    val select: Boolean = false, val selectedItem: ProxyEntity? = null, val titleRes: Int = 0
) : ToolbarFragment(R.layout.layout_group_list),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener {

    companion object {
        const val ARG_DISPLAY_SETTINGS = "displaySettings"

        /**
         * Round 55: the groups and each group's nodes as the node page last showed them (while the
         * process lives). A page built again (the screen recreated after a while in the background,
         * a system setting or a 配色 change) starts with them on its first frame instead of showing
         * the group tabs first and the node cards only once read from the database; the database
         * is still read right after and only what changed is rebound.
         */
        private val shownGroups = java.util.concurrent.atomic.AtomicReference<List<ProxyGroup>?>(null)
        private val shownProfiles = java.util.concurrent.ConcurrentHashMap<Long, List<ProxyEntity>>()
        private val shownMembers = java.util.concurrent.ConcurrentHashMap<Long, Map<Long, List<ProxyEntity>?>>()
    }

    val onBackPressedCallback = object : OnBackPressedCallback(enabled = false) {
        override fun handleOnBackPressed() {
            collapseSearch()
        }
    }

    /** Close the search box (round 15: the search item is expanded by the toolbar). */
    fun collapseSearch() {
        val item = searchItem
        if (item != null && item.isActionViewExpanded) {
            item.collapseActionView()
        } else {
            searchView?.clearFocus()
        }
        onBackPressedCallback.isEnabled = false
    }

    interface SelectCallback {
        fun returnProfile(profileId: Long)
    }

    lateinit var adapter: GroupPagerAdapter
    lateinit var tabLayout: TabLayout
    lateinit var groupPager: ViewPager2
    var searchView: SearchView? = null
    var searchItem: MenuItem? = null
    val selectedGroup get() = if (tabLayout.isGone && adapter.groupList.size > 0) adapter.groupList[0] else (if (adapter.groupList.size > 0 && tabLayout.selectedTabPosition > -1) adapter.groupList[tabLayout.selectedTabPosition] else ProxyGroup())
    val alwaysShowAddress by lazy { DataStore.alwaysShowAddress }

    /** round 17: the node card settings this page was built with (MainActivity keeps the page) */
    val displaySettings: String? get() = arguments?.getString(ARG_DISPLAY_SETTINGS)

    /**
     * Round 17: MainActivity hides this page instead of destroying it while another page is shown;
     * coming back shows the same page, which catches up with the selection and back handling.
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            collapseSearch()
        } else {
            (activity as? MainActivity)?.onBackPressedCallback?.isEnabled = false
            refreshAllSelections()
        }
    }

    fun refreshAllSelections() {
        if (!::adapter.isInitialized) return
        adapter.groupFragments.values.forEach {
            it.refreshSelection()
        }
    }

    val updateSelectedCallback = object : ViewPager2.OnPageChangeCallback() {
        // was onPageScrolled: that wrote the setting to the database on the main thread for every
        // frame of a swipe, which made switching groups stutter
        override fun onPageSelected(position: Int) {
            if (adapter.groupList.size > position) {
                val id = adapter.groupList[position].id
                if (DataStore.selectedGroup != id) DataStore.selectedGroup = id
                showSubtitle(id)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            parentFragmentManager.beginTransaction()
                .setReorderingAllowed(false)
                .detach(this)
                .attach(this)
                .commit()
        }
    }

    /** round 35: shows [groupId]'s page (a tap on its card on 分组) */
    fun selectGroup(groupId: Long) {
        if (!::adapter.isInitialized || view == null) {
            DataStore.selectedGroup = groupId
            return
        }
        val index = adapter.groupList.indexOfFirst { it.id == groupId }
        if (index >= 0) {
            if (::tabLayout.isInitialized) tabLayout.getTabAt(index)?.select()
            if (::groupPager.isInitialized) groupPager.setCurrentItem(index, false)
        } else {
            DataStore.selectedGroup = groupId
            adapter.reload()
        }
    }

    // round 35: "49 个节点 · 默认分组" under the title, for the group on screen
    private val nodeCounts = HashMap<Long, Int>().apply {
        // round 55: the counts of the tabs known from the last page (no "· 12" popping in)
        if (!select) shownProfiles.forEach { (id, profiles) -> put(id, profiles.size) }
    }

    /**
     * Round 36: a group tab's text: its name, or 分组 N when the name is empty or only emoji (a tab
     * showing just ☁️ said nothing), with its node count once known (香港 · 12)
     */
    /** round 38: group names by id, for the load balancers that balance a whole group */
    val groupNames: Map<Long, String>
        get() = if (::adapter.isInitialized) adapter.groupList.associate { it.id to it.displayName() } else emptyMap()

    fun groupTitle(group: ProxyGroup, position: Int): String {
        val name = group.displayName().trim()
        // round 43: a name of emoji only (☁️) is shown as it is, without 分组 N after it
        return name.ifEmpty { getString(R.string.group_fallback_name, position + 1) }
    }

    fun tabTitle(group: ProxyGroup, position: Int): String {
        val title = groupTitle(group, position)
        val count = nodeCounts[group.id] ?: return title
        return "$title · $count"
    }

    fun updateNodeCount(groupId: Long, count: Int) {
        val changed = nodeCounts[groupId] != count
        nodeCounts[groupId] = count
        if (changed && ::adapter.isInitialized && ::tabLayout.isInitialized) {
            val index = adapter.groupList.indexOfFirst { it.id == groupId }
            if (index >= 0) tabLayout.getTabAt(index)?.text = tabTitle(adapter.groupList[index], index)
        }
        if (::adapter.isInitialized && ::groupPager.isInitialized) {
            val position = groupPager.currentItem
            val shown = adapter.groupList.getOrNull(position)?.id ?: DataStore.selectedGroup
            if (shown == groupId) showSubtitle(groupId)
        }
    }

    private fun showSubtitle(groupId: Long) {
        if (select || view == null) return
        val count = nodeCounts[groupId] ?: return
        // round 40: the same name as the tab (an emoji-only name reads "☁️ 分组 3", not a lone ☁️)
        val name = if (::adapter.isInitialized) {
            val index = adapter.groupList.indexOfFirst { it.id == groupId }
            if (index >= 0) groupTitle(adapter.groupList[index], index) else null
        } else null
        // round 55: on its own line under the bar, so the title sits where the other tabs' titles do
        val line = view?.findViewById<TextView>(R.id.node_subtitle) ?: return
        line.text = if (name.isNullOrBlank()) getString(R.string.nodes_count, count)
        else getString(R.string.nodes_subtitle, count, name)
        line.isVisible = true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!select) {
            // round 35: the large page title 节点, the group's node count under it
            toolbar.setTitle(R.string.nav_nodes)
            toolbar.inflateMenu(R.menu.add_profile_menu)
            toolbar.setOnMenuItemClickListener(this)
        } else {
            view.findViewById<View>(R.id.node_subtitle)?.isGone = true // picking a node: no count line
            toolbar.setTitle(titleRes)
            toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
            toolbar.setNavigationOnClickListener {
                requireActivity().finish()
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(view.findViewById(R.id.group_tab)) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(
                left = bars.left,
                right = bars.right,
            )
            insets
        }

        // round 15: the search item is "always|collapseActionView": the toolbar swaps the title for a
        // Re-NekoBox search pill (arrow button to close it), see applyFloatingSearchStyle
        searchItem = toolbar.menu.findItem(R.id.action_search)
        searchView = searchItem?.actionView as? SearchView
        searchView?.applyFloatingSearchStyle()
        searchView?.queryHint = getString(android.R.string.search_go)
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?) = false
            override fun onQueryTextChange(query: String?): Boolean {
                query?.let {
                    try {
                        val fragment = (childFragmentManager.findFragmentByTag("f" + selectedGroup.id) as? GroupFragment)
                        fragment?.adapter?.filter(query)
                    } catch (e: Exception) {
                        Logs.w(e)
                    }
                }
                return false
            }
        })
        // back closes the search box while it is open
        searchItem?.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                onBackPressedCallback.isEnabled = true
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                onBackPressedCallback.isEnabled = false
                return true
            }
        })
        searchView?.let {
            // override onBackPressedCallback of MainActivity
            (requireActivity() as? MainActivity)?.onBackPressedDispatcher?.addCallback(this, onBackPressedCallback)
        }

        groupPager = view.findViewById(R.id.group_pager)
        tabLayout = view.findViewById(R.id.group_tab)
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)

        groupPager.adapter = adapter
        groupPager.offscreenPageLimit = 2

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                collapseSearch()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {
                try {
                    // the group being left (selectedGroup is already the new one here)
                    val group = adapter.groupList.getOrNull(tab.position) ?: return
                    val fragment = (childFragmentManager.findFragmentByTag("f" + group.id) as? GroupFragment)
                    fragment?.adapter?.filter("")
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }

            override fun onTabReselected(tab: TabLayout.Tab) {}

        })

        // tapping a group name jumps straight to it: a smooth scroll across several groups builds
        // and lays out every page in between
        TabLayoutMediator(tabLayout, groupPager, true, false) { tab, position ->
            if (adapter.groupList.size > position) {
                tab.text = tabTitle(adapter.groupList[position], position)
            }
            tab.view.setOnLongClickListener { // clear toast
                true
            }
        }.attach()
        // round 15: the selected group tab follows the page after every swipe, also one the system
        // back gesture cut short at the screen edge (tapping a tab still switches the page)
        tabLayout.followPager(groupPager)
        // round 55: the groups known at once: the selected group's page and the tabs on the first
        // frame (the page change callback is registered by the reload, as before)
        if (adapter.groupList.isNotEmpty()) {
            val hideTab = adapter.groupList.size < 2
            tabLayout.isGone = hideTab
            toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()
            groupPager.setCurrentItem(adapter.selectedGroupIndex, false)
        }

        toolbar.setOnClickListener {

            val fragment = (childFragmentManager.findFragmentByTag("f" + selectedGroup.id) as? GroupFragment)

            if (fragment != null) {
                val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
                val selectedProfileIndex = fragment.adapter.configurationIdList.indexOf(
                    selectedProxy
                )
                if (selectedProfileIndex != -1) {
                    val layoutManager = fragment.layoutManager
                    val first = layoutManager.findFirstVisibleItemPosition()
                    val last = layoutManager.findLastVisibleItemPosition()

                    if (selectedProfileIndex !in first..last) {
                        fragment.configurationListView.scrollTo(selectedProfileIndex, true)
                        return@setOnClickListener
                    }

                }

                fragment.configurationListView.scrollTo(0)
            }

        }

        toolbar.setOnLongClickListener {
            val selectedProxy = selectedItem
                ?: SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                ?: return@setOnLongClickListener true
            val groupIndex = adapter.groupList.indexOfFirst {
                it.id == selectedProxy.groupId
            }
            if (groupIndex < 0) return@setOnLongClickListener true
            DataStore.selectedGroup = selectedProxy.groupId
            groupPager.currentItem = groupIndex

            val fragment = (childFragmentManager.findFragmentByTag("f" + selectedGroup.id) as? GroupFragment)
            if (fragment != null) {
                val selectedProfileIndex = fragment.adapter.configurationIdList.indexOfFirst {
                    it == selectedProxy.id
                }
                if (selectedProfileIndex > 0) {
                    fragment.configurationListView.scrollTo(selectedProfileIndex, true)
                }
            }

            true
        }

        // round 22: only while this page is shown: restored hidden behind another page (the screen
        // was recreated on 设置), it switched back off there and back closed the app
        (requireActivity() as? MainActivity)?.updatePageBack()
        // round 55: the count line of a rebuilt page at once when the count is known already
        showSubtitle(DataStore.selectedGroup)
    }

    override fun onDestroy() {
        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }

        super.onDestroy()
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val fragment = (childFragmentManager.findFragmentByTag("f" + selectedGroup.id) as? GroupFragment)
        fragment?.configurationListView?.apply {
            if (!hasFocus()) requestFocus()
        }
        return super.onKeyDown(ketCode, event)
    }

    val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        var fileText = ""
        if (file != null) runOnDefaultDispatcher {
            try {
                val fileName = requireContext().contentResolver.query(file, null, null, null, null)
                    ?.use { cursor ->
                        cursor.moveToFirst()
                        cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                            .let(cursor::getString)
                    }

                val proxies = mutableListOf<AbstractBean>()
                // round 50: a single (non-zip) file may be a full Clash / sing-box config
                var fullConfigText: String? = null
                if (fileName != null && fileName.endsWith(".zip")) {
                    // try parse wireguard zip
                    ZipInputStream(requireContext().contentResolver.openInputStream(file)!!).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (entry.isDirectory) continue
                            fileText = zip.bufferedReader().readText()
                            RawUpdater.parseRaw(fileText)?.let { pl -> proxies.addAll(pl) }
                            zip.closeEntry()
                        }
                    }
                } else {
                    fileText = requireContext().contentResolver.openInputStream(file)!!.use {
                        it.bufferedReader().readText()
                    }
                    RawUpdater.parseRaw(fileText)?.let { pl -> proxies.addAll(pl) }
                    fullConfigText = fileText
                }

                if (proxies.isEmpty()) {
                    if (!fileText.contains("\n") && !fileText.contains("\r") && isHTTPorHTTPSURL(fileText)) {
                        (requireActivity() as? MainActivity)?.importSubscription(fileText)
                    } else {
                        onMainDispatcher {
                            snackbar(getString(R.string.no_proxies_found_in_file)).show()
                        }
                    }
                } else importWithFullConfig(fullConfigText, proxies)
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    snackbar(e.readableMessage).show()
                }
            }
        }
    }

    val importBackupFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        if (file != null) runOnDefaultDispatcher {
            try {
                val text = requireContext().contentResolver.openInputStream(file)!!.use {
                    it.bufferedReader().readText()
                }
                val proxies = parseBackupLines(text)
                if (proxies.isNotEmpty()) {
                    import(proxies)
                } else onMainDispatcher {
                    snackbar(getString(R.string.no_proxies_found_in_file)).show()
                }
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    snackbar(e.readableMessage).show()
                }
            }
        }
    }

    suspend fun import(proxies: List<AbstractBean>) {
        if (proxies.size <= 32) {
            finishImport(proxies)
        } else {
            val name = SagerDatabase.groupDao.getById(DataStore.selectedGroupForImport())!!.displayName()
            onMainDispatcher {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.profile_import)
                    .setMessage(resources.getQuantityString(R.plurals.profile_multi_import_message, proxies.size, proxies.size, name))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        runOnDefaultDispatcher {
                            finishImport(proxies)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    /**
     * round 50: when [text] is a full Clash / sing-box config with groups, rules or DNS, asks which of
     * them to import with the nodes ("检测到完整配置"); otherwise the plain [import].
     */
    private suspend fun importWithFullConfig(text: String?, proxies: List<AbstractBean>) {
        val config = text?.let { FullConfigImporter.parse(it) }
        if (config == null) {
            import(proxies)
            return
        }
        val targetGroup = SagerDatabase.groupDao.getById(DataStore.selectedGroupForImport())!!
        val options = FullConfigDialog.ask(requireContext(), config, targetGroup) ?: return
        if (FullConfigDialog.isNodesOnly(options)) {
            import(proxies)
        } else {
            // the dialog already confirmed the import, so no second "import N profiles?" here
            finishImport(proxies, config, options)
        }
    }

    private suspend fun finishImport(
        proxies: List<AbstractBean>,
        fullConfig: FullConfigImporter.Config? = null,
        fullConfigOptions: FullConfigApplier.Options? = null,
    ) {
        val targetId = DataStore.selectedGroupForImport()
        val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }

        val created = proxies.map { proxy ->
            ProfileManager.createProfile(targetId, proxy)
        }
        // round 50: groups → balancers (by profile id), rules, DNS of a full config
        val fullConfigResult = if (fullConfig != null && fullConfigOptions != null) {
            try {
                FullConfigApplier.apply(
                    fullConfig, fullConfigOptions, SagerDatabase.groupDao.getById(targetId)!!, created,
                    balancerGroupId = targetId, byGroupFilter = false,
                )
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher { snackbar(e.readableMessage).show() }
                null
            }
        } else null
        onMainDispatcher {
            if (adapter.groupList.isEmpty() || selectedGroup.id != targetId) {
                if (targetIndex != -1) {
                    tabLayout.getTabAt(targetIndex)?.select()
                } else {
                    DataStore.selectedGroup = targetId
                    adapter.reload()
                }
            }

            if (fullConfigResult != null) {
                snackbar(FullConfigDialog.summary(requireContext(), proxies.size, fullConfigResult)).apply {
                    // rules and DNS take effect on the next start
                    if (SagerNet.started && (fullConfigResult.rules > 0 || fullConfigResult.dns != null)) {
                        setAction(R.string.apply) { SagerNet.reloadService() }
                    }
                }.show()
            } else {
                snackbar(
                    requireContext().resources.getQuantityString(
                        R.plurals.added, proxies.size, proxies.size
                    )
                ).show()
            }

            val group = SagerDatabase.groupDao.getById(targetId)!!
            GroupManager.updateGroup(group, reconfigureUpdater = false)
        }

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }
            R.id.action_import_clipboard -> {
                val text = SagerNet.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else {
                    runOnDefaultDispatcher {
                        try {
                            val proxies = RawUpdater.parseRaw(text)
                            if (proxies.isNullOrEmpty()) {
                                if (!text.contains("\n") && !text.contains("\r") && isHTTPorHTTPSURL(text)) {
                                    (requireActivity() as? MainActivity)?.importSubscription(text)
                                } else onMainDispatcher {
                                    snackbar(getString(R.string.no_proxies_found_in_clipboard)).show()
                                }
                            } else {
                                // round 50: the clipboard may hold a full Clash / sing-box config
                                importWithFullConfig(text, proxies)
                            }
                        } catch (e: Exception) {
                            Logs.w(e)
                            onMainDispatcher {
                                snackbar(e.readableMessage).show()
                            }
                        }
                    }
                }
            }
            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }
            R.id.action_import_backup_clipboard -> {
                val text = SagerNet.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else {
                    runOnDefaultDispatcher {
                        try {
                            val proxies = parseBackupLines(text)
                            if (proxies.isNotEmpty()) {
                                import(proxies)
                            } else onMainDispatcher {
                                snackbar(getString(R.string.no_proxies_found_in_file)).show()
                            }
                        } catch (e: Exception) {
                            Logs.w(e)
                            onMainDispatcher {
                                snackbar(e.readableMessage).show()
                            }
                        }
                    }
                }
            }
            R.id.action_import_backup_file -> {
                startFilesForResult(importBackupFile, "*/*")
            }
            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }
            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }
            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }
            R.id.action_new_ssr -> {
                startActivity(Intent(requireActivity(), ShadowsocksRSettingsActivity::class.java))
            }
            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }
            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VLESSSettingsActivity::class.java))
            }
            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }
            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }
            R.id.action_new_hysteria2 -> {
                startActivity(Intent(requireActivity(), Hysteria2SettingsActivity::class.java))
            }
            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }
            R.id.action_new_tuic5 -> {
                startActivity(Intent(requireActivity(), Tuic5SettingsActivity::class.java))
            }
            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }
            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }
            R.id.action_new_juicity -> {
                startActivity(Intent(requireActivity(), JuicitySettingsActivity::class.java))
            }
            R.id.action_new_http3 -> {
                startActivity(Intent(requireActivity(), Http3SettingsActivity::class.java))
            }
            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), AnyTLSSettingsActivity::class.java))
            }
            R.id.action_new_shadowquic -> {
                startActivity(Intent(requireActivity(), ShadowQUICSettingsActivity::class.java))
            }
            R.id.action_new_trusttunnel -> {
                startActivity(Intent(requireActivity(), TrustTunnelSettingsActivity::class.java))
            }
            R.id.action_new_snell -> {
                startActivity(Intent(requireActivity(), SnellSettingsActivity::class.java))
            }
            R.id.action_new_masque -> {
                startActivity(Intent(requireActivity(), MASQUESettingsActivity::class.java))
            }
            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingsActivity::class.java))
            }
            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }
            R.id.action_new_balancer -> {
                startActivity(Intent(requireActivity(), BalancerSettingsActivity::class.java))
            }
            R.id.action_clear_traffic_statistics -> {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.tx != 0L || profile.rx != 0L) {
                            profile.tx = 0
                            profile.rx = 0
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        ProfileManager.updateProfile(toClear)
                    }
                }
            }
            R.id.action_connection_test_clear_results -> {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.status != 0) {
                            profile.status = 0
                            profile.ping = 0
                            profile.error = null
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        ProfileManager.updateProfile(toClear)
                    }
                }
            }
            R.id.action_remove_duplicate -> {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
                    for (p in profiles) {
                        val proxy = Protocols.Deduplication(p.requireBean(), p.displayType())
                        if (!uniqueProxies.add(proxy)) {
                            toClear += p
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(
                                    getString(R.string.delete_multi_confirm_prompt) + "\n" +
                                            toClear.mapIndexedNotNull { index, proxyEntity ->
                                                if (index < 20) {
                                                    proxyEntity.displayName()
                                                } else if (index == 20) {
                                                    "......"
                                                } else {
                                                    null
                                                }
                                            }.joinToString("\n")
                                )
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    for (profile in toClear) {
                                        adapter.groupFragments[DataStore.selectedGroup]?.adapter?.apply {
                                            val index = configurationIdList.indexOf(profile.id)
                                            if (index >= 0) {
                                                configurationIdList.removeAt(index)
                                                configurationList.remove(profile.id)
                                                notifyItemRemoved(index)
                                            }
                                        }
                                    }
                                    runOnDefaultDispatcher {
                                        for (profile in toClear) {
                                            ProfileManager.deleteProfile2(
                                                profile.groupId, profile.id
                                            )
                                        }
                                    }
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                                .also { DangerConfirm.arm(it, DangerConfirm.Level.RED) } // round 53
                        }
                    }
                }
            }
            R.id.action_connection_test_delete_unavailable -> {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.status != -1 && profile.status != 0 && profile.status != 1) {
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(
                                    getString(R.string.delete_multi_confirm_prompt) + "\n" +
                                            toClear.mapIndexedNotNull { index, proxyEntity ->
                                                if (index < 20) {
                                                    proxyEntity.displayName()
                                                } else if (index == 20) {
                                                    "......"
                                                } else {
                                                    null
                                                }
                                            }.joinToString("\n")
                                )
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    for (profile in toClear) {
                                        adapter.groupFragments[DataStore.selectedGroup]?.adapter?.apply {
                                            val index = configurationIdList.indexOf(profile.id)
                                            if (index >= 0) {
                                                configurationIdList.removeAt(index)
                                                configurationList.remove(profile.id)
                                                notifyItemRemoved(index)
                                            }
                                        }
                                    }
                                    runOnDefaultDispatcher {
                                        for (profile in toClear) {
                                            ProfileManager.deleteProfile2(
                                                profile.groupId, profile.id
                                            )
                                        }
                                    }
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                                .also { DangerConfirm.arm(it, DangerConfirm.Level.RED) } // round 53
                        }
                    }
                }
            }
            R.id.action_connection_url_test -> {
                urlTest()
            }
            R.id.action_connection_url_test_unavailable -> {
                urlTest(onlyUnavailable = true)
            }
            R.id.action_update_subscription -> {
                runOnDefaultDispatcher {
                    val currentGroup = DataStore.currentGroup()
                    if (currentGroup.type == GroupType.SUBSCRIPTION) {
                        if (currentGroup.id !in GroupUpdater.updating) {
                            GroupUpdater.startUpdate(currentGroup, true)
                        }
                    } else {
                        snackbar(R.string.group_not_a_subscription).show()
                    }
                }
            }
        }
        return true
    }

    inner class TestDialog {
        val binding = LayoutProgressListBinding.inflate(layoutInflater)
        val builder = MaterialAlertDialogBuilder(requireContext()).setView(binding.root)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                close()
                cancel()
            }
            .setNeutralButton(" ", null)
            .setCancelable(false)
        lateinit var cancel: () -> Unit
        val results = ArrayList<ProxyEntity>()
        val adapter = TestAdapter()
        val scrollTimer = Timer("insert timer")
        var currentTask: TimerTask? = null

        fun insert(profile: ProxyEntity) {
            binding.listView.post {
                results.add(profile)
                val index = results.size - 1
                adapter.notifyItemInserted(index)
                try {
                    scrollTimer.schedule(timerTask {
                        binding.listView.post {
                            if (currentTask == this) binding.listView.smoothScrollToPosition(index)
                        }
                    }.also {
                        currentTask?.cancel()
                        currentTask = it
                    }, 500L)
                } catch (ignored: Exception) {
                }
            }
        }

        fun update(profile: ProxyEntity) {
            binding.listView.post {
                val index = results.indexOf(profile)
                adapter.notifyItemChanged(index)
            }
        }

        fun close() {
            try {
                scrollTimer.schedule(timerTask {
                    scrollTimer.cancel()
                }, 0)
            } catch (ignored: Exception) {
            }
        }

        init {
            binding.listView.layoutManager = FixedLinearLayoutManager(binding.listView)
            binding.listView.itemAnimator = DefaultItemAnimator()
            binding.listView.adapter = adapter
        }

        inner class TestAdapter : RecyclerView.Adapter<TestResultHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                TestResultHolder(LayoutProfileBinding.inflate(layoutInflater, parent, false))

            override fun onBindViewHolder(holder: TestResultHolder, position: Int) {
                holder.bind(results[position])
            }

            override fun getItemCount() = results.size
        }

        inner class TestResultHolder(val binding: LayoutProfileBinding) : RecyclerView.ViewHolder(
            binding.root
        ) {
            init {
                binding.edit.isGone = true
                binding.share.isGone = true
                binding.deleteIcon.isGone = true
            }

            fun bind(profile: ProxyEntity) {
                binding.profileName.text = profile.displayName()
                binding.profileType.text = profile.displayType()

                when (profile.status) {
                    -1 -> {
                        binding.profileStatus.text = profile.error
                        binding.profileStatus.setTextColor(requireContext().getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)) // round 51
                    }
                    0 -> {
                        binding.profileStatus.setText(R.string.connection_test_testing)
                        binding.profileStatus.setTextColor(requireContext().getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)) // round 51
                    }
                    1 -> {
                        binding.profileStatus.text = getString(R.string.available, profile.ping)
                        binding.profileStatus.setTextColor(LatencyColors(requireContext()).of(profile.ping))
                    }
                    2 -> {
                        binding.profileStatus.text = profile.error
                        binding.profileStatus.setTextColor(requireContext().getColour(R.color.material_red_500))
                    }
                    3 -> {
                        binding.profileStatus.setText(R.string.unavailable)
                        binding.profileStatus.setTextColor(requireContext().getColour(R.color.material_red_500))
                    }
                }

                if (profile.status == 3) {
                    binding.content.setOnClickListener {
                        alert(profile.error ?: "<?>").show()
                    }
                } else {
                    binding.content.setOnClickListener {}
                }
            }
        }

    }

    private fun ProxyEntity.useBrowserForwarder(): Boolean {
        return when (val bean = requireBean()) {
            is StandardV2RayBean -> {
                when (bean.type) {
                    "ws" -> bean.wsUseBrowserForwarder
                    "splithttp" -> bean.shUseBrowserForwarder
                    else -> false
                }
            }
            is ChainBean -> {
                SagerDatabase.proxyDao.getEntities(bean.proxies).any {
                    it.useBrowserForwarder()
                }
            }
            is BalancerBean -> {
                SagerDatabase.proxyDao.getEntities(bean.proxies).any {
                    it.useBrowserForwarder()
                }
            }
            else -> false
        }
    }

    /** @param onlyUnavailable test only the nodes whose last result was 不可用 / an error */
    fun urlTest(onlyUnavailable: Boolean = false) {
        if (onlyUnavailable) {
            // checked before the dialog opens, so an empty run does not flash a dialog
            runOnDefaultDispatcher {
                val group = DataStore.currentGroup()
                val any = SagerDatabase.proxyDao.getByGroup(group.id).any { it.status == 2 || it.status == 3 }
                onMainDispatcher {
                    if (!isAdded) return@onMainDispatcher
                    if (any) startUrlTest(true) else snackbar(R.string.connection_test_no_unavailable).show()
                }
            }
        } else {
            startUrlTest(false)
        }
    }

    /** Round 35: 测速 from a node's long-press menu */
    fun testProfile(id: Long) = startUrlTest(false, setOf(id))

    @Suppress("EXPERIMENTAL_API_USAGE")
    private fun startUrlTest(onlyUnavailable: Boolean, onlyIds: Set<Long>? = null) {
        val test = TestDialog()
        val dialog = test.builder.show()
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isEnabled = false
        val testJobs = mutableListOf<Job>()

        val mainJob = runOnDefaultDispatcher {
            val group = DataStore.currentGroup()
            var profilesUnfiltered = SagerDatabase.proxyDao.getByGroup(group.id)
            profilesUnfiltered = profilesUnfiltered.filter {
                !it.useBrowserForwarder() && (!onlyUnavailable || it.status == 2 || it.status == 3) &&
                    (onlyIds == null || it.id in onlyIds)
            }
            val profiles = ConcurrentLinkedQueue(profilesUnfiltered)

            val profileCount = profilesUnfiltered.size
            var finishedProfileCount = 0
            //stopService()

            val link = DataStore.connectionTestURL
            // 设置 → URL 测试超时 / 并发数 (defaults 5 s / 5, like before)
            val timeout = DataStore.connectionTestTimeout.takeIf { it in 500..60000 } ?: 5000
            val concurrency = DataStore.connectionTestConcurrency.coerceIn(1, 32)

            repeat(concurrency) { // nodes tested at a time (5 by default, like NekoBox)
                testJobs.add(launch {
                    while (isActive) {
                        val profile = profiles.poll() ?: break
                        profile.status = 0
                        test.insert(profile)
                        // round 35: the card shows a spinner where its latency goes
                        testingIds.add(profile.id)
                        onMainDispatcher { if (isAdded) adapter.groupFragments[group.id]?.refreshProfile(profile.id) }

                        try {
                            val instance = if (DataStore.tunImplementation == TunImplementation.SYSTEM && DataStore.serviceMode == Key.MODE_VPN && SagerNet.started && DataStore.startedProfile > 0) {
                                V2RayTestInstance(profile, link, timeout, protectPath = SagerNet.deviceStorage.noBackupFilesDir.toString() + "/protect_path")
                            } else {
                                V2RayTestInstance(profile, link, timeout)
                            }
                            val result = instance.use {
                                it.doTest()
                            }
                            if (result > 0) {
                                profile.status = 1
                                profile.ping = result
                            } else {
                                // round 47: 0 ms is no measurement, not the fastest node
                                profile.status = 3
                                profile.ping = 0
                                profile.error = app.getString(R.string.latency_not_measured)
                            }
                        } catch (e: PluginManager.PluginNotFoundException) {
                            profile.status = -1
                            profile.error = e.readableMessage
                        } catch (e: Exception) {
                            profile.status = 3
                            profile.error = e.readableMessage
                        }
                        onMainDispatcher {
                            finishedProfileCount++
                            test.binding.progressCircular.apply {
                                isVisible = true
                                setProgressCompat(
                                    ((finishedProfileCount.toDouble() / profileCount.toDouble()) * 100).toInt(),
                                    true
                                )
                            }
                            // TODO: fix l10n
                            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).text = "$finishedProfileCount/$profileCount"
                        }

                        test.update(profile)
                        testingIds.remove(profile.id)
                        // round 48: 测速历史 (before the card is rebound with the new result)
                        if (profile.status == 1 || profile.status == 3) {
                            LatencyHistory.record(profile.groupId, profile.id, if (profile.status == 1) profile.ping else -1)
                        }
                        ProfileManager.updateProfile(profile)
                    }
                })
            }

            testJobs.joinAll()
            testingIds.clear()
            test.close()
            if (DataStore.connectionTestSortAfter && profileCount > 0) {
                // 测试后按延迟排序: switch the group to 按延迟 (or re-sort when it already is)
                val current = SagerDatabase.groupDao.getById(group.id)
                if (current != null && current.order != GroupOrder.BY_DELAY) {
                    current.order = GroupOrder.BY_DELAY
                    GroupManager.updateGroup(current, reconfigureUpdater = false)
                } else {
                    GroupManager.postReload(group.id)
                }
            }
            onMainDispatcher {
                test.binding.progressCircular.isGone = true
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setText(android.R.string.ok)
                if (DataStore.connectionTestSortAfter && isAdded) {
                    adapter.groupFragments[group.id]?.takeIf { it.isAdded }?.checkOrderMenu()
                }
            }
        }
        test.cancel = {
            mainJob.cancel()
            testingIds.clear()
            runOnDefaultDispatcher {
                GroupManager.postReload(DataStore.currentGroupId())
            }
        }
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var selectedGroupIndex = 0
        var groupList: ArrayList<ProxyGroup> = ArrayList()
        var groupFragments: HashMap<Long, GroupFragment> = HashMap()

        private fun loadGroups(): ArrayList<ProxyGroup> {
            var newGroupList = ArrayList(SagerDatabase.groupDao.allGroups())
            if (newGroupList.isEmpty()) {
                SagerDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
                newGroupList = ArrayList(SagerDatabase.groupDao.allGroups())
            }
            newGroupList.find { it.ungrouped }?.let {
                if (SagerDatabase.proxyDao.countByGroup(it.id) == 0L) {
                    newGroupList.remove(it)
                }
            }
            return newGroupList
        }

        /** round 55: the same groups with the same names (nothing for the pager and the tabs to redo) */
        private fun sameGroups(a: List<ProxyGroup>, b: List<ProxyGroup>) = a.size == b.size &&
            a.indices.all { a[it].id == b[it].id && a[it].displayName() == b[it].displayName() }

        fun reload(now: Boolean = false) {

            if (!select) {
                groupPager.unregisterOnPageChangeCallback(updateSelectedCallback)
            }

            runOnDefaultDispatcher {
                val newGroupList = loadGroups()

                var selectedGroup = selectedItem?.groupId ?: DataStore.currentGroupId()
                var set = false
                if (selectedGroup > 0L) {
                    selectedGroupIndex = newGroupList.indexOfFirst { it.id == selectedGroup }
                    set = true
                } else if (groupList.size == 1) {
                    selectedGroup = groupList[0].id
                    if (DataStore.selectedGroup != selectedGroup) {
                        DataStore.selectedGroup = selectedGroup
                    }
                }

                try {
                    val runFunc = if (now) requireActivity()::runOnUiThread else groupPager::post
                    runFunc {
                        // round 55: the groups shown already (kept from the last page): no rebuild
                        // of the pages and the tabs
                        val same = groupList.isNotEmpty() && sameGroups(groupList, newGroupList)
                        groupList = newGroupList
                        if (!select) shownGroups.set(ArrayList(newGroupList))
                        if (!same) notifyDataSetChanged()
                        if (set && (!same || groupPager.currentItem != selectedGroupIndex.coerceAtLeast(0))) {
                            groupPager.setCurrentItem(selectedGroupIndex, false)
                        }
                        val hideTab = groupList.size < 2
                        tabLayout.isGone = hideTab
                        toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()
                        if (!select) {
                            groupPager.registerOnPageChangeCallback(updateSelectedCallback)
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    return@runOnDefaultDispatcher
                }
            }
        }

        init {
            // round 55: the groups at once (the last page's, or read now: a few rows), so the pager
            // has its pages from the first frame; the reload below catches up with any change
            if (!select) {
                groupList = ArrayList(shownGroups.get() ?: loadGroups().also { shownGroups.set(ArrayList(it)) })
                val selectedGroup = selectedItem?.groupId ?: DataStore.currentGroupId()
                selectedGroupIndex = groupList.indexOfFirst { it.id == selectedGroup }.coerceAtLeast(0)
            }
            reload(true)
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun createFragment(position: Int): Fragment {
            return GroupFragment().apply {
                proxyGroup = groupList[position]
                groupFragments[proxyGroup.id] = this
                if (position == selectedGroupIndex) {
                    selected = true
                }
            }
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        override fun containsItem(itemId: Long): Boolean {
            return groupList.any { it.id == itemId }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            tabLayout.post {
                groupList.add(group)

                if (groupList.any { !it.ungrouped }) tabLayout.post {
                    tabLayout.visibility = View.VISIBLE
                }

                notifyItemInserted(groupList.size - 1)
                if (!select) shownGroups.set(ArrayList(groupList)) // round 55
                tabLayout.getTabAt(groupList.size - 1)?.select()
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            tabLayout.post {
                val index = groupList.indexOfFirst { it.id == groupId }
                if (index == -1) return@post
                groupList.removeAt(index)
                notifyItemRemoved(index)
                if (!select) shownGroups.set(ArrayList(groupList)) // round 55
                shownProfiles.remove(groupId)
                shownMembers.remove(groupId)
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            val index = groupList.indexOfFirst { it.id == group.id }
            if (index == -1) return

            tabLayout.post {
                tabLayout.getTabAt(index)?.text = tabTitle(group, index)
            }
        }

        override suspend fun groupUpdated(groupId: Long) = Unit

        override suspend fun onAdd(profile: ProxyEntity) {
            if (groupList.find { it.id == profile.groupId } == null) {
                DataStore.selectedGroup = profile.groupId
                reload()
            }
        }

        override suspend fun onUpdated(profileId: Long, trafficStats: TrafficStats) = Unit

        override suspend fun onUpdated(profile: ProxyEntity) = Unit

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            val group = groupList.find { it.id == groupId } ?: return
            if (group.ungrouped && SagerDatabase.proxyDao.countByGroup(groupId) == 0L) {
                reload()
            }
        }
    }

    class GroupFragment : Fragment() {

        lateinit var proxyGroup: ProxyGroup
        var selected = false
        var scrolled = false
        val showBackup = DataStore.enableProfileBackup
        // read once per page instead of several database reads for every card bound
        val useIECUnit = DataStore.useIECUnit
        val securityAdvisory = DataStore.profileSecurityAdvisory
        // node card colors from the theme, resolved once per page
        var cardColors: NodeCardColors? = null

        // first load of this page's nodes, started as soon as its view exists (also for the
        // neighbouring pages kept off screen), so a swipe shows a filled page instead of loading it
        // only once it has become the current one
        private var initialLoad: kotlinx.coroutines.Job? = null

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
        ): View? {
            return LayoutProfileListBinding.inflate(inflater).root
        }

        lateinit var undoManager: UndoSnackbarManager<ProxyEntity>
        lateinit var adapter: ConfigurationAdapter

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            // round 55: the cards as they are now (moved, deleted) for the page built again
            if (::adapter.isInitialized && ::proxyGroup.isInitialized && parent?.select == false) {
                adapter.keepShown()
            }

            if (::proxyGroup.isInitialized) {
                outState.putParcelable("proxyGroup", proxyGroup)
            }
            if (::layoutManager.isInitialized) {
                outState.putInt("scrollPosition", layoutManager.findFirstVisibleItemPosition())
            }
        }

        override fun onViewStateRestored(savedInstanceState: Bundle?) {
            super.onViewStateRestored(savedInstanceState)

            savedInstanceState?.getParcelable<ProxyGroup>("proxyGroup")?.also {
                proxyGroup = it
                onViewCreated(requireView(), null)
            }
            savedInstanceState?.getInt("scrollPosition", -1)?.takeIf { it >= 0 }?.let { pos ->
                scrolled = true
                configurationListView.scrollToPosition(pos)
            }
        }

        private val isEnabled: Boolean
            get() {
                return ((activity as? MainActivity)
                    ?: return false).state.let { it.canStop || it == BaseService.State.Stopped }
            }

        private var actionButtonPressed = false

        private fun isProfileEditable(id: Long): Boolean {
            return ((activity as? MainActivity)
                ?: return false).state == BaseService.State.Stopped || id != DataStore.selectedProxy
        }

        lateinit var layoutManager: LinearLayoutManager
        lateinit var configurationListView: RecyclerView

        val parent get() = parentFragment as? ConfigurationFragment

        /** round 35: re-binds one node card (the testing spinner) */
        fun refreshProfile(id: Long) {
            if (!::adapter.isInitialized) return
            val index = adapter.configurationIdList.indexOf(id)
            if (index >= 0) adapter.notifyItemChanged(index)
        }
        fun requirePrent() = requireParentFragment() as ConfigurationFragment

        fun refreshSelection() {
            if (::adapter.isInitialized) {
                adapter.refreshSelection()
            }
        }

        override fun onResume() {
            super.onResume()
            if (::adapter.isInitialized) {
                if (adapter.itemCount == 0 && initialLoad?.isActive != true) {
                    runOnDefaultDispatcher { adapter.reloadProfiles() }
                }
                adapter.refreshSelection()
            } else {
                onViewCreated(requireView(), null)
            }
            checkOrderMenu()
            applyColumns()

            if (showBackup) {
                (parentFragment as? ToolbarFragment)
                    ?.toolbar?.menu?.findItem(R.id.action_import_backup)?.isVisible = true
            }

            if (::configurationListView.isInitialized) {
                configurationListView.requestFocus()
            }
        }

        fun checkOrderMenu() {
            if (parent?.select == true) return

            val pf = parentFragment as? ToolbarFragment ?: return
            val menu = pf.toolbar.menu
            val origin = menu.findItem(R.id.action_order_origin)
            val byName = menu.findItem(R.id.action_order_by_name)
            val byDelay = menu.findItem(R.id.action_order_by_delay)
            when (proxyGroup.order) {
                GroupOrder.ORIGIN -> {
                    origin.isChecked = true
                }
                GroupOrder.BY_NAME -> {
                    byName.isChecked = true
                }
                GroupOrder.BY_DELAY -> {
                    byDelay.isChecked = true
                }
            }

            fun updateTo(order: Int) {
                if (proxyGroup.order == order) return
                runOnDefaultDispatcher {
                    proxyGroup.order = order
                    GroupManager.updateGroup(proxyGroup, reconfigureUpdater = false)
                }
            }

            origin.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.ORIGIN)
                true
            }
            byName.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_NAME)
                true
            }
            byDelay.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_DELAY)
                true
            }

            val layoutSingle = menu.findItem(R.id.action_layout_single)
            val layoutDouble = menu.findItem(R.id.action_layout_double)
            if (DataStore.profileListColumns >= 2) {
                layoutDouble.isChecked = true
            } else {
                layoutSingle.isChecked = true
            }
            layoutSingle.setOnMenuItemClickListener {
                it.isChecked = true
                DataStore.profileListColumns = 1
                applyColumns()
                true
            }
            layoutDouble.setOnMenuItemClickListener {
                it.isChecked = true
                DataStore.profileListColumns = 2
                applyColumns()
                true
            }
        }

        var columns = 1

        /** 单列 = 1; 双列 = 2, or 3 on wide screens (≥ 600dp, e.g. landscape / tablets) */
        private fun wantedColumns(): Int {
            if (DataStore.profileListColumns < 2) return 1
            return if (resources.configuration.screenWidthDp >= 600) 3 else 2
        }

        private fun createLayoutManager(): LinearLayoutManager {
            columns = wantedColumns()
            return if (columns > 1) {
                FixedGridLayoutManager(configurationListView, columns)
            } else {
                FixedLinearLayoutManager(configurationListView)
            }
        }

        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            super.onConfigurationChanged(newConfig)
            // a window resize that does not recreate the activity (e.g. multi-window)
            applyColumns()
        }

        fun applyColumns() {
            if (!::configurationListView.isInitialized || !::layoutManager.isInitialized) return
            if (wantedColumns() == columns) return
            val position = layoutManager.findFirstVisibleItemPosition()
            layoutManager = createLayoutManager()
            configurationListView.layoutManager = layoutManager
            if (::adapter.isInitialized) adapter.notifyDataSetChanged()
            if (position >= 0) layoutManager.scrollToPosition(position)
            ViewCompat.requestApplyInsets(configurationListView)
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            val parent = parent ?: return
            if (!::proxyGroup.isInitialized) return

            configurationListView = view.findViewById(R.id.configuration_list)
            ViewCompat.setOnApplyWindowInsetsListener(configurationListView) { v, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            or WindowInsetsCompat.Type.displayCutout()
                )
                // round 15: cards 16dp from the screen edges like the tabs and the top bar
                // (list cards have 12dp side margins, grid cards 4dp)
                // round 34: 16dp page margins; grid cards have 5dp side margins (10dp between columns)
                val side = dp2px(if (columns > 1) 11 else 16)
                v.updatePadding(
                    left = bars.left + side,
                    right = bars.right + side,
                    bottom = bars.bottom + bottomReserve(), // round 14: room for the floating connection dock
                )
                insets
            }
            layoutManager = createLayoutManager()
            configurationListView.layoutManager = layoutManager
            adapter = ConfigurationAdapter()
            ProfileManager.addListener(adapter)
            GroupManager.addListener(adapter)
            configurationListView.adapter = adapter
            // round 14: keep the segmented card corners right after moves / deletes / undo
            Segmented.keepShapes(configurationListView) { holder, position, count ->
                (holder as? ConfigurationHolder)?.applyShape(position, count)
            }
            configurationListView.setItemViewCacheSize(20)
            // round 36: no change animations: a re-bound card cross-faded over its old self and cards
            // seemed to overlap while scrolling
            (configurationListView.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
            configurationListView.setHasFixedSize(true)
            // round 55: the cards as last shown at once, then read again (only changes are rebound)
            if (!parent.select) shownProfiles[proxyGroup.id]?.let { adapter.prefill(it) }
            initialLoad = runOnDefaultDispatcher { adapter.reloadProfiles() }

            if (!parent.select) {
                undoManager = UndoSnackbarManager(activity as MainActivity, adapter)
            }

            if (!parent.select && proxyGroup.type == GroupType.BASIC) {
                ItemTouchHelper(object : HapticItemTouchCallback(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
                ) {
                    override fun getSwipeDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ): Int {
                        return 0
                    }

                    override fun getDragDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) = if (isEnabled && !actionButtonPressed) super.getDragDirs(
                        recyclerView, viewHolder
                    ) or (if (columns > 1) ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT else 0) else 0

                    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    }

                    override fun onMove(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
                    ): Boolean {
                        adapter.move(
                            viewHolder.adapterPosition, target.adapterPosition
                        )
                        return true
                    }

                    // round 35: a long press released where it started opens the node's menu; one
                    // that moves reorders
                    private var moved = false

                    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                        super.onSelectedChanged(viewHolder, actionState)
                        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) moved = false
                    }

                    override fun onMoved(
                        recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, fromPos: Int,
                        target: RecyclerView.ViewHolder, toPos: Int, x: Int, y: Int,
                    ) {
                        super.onMoved(recyclerView, viewHolder, fromPos, target, toPos, x, y)
                        moved = true
                    }

                    override fun clearView(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) {
                        super.clearView(recyclerView, viewHolder)
                        adapter.commitMove()
                        if (!moved) (viewHolder as? ConfigurationHolder)?.let { it.showMore(it.view) }
                        moved = false
                    }
                }).attachToRecyclerView(configurationListView)

            }

        }

        override fun onDestroy() {
            if (::adapter.isInitialized) {
                ProfileManager.removeListener(adapter)
                GroupManager.removeListener(adapter)
            }

            super.onDestroy()

            if (!::undoManager.isInitialized) return
            undoManager.flush()
        }

        inner class ConfigurationAdapter : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener,
            UndoSnackbarManager.Interface<ProxyEntity> {

            init {
                setHasStableIds(true)
            }

            var configurationIdList: MutableList<Long> = mutableListOf()
            val configurationList = HashMap<Long, ProxyEntity>()
            val pendingDeletedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

            private fun getItem(profileId: Long): ProxyEntity? {
                var profile = configurationList[profileId]
                if (profile == null) {
                    profile = ProfileManager.getProfile(profileId)
                    if (profile != null) {
                        configurationList[profileId] = profile
                    }
                }
                return profile
            }

            private fun getItemAt(index: Int) = getItem(configurationIdList[index])

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): ConfigurationHolder {
                return ConfigurationHolder(
                    LayoutInflater.from(parent.context).inflate(
                        // round 36: a fixed 76dp row for the list, a fixed 108dp card for the grid
                        if (viewType >= 2) R.layout.layout_profile_grid else R.layout.layout_profile,
                        parent,
                        false
                    )
                )
            }

            // 1 = list card, 2 = grid card (also used for 3 columns)
            override fun getItemViewType(position: Int) = columns.coerceAtMost(2)

            override fun getItemId(position: Int): Long {
                return configurationIdList[position]
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                try {
                    getItemAt(position)?.let {
                        holder.bind(it)
                        holder.applyShape(position, itemCount)
                    }
                } catch (ignored: NullPointerException) { // when group deleted
                }
            }

            override fun getItemCount(): Int {
                return configurationIdList.size
            }
            var activeSelectionId: Long = -1
            var activeStarted: Boolean = false
            var activeStartedProfile: Long = -1

            /** round 55: the cards the last page of this group showed, before the database is read */
            fun prefill(profiles: List<ProxyEntity>) {
                if (configurationIdList.isNotEmpty() || profiles.isEmpty()) return
                shownMembers[proxyGroup.id]?.let { balancerMembers = it }
                configurationList.putAll(profiles.associateBy { it.id })
                configurationIdList.addAll(profiles.map { it.id })
                activeSelectionId = DataStore.selectedProxy
                activeStarted = SagerNet.started
                activeStartedProfile = DataStore.startedProfile
                notifyDataSetChanged()
                parent?.updateNodeCount(proxyGroup.id, profiles.size)
                if (!scrolled) {
                    val index = if (selected) configurationIdList.indexOf(activeSelectionId) else -1
                    layoutManager.scrollToPositionWithOffset(index.coerceAtLeast(0), 0)
                    scrolled = true
                }
            }

            /** round 55: remembers the cards as shown now (see shownProfiles) */
            fun keepShown() {
                val profiles = configurationIdList.mapNotNull { configurationList[it] }
                if (profiles.isEmpty()) return
                shownProfiles[proxyGroup.id] = profiles
                shownMembers[proxyGroup.id] = balancerMembers
            }

            fun refreshSelection() {
                val newId = DataStore.selectedProxy
                val newStarted = SagerNet.started
                val newStartedProfile = DataStore.startedProfile

                if (activeSelectionId == newId && activeStarted == newStarted && activeStartedProfile == newStartedProfile) return

                val oldId = activeSelectionId
                val oldStartedProfile = activeStartedProfile

                activeSelectionId = newId
                activeStarted = newStarted
                activeStartedProfile = newStartedProfile

                listOf(oldId, newId, oldStartedProfile, newStartedProfile).filter { it != -1L }.distinct().forEach { id ->
                    val index = configurationIdList.indexOf(id)
                    if (index != -1) notifyItemChanged(index, "PAYLOAD_SELECTION_CHANGE")
                }
            }

            override fun onBindViewHolder(
                holder: ConfigurationHolder,
                position: Int,
                payloads: MutableList<Any>
            ) {
                if (payloads.isEmpty()) {
                    super.onBindViewHolder(holder, position, payloads)
                    return
                }

                val entityId = configurationIdList[position]

                if (payloads.contains("PAYLOAD_SELECTION_CHANGE")) {
                    holder.updateSelectionState(entityId)
                    holder.applyShape(position, itemCount)
                }

                if (payloads.contains("PAYLOAD_STATE_UPDATE")) {
                    getItemAt(position)?.let { profile ->
                        if (holder.entity.id == profile.id) {
                            holder.updateState(profile)
                        } else {
                            holder.bind(profile)
                        }
                    }
                }
            }

            private val updated = HashSet<ProxyEntity>()

            // true while a search filter is shown: clearing an unfiltered list (every group switch
            // calls filter("") for the group being left) no longer re-reads it from the database
            // on the main thread
            private var filtered = false

            fun filter(name: String) {
                if (name.isEmpty()) {
                    if (!filtered) return
                    filtered = false
                    reloadProfiles()
                    return
                }
                filtered = true
                configurationIdList.clear()
                val lower = name.lowercase()
                configurationIdList.addAll(configurationList.filter {
                    it.value.displayName().lowercase().contains(lower) ||
                            it.value.displayType().lowercase().contains(lower) ||
                            it.value.displayAddress().lowercase().contains(lower)
                }.keys)
                notifyDataSetChanged()
            }

            fun move(from: Int, to: Int) {
                val first = getItemAt(from) ?: return
                var previousOrder = first.userOrder
                val (step, range) = if (from < to) Pair(1, from until to) else Pair(
                    -1, to + 1 downTo from
                )
                for (i in range) {
                    val next = getItemAt(i + step) ?: return
                    val order = next.userOrder
                    next.userOrder = previousOrder
                    previousOrder = order
                    configurationIdList[i] = next.id
                    updated.add(next)
                }
                first.userOrder = previousOrder
                configurationIdList[to] = first.id
                updated.add(first)
                notifyItemMoved(from, to)
            }

            fun commitMove() = runOnDefaultDispatcher {
                updated.forEach { SagerDatabase.proxyDao.updateProxy(it) }
                updated.clear()
            }

            fun remove(pos: Int) {
                if (pos < 0) return
                configurationIdList.removeAt(pos)
                notifyItemRemoved(pos)
            }

            override fun undo(actions: List<Pair<Int, ProxyEntity>>) {
                for ((index, item) in actions) {
                    pendingDeletedIds.remove(item.id)
                    configurationListView.post {
                        if (!configurationIdList.contains(item.id)) {
                            configurationList[item.id] = item
                            val safeIndex = index.coerceIn(0, configurationIdList.size)
                            configurationIdList.add(safeIndex, item.id)
                            notifyItemInserted(safeIndex)
                        }
                    }
                }
            }

            override fun commit(actions: List<Pair<Int, ProxyEntity>>) {
                val profiles = actions.map { it.second }
                runOnDefaultDispatcher {
                    for (entity in profiles) {
                        ProfileManager.deleteProfile(entity.groupId, entity.id)
                    }
                }
            }

            override suspend fun onAdd(profile: ProxyEntity) {
                if (profile.groupId != proxyGroup.id) return

                configurationListView.post {
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    val pos = itemCount
                    configurationList[profile.id] = profile
                    configurationIdList.add(profile.id)
                    notifyItemInserted(pos)
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity) {
                if (profile.groupId != proxyGroup.id) return
                val index = configurationIdList.indexOf(profile.id)
                if (index < 0) return
                // round 51: an edited balancer's members (its group or name filters may have changed)
                if (profile.type == ProxyEntity.TYPE_BALANCER) {
                    balancerMembers = HashMap(balancerMembers).apply { putAll(readBalancerMembers(listOf(profile))) }
                }
                configurationListView.post {
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    configurationList[profile.id] = profile
                    notifyItemChanged(index, "PAYLOAD_STATE_UPDATE")
                }
            }

            override suspend fun onUpdated(profileId: Long, trafficStats: TrafficStats) {
                val index = configurationIdList.indexOf(profileId)
                if (index != -1) {
                    val profile = configurationList[profileId]
                    if (profile != null) {
                        profile.stats = trafficStats
                        // round 21: the kept 配置 page is hidden behind another page: keep the numbers
                        // (shown when the card is bound again) but skip the per-node main-thread work
                        // every second; also skip group pages that are not on screen
                        val parentPage = parentFragment
                        if (parentPage == null || parentPage.isHidden) return
                        if (!isResumed) return
                        onMainDispatcher {
                            val holder = configurationListView.findViewHolderForAdapterPosition(index) as? ConfigurationHolder
                            if (holder != null && holder.entity.id == profileId) {
                                holder.updateTraffic(profile)
                            }
                        }
                    }
                }
            }

            override suspend fun onRemoved(groupId: Long, profileId: Long) {
                if (groupId != proxyGroup.id) return

                pendingDeletedIds.remove(profileId)
                configurationListView.post {
                    val index = configurationIdList.indexOf(profileId)
                    if (index >= 0) {
                        configurationIdList.removeAt(index)
                        configurationList.remove(profileId)
                        notifyItemRemoved(index)
                    }
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) = Unit

            override suspend fun groupUpdated(group: ProxyGroup) {
                if (group.id != proxyGroup.id) return
                proxyGroup = group
                reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) {
                if (groupId != proxyGroup.id) {
                    refreshRunningBalancer() // round 51
                    return
                }
                proxyGroup = SagerDatabase.groupDao.getById(groupId)!!
                reloadProfiles()
            }

            /** round 21: what a node card shows (state line and, separately, the node itself) */
            private inner class CardSignature(val state: String, val bean: Int) {
                override fun equals(other: Any?) =
                    other is CardSignature && other.state == state && other.bean == bean

                override fun hashCode() = state.hashCode() * 31 + bean
            }

            /**
             * round 51: the members of the load balancers of this page (null: a name filter is no
             * valid regex), read with the page off the main thread, for the line on their cards
             */
            @Volatile
            var balancerMembers: Map<Long, List<ProxyEntity>?> = emptyMap()

            private fun readBalancerMembers(profiles: Collection<ProxyEntity>): Map<Long, List<ProxyEntity>?> =
                profiles.filter { it.type == ProxyEntity.TYPE_BALANCER }.associate { profile ->
                    profile.id to try {
                        BalancerMembers.of(profile)
                    } catch (_: Exception) {
                        emptyList()
                    }
                }

            /** round 51: what a balancer card's line depends on: its member count and fastest member */
            private fun balancerKey(profile: ProxyEntity, members: Map<Long, List<ProxyEntity>?>): String? {
                if (profile.type != ProxyEntity.TYPE_BALANCER) return null
                val list = members[profile.id]
                val fastest = list?.let { BalancerMembers.fastest(it) }
                return "${list?.size}/${fastest?.id}/${fastest?.ping}"
            }

            /**
             * round 51: the probe results of the running balancer's members came for another group
             * (GroupManager.postReload of the members' group): rebind its card when its line changes
             */
            private fun refreshRunningBalancer() {
                if (!activeStarted) return
                val id = activeStartedProfile
                val profile = configurationList[id] ?: return
                if (profile.type != ProxyEntity.TYPE_BALANCER) return
                val old = balancerKey(profile, balancerMembers)
                val members = HashMap(balancerMembers)
                members[id] = try {
                    BalancerMembers.of(profile)
                } catch (_: Exception) {
                    emptyList()
                }
                if (balancerKey(profile, members) == old) return
                balancerMembers = members
                configurationListView.post {
                    val index = configurationIdList.indexOf(id)
                    if (index >= 0) notifyItemChanged(index, "PAYLOAD_STATE_UPDATE")
                }
            }

            private fun cardSignature(
                profile: ProxyEntity,
                members: Map<Long, List<ProxyEntity>?> = balancerMembers,
            ): CardSignature {
                val bean = try {
                    io.nekohasekai.sagernet.fmt.KryoConverters.serialize(profile.requireBean()).contentHashCode()
                } catch (_: Exception) {
                    profile.hashCode()
                }
                val state = listOf(
                    profile.status, profile.ping, profile.error, profile.tx, profile.rx, profile.type,
                    profile.userOrder,
                    // round 48: the stability line, so a card is rebound when only its history changed
                    LatencyHistory.summary(profile.groupId, profile.id)?.let { "${it.average}/${it.failurePercent}" },
                    // round 51: the balancer line (no matching node / 当前 member)
                    balancerKey(profile, members),
                ).joinToString("|")
                return CardSignature(state, bean)
            }

            fun reloadProfiles() {
                val selectedItem = try {
                    requirePrent().selectedItem
                } catch (ignored: IllegalStateException) {
                    return
                }

                val oldSelection = Triple(activeSelectionId, activeStarted, activeStartedProfile)
                activeSelectionId = selectedItem?.id ?: DataStore.selectedProxy
                activeStarted = SagerNet.started
                activeStartedProfile = DataStore.startedProfile
                val selectionChanged = oldSelection != Triple(activeSelectionId, activeStarted, activeStartedProfile)
                // round 21: what each card shows, to rebind only the cards that changed
                val oldCards = try {
                    HashMap(configurationList).mapValues { (_, profile) -> cardSignature(profile) to profile.stats }
                } catch (_: Exception) {
                    null
                }

                // round 48: the stability line of the cards (测速历史), re-read when the file changed
                LatencyHistory.preload(proxyGroup.id)
                var newProfiles = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
                newProfiles = newProfiles.filter { it.id !in pendingDeletedIds }
                when (proxyGroup.order) {
                    GroupOrder.BY_NAME -> {
                        newProfiles = newProfiles.sortedBy { it.displayName() }

                    }
                    GroupOrder.BY_DELAY -> {
                        newProfiles = newProfiles.sortedBy { if (it.status == 1) it.ping else 114514 }
                    }
                }

                // the session traffic of a card is not in the database: keep it
                if (oldCards != null) for (profile in newProfiles) {
                    if (profile.stats == null) profile.stats = oldCards[profile.id]?.second
                }
                // round 51: the balancers' members, before the cards are compared and bound
                val newMembers = readBalancerMembers(newProfiles)
                val newCards = if (oldCards != null && !selectionChanged) {
                    newProfiles.associate { it.id to cardSignature(it, newMembers) }
                } else null
                balancerMembers = newMembers
                configurationList.clear()
                configurationList.putAll(newProfiles.associateBy { it.id })
                val newProfileIds = newProfiles.map { it.id }

                var selectedProfileIndex = -1

                if (selected) {
                    val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
                    selectedProfileIndex = newProfileIds.indexOf(selectedProxy)
                }

                configurationListView.post {
                    if (newCards != null && configurationIdList == newProfileIds) {
                        // Round 21: the same nodes in the same order, e.g. the balancer's probe results
                        // (a reload of the group every probe round): rebind only the cards whose
                        // numbers changed. A full notifyDataSetChanged() every few seconds rebound and
                        // re-laid out every card and made scrolling the node list stutter.
                        newProfileIds.forEachIndexed { index, id ->
                            val old = oldCards!![id]?.first
                            val new = newCards[id]
                            if (old == null || new == null || old.bean != new.bean) {
                                notifyItemChanged(index)
                            } else if (old != new) {
                                notifyItemChanged(index, "PAYLOAD_STATE_UPDATE")
                            }
                        }
                    } else {
                        configurationIdList.clear()
                        configurationIdList.addAll(newProfileIds)
                        notifyDataSetChanged()
                    }

                    parent?.updateNodeCount(proxyGroup.id, newProfiles.size) // round 35: the subtitle
                    // round 55: for a page built again (see shownProfiles)
                    if (parent?.select == false) {
                        if (newProfiles.isEmpty()) shownProfiles.remove(proxyGroup.id)
                        else shownProfiles[proxyGroup.id] = newProfiles
                        shownMembers[proxyGroup.id] = newMembers
                    }
                    if (selectedProfileIndex != -1 && !scrolled) {
                        layoutManager.scrollToPositionWithOffset(selectedProfileIndex, 0)
                        scrolled = true
                    } else if (newProfiles.isNotEmpty() && !scrolled) {
                        layoutManager.scrollToPositionWithOffset(0, 0)
                        scrolled = true
                    }

                }
            }

        }

        val profileAccess = Mutex()
        val reloadAccess = Mutex()

        inner class ConfigurationHolder(val view: View) : RecyclerView.ViewHolder(view),
            PopupMenu.OnMenuItemClickListener {

            lateinit var entity: ProxyEntity

            val profileName: TextView = view.findViewById(R.id.profile_name)
            val profileType: TextView = view.findViewById(R.id.profile_type)
            val profileAddress: TextView = view.findViewById(R.id.profile_address)
            val profileStatus: TextView = view.findViewById(R.id.profile_status)

            // round 16: upload (↑, start) and download (↓, end) side by side in one row
            val trafficText: TextView = view.findViewById(R.id.traffic_text)
            val trafficDown: TextView = view.findViewById(R.id.traffic_down)
            val trafficBlock: View = view.findViewById(R.id.traffic_block)
            val selectedView: View = view.findViewById(R.id.selected_view)
            val editButton: ImageView = view.findViewById(R.id.edit)
            val shareLayout: LinearLayout = view.findViewById(R.id.share)
            val shareLayer: LinearLayout = view.findViewById(R.id.share_layer)
            val shareButton: ImageView = view.findViewById(R.id.shareIcon)
            val deleteButton: ImageView = view.findViewById(R.id.deleteIcon)
            // two-column card only: ⋮ menu holding edit / share / delete
            val moreButton: ImageView? = view.findViewById(R.id.more)
            // round 35: signal bars next to the latency, the spinner while testing, the selected check
            val profileSignal: ImageView? = null // round 40: no signal bars on the cards
            val profileTesting: View? = view.findViewById(R.id.profile_testing)
            val profileCheck: ImageView? = view.findViewById(R.id.profile_check)
            // round 36: 使用中 on the connected node; round 40 dropped it, round 47: 运行中 again (round 51:
            // named 使用中 again), but
            // only on the running node while another one is selected (see updateSelectionState)
            val profileInUse: TextView? = view.findViewById(R.id.profile_in_use)
            // round 48: 均 123 ms · 失败 10% under the latency (list cards only, the grid has no room)
            val profileStability: TextView? = view.findViewById(R.id.profile_stability)

            fun bind(proxyEntity: ProxyEntity) {
                val parent = parent ?: return

                entity = proxyEntity

                if (parent.select) {
                    view.setOnClickListener {
                        Appearance.haptic(it) // round 16: 触感反馈
                        (requireActivity() as SelectCallback).returnProfile(entity.id)
                    }
                } else {
                    val pa = activity as MainActivity

                    view.setOnClickListener {
                        Appearance.haptic(it) // round 16: 触感反馈
                        runOnDefaultDispatcher {
                            val id = entity.id
                            var update: Boolean
                            profileAccess.withLock {
                                update = DataStore.selectedProxy != id
                                DataStore.selectedProxy = id
                            }

                            if (update) {
                                onMainDispatcher {
                                    adapter.refreshSelection()
                                }

                                if (pa.state.canStop && reloadAccess.tryLock()) {
                                    SagerNet.reloadService()
                                    reloadAccess.unlock()
                                }
                            } else if (SagerNet.isTv) {
                                if (SagerNet.started) {
                                    SagerNet.stopService()
                                } else {
                                    SagerNet.startService()
                                }
                            }
                        }
                    }
                }

                profileStatus.setOnClickListener {
                    if (entity.status == 3) {
                        alert(entity.error ?: "<?>").show()
                    }
                }

                editButton.setOnClickListener {
                    entity.settingIntent(it.context, proxyGroup.type == GroupType.SUBSCRIPTION)?.let {
                        editProfileLauncher.launch(it)
                    }
                }

                deleteButton.setOnClickListener { view ->
                    view.post {
                        adapter.let {
                            val profile = entity
                            val index = it.configurationIdList.indexOf(profile.id)
                            if (index >= 0) {
                                it.remove(index)
                                it.pendingDeletedIds.add(profile.id)
                                undoManager.remove(index to profile)
                            }
                        }
                    }
                }

                // Suppress ItemTouchHelper drag while a row button is held to avoid conflict with parent item's long press.
                deleteButton.suppressDragWhilePressed { actionButtonPressed = it }
                editButton.suppressDragWhilePressed { actionButtonPressed = it }
                shareLayout.suppressDragWhilePressed { actionButtonPressed = it }

                if (!parent.select) {
                    shareLayout.setOnClickListener { anchor -> onShare(anchor) }
                } else {
                    shareLayout.setOnClickListener(null)
                }

                editButton.isGone = parent.select
                deleteButton.isGone = parent.select
                shareButton.isGone = parent.select

                // round 35: no ⋮; tap selects, a long press opens 编辑 / 分享 / 删除 / 测速. In 自定义分组
                // a long press that moves reorders (ItemTouchHelper) and one released in place opens
                // the menu (see the touch helper's clearView)
                editButton.isGone = true
                deleteButton.isGone = true
                shareLayout.isGone = true
                moreButton?.isGone = true
                if (!parent.select && proxyGroup.type != GroupType.BASIC) {
                    view.setOnLongClickListener { card ->
                        Appearance.haptic(card)
                        showMore(card)
                        true
                    }
                } else {
                    view.setOnLongClickListener(null)
                    view.isLongClickable = !parent.select && proxyGroup.type == GroupType.BASIC
                }


                // round 34: grid cards 5dp from each other's sides, list cards none (page margin)
                (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    val side = if (columns > 1) dp2px(5) else 0
                    if (lp.leftMargin != side || lp.rightMargin != side) {
                        lp.leftMargin = side
                        lp.rightMargin = side
                        lp.marginStart = side
                        lp.marginEnd = side
                        view.layoutParams = lp
                    }
                }

                updateState(proxyEntity)
                updateSelectionState(proxyEntity.id)
            }

            fun updateSelectionState(entityId: Long) {
                val isSelected = entityId == adapter.activeSelectionId
                // same values refreshSelection() tracks (and re-binds on change): no database read per card
                val isStarted = adapter.activeStarted && adapter.activeStartedProfile == entityId

                // Re-NekoBox ProfileExpressiveCard (round 14): borderless surfaceContainer card, the selected
                // node filled with primaryContainer (name in onPrimaryContainer, protocol pill in primary)
                // round 35: selected = primary 1.5dp outline + primaryContainer glass + a check at the
                // top end + a bold name (three signs, not colour alone)
                selectedView.visibility = View.GONE
                deleteButton.isEnabled = !isStarted
                val colors = cardColors ?: NodeCardColors(view.context).also { cardColors = it }
                (view as? MaterialCardView)?.apply {
                    setCardBackgroundColor(if (isSelected) colors.selectedFill else colors.fill)
                    strokeColor = if (isSelected) colors.selectedOutline else colors.outline
                    strokeWidth = if (isSelected) colors.selectedOutlineWidth else colors.outlineWidth
                }
                profileCheck?.isVisible = isSelected
                // 完整方案: 使用中 is a primary pill with onPrimary text; in the grid it sits at the top
                // end and the name keeps clear of it
                profileInUse?.let { chip ->
                    // round 47: the selected card already says it is the one in use; the chip only
                    // marks the running node when the selection moved away from it
                    chip.isVisible = isStarted && !isSelected
                    if (chip.background == null) chip.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 9 * chip.resources.displayMetrics.density
                        setColor(colors.selectedOutline)
                    }
                }
                if (columns > 1) profileCheck?.isVisible = false
                profileName.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL),
                    if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                profileName.setTextColor(if (isSelected) colors.selectedName else colors.name)
                profileType.setTextColor(if (isSelected) colors.selectedName else colors.pillText)
                // round 51: the details at full strength on the selected card too (was 80 %)
                profileType.alpha = 1f
                // round 51: a balancer that started or stopped running shows or drops its 当前 line
                if (::entity.isInitialized && entity.id == entityId && entity.type == ProxyEntity.TYPE_BALANCER) {
                    showAddress(entity)
                }
            }

            /** Round 35: one corner size (20dp, all round) for list and grid cards. */
            @Suppress("UNUSED_PARAMETER")
            fun applyShape(position: Int, count: Int) {
                val card = view as? MaterialCardView ?: return
                val radius = 20 * card.resources.displayMetrics.density
                if (card.radius != radius || card.shapeAppearanceModel.topLeftCornerSize !=
                    card.shapeAppearanceModel.bottomLeftCornerSize
                ) {
                    card.shapeAppearanceModel = card.shapeAppearanceModel.toBuilder().setAllCornerSizes(radius).build()
                }
            }

            /**
             * Round 35: the latency in 17sp semibold in its tier colour (LatencyColors: < 200 ms /
             * 200-499 ms / >= 500 ms) with 3 / 2 / 1 signal bars; 不可用 / errors in
             * material_red_500 as upstream; "—" in onSurfaceVariant when untested; a spinner while
             * the node is being tested.
             */
            private fun styleLatency(proxyEntity: ProxyEntity) {
                val colors = cardColors ?: NodeCardColors(view.context).also { cardColors = it }
                val testing = proxyEntity.id in testingIds
                profileTesting?.isVisible = testing
                profileStatus.isVisible = !testing
                profileSignal?.isVisible = false
                if (testing) return
                when (proxyEntity.status) {
                    1 -> {
                        val c = colors.latency(proxyEntity.ping)
                        profileStatus.setTextColor(c)
                        profileSignal?.let {
                            it.setImageResource(
                                when {
                                    proxyEntity.ping < 200 -> R.drawable.ic_signal_3
                                    proxyEntity.ping < 500 -> R.drawable.ic_signal_2
                                    else -> R.drawable.ic_signal_1
                                }
                            )
                            it.imageTintList = ColorStateList.valueOf(c)
                            it.isVisible = true
                        }
                    }
                    2, 3 -> profileStatus.setTextColor(colors.unavailable)
                    else -> profileStatus.setTextColor(colors.secondaryText)
                }
            }

            /** round 48: average of the successful tests and the failure rate of the last 7 days */
            private fun showStability(proxyEntity: ProxyEntity) {
                val stability = profileStability ?: return
                val summary = LatencyHistory.summary(proxyEntity.groupId, proxyEntity.id)
                stability.isVisible = summary != null
                if (summary == null) return
                stability.text = if (summary.average != null) {
                    view.context.getString(R.string.latency_stability, summary.average, summary.failurePercent)
                } else {
                    view.context.getString(R.string.latency_stability_failed, summary.failurePercent)
                }
            }

            /** round 51: a balancer strategy's name, as the balancer settings list it */
            private fun strategyLabel(strategy: String): String {
                val res = view.resources
                val index = res.getStringArray(R.array.balancer_strategy_value).indexOf(strategy)
                val entries = res.getStringArray(R.array.balancer_strategy_entry)
                return if (index in entries.indices) entries[index] else strategy
            }

            /**
             * round 51: instead of the balancer's details, a warning when it has no member, and
             * while it runs the member with the lowest latency of the latest probe results (the
             * core does not tell which member it picks: 当前 for 最低延迟, which picks that one,
             * 最快 for the other strategies)
             */
            private fun balancerLine(proxyEntity: ProxyEntity, bean: io.nekohasekai.sagernet.fmt.internal.BalancerBean): String? {
                val members = adapter.balancerMembers
                if (!members.containsKey(proxyEntity.id)) return null
                val list = members[proxyEntity.id]
                if (list.isNullOrEmpty()) {
                    val warning = view.context.getString(
                        if (bean.type == io.nekohasekai.sagernet.fmt.internal.BalancerBean.TYPE_GROUP) R.string.balancer_no_match
                        else R.string.balancer_no_member
                    )
                    return proxyEntity.displayType() + " · ⚠ " + warning
                }
                if (!adapter.activeStarted || adapter.activeStartedProfile != proxyEntity.id) return null
                val fastest = BalancerMembers.fastest(list) ?: return null
                return view.context.getString(
                    if (bean.strategy == "leastPing") R.string.balancer_current else R.string.balancer_fastest,
                    fastest.displayName(), fastest.ping,
                )
            }

            /** Round 35: protocol · transport · port (VLESS · REALITY · 443) */
            private fun detailLine(proxyEntity: ProxyEntity): String {
                val bean = proxyEntity.requireBean()
                // round 37: a load balancer says what it balances (it showed only its type and dashes)
                if (bean is io.nekohasekai.sagernet.fmt.internal.BalancerBean) {
                    balancerLine(proxyEntity, bean)?.let { return it }
                    val parts = arrayListOf(proxyEntity.displayType())
                    // round 51: the strategy by its name (最低延迟), not its config value (leastPing)
                    bean.strategy?.takeIf { it.isNotBlank() }?.let { parts.add(strategyLabel(it)) }
                    if (bean.type == io.nekohasekai.sagernet.fmt.internal.BalancerBean.TYPE_GROUP) {
                        // round 38: the group it balances, by name
                        val group = parent?.groupNames?.get(bean.groupId ?: -1L)
                        parts.add(group ?: view.context.getString(R.string.balancer_by_group))
                    } else {
                        parts.add(view.context.getString(R.string.nodes_count, bean.proxies?.size ?: 0))
                    }
                    return parts.joinToString(" · ")
                }
                if (bean is io.nekohasekai.sagernet.fmt.internal.ChainBean) {
                    return proxyEntity.displayType() + " · " + view.context.getString(R.string.nodes_count, bean.proxies?.size ?: 0)
                }
                val parts = arrayListOf(proxyEntity.displayType())
                if (bean is io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean) {
                    when {
                        bean.security.equals("reality", ignoreCase = true) -> parts.add("REALITY")
                        !bean.type.isNullOrBlank() && !bean.type.equals("tcp", ignoreCase = true) -> parts.add(bean.type.uppercase())
                        bean.security.equals("tls", ignoreCase = true) -> parts.add("TLS")
                        else -> parts.add("TCP")
                    }
                }
                bean.serverPort?.takeIf { it > 0 }?.let { parts.add(it.toString()) }
                return parts.joinToString(" · ")
            }

            fun updateState(proxyEntity: ProxyEntity) {
                val parent = parent ?: return

                entity = proxyEntity

                // round 35: the name's own flag, or one added from its region, never both
                profileName.text = RegionBadge.withFlag(proxyEntity.displayName())
                profileType.text = detailLine(proxyEntity)

                var rx = proxyEntity.rx
                var tx = proxyEntity.tx
                proxyEntity.stats?.let { stats ->
                    rx += stats.rxTotal
                    tx += stats.txTotal
                }

                // round 34: ↑ ↓ on the protocol line only when there is traffic, the address line only
                // when 总是显示地址 is on
                showTraffic(tx, rx)
                showAddress(proxyEntity)

                // round 46: only an error has a tooltip (a recycled card dropped the old one)
                androidx.appcompat.widget.TooltipCompat.setTooltipText(profileStatus, if (proxyEntity.status == 2) proxyEntity.error else null)
                when {
                    // round 38: nothing while untested (round 37 wrote 未测, before that a dash)
                    proxyEntity.status <= 0 -> profileStatus.text = ""
                    proxyEntity.status == 1 -> {
                        // round 36: the number in 17sp, a small "ms"
                        profileStatus.text = android.text.SpannableString("${proxyEntity.ping} ms").apply {
                            setSpan(android.text.style.RelativeSizeSpan(0.65f), length - 2, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        profileStatus.setTextColor(
                            (cardColors ?: NodeCardColors(view.context).also { cardColors = it }).latency(proxyEntity.ping)
                        )
                    }
                    proxyEntity.status == 2 -> {
                        // round 37: a short 错误 on the card, the message in the tooltip
                        profileStatus.setText(R.string.latency_error)
                        profileStatus.setTextColor(requireContext().getColour(R.color.material_red_500))
                    }
                    proxyEntity.status == 3 -> {
                        profileStatus.setText(R.string.unavailable)
                        profileStatus.setTextColor(requireContext().getColour(R.color.material_red_500))
                    }
                }

                styleLatency(proxyEntity)
                showStability(proxyEntity)

                profileStatus.isClickable = proxyEntity.status == 3

                if (!parent.select) {
                    val isInsecure = securityAdvisory && proxyEntity.requireBean().isInsecure
                    if (isInsecure) {
                        shareLayer.setBackgroundColor(Color.RED)
                        shareButton.setImageResource(R.drawable.ic_baseline_warning_24)
                        shareButton.setColorFilter(Color.WHITE)
                    } else {
                        shareLayer.setBackgroundColor(Color.TRANSPARENT)
                        shareButton.setImageResource(R.drawable.ic_social_share)
                        shareButton.setColorFilter(Color.GRAY)
                    }
                    shareButton.isVisible = true
                    // two-column card: an insecure profile shows a red ⋮ instead of the red share icon
                    moreButton?.let {
                        if (isInsecure) it.setColorFilter(Color.RED) else it.clearColorFilter()
                    }
                }
            }

            fun onShare(anchor: View) {
                val profile = entity
                if (DataStore.profileSecurityAdvisory && profile.requireBean().isInsecure) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.insecure_warn)
                        .setMessage(R.string.insecure_warning_detail)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            showShare(anchor)
                        }
                        .show()
                } else {
                    showShare(anchor)
                }
            }

            /** Two-column card: ⋮ menu with 编辑 / 分享 / 删除 (same actions as the row buttons). */
            fun showMore(anchor: View) {
                val popup = PopupMenu(requireContext(), anchor)
                popup.menu.add(0, 1, 0, R.string.edit).setIcon(R.drawable.ic_round_edit)
                popup.menu.add(0, 2, 1, R.string.share).setIcon(R.drawable.ic_round_share)
                popup.menu.add(0, 3, 2, R.string.delete).setIcon(R.drawable.ic_round_delete).isEnabled =
                    deleteButton.isEnabled
                // round 35: test this node only
                popup.menu.add(0, 4, 3, R.string.connection_test_url_test).setIcon(R.drawable.ic_round_speed).isEnabled =
                    entity.id !in testingIds
                // round 48: the last 20 URL test results of this node
                popup.menu.add(0, 5, 4, R.string.latency_history).setIcon(R.drawable.ic_round_schedule)
                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> editButton.performClick()
                        2 -> onShare(anchor)
                        3 -> deleteButton.performClick()
                        4 -> parent?.testProfile(entity.id)
                        5 -> showLatencyHistory(entity)
                    }
                    true
                }
                popup.showWithIcons(anchor)
            }

            /** round 48: 测速历史, newest first, with the stability line of the card on top */
            fun showLatencyHistory(profile: ProxyEntity) {
                runOnDefaultDispatcher {
                    val entries = LatencyHistory.entries(profile.groupId, profile.id).take(20)
                    val summary = LatencyHistory.summary(profile.groupId, profile.id)
                    onMainDispatcher {
                        if (!isAdded) return@onMainDispatcher
                        val context = requireContext()
                        val format = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                        val message = if (entries.isEmpty()) {
                            context.getString(R.string.latency_history_empty)
                        } else buildString {
                            if (summary != null) {
                                append(
                                    if (summary.average != null) context.getString(R.string.latency_stability, summary.average, summary.failurePercent)
                                    else context.getString(R.string.latency_stability_failed, summary.failurePercent)
                                )
                                append("\n\n")
                            }
                            for ((index, entry) in entries.withIndex()) {
                                if (index > 0) append('\n')
                                append(format.format(Date(entry.time)))
                                append("    ")
                                append(if (entry.ms > 0) "${entry.ms} ms" else context.getString(R.string.latency_history_failed))
                            }
                        }
                        MaterialAlertDialogBuilder(context)
                            .setTitle(context.getString(R.string.latency_history_title, profile.displayName()))
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            }

            fun showShare(anchor: View) {
                val profile = entity
                val popup = PopupMenu(requireContext(), anchor)
                popup.menuInflater.inflate(R.menu.profile_share_menu, popup.menu)

                if (!profile.hasShareLink() && profile.wgBean == null) {
                    popup.menu.removeItem(R.id.action_qr)
                    popup.menu.removeItem(R.id.action_clipboard)
                }
                if (showBackup && profile.canExportBackup()) {
                    popup.menu.findItem(R.id.action_export_backup).isVisible = true
                }

                popup.setOnMenuItemClickListener(this@ConfigurationHolder)
                popup.showWithIcons(anchor)
            }

            fun updateTraffic(proxyEntity: ProxyEntity) {
                if (parent == null) return
                if (!::entity.isInitialized) return

                entity.stats = proxyEntity.stats

                var rx = proxyEntity.rx
                var tx = proxyEntity.tx

                val stats = proxyEntity.stats
                if (stats != null) {
                    rx += stats.rxTotal
                    tx += stats.txTotal
                }

                showTraffic(tx, rx)
                showAddress(proxyEntity)
                if (proxyEntity.status <= 0) profileStatus.text = "" // round 38: as updateState
                styleLatency(proxyEntity)
            }

            private fun showTraffic(tx: Long, rx: Long) {
                trafficDown.isVisible = false
                // round 36: the total under the latency, with its unit (⇅ 14.5 GB), only when there is some
                // round 38: upload and download apart (↑ 1.2 MB  ↓ 36.7 MB), never one total
                trafficText.text = if (tx + rx == 0L) "" else
                    "↑ " + FormatFileSizeCompat.formatFileSize(view.context, tx, useIECUnit) +
                        "  ↓ " + FormatFileSizeCompat.formatFileSize(view.context, rx, useIECUnit)
                // round 37: the traffic is back on every card (asked for after the 完整方案 build)
                trafficText.isVisible = tx + rx != 0L
                trafficBlock.isGone = true
            }

            private fun showAddress(proxyEntity: ProxyEntity) {
                val parent = parent ?: return
                var address = proxyEntity.displayAddress()
                if (proxyEntity.requireBean().name.isEmpty() || !parent.alwaysShowAddress) {
                    address = ""
                }
                // round 36: the address takes the place of transport · port on the details line
                profileAddress.text = address
                trafficBlock.isGone = true
                profileType.text = if (address.isEmpty()) detailLine(proxyEntity) else proxyEntity.displayType() + " · " + address
                // 完整方案: the grid's 16dp line is protocol · port
                if (columns > 1 && address.isEmpty() && proxyEntity.requireBean() !is io.nekohasekai.sagernet.fmt.internal.InternalBean) {
                    val port = proxyEntity.requireBean().serverPort?.takeIf { it > 0 }
                    profileType.text = if (port == null) proxyEntity.displayType() else proxyEntity.displayType() + " · " + port
                }
                // round 47: the red share / ⋮ icon of an insecure node went with those buttons (round 37);
                // a red ⚠ before the details line warns instead (here, as every refresh rewrites the line)
                if (securityAdvisory && proxyEntity.requireBean().isInsecure) {
                    val details = profileType.text
                    profileType.text = android.text.SpannableStringBuilder("⚠ ").apply {
                        setSpan(
                            android.text.style.ForegroundColorSpan(view.context.getColour(R.color.material_red_500)),
                            0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        append(details)
                    }
                }
            }

            /** one-line traffic for the status pill of a profile that was not tested */
            private fun trafficSummary(tx: Long, rx: Long) = view.context.getString(
                R.string.traffic_summary,
                FormatFileSizeCompat.formatFileSize(view.context, tx, useIECUnit),
                FormatFileSizeCompat.formatFileSize(view.context, rx, useIECUnit)
            )

            fun showCode(link: String) {
                QRCodeDialog(link).showAllowingStateLoss(parentFragmentManager)
            }

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                (activity as MainActivity).snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            override fun onMenuItemClick(item: MenuItem): Boolean {
                try {
                    when (item.itemId) {
                        R.id.action_qr -> {
                            if (entity.wgBean != null) {
                                entity.wgBean?.toConf()?.let { showCode(it) }
                            } else {
                                entity.toLink()?.let { showCode(it) }
                            }
                        }
                        R.id.action_clipboard -> {
                            if (entity.wgBean != null) {
                                entity.wgBean?.toConf()?.let { export(it) }
                            } else {
                                entity.toLink()?.let { export(it) }
                            }
                        }
                        R.id.action_export_config_clipboard -> export(entity.exportConfig().first)
                        R.id.action_export_config_file -> {
                            val cfg = entity.exportConfig()
                            DataStore.serverConfig = cfg.first
                            startFilesForResult(
                                (parentFragment as ConfigurationFragment).exportConfig, cfg.second
                            )
                        }
                        R.id.action_export_backup_clipboard -> export(entity.requireBean().exportBackup())
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    (activity as MainActivity).snackbar(e.readableMessage).show()
                    return true
                }
                return true
            }
        }

        private val editProfileLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == Activity.RESULT_OK) {
                    if (DataStore.currentProfile == DataStore.editingId) {
                        needReload()
                    }
                }
            }

    }

    private val exportConfig = registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
        if (data != null) {
            runOnDefaultDispatcher {
                try {
                    (requireActivity() as MainActivity).contentResolver.openOutputStream(data)!!
                        .bufferedWriter()
                        .use {
                            it.write(DataStore.serverConfig)
                        }
                    onMainDispatcher {
                        snackbar(getString(R.string.action_export_msg)).show()
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    onMainDispatcher {
                        snackbar(e.readableMessage).show()
                    }
                }

            }
        }
    }
}

/**
 * Round 34: the region of a node from its name: a flag emoji at the start, an ISO code standing on its
 * own (HK, US-01, [JP]) or a place name (香港, Tokyo).
 */
/** Round 35: the nodes being tested right now (their cards show a spinner) */
val testingIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

object RegionBadge {
    private val CODES = setOf(
        "HK", "TW", "MO", "CN", "JP", "KR", "SG", "US", "UK", "GB", "DE", "FR", "NL", "CA", "AU", "RU",
        "IN", "TR", "IT", "ES", "SE", "CH", "PL", "BR", "AR", "MX", "TH", "VN", "MY", "PH", "ID", "AE",
        "IE", "FI", "NO", "DK", "AT", "BE", "UA", "IL", "ZA", "NZ", "KZ", "PT", "CZ", "RO", "HU", "LU",
    )
    private val NAMES = listOf(
        "香港" to "HK", "台湾" to "TW", "臺灣" to "TW", "澳门" to "MO", "日本" to "JP", "东京" to "JP",
        "大阪" to "JP", "韩国" to "KR", "首尔" to "KR", "新加坡" to "SG", "狮城" to "SG", "美国" to "US",
        "洛杉矶" to "US", "硅谷" to "US", "英国" to "UK", "伦敦" to "UK", "德国" to "DE", "法国" to "FR",
        "荷兰" to "NL", "加拿大" to "CA", "澳大利亚" to "AU", "澳洲" to "AU", "俄罗斯" to "RU", "印度" to "IN",
        "土耳其" to "TR", "意大利" to "IT", "西班牙" to "ES", "瑞典" to "SE", "瑞士" to "CH", "巴西" to "BR",
        "泰国" to "TH", "越南" to "VN", "马来西亚" to "MY", "菲律宾" to "PH", "印尼" to "ID", "迪拜" to "AE",
        "阿联酋" to "AE", "中国" to "CN",
        "Hong Kong" to "HK", "Taiwan" to "TW", "Japan" to "JP", "Tokyo" to "JP", "Korea" to "KR",
        "Singapore" to "SG", "United States" to "US", "America" to "US", "Germany" to "DE",
        "France" to "FR", "Netherlands" to "NL", "Canada" to "CA", "Australia" to "AU", "Russia" to "RU",
        "India" to "IN", "London" to "UK",
    )
    private val CODE_TOKEN = Regex("(?<![A-Za-z])([A-Z]{2})(?![A-Za-z])")

    /** a flag (two regional indicator letters) at the start of [name] */
    fun flag(name: String): String? {
        val trimmed = name.trimStart()
        if (trimmed.length < 4) return null
        val first = trimmed.codePointAt(0)
        val second = trimmed.codePointAt(Character.charCount(first))
        fun regional(cp: Int) = cp in 0x1F1E6..0x1F1FF
        if (!regional(first) || !regional(second)) return null
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    /** the flag emoji of an ISO code (UK is GB's) */
    fun flagOf(code: String): String {
        val iso = if (code == "UK") "GB" else code
        return iso.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
    }

    /** any flag emoji anywhere in [name] */
    fun hasFlag(name: String): Boolean {
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (cp in 0x1F1E6..0x1F1FF) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /** Round 35: [name] as it is when it has a flag, else with its region's flag in front */
    fun withFlag(name: String): String {
        if (hasFlag(name)) return name
        val code = code(name) ?: return name
        return flagOf(code) + " " + name
    }

    fun code(name: String): String? {
        for ((place, code) in NAMES) if (name.contains(place, ignoreCase = true)) return code
        CODE_TOKEN.findAll(name).forEach { match ->
            val code = match.groupValues[1]
            if (code in CODES) return code
        }
        return null
    }
}

/** Node card colors (round 13, Re-NekoBox / Material 3 look), resolved from the theme once. */
class NodeCardColors(context: android.content.Context) {
    // round 17 (卡片不透明度): see-through cards while a dynamic background is shown
    val fill = Appearance.cardColor(
        context, context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)
    )
    val selectedFill = Appearance.cardColor(
        context, context.getColorAttr(com.google.android.material.R.attr.colorPrimaryContainer)
    )

    // round 14, Re-NekoBox pill badges
    val name = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
    val selectedName = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimaryContainer)
    // round 34 (统一玻璃): protocol and latency badges are one kind, the role color at 12-14 % with
    // the role color as text, so they sit on glass cards without an opaque block
    val pillText = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
    val pillFill = io.nekohasekai.sagernet.ui.appearance.Glass.tint(pillText, 12)
    private val primary = context.getColorAttr(R.attr.primaryOrTextPrimary)
    val selectedPillFill = io.nekohasekai.sagernet.ui.appearance.Glass.tint(primary, 14)
    // round 34: the round region badge, primary 12 % with primary text
    val badgeFill = io.nekohasekai.sagernet.ui.appearance.Glass.tint(primary, 12)
    val badgeText = primary
    // round 35: the selected card's 1.5dp primary outline
    val selectedOutline = primary
    val selectedOutlineWidth = (1.5f * context.resources.displayMetrics.density).toInt().coerceAtLeast(2)
    // round 34: the highlight outline of every glass surface (the XML stroke was cleared in code)
    val outline = io.nekohasekai.sagernet.ui.appearance.Glass.highlight(context)
    val outlineWidth = io.nekohasekai.sagernet.ui.appearance.Glass.strokeWidth(context).toInt().coerceAtLeast(1)
    val selectedPillText = primary
    val error = context.getColorAttr(androidx.appcompat.R.attr.colorError)
    val errorContainer = context.getColorAttr(com.google.android.material.R.attr.colorErrorContainer)
    val onErrorContainer = context.getColorAttr(com.google.android.material.R.attr.colorOnErrorContainer)
    // Round 28: latency tiers of the colour theme; 不可用 / errors stay upstream's material_red_500
    private val latencyColors = LatencyColors(context)
    fun latency(ping: Int) = latencyColors.of(ping)
    val unavailable = context.getColour(R.color.material_red_500)
    // round 51: the theme's secondary text color (android:textColorSecondary is lighter in some themes)
    val secondaryText = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
}

/**
 * Round 28: latency tier colours of the current colour theme (theme attrs latencyFastColor /
 * latencyMediumColor / latencySlowColor, values in colors_latency.xml, day and night sets): fast under
 * 200 ms, medium 200-499 ms, slow from 500 ms. 动态取色 (Material You) has the neutral set, tinted
 * towards the wallpaper's primary here.
 */
class LatencyColors(context: android.content.Context) {
    private val dynamic = io.nekohasekai.sagernet.utils.Theme.currentTheme() == io.nekohasekai.sagernet.utils.Theme.DYNAMIC
    private fun resolve(context: android.content.Context, attr: Int, fallback: Int): Int {
        val value = android.util.TypedValue()
        val color = if (context.theme.resolveAttribute(attr, value, true)) context.getColorAttr(attr)
        else context.getColour(fallback)
        return if (dynamic) com.google.android.material.color.MaterialColors.harmonizeWithPrimary(context, color) else color
    }
    private val fast = resolve(context, R.attr.latencyFastColor, R.color.latency_default_fast)
    private val medium = resolve(context, R.attr.latencyMediumColor, R.color.latency_default_medium)
    private val slow = resolve(context, R.attr.latencySlowColor, R.color.latency_default_slow)

    fun of(ping: Int) = when {
        ping < 200 -> fast
        ping < 500 -> medium
        else -> slow
    }
}
