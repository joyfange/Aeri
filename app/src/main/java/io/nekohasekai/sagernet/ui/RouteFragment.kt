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

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ItemTouchHelper
import io.nekohasekai.sagernet.widget.HapticItemTouchCallback
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import android.widget.LinearLayout
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutEmptyRouteBinding
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.databinding.LayoutRouteTestBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.RouteMode
import com.google.android.material.card.MaterialCardView

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    lateinit var undoManager: UndoSnackbarManager<RuleEntity>

    /**
     * Round 35: 规则 / 全局 / 直连 as three independent chips at the top (the 路由模式 setting): the
     * selected one primary with onPrimary text, the others glass with the highlight outline. A
     * change reloads a running service.
     */
    private fun setupRouteModes(container: LinearLayout) {
        val context = container.context
        val density = resources.displayMetrics.density
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val onPrimary = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val surface = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)
        val modes = listOf(
            RouteMode.RULE to R.string.route_mode_rule,
            RouteMode.GLOBAL to R.string.route_mode_global,
            RouteMode.DIRECT to R.string.route_mode_direct,
        )
        val chips = ArrayList<com.google.android.material.button.MaterialButton>()
        fun paint() {
            val current = DataStore.routeMode
            chips.forEachIndexed { index, chip ->
                val selected = modes[index].first == current
                chip.isChecked = selected
                chip.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    if (selected) primary else Glass.fill(context, surface)
                )
                chip.setTextColor(if (selected) onPrimary else onSurfaceVariant)
                chip.strokeColor = android.content.res.ColorStateList.valueOf(
                    if (selected) android.graphics.Color.TRANSPARENT else Glass.highlight(context)
                )
            }
        }
        modes.forEachIndexed { index, (mode, title) ->
            val chip = com.google.android.material.button.MaterialButton(
                context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                setText(title)
                isCheckable = true
                minHeight = (48 * density).toInt()
                insetTop = (4 * density).toInt()
                insetBottom = (4 * density).toInt()
                strokeWidth = Glass.strokeWidth(context).toInt().coerceAtLeast(1)
                setOnClickListener {
                    Appearance.haptic(it)
                    if (DataStore.routeMode != mode) {
                        DataStore.routeMode = mode
                        needReload()
                    }
                    paint()
                }
            }
            chips.add(chip)
            container.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = (8 * density).toInt()
            })
        }
        paint()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        toolbar.setTitle(R.string.menu_route)
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.setOnMenuItemClickListener(this)

        ruleListView = view.findViewById(R.id.route_list)
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ViewCompat.setOnApplyWindowInsetsListener(ruleListView) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(
                left = bars.left,
                right = bars.right,
                bottom = bars.bottom + bottomReserve(),
            )
            insets
        }

        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        setupInvalidBanner(view.findViewById(R.id.route_invalid_banner))
        // round 35: independent glass rule cards
        setupRouteModes(view.findViewById(R.id.route_modes))
        undoManager = UndoSnackbarManager(requireActivity() as ThemedActivity, ruleAdapter)

        ItemTouchHelper(object : HapticItemTouchCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.adapterPosition
                ruleAdapter.remove(index)
                undoManager.remove(index to (viewHolder as RuleAdapter.RuleHolder).rule)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return if (target is RuleAdapter.DocumentHolder) {
                    false
                } else {
                    ruleAdapter.move(viewHolder.adapterPosition, target.adapterPosition)
                    true
                }
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                ruleAdapter.commitMove()
            }
        }).attachToRecyclerView(ruleListView)

        (requireActivity() as? MainActivity)?.onBackPressedCallback?.isEnabled = true
    }

    /**
     * round 52: 出站已失效 — rules whose outbound is a profile that no longer exists (deleted, or
     * renamed away by a subscription refresh) are skipped when the config is built. A one-line banner
     * counts them; it follows every change of the list, and a tap scrolls to the first one.
     */
    private fun setupInvalidBanner(banner: android.widget.TextView) {
        val context = banner.context
        banner.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Glass.RADIUS_SMALL * resources.displayMetrics.density
            setColor(Glass.tint(context.getColorAttr(androidx.appcompat.R.attr.colorError), 14))
        }
        var firstInvalid = -1L
        banner.setOnClickListener {
            val index = ruleAdapter.ruleList.indexOfFirst { it.id == firstInvalid }
            if (index >= 0) ruleListView.smoothScrollToPosition(index + 1)
        }
        fun update() {
            val rules = ruleAdapter.ruleList.toList()
            runOnDefaultDispatcher {
                val invalid = rules.filter { it.hasInvalidOutbound() }
                onMainDispatcher {
                    if (!isAdded || view == null) return@onMainDispatcher
                    firstInvalid = invalid.firstOrNull()?.id ?: -1L
                    banner.isVisible = invalid.isNotEmpty()
                    if (invalid.isNotEmpty()) {
                        banner.text = resources.getQuantityString(R.plurals.route_invalid_banner, invalid.size, invalid.size)
                    }
                }
            }
        }
        ruleAdapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = update()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = update()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = update()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = update()
        })
    }

    override fun onResume() {
        super.onResume()
        // round 52: a profile may have been deleted on another page: rebind the warnings
        if (::ruleAdapter.isInitialized && ruleAdapter.ruleList.isNotEmpty()) {
            ruleAdapter.notifyItemRangeChanged(1, ruleAdapter.ruleList.size)
        }
    }

    /**
     * Round 55: MainActivity keeps this page (hidden) while another tab is shown: a pending swipe
     * delete is committed when it is left, the warnings are rebound when it is shown again.
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            if (::undoManager.isInitialized) undoManager.flush()
        } else if (::ruleAdapter.isInitialized && ruleAdapter.ruleList.isNotEmpty()) {
            // a payload: rebound in place, without the change cross-fade
            ruleAdapter.notifyItemRangeChanged(1, ruleAdapter.ruleList.size, "refresh")
        }
    }

    override fun onDestroy() {
        if (::ruleAdapter.isInitialized) {
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroy()
    }

    @SuppressLint("CheckResult")
    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java))
            }
            R.id.action_rule_presets -> showRulePresets()
            R.id.action_route_test -> showRouteTest()
            R.id.action_disable_all -> {
                runOnDefaultDispatcher {
                    SagerDatabase.rulesDao.enableAll(enabled = false)
                    ruleAdapter.reload()
                    onMainDispatcher {
                        needReload()
                    }
                }
            }
            R.id.action_enable_all -> {
                runOnDefaultDispatcher {
                    SagerDatabase.rulesDao.enableAll()
                    ruleAdapter.reload()
                    onMainDispatcher {
                        needReload()
                    }
                }
            }
            R.id.action_import -> {
                val text = SagerNet.getClipboardText()
                if (text.isEmpty()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else {
                    runOnDefaultDispatcher {
                        try {
                            val rawRules = parseJson(text).asJsonArray
                            val rules = mutableListOf<RuleEntity>()
                            for ((i, rawRule) in rawRules.withIndex()) {
                                rawRule as JsonObject
                                rules.add(RuleEntity().apply {
                                    userOrder = (i + 1).toLong()
                                    rawRule.get("locked")?.takeIf { !it.isJsonNull }?.asString
                                    name = rawRule.get("remarks")?.takeIf { !it.isJsonNull }?.asString ?: ""
                                    enabled = rawRule.get("enabled")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
                                    outbound = when (rawRule.get("outboundTag")?.takeIf { !it.isJsonNull }?.asString?.trim()) {
                                        "proxy" -> 0L
                                        "direct" -> -1L
                                        "block" -> -2L
                                        else -> 0L
                                    }
                                    rawRule.get("domain")?.takeIf { !it.isJsonNull }?.let {
                                        domains = Gson().fromJson(it, Array<String>::class.java).mapNotNull { it.trim().ifBlank { null } }.joinToString("\n")
                                    }
                                    rawRule.get("ip")?.takeIf { !it.isJsonNull }?.let {
                                        // Fuck https://github.com/XTLS/Xray-core/pull/5951, I don't care about it.
                                        ip = Gson().fromJson(it, Array<String>::class.java).mapNotNull { it.trim().ifBlank { null } }.joinToString("\n")
                                    }
                                    port = rawRule.get("port")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: ""
                                    network = when (rawRule.get("network")?.takeIf { !it.isJsonNull }?.asString?.lowercase()?.trim()) {
                                        "tcp" -> "tcp"
                                        "udp" -> "udp"
                                        "tcp,udp", "udp,tcp", "" -> ""
                                        else -> ""
                                    }
                                    rawRule.get("protocol")?.takeIf { !it.isJsonNull }?.let {
                                        protocol = Gson().fromJson(it, Array<String>::class.java).mapNotNull { it.trim().ifBlank { null } }.joinToString("\n")
                                    }
                                    rawRule.get("process")?.takeIf { !it.isJsonNull }?.let {
                                        packages = Gson().fromJson(it, Array<String>::class.java).mapNotNull { it.trim().ifBlank { null } }
                                    }
                                })
                            }
                            if (rules.isNotEmpty()) {
                                onMainDispatcher {
                                    MaterialAlertDialogBuilder(requireContext())
                                        .setTitle(R.string.confirm)
                                        .setMessage(R.string.import_routing_rules_warning)
                                        .setPositiveButton(android.R.string.ok) { _, _ ->
                                            runOnDefaultDispatcher {
                                                SagerDatabase.rulesDao.reset()
                                                SagerDatabase.rulesDao.insert(rules)
                                                ruleAdapter.reload()
                                                needReload()
                                            }
                                        }
                                        .setNegativeButton(android.R.string.cancel, null)
                                        .show()
                                }
                            } else {
                                error(R.string.action_import_err)
                            }
                        } catch (e: Exception) {
                            Logs.w(e)
                            snackbar(e.readableMessage).show()
                        }
                    }
                }
            }
            R.id.action_export -> {
                runOnDefaultDispatcher {
                    try {
                        val rules = SagerDatabase.rulesDao.allRules()
                        if (rules.isNotEmpty()) {
                            val jsonArray = JsonArray()
                            for (rule in rules) {
                                val protocols = JsonArray().apply {
                                    if (rule.protocol.isNotEmpty()) {
                                        rule.protocol.listByLineOrComma().forEach {
                                            when (it) {
                                                "http", "tls", "quic", "bittorrent" -> add(it)
                                            }
                                        }
                                    }
                                }
                                val processes = JsonArray().apply {
                                    if (rule.customPackageNames.isNotEmpty()) {
                                        rule.customPackageNames.forEach { if (it.toIntOrNull() == null) add(it) }
                                    } else if (rule.packages.isNotEmpty()) {
                                        rule.packages.forEach { add(it) }
                                    }
                                }
                                if (rule.domains.isEmpty() && rule.ip.isEmpty() && rule.port.isEmpty() && protocols.isEmpty && processes.isEmpty) {
                                    continue
                                }
                                jsonArray.add(JsonObject().apply {
                                    addProperty("locked", false)
                                    addProperty("remarks", rule.displayName())
                                    addProperty("enabled", rule.enabled)
                                    addProperty("outboundTag", when (rule.outbound) {
                                        0L -> "proxy"
                                        -1L -> "direct"
                                        -2L -> "block"
                                        else -> "proxy"
                                    })
                                    if (rule.domains.isNotEmpty()) {
                                        add("domain", JsonArray().apply {
                                            rule.domains.listByLineOrComma().forEach {
                                                add(it)
                                            }
                                        })
                                    }
                                    if (rule.ip.isNotEmpty()) {
                                        add("ip", JsonArray().apply {
                                            rule.ip.listByLineOrComma().forEach {
                                                add(it)
                                            }
                                        })
                                    }
                                    if (rule.port.isNotEmpty()) {
                                        addProperty("port", rule.port)
                                    }
                                    when (rule.network) {
                                        "tcp" -> addProperty("network", "tcp")
                                        "udp" -> addProperty("network", "udp")
                                    }
                                    if (!protocols.isEmpty) {
                                        add("protocol", protocols)
                                    }
                                    if (!processes.isEmpty) {
                                        add("process", processes)
                                    }
                                })
                            }
                            if (!jsonArray.isEmpty) {
                                onMainDispatcher {
                                    if (SagerNet.trySetPrimaryClip(jsonArray.toString())) {
                                        if (DataStore.doNotShowRuleExportWarning) {
                                            snackbar(R.string.action_export_msg).show()
                                        } else {
                                            MaterialAlertDialogBuilder(requireContext())
                                                .setTitle(R.string.action_export_msg)
                                                .setMessage(R.string.export_routing_rules_warning)
                                                .setPositiveButton(android.R.string.ok, null)
                                                .setNeutralButton(R.string.do_not_show_again) { _, _ ->
                                                    DataStore.doNotShowRuleExportWarning = true
                                                }
                                                .show()
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        snackbar(e.readableMessage).show()
                    }
                }
            }
            R.id.action_reset_route -> {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.route_reset)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        runOnDefaultDispatcher {
                            SagerDatabase.rulesDao.reset()
                            DataStore.rulesFirstCreate = false
                            ruleAdapter.reload()
                            onMainDispatcher {
                                needReload()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
        }
        return true
    }

    // round 52: 规则命中测试 — the first enabled rule that matches a domain / IP (and an optional app)
    private fun showRouteTest() {
        val binding = LayoutRouteTestBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.route_test)
            .setView(binding.root)
            .setPositiveButton(R.string.route_test_run, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // round 52: the dialog stays open so that several targets can be tried
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val result = binding.routeTestResult
            result.isVisible = true
            val target = RouteMatchTester.parseTarget(binding.routeTestTarget.text?.toString() ?: "")
            if (target == null) {
                result.setText(R.string.route_test_invalid)
                return@setOnClickListener
            }
            result.setText(R.string.route_test_testing)
            val packageInput = binding.routeTestPackage.text?.toString() ?: ""
            val context = requireContext()
            runOnDefaultDispatcher {
                val text: CharSequence = try {
                    formatRouteTest(context, RouteMatchTester.test(target, packageInput))
                } catch (e: Exception) {
                    Logs.w(e)
                    e.readableMessage
                }
                onMainDispatcher {
                    if (dialog.isShowing) result.text = text
                }
            }
        }
    }

    /** round 52: the route mode note, the rules the core decides, then the match (bold) and its outbound */
    private fun formatRouteTest(context: Context, result: RouteMatchTester.Result): CharSequence {
        val text = SpannableStringBuilder()
        when (DataStore.routeMode) {
            RouteMode.GLOBAL -> text.append(context.getString(R.string.route_test_mode_global)).append("\n\n")
            RouteMode.DIRECT -> text.append(context.getString(R.string.route_test_mode_direct)).append("\n\n")
        }
        for (step in result.steps) {
            text.append(
                context.getString(
                    if (step.skipped) R.string.route_test_skipped else R.string.route_test_core,
                    step.rule.displayName(), context.getString(step.reason)
                )
            ).append("\n")
        }
        val match = result.match
        if (match == null) {
            text.append(
                context.getString(R.string.route_test_no_match),
                StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        } else {
            text.append(
                context.getString(R.string.route_test_matched, match.displayName()),
                StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            text.append("\n").append(context.getString(R.string.route_test_outbound, match.displayOutbound()))
        }
        return text
    }

    // round 49: 规则预设包 — pick packs, add them as enabled rules at the top
    private fun showRulePresets() {
        val packs = RoutePresets.packs
        val checked = BooleanArray(packs.size)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.route_presets)
            .setMultiChoiceItems(
                packs.map { getString(it.title) }.toTypedArray(), checked
            ) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.route_presets_add) { _, _ ->
                val chosen = packs.filterIndexed { index, _ -> checked[index] }
                if (chosen.isEmpty()) return@setPositiveButton
                val appContext = requireContext().applicationContext
                runOnDefaultDispatcher {
                    val (added, skipped) = try {
                        RoutePresets.apply(appContext, chosen)
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher { if (isAdded) snackbar(e.readableMessage).show() }
                        return@runOnDefaultDispatcher
                    }
                    onMainDispatcher {
                        if (!isAdded) return@onMainDispatcher
                        snackbar(
                            when {
                                added == 0 -> getString(R.string.route_presets_all_exist)
                                skipped > 0 -> getString(R.string.route_presets_added_skipped, added, skipped)
                                else -> getString(R.string.route_presets_added, added)
                            }
                        ).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    inner class RuleAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), ProfileManager.RuleListener, UndoSnackbarManager.Interface<RuleEntity> {

        val ruleList = ArrayList<RuleEntity>()
        suspend fun reload() {
            val rules = ProfileManager.getRules()
            ruleListView.post {
                ruleList.clear()
                ruleList.addAll(rules)
                ruleAdapter.notifyDataSetChanged()
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): RecyclerView.ViewHolder {
            return if (viewType == 0) {
                DocumentHolder(LayoutEmptyRouteBinding.inflate(layoutInflater, parent, false))
            } else {
                RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return 0
            return 1
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DocumentHolder) {
                holder.bind()
            } else if (holder is RuleHolder) {
                holder.bind(ruleList[position - 1])
                (holder.itemView as? MaterialCardView)?.let { Glass.styleCard(it) }
            }
        }

        override fun getItemCount(): Int {
            return ruleList.size + 1
        }

        override fun getItemId(position: Int): Long {
            if (position == 0) return 0L
            return ruleList[position - 1].id
        }

        private val updated = HashSet<RuleEntity>()
        fun move(from: Int, to: Int) {
            val first = ruleList[from - 1]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from - 1 until to - 1) else Pair(-1, from - 1 downTo to)
            for (i in range) {
                val next = ruleList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                ruleList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            ruleList[to - 1] = first
            updated.add(first)
            notifyItemMoved(from, to)
        }

        fun commitMove() = runOnDefaultDispatcher {
            if (updated.isNotEmpty()) {
                SagerDatabase.rulesDao.updateRules(updated.toList())
                updated.clear()
                needReload()
            }
        }

        fun remove(index: Int) {
            ruleList.removeAt(index - 1)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, RuleEntity>>) {
            for ((index, item) in actions) {
                ruleList.add(index - 1, item)
                notifyItemInserted(index)
            }
        }

        override fun commit(actions: List<Pair<Int, RuleEntity>>) {
            val rules = actions.map { it.second }
            runOnDefaultDispatcher {
                ProfileManager.deleteRules(rules)
            }
        }

        override suspend fun onAdd(rule: RuleEntity) {
            ruleListView.post {
                // rules can be inserted at the top (创建路由 插到最前): keep the list in priority order
                val index = ruleList.indexOfFirst { it.userOrder > rule.userOrder }.let { if (it < 0) ruleList.size else it }
                ruleList.add(index, rule)
                ruleAdapter.notifyItemInserted(index + 1)
                needReload()
            }
        }

        override suspend fun onUpdated(rule: RuleEntity) {
            val index = ruleList.indexOfFirst { it.id == rule.id }
            if (index == -1) return
            ruleListView.post {
                ruleList[index] = rule
                ruleAdapter.notifyItemChanged(index + 1)
                needReload()
            }
        }

        override suspend fun onRemoved(ruleId: Long) {
            val index = ruleList.indexOfFirst { it.id == ruleId }
            if (index == -1) {
                onMainDispatcher {
                    needReload()
                }
            } else ruleListView.post {
                ruleList.removeAt(index)
                ruleAdapter.notifyItemRemoved(index + 1)
                needReload()
            }
        }

        override suspend fun onCleared() {
            ruleListView.post {
                ruleList.clear()
                ruleAdapter.notifyDataSetChanged()
                needReload()
            }
        }

        inner class DocumentHolder(binding: LayoutEmptyRouteBinding) : RecyclerView.ViewHolder(binding.root) {
            private val close = binding.routeHintClose

            fun bind() {
                // round 36: closed once, the hint stays hidden
                itemView.isVisible = !DataStore.routeHintClosed
                itemView.layoutParams = itemView.layoutParams?.apply {
                    height = if (DataStore.routeHintClosed) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
                }
                close.setOnClickListener {
                    DataStore.routeHintClosed = true
                    bind()
                }
                itemView.setOnClickListener {
                    startActivity(Intent(
                        Intent.ACTION_VIEW,
                        "https://www.v2fly.org/config/routing.html#ruleobject".toUri()
                    ))
                }
            }
        }

        inner class RuleHolder(binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {

            lateinit var rule: RuleEntity
            val profileName = binding.profileName
            val profileType = binding.profileType
            val routeOutbound = binding.routeOutbound
            val editButton = binding.edit
            val shareLayout = binding.share
            val enableSwitch = binding.enable

            fun bind(ruleEntity: RuleEntity) {
                rule = ruleEntity
                profileName.text = rule.displayName()
                profileType.text = rule.mkSummary().replace("\n", " · ") // round 37b: one line
                // round 52: a rule sending to a deleted profile is marked in red (出站已失效)
                val invalid = rule.hasInvalidOutbound()
                routeOutbound.text = if (invalid) getString(R.string.route_outbound_invalid) else rule.displayOutbound()
                routeOutbound.setTextColor(
                    itemView.context.getColorAttr(
                        if (invalid) androidx.appcompat.R.attr.colorError else androidx.appcompat.R.attr.colorPrimary
                    )
                )
                // round 35: tap edits the rule, the switch turns it on / off
                itemView.setOnClickListener { editButton.performClick() }
                enableSwitch.setOnCheckedChangeListener(null)
                enableSwitch.isChecked = rule.enabled
                enableSwitch.setOnCheckedChangeListener { _, isChecked ->
                    runOnDefaultDispatcher {
                        rule.enabled = isChecked
                        SagerDatabase.rulesDao.updateRule(rule)
                        onMainDispatcher {
                            needReload()
                        }
                    }
                }
                editButton.setOnClickListener {
                    startActivity(Intent(it.context, RouteSettingsActivity::class.java).apply {
                        putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, rule.id)
                    })
                }
            }
        }

    }

}