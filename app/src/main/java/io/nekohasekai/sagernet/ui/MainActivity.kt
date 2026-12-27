/******************************************************************************
 *                                                                            *
 * Copyright (C) 2021 by nekohasekai <contact-sagernet@sekai.icu>             *
 * Copyright (C) 2021 by Max Lv <max.c.lv@gmail.com>                          *
 * Copyright (C) 2021 by Mygod Studio <contact-shadowsocks-android@mygod.be>  *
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

import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.provider.Settings
import android.text.util.Linkify
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.IdRes
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.setPadding
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.widget.AeriWidget
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.aidl.AppStats
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.TrafficStats
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutMainBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.Alerts
import io.nekohasekai.sagernet.fmt.PluginEntry
import io.nekohasekai.sagernet.group.GroupInterfaceAdapter
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.PackageCache
import io.noties.markwon.Markwon
import libexclavecore.Libexclavecore

class MainActivity : ThemedActivity(),
    SagerConnection.Callback,
    OnPreferenceDataStoreChangeListener {

    lateinit var binding: LayoutMainBinding

    val userInterface by lazy { GroupInterfaceAdapter(this) }

    /**
     * Round 35: back on a page opened from 我的 (设置, 日志, 流量, 工具, 关于) returns to 我的; on 分组 /
     * 路由 / 我的 it returns to 节点; only 节点 leaves the app.
     */
    override val onBackPressedCallback = object : OnBackPressedCallback(enabled = false) {
        override fun handleOnBackPressed() {
            // round 46: after a recreate currentPage is null; the page on screen is the one shown
            val shown = currentPage ?: supportFragmentManager.fragments.lastOrNull {
                it.id == R.id.fragment_holder && it.isAdded && !it.isHidden && !it.isRemoving
            }
            displayFragmentWithId(if (shown != null && isSubPage(shown)) R.id.nav_me else R.id.nav_configuration)
        }
    }

    /** round 35: a page reached from 我的, with a back arrow instead of a bottom tab of its own */
    fun isSubPage(fragment: Fragment) = fragment is SettingsFragment || fragment is LogcatFragment ||
        fragment is TrafficFragment || fragment is ToolsFragment || fragment is AboutFragment

    /**
     * Round 22: back on any page other than 配置 returns to 配置 (Re-NekoBox); only 配置 leaves the
     * app. Worked out from the pages actually shown instead of each page switching the callback:
     * after the screen was recreated (a 配色方案 / 夜间模式 change) the kept, hidden 配置 page switched
     * it off again while 设置 was shown, so back closed the app.
     */
    fun updatePageBack() {
        val shown = supportFragmentManager.fragments.filter {
            it.id == R.id.fragment_holder && it.isAdded && !it.isRemoving && !it.isHidden
        }
        if (shown.isEmpty()) return
        onBackPressedCallback.isEnabled = shown.none { it is ConfigurationFragment }
    }

    private val pageLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
            if (f.id == R.id.fragment_holder) updatePageBack()
        }

        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
            if (f.id == R.id.fragment_holder) updatePageBack()
        }

        override fun onFragmentDestroyed(fm: FragmentManager, f: Fragment) {
            if (f.id == R.id.fragment_holder) updatePageBack()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        runOnDefaultDispatcher {
            SagerNet.setDynamicShortcuts(this@MainActivity, DataStore.disableToggleShortcut)
        }

        binding = LayoutMainBinding.inflate(layoutInflater)
        // Round 15: one connection dock (StatsBar) for both FAB styles: the round connect button is a
        // child of the floating pill (layout_main.xml). The style still decides the progress ring
        // (SagerNet style), see ServiceButton.
        binding.fab.initProgress(binding.fabProgress)
        // round 35: bottom navigation (节点 / 分组 / 路由 / 我的) instead of the drawer
        setupBottomNavigation()
        // every child gets the window insets (a FrameLayout stops at the first child consuming them
        // before Android 11): the pages, the dock and the bottom navigation all pad for the bars
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val group = root as android.view.ViewGroup
            for (i in 0 until group.childCount) ViewCompat.dispatchApplyWindowInsets(group.getChildAt(i), insets)
            WindowInsetsCompat.CONSUMED
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(pageLifecycleCallbacks, false)
        if (savedInstanceState == null) {
            displayFragmentWithId(R.id.nav_configuration)
            prepareTabs() // round 55
        } else {
            // round 35: the restored page marks its tab
            binding.root.post { if (!isFinishing && !isDestroyed) syncBottomNavigation() }
            prepareTabs() // round 55
        }

        binding.fab.setOnClickListener {
            io.nekohasekai.sagernet.ui.appearance.Appearance.haptic(it) // round 16: 触感反馈
            if (state.canStop) SagerNet.stopService() else connect.launch(
                null
            )
        }
        // round 36: no "点击此处测试连接" on the status any more; 测速 is the top bar button

        setContentView(binding.root)

        changeState(BaseService.State.Idle)
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)

        if (intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        runOnMainDispatcher {
            fun getLicenseKeyName(only: Boolean): String {
                return if (only) "gplv3OnlyAccepted" else "gplv3OrLaterAccepted"
            }
            val only = Libexclavecore.buildWithClash()
            if (DataStore.configurationStore.getBoolean(getLicenseKeyName(only)) != true) {
                DataStore.configurationStore.putBoolean(getLicenseKeyName(only), true)
                DataStore.configurationStore.remove(getLicenseKeyName(!only))
                MaterialAlertDialogBuilder(this@MainActivity).apply {
                    setTitle(R.string.license)
                    setView(
                        TextView(this@MainActivity).apply {
                            setPadding(dp2px(16))
                            text = getString(if (only) {
                                R.string.license_gpl_v3_only
                            } else {
                                R.string.license_gpl_v3_or_later
                            })
                            setTextIsSelectable(true)
                            Linkify.addLinks(this, Linkify.EMAIL_ADDRESSES or Linkify.WEB_URLS)
                        }
                    )
                    setPositiveButton(android.R.string.ok) { _, _ ->
                        requestPermissions()
                    }
                    setOnCancelListener { _ ->
                        requestPermissions()
                    }
                }.show()
            } else {
                requestPermissions()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val uri = intent.data ?: return

        runOnDefaultDispatcher {
            if (uri.scheme == "exclave" && uri.host == "subscription") {
                uri.getQueryParameter("url")?.let {
                    importSubscription(it)
                }
            } else {
                importProfile(uri)
            }
        }
    }

    private fun requestPermissions() {
        if (!DataStore.getInstalledPackagesInited) {
            // For bullshit Chinese OEMs
            DataStore.getInstalledPackagesInited = true
            runOnDefaultDispatcher {
                PackageCache.register()
            }
        }
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!DataStore.postNotificationsPermissionRequested) {
                DataStore.postNotificationsPermissionRequested = true
                if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            if (!DataStore.accessLocalNetworkPermissionRequested) {
                DataStore.accessLocalNetworkPermissionRequested = true
                if (app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
                    permissions.add(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }
            }
        }
        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this@MainActivity, permissions.toTypedArray(), 0)
        }
    }

    fun urlTest(): Int {
        if (state != BaseService.State.Connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    suspend fun importSubscription(uri: String) {
        val group = ProxyGroup(type = GroupType.SUBSCRIPTION).apply {
            subscription = SubscriptionBean().apply {
                link = uri
                name = getString(R.string.subscription)
            }
        }

        onMainDispatcher {

            displayFragmentWithId(R.id.nav_group)

            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, uri))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

        }

    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        GroupManager.createGroup(subscription)
        // GroupUpdater.startUpdate(subscription, true)
    }

    suspend fun importProfile(uri: Uri) {
        val profile = try {
            parseShareLinks(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()

        ProfileManager.createProfile(targetId, profile)

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)

            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }

        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, profileName, getString(pluginEntity.nameId)
                )
            ).show()
    }

    /** Round 35: the bottom navigation: a tap shows the tab's page, a second tap on 节点 does nothing */
    private fun setupBottomNavigation() {
        val nav = binding.bottomNav
        nav.setOnItemSelectedListener { item ->
            io.nekohasekai.sagernet.ui.appearance.Appearance.haptic(nav)
            displayFragmentWithId(item.itemId)
            true
        }
        nav.setOnItemReselectedListener { item ->
            // 我的 shown again from a page opened there (设置, 日志 ...)
            val page = currentPage
            if (item.itemId == R.id.nav_me && page != null && isSubPage(page)) displayFragmentWithId(R.id.nav_me)
        }
        // glass: the card alpha of the screen, a highlight line on top, rounded top corners
        nav.post {
            val surface = getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)
            nav.background = com.google.android.material.shape.MaterialShapeDrawable(
                com.google.android.material.shape.ShapeAppearanceModel.builder()
                    .setTopLeftCornerSize(io.nekohasekai.sagernet.ui.appearance.Glass.RADIUS_LARGE * resources.displayMetrics.density)
                    .setTopRightCornerSize(io.nekohasekai.sagernet.ui.appearance.Glass.RADIUS_LARGE * resources.displayMetrics.density)
                    .build()
            ).apply {
                fillColor = android.content.res.ColorStateList.valueOf(
                    io.nekohasekai.sagernet.ui.appearance.Glass.chrome(this@MainActivity, surface)
                )
                setStroke(
                    io.nekohasekai.sagernet.ui.appearance.Glass.strokeWidth(this@MainActivity),
                    io.nekohasekai.sagernet.ui.appearance.Glass.highlight(this@MainActivity),
                )
            }
        }
    }

    /** the tab of the page on screen (pages opened from 我的 keep 我的 marked) */
    private fun syncBottomNavigation(animate: Boolean = false) {
        val page = shownPage()
        val id = when (page) {
            is ConfigurationFragment, null -> R.id.nav_configuration
            is GroupFragment -> R.id.nav_group
            is RouteFragment -> R.id.nav_route
            else -> R.id.nav_me
        }
        binding.bottomNav.menu.findItem(id)?.isChecked = true
        // the connect area belongs to 节点 only (also for a page restored after a recreate)
        binding.stats.isVisible = id == R.id.nav_configuration
        // round 42: 个性背景's 显示页面 and the page mask of the pages opened from 我的
        showWallpaperOn(wallpaperPage, animate)
    }

    override val wallpaperPage: io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page
        get() {
            val page = shownPage()
            return when (page) {
                is ConfigurationFragment, null -> io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page.NODES
                is GroupFragment -> io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page.GROUPS
                is RouteFragment -> io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page.ROUTE
                is MeFragment -> io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page.ME
                else -> io.nekohasekai.sagernet.ui.appearance.Wallpaper.Page.OTHER
            }
        }

    /**
     * Round 17: the 配置 page is kept (hidden) while another page is shown, so coming back to it is
     * instant instead of rebuilding the group pager and every node card. Round 55: so are the other
     * three tabs (分组 / 路由 / 我的): a tab switch shows and hides kept pages instead of replacing them
     * with a new page that loaded its list from the database after its first frame (the empty or
     * half drawn page seen for a moment on every tab switch). Pages opened from 我的 are still
     * replaced.
     */
    private var currentPage: Fragment? = null

    /** the settings shown on the node cards: a kept 配置 page built with other values is rebuilt */
    private fun configurationDisplaySettings() = listOf(
        DataStore.alwaysShowAddress,
        DataStore.enableProfileBackup,
        DataStore.useIECUnit,
        DataStore.profileSecurityAdvisory,
    ).joinToString(",")

    private fun keptConfiguration(): ConfigurationFragment? = keptTab(TAG_CONFIGURATION) as? ConfigurationFragment

    /** round 55: the kept page of a tab, by its tag */
    private fun keptTab(tag: String): Fragment? {
        val fragment = supportFragmentManager.findFragmentByTag(tag)
        return fragment?.takeIf { it.isAdded && !it.isRemoving }
    }

    /** round 55: the tag a tab page is kept under, null for the pages opened from 我的 */
    private fun tabTag(fragment: Fragment): String? = when (fragment) {
        is ConfigurationFragment -> TAG_CONFIGURATION
        is GroupFragment -> TAG_GROUP
        is RouteFragment -> TAG_ROUTE
        is MeFragment -> TAG_ME
        else -> null
    }

    /** the page on screen in the holder */
    private fun shownPage(): Fragment? = currentPage?.takeIf { it.isAdded && !it.isRemoving && !it.isHidden }
        ?: supportFragmentManager.fragments.lastOrNull {
            it.id == R.id.fragment_holder && it.isAdded && !it.isHidden && !it.isRemoving
        }

    fun displayFragment(fragment: ToolbarFragment) = showPage(fragment)

    /**
     * Round 55: shows [fragment] in the holder: the other kept tabs are hidden, any other page is
     * removed (also an outdated instance of the same tab). One short fade for every page change
     * (tabs and the pages of 我的) instead of a cut to a page that is still empty.
     */
    private fun showPage(fragment: Fragment) {
        // round 36: finish whatever page change is still queued first
        runPendingPages()
        val tag = tabTag(fragment)
        val shown = shownPage()
        // round 35: the connect area belongs to 节点 only
        binding.stats.isVisible = fragment is ConfigurationFragment
        if (fragment is ConfigurationFragment && shown !is ConfigurationFragment) binding.stats.slideIn()
        if (shown === fragment && fragment.isAdded) {
            currentPage = fragment
            onBackPressedCallback.isEnabled = fragment !is ConfigurationFragment
            syncBottomNavigation()
            return
        }
        val transaction = supportFragmentManager.beginTransaction()
        if (shown != null) transaction.setCustomAnimations(R.anim.page_enter, R.anim.page_exit)
        val pages = supportFragmentManager.fragments.filter { it.id == R.id.fragment_holder }.toMutableList()
        currentPage?.let { if (it !in pages) pages.add(it) }
        for (page in pages) {
            if (page === fragment || page.isRemoving) continue
            val pageTag = page.tag
            if (pageTag != null && pageTag in TAB_TAGS && pageTag != tag) {
                if (!page.isHidden) transaction.hide(page)
            } else {
                transaction.remove(page)
            }
        }
        if (fragment.isAdded) {
            transaction.show(fragment)
        } else {
            transaction.add(R.id.fragment_holder, fragment, tag)
        }
        currentPage = fragment
        // round 36: at once, so a second tab tap before the first page was added cannot leave two
        // pages showing over each other (the ghosting seen when switching tabs quickly)
        commitPage(transaction)
        onBackPressedCallback.isEnabled = fragment !is ConfigurationFragment // round 22
        syncBottomNavigation(animate = shown != null)
    }

    /** round 55: the kept page of a tab, or a new one when there is none yet */
    private fun showTab(tag: String, create: () -> Fragment) {
        showPage(keptTab(tag) ?: create())
    }

    /**
     * Round 55: builds the tabs not visited yet (分组 / 路由 / 我的) hidden, once the screen is idle
     * after its first page, so their lists are loaded before their first visit too.
     */
    private fun prepareTabs() {
        android.os.Looper.myQueue().addIdleHandler {
            if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return@addIdleHandler false
            val missing = listOf(
                TAG_GROUP to { GroupFragment() },
                TAG_ROUTE to { RouteFragment() },
                TAG_ME to { MeFragment() },
            ).filter { (tag, _) -> supportFragmentManager.findFragmentByTag(tag) == null }
            if (missing.isEmpty()) return@addIdleHandler false
            val transaction = supportFragmentManager.beginTransaction()
            for ((tag, create) in missing) {
                val fragment = create()
                transaction.add(R.id.fragment_holder, fragment, tag)
                transaction.hide(fragment)
            }
            transaction.setReorderingAllowed(true)
            transaction.commitAllowingStateLoss()
            false
        }
    }

    /** round 36: runs the queued page changes, unless the fragment manager is busy right now */
    private fun runPendingPages() {
        try {
            supportFragmentManager.executePendingTransactions()
        } catch (ignored: IllegalStateException) {
        }
    }

    /**
     * Round 36: a page change at once (a second tab tap before the first page was added left two
     * pages showing over each other); queued as before when the fragment manager is busy.
     */
    private fun commitPage(transaction: FragmentTransaction) {
        transaction.setReorderingAllowed(true)
        try {
            transaction.commitNowAllowingStateLoss()
        } catch (ignored: IllegalStateException) {
            transaction.commitAllowingStateLoss()
        }
    }

    /** round 17: shows the kept 配置 page again, or builds it when there is none (or it is outdated) */
    private fun displayConfiguration() {
        runPendingPages()
        val kept = keptConfiguration()
        if (kept == null || kept.displaySettings != configurationDisplaySettings()) {
            displayFragment(ConfigurationFragment().apply {
                arguments = Bundle().apply {
                    putString(ConfigurationFragment.ARG_DISPLAY_SETTINGS, configurationDisplaySettings())
                }
            })
            return
        }
        showPage(kept)
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        when (id) {
            R.id.nav_configuration -> {
                displayConfiguration()
                connection.bandwidthTimeout = connection.bandwidthTimeout
            }
            R.id.nav_group -> showTab(TAG_GROUP) { GroupFragment() }
            R.id.nav_route -> showTab(TAG_ROUTE) { RouteFragment() }
            R.id.nav_settings -> displayFragment(SettingsFragment())
            R.id.nav_traffic -> {
                displayFragment(TrafficFragment())
                connection.trafficTimeout = connection.trafficTimeout
            }
            R.id.nav_tools -> displayFragment(ToolsFragment())
            R.id.nav_logcat -> displayFragment(LogcatFragment())
            R.id.nav_about -> displayFragment(AboutFragment())
            R.id.nav_me -> showTab(TAG_ME) { MeFragment() }
            else -> return false
        }
        syncBottomNavigation()
        return true
    }

    /** Round 35: the settings on one of their sub pages (rows of 我的) */
    fun openSettingsPage(page: String) {
        displayFragment(SettingsFragment.newInstance(page))
        syncBottomNavigation()
    }

    /** Round 35: 节点 with [groupId]'s nodes (a tap on a group card) */
    fun showGroup(groupId: Long) {
        DataStore.selectedGroup = groupId
        displayFragmentWithId(R.id.nav_configuration)
        binding.root.post { keptConfiguration()?.selectGroup(groupId) }
    }

    /** @param message shown instead of the generic reload hint, e.g. "已创建 2 条路由" */
    fun ruleCreated(message: String? = null) {
        // Round 27: goes through displayFragmentWithId like a drawer pick. A plain replace() left
        // currentPage pointing at the removed page and also dropped the kept, hidden 配置 page.
        displayFragmentWithId(R.id.nav_route)
        if (SagerNet.started) {
            snackbar(message ?: getString(R.string.restart)).setAction(R.string.apply_now) {
                SagerNet.reloadService()
            }.show()
        } else if (message != null) {
            snackbar(message).show()
        }
    }

    var state = BaseService.State.Idle

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
    ) {
        val started = state == BaseService.State.Connected

        // round 21: the 流量 page re-checks its empty-page text (it said 应用流量统计已禁用 while the
        // service was not bound yet, e.g. in a new MIUI small window) and drops a stopped session's stats
        trafficFragment()?.serviceStateChanged(started)

        binding.fab.changeState(state, this.state, animate)
        binding.stats.changeState(state)
        if (msg != null) snackbar(msg).show()
        this.state = state

        when (state) {
            BaseService.State.Connected, BaseService.State.Stopped -> {
                runOnDefaultDispatcher {
                    // refresh view
                    ProfileManager.postUpdate(DataStore.currentProfile)
                }
            }
            else -> {}
        }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            anchorView = if (binding.stats.isVisible) binding.stats else binding.bottomNav
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        binding.stats.setProfileName(profileName) // round 34: the node next to 已连接
        changeState(state, msg, true)

        // round 55: the kept 节点 page (the last added page of the holder may be another kept tab)
        keptConfiguration()?.refreshAllSelections()
    }

    /**
     * Round 21: the 流量 page wherever it is in the holder (findFragmentById returned the last added
     * page, which is not always the shown one, e.g. after the kept 配置 page was rebuilt).
     */
    private fun trafficFragment(): TrafficFragment? = supportFragmentManager.fragments
        .firstOrNull { it is TrafficFragment && it.isAdded && !it.isRemoving } as? TrafficFragment

    // called on a binder thread: the fragment manager is read on the main thread
    override fun statsUpdated(stats: List<AppStats>) {
        runOnMainDispatcher {
            if (isDestroyed) return@runOnMainDispatcher
            trafficFragment()?.emitStats(stats, fromService = true)
        }
    }

    override fun routeAlert(type: Int, routeName: String) {
        val markwon = Markwon.create(this)
        when (type) {
            Alerts.ROUTE_ALERT_NOT_VPN -> {
                val message = markwon.toMarkdown(getString(R.string.route_need_vpn, routeName))
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            Alerts.ROUTE_ALERT_NEED_COARSE_LOCATION_ACCESS -> {
                val message = markwon.toMarkdown(getString(R.string.route_need_coarse_location, routeName))
                MaterialAlertDialogBuilder(this).setTitle(R.string.missing_permission)
                    .setMessage(message)
                    .setNeutralButton(R.string.open_settings) { _, _ ->
                        try {
                            startActivity(Intent().apply {
                                action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                data = Uri.fromParts(
                                    "package", packageName, null
                                )
                            })
                        } catch (e: Exception) {
                            snackbar(e.readableMessage).show()
                        }
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            Alerts.ROUTE_ALERT_NEED_FINE_LOCATION_ACCESS -> {
                val message = markwon.toMarkdown(getString(R.string.route_need_fine_location, routeName))
                MaterialAlertDialogBuilder(this).setTitle(R.string.missing_permission)
                    .setMessage(message)
                    .setNeutralButton(R.string.open_settings) { _, _ ->
                        try {
                            startActivity(Intent().apply {
                                action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                data = Uri.fromParts(
                                    "package", packageName, null
                                )
                            })
                        } catch (e: Exception) {
                            snackbar(e.readableMessage).show()
                        }
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            Alerts.ROUTE_ALERT_NEED_BACKGROUND_LOCATION_ACCESS -> {
                val message = markwon.toMarkdown(getString(R.string.route_need_background_location, routeName))
                MaterialAlertDialogBuilder(this).setTitle(R.string.missing_permission)
                    .setMessage(message)
                    .setNeutralButton(R.string.open_settings) { _, _ ->
                        try {
                            startActivity(Intent().apply {
                                action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                data = Uri.fromParts(
                                    "package", packageName, null
                                )
                            })
                        } catch (e: Exception) {
                            snackbar(e.readableMessage).show()
                        }
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            Alerts.ROUTE_ALERT_LOCATION_DISABLED -> {
                val message = markwon.toMarkdown(getString(R.string.route_need_location_enabled, routeName))
                MaterialAlertDialogBuilder(this).setTitle(R.string.location_disabled)
                    .setMessage(message)
                    .setNeutralButton(R.string.open_settings) { _, _ ->
                        try {
                            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        } catch (e: Exception) {
                            snackbar(e.readableMessage).show()
                        }
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            Alerts.ROUTE_ALERT_ALL_PACKAGES_UNINSTALLED -> {
                val message = markwon.toMarkdown("Ignored $routeName because all packages are uninstalled.")
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            Alerts.ROUTE_ALERT_RULE_SET_UNAVAILABLE -> {
                Toast.makeText(this, getString(R.string.route_rule_set_unavailable, routeName), Toast.LENGTH_LONG).show()
            }
            Alerts.ROUTE_ALERT_OUTBOUND_MISSING -> {
                Toast.makeText(this, getString(R.string.route_outbound_missing, routeName), Toast.LENGTH_LONG).show()
            }
        }
    }

    val connection = SagerConnection(true)
    override fun onServiceConnected(service: ISagerNetService) = changeState(try {
        BaseService.State.entries[service.state].also {
            SagerNet.started = it.canStop
            // round 34: the state found on binding (a recreated screen keeps its quiet background)
            io.nekohasekai.sagernet.ui.appearance.ConnectionQuiet.update(it == BaseService.State.Connected)
        }
    } catch (_: RemoteException) {
        BaseService.State.Idle
    })

    override fun onServiceDisconnected() = changeState(BaseService.State.Idle)
    override fun onBinderDied() {
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    override fun trafficUpdated(profileId: Long, stats: TrafficStats, isCurrent: Boolean) {
        if (profileId == 0L) return

        if (isCurrent) binding.stats.updateTraffic(
            stats.txRateProxy, stats.rxRateProxy
        )

        runOnDefaultDispatcher {
            ProfileManager.postTrafficUpdated(profileId, stats)
        }
    }

    override fun profilePersisted(profileId: Long) {
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(profileId)
        }
    }

    override fun observatoryResultsUpdated(groupId: Long) {
        runOnDefaultDispatcher {
            GroupManager.postReload(groupId)
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        when (key) {
            Key.SERVICE_MODE -> onBinderDied()
            // round 48: 桌面小组件 shows the selected node
            Key.PROFILE_ID -> AeriWidget.requestUpdate(this)
            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                if (state.canStop) {
                    snackbar(getString(R.string.restart)).setAction(R.string.apply) {
                        SagerNet.reloadService()
                    }.show()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        connection.bandwidthTimeout = 1000
        GroupManager.userInterface = userInterface
    }

    override fun onStop() {
        connection.bandwidthTimeout = 0
        GroupManager.userInterface = null
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (super.onKeyDown(keyCode, event)) return true

        val fragment = shownPage() as? ToolbarFragment // round 55: the page on screen, not the last added
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

}
private const val TAG_CONFIGURATION = "configuration"
private const val TAG_GROUP = "tab_group"
private const val TAG_ROUTE = "tab_route"
private const val TAG_ME = "tab_me"
private val TAB_TAGS = setOf(TAG_CONFIGURATION, TAG_GROUP, TAG_ROUTE, TAG_ME)
