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

import io.nekohasekai.sagernet.widget.showWithIcons
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.*
import androidx.recyclerview.widget.ItemTouchHelper
import io.nekohasekai.sagernet.widget.HapticItemTouchCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutGroupItemBinding
import io.nekohasekai.sagernet.databinding.LayoutTextInputBinding
import io.nekohasekai.sagernet.fmt.exportBackup
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionFailure
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.FormatFileSizeCompat
import io.nekohasekai.sagernet.widget.DangerConfirm
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import com.google.android.material.card.MaterialCardView
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.text.Collator
import java.util.*

/** round 55: a card rebound in place (no change animation) when the kept page is shown again */
private const val PAYLOAD_REFRESH = "refresh"

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    lateinit var undoManager: UndoSnackbarManager<ProxyGroup>
    val showBackup = DataStore.enableProfileBackup

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)

        groupListView = view.findViewById(R.id.group_list)
        ViewCompat.setOnApplyWindowInsetsListener(groupListView) { v, insets ->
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

        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter
        // round 35: independent glass cards (no segmented corners)

        undoManager = UndoSnackbarManager(requireActivity() as ThemedActivity, groupAdapter)

        ItemTouchHelper(object : HapticItemTouchCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.adapterPosition
                groupAdapter.remove(index)
                undoManager.remove(index to (viewHolder as GroupHolder).proxyGroup)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                groupAdapter.move(viewHolder.adapterPosition, target.adapterPosition)
                return true
            }

            // round 35: a long press released where it started opens the group's menu; one that
            // moves reorders
            private var dragging = false
            private var moved = false

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    dragging = true
                    moved = false
                }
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
                groupAdapter.commitMove()
                if (dragging && !moved) (viewHolder as? GroupHolder)?.let { it.showOptions(it.itemView) }
                dragging = false
                moved = false
            }
        }).attachToRecyclerView(groupListView)

        (requireActivity() as? MainActivity)?.onBackPressedCallback?.isEnabled = true
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_group -> {
                startActivity(Intent(context, GroupSettingsActivity::class.java))
            }
            R.id.action_scan_qr_code -> { // round 35: a subscription or node link from a QR code
                startActivity(Intent(context, ScannerActivity::class.java))
            }
            R.id.action_update_all_subscriptions -> {
                val connected = SagerNet.started && DataStore.startedProfile > 0
                // round 24: Re-NekoBox's confirm dialog (icon, title, text); a title alone sat in a big
                // empty dialog
                MaterialAlertDialogBuilder(requireContext())
                    .setIcon(R.drawable.ic_baseline_update_24)
                    .setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscriptions)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        SagerDatabase.groupDao.allGroups()
                            .filter { it.type == GroupType.SUBSCRIPTION }
                            .filter { if (connected) true else !it.subscription!!.updateWhenConnectedOnly }
                            .forEach {
                                GroupUpdater.startUpdate(it, byUser = false) // Do not display changelog or error message
                            }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            R.id.action_sort_groups -> { // round 53: 排序
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.group_sort)
                    .setItems(
                        arrayOf(
                            getString(R.string.group_sort_by_name),
                            getString(R.string.group_sort_by_count),
                            getString(R.string.group_sort_manual),
                        )
                    ) { _, which ->
                        if (which == 2) {
                            snackbar(R.string.group_sort_manual_hint).show()
                        } else {
                            runOnDefaultDispatcher { sortGroups(byName = which == 0) }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        return true
    }

    /** round 53: 排序 by name or by the number of nodes (most first); 未分组 stays on top */
    private suspend fun sortGroups(byName: Boolean) {
        val (ungrouped, others) = SagerDatabase.groupDao.allGroups().partition { it.ungrouped }
        val sorted = if (byName) {
            others.sortedWith(compareBy(Collator.getInstance()) { it.displayName() })
        } else {
            others.map { it to SagerDatabase.proxyDao.countByGroup(it.id) }
                .sortedByDescending { it.second }
                .map { it.first }
        }
        (ungrouped + sorted).forEachIndexed { index, group ->
            if (group.userOrder != index + 1L) {
                group.userOrder = index + 1L
                SagerDatabase.groupDao.updateGroup(group)
            }
        }
        groupAdapter.reload()
        onMainDispatcher {
            if (isAdded) snackbar(R.string.group_sorted).show()
        }
    }

    private lateinit var selectedGroup: ProxyGroup

    private val exportProfiles = registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
        if (data != null) {
            runOnDefaultDispatcher {
                val profiles = SagerDatabase.proxyDao.getByGroup(selectedGroup.id)
                val links = profiles.mapNotNull {
                    try {
                        it.toLink()
                    } catch (_: Exception) {
                        null
                    }
                }.joinToString("\n")
                try {
                    (requireActivity() as MainActivity).contentResolver.openOutputStream(
                        data
                    )!!.bufferedWriter().use {
                        it.write(links)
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

    private val exportBackupOfAllProfiles = registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
        if (data != null) {
            runOnDefaultDispatcher {
                val profiles = SagerDatabase.proxyDao.getByGroup(selectedGroup.id)
                val links = profiles.mapNotNull {
                    if (it.canExportBackup()) {
                        it.requireBean().exportBackup()
                    } else null
                }.joinToString("\n")
                try {
                    (requireActivity() as MainActivity).contentResolver.openOutputStream(
                        data
                    )!!.bufferedWriter().use {
                        it.write(links)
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

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>(),
        GroupManager.Listener,
        UndoSnackbarManager.Interface<ProxyGroup> {

        val groupList = ArrayList<ProxyGroup>()

        private fun loadGroups(): List<ProxyGroup> {
            val groups = SagerDatabase.groupDao.allGroups().toMutableList()
            groups.find { it.ungrouped }?.let {
                if (SagerDatabase.proxyDao.countByGroup(it.id) == 0L) {
                    groups.remove(it)
                }
            }
            return groups
        }

        /**
         * Round 55: the kept page shown again: the groups are read again and replace the list on the
         * main thread once read (the cards stay on screen meanwhile; the same groups are rebound for
         * their counts and traffic)
         */
        fun refresh() {
            runOnDefaultDispatcher {
                val groups = loadGroups()
                onMainDispatcher {
                    if (view == null) return@onMainDispatcher
                    if (groups.map { it.id } == groupList.map { it.id }) {
                        groups.forEachIndexed { index, group -> groupList[index] = group }
                        // a payload: rebound in place, without the change cross-fade
                        notifyItemRangeChanged(0, groups.size, PAYLOAD_REFRESH)
                    } else {
                        groupList.clear()
                        groupList.addAll(groups)
                        notifyDataSetChanged()
                    }
                }
            }
        }

        fun reload() {
            val groups = loadGroups()

            groupList.clear()
            groupList.addAll(groups)
            groupListView.post {
                notifyDataSetChanged()
            }
        }

        init {
            setHasStableIds(true)

            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder {
            return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            holder.bind(groupList[position])
            (holder.itemView as? MaterialCardView)?.let { Glass.styleCard(it) }
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        private val updated = HashSet<ProxyGroup>()

        fun move(from: Int, to: Int) {
            val first = groupList[from]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from until to) else Pair(
                -1, to + 1 downTo from
            )
            for (i in range) {
                val next = groupList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                groupList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            groupList[to] = first
            updated.add(first)
            notifyItemMoved(from, to)
        }

        fun commitMove() = runOnDefaultDispatcher {
            updated.forEach { SagerDatabase.groupDao.updateGroup(it) }
            updated.clear()
        }

        fun remove(index: Int) {
            groupList.removeAt(index)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, ProxyGroup>>) {
            for ((index, item) in actions) {
                groupList.add(index, item)
                notifyItemInserted(index)
            }
        }

        override fun commit(actions: List<Pair<Int, ProxyGroup>>) {
            val groups = actions.map { it.second }
            runOnDefaultDispatcher {
                GroupManager.deleteGroup(groups)
                reload()
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            groupList.add(group)
            onMainDispatcher {
                undoManager.flush()
                notifyItemInserted(groupList.size - 1)

                /*if (group.type == GroupType.SUBSCRIPTION) {
                    GroupUpdater.startUpdate(group, true)
                }*/
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) return
            onMainDispatcher {
                undoManager.flush()

                groupList.removeAt(index)
                notifyItemRemoved(index)
            }
        }


        override suspend fun groupUpdated(group: ProxyGroup) {
            val index = groupList.indexOfFirst { it.id == group.id }
            if (index == -1) {
                reload()
                return
            }
            groupList[index] = group
            onMainDispatcher {
                undoManager.flush()

                notifyItemChanged(index)
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) {
                reload()
                return
            }
            onMainDispatcher {
                notifyItemChanged(index)
            }
        }

    }

    /** round 55: MainActivity keeps this page (hidden) while another tab is shown */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            if (::undoManager.isInitialized) undoManager.flush()
        } else if (::groupAdapter.isInitialized) {
            groupAdapter.refresh()
        }
    }

    override fun onDestroy() {
        if (::groupAdapter.isInitialized) {
            GroupManager.removeListener(groupAdapter)
        }

        super.onDestroy()

        if (!::undoManager.isInitialized) return
        undoManager.flush()
    }


    inner class GroupHolder(binding: LayoutGroupItemBinding) : RecyclerView.ViewHolder(binding.root),
        PopupMenu.OnMenuItemClickListener {

        lateinit var proxyGroup: ProxyGroup
        val groupName = binding.groupName
        val groupStatus = binding.groupStatus
        val groupTraffic = binding.groupTraffic
        val editButton = binding.edit
        val optionsButton = binding.options
        val updateButton = binding.groupUpdate
        val subscriptionUpdateProgress = binding.subscriptionUpdateProgress

        override fun onMenuItemClick(item: MenuItem): Boolean {
            if (item.itemId == R.id.action_edit_group) {
                editButton.performClick()
                return true
            }
            // round 53: 重命名 and 上移 / 下移 from the card menu
            when (item.itemId) {
                R.id.action_rename_group -> {
                    rename()
                    return true
                }
                R.id.action_move_group_up -> {
                    moveBy(-1)
                    return true
                }
                R.id.action_move_group_down -> {
                    moveBy(1)
                    return true
                }
                // round 53: 分享订阅链接二维码 right in the card menu (also under 分享 › 订阅链接)
                R.id.action_subscription_qr -> {
                    proxyGroup.subscription?.link?.takeIf { it.isNotBlank() }?.let {
                        QRCodeDialog(it).showAllowingStateLoss(parentFragmentManager)
                    }
                    return true
                }
            }
            fun showCode(link: String) {
                QRCodeDialog(link).showAllowingStateLoss(parentFragmentManager)
            }

            when (item.itemId) {
                R.id.action_subscription_link_qr -> {
                    showCode(proxyGroup.subscription!!.link!!)
                }
                R.id.action_subscription_link_clipboard -> {
                    val link = proxyGroup.subscription!!.link!!
                    runOnDefaultDispatcher {
                        onMainDispatcher {
                            SagerNet.trySetPrimaryClip(link)
                            snackbar(R.string.action_export_msg).show()
                        }
                    }
                }
                R.id.action_clipboard -> {
                    runOnDefaultDispatcher {
                        val profiles = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
                        val links = profiles.mapNotNull {
                            try {
                                it.toLink()
                            } catch (_: Exception) {
                                null
                            }
                        }.joinToString("\n")
                        onMainDispatcher {
                            SagerNet.trySetPrimaryClip(links)
                            snackbar(R.string.action_export_msg).show()
                        }
                    }
                }
                R.id.action_file -> {
                    startFilesForResult(exportProfiles, "profiles_${proxyGroup.displayName()}.txt")
                }
                R.id.action_export_backup_of_all_profiles_clipboard -> {
                    runOnDefaultDispatcher {
                        val profiles = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
                        val links = profiles.mapNotNull {
                            if (it.canExportBackup()) {
                                it.requireBean().exportBackup()
                            } else null
                        }.joinToString("\n")
                        onMainDispatcher {
                            SagerNet.trySetPrimaryClip(links)
                            snackbar(R.string.action_export_msg).show()
                        }
                    }
                }
                R.id.action_export_backup_of_all_profiles_file -> {
                    startFilesForResult(exportBackupOfAllProfiles, "profiles_${proxyGroup.displayName()}_backup.txt")
                }
                R.id.action_clear -> {
                    // round 53: a subscription can be fetched again (3 s wait); a local group's
                    // nodes are gone for good (type 确认)
                    val group = proxyGroup
                    DangerConfirm.show(
                        requireContext(),
                        getString(R.string.confirm),
                        getString(R.string.clear_profiles_message),
                        if (group.type == GroupType.SUBSCRIPTION) DangerConfirm.Level.COUNTDOWN else DangerConfirm.Level.TYPE,
                    ) {
                        runOnDefaultDispatcher {
                            GroupManager.clearGroup(group.id)
                        }
                    }
                }
            }

            return true
        }

        /** round 53: the group's name, edited right from its card */
        private fun rename() {
            val group = proxyGroup
            val input = LayoutTextInputBinding.inflate(layoutInflater)
            input.textLayout.hint = getString(R.string.group_name)
            input.textInput.setText(group.name ?: "")
            input.textInput.setSelection(input.textInput.text?.length ?: 0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.group_rename_title)
                .setView(input.root)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val name = input.textInput.text?.toString()?.trim() ?: ""
                    if (name.isEmpty() || name == group.name) return@setPositiveButton
                    runOnDefaultDispatcher {
                        val fresh = SagerDatabase.groupDao.getById(group.id) ?: return@runOnDefaultDispatcher
                        fresh.name = name
                        GroupManager.updateGroup(fresh, reconfigureUpdater = false)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        /** round 53: 上移 / 下移, the same reorder as dragging the card */
        private fun moveBy(delta: Int) {
            val from = bindingAdapterPosition
            val to = from + delta
            if (from == RecyclerView.NO_POSITION || to !in groupAdapter.groupList.indices) return
            groupAdapter.move(from, to)
            groupAdapter.commitMove()
        }

        /** round 35: 编辑 and the group's actions (分享 / 导出 / 清空), from a long press */
        fun showOptions(anchor: View) {
            val group = proxyGroup
            selectedGroup = group
            val popup = PopupMenu(requireContext(), anchor)
            popup.menuInflater.inflate(R.menu.group_action_menu, popup.menu)
            if (!group.ungrouped) popup.menu.add(0, R.id.action_edit_group, 0, R.string.edit).setIcon(R.drawable.ic_round_edit)
            // round 53: 重命名, 上移 / 下移 (dragging the card does the same)
            if (!group.ungrouped) {
                popup.menu.add(0, R.id.action_rename_group, 0, R.string.group_rename).setIcon(R.drawable.ic_round_edit)
                val position = bindingAdapterPosition
                if (position > 0) {
                    popup.menu.add(0, R.id.action_move_group_up, 0, R.string.group_move_up).setIcon(R.drawable.ic_round_sort)
                }
                if (position != RecyclerView.NO_POSITION && position < groupAdapter.groupList.size - 1) {
                    popup.menu.add(0, R.id.action_move_group_down, 0, R.string.group_move_down).setIcon(R.drawable.ic_round_sort)
                }
            }
            // round 53: 分享订阅链接二维码 for a subscription with a web link
            if (group.type == GroupType.SUBSCRIPTION &&
                group.subscription?.link?.let { it.startsWith("http://", true) || it.startsWith("https://", true) } == true
            ) {
                popup.menu.add(0, R.id.action_subscription_qr, 0, R.string.group_share_subscription_qr)
                    .setIcon(R.drawable.ic_round_qr_code)
            }
            if (group.type != GroupType.SUBSCRIPTION) {
                popup.menu.findItem(R.id.action_share).subMenu?.removeItem(R.id.action_export_backup)
                popup.menu.findItem(R.id.action_share).subMenu?.removeItem(R.id.action_subscription_link)
            }
            if (showBackup) {
                popup.menu.findItem(R.id.action_export_backup_of_all_profiles).isVisible = true
            }
            popup.setOnMenuItemClickListener(this)
            popup.showWithIcons(anchor)
        }

        /** round 37: the info line of a group with no subscription traffic, so every card is equal */
        private fun localLine() {
            groupTraffic.isVisible = true
            groupTraffic.setText(if (proxyGroup.type == GroupType.SUBSCRIPTION) R.string.group_info_subscription else R.string.group_info_local)
            groupStatus.setPadding(0)
            subscriptionUpdateProgress.isInvisible = true
        }

        fun bind(group: ProxyGroup) {
            proxyGroup = group

            // round 35: tap shows the group's nodes on 节点; long press opens its menu (a group that can
            // be dragged gets it from the touch helper, see clearView)
            itemView.setOnClickListener {
                Appearance.haptic(it)
                (activity as? MainActivity)?.showGroup(group.id)
            }
            if (group.ungrouped || group.id in GroupUpdater.updating) {
                itemView.setOnLongClickListener { card ->
                    Appearance.haptic(card)
                    showOptions(card)
                    true
                }
            } else {
                itemView.setOnLongClickListener(null)
            }

            editButton.isGone = group.ungrouped
            updateButton.isVisible = group.type == GroupType.SUBSCRIPTION
            optionsButton.isGone = false
            groupName.text = group.displayName()

            editButton.setOnClickListener {
                startActivity(Intent(it.context, GroupSettingsActivity::class.java).apply {
                    putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                })
            }

            updateButton.setOnClickListener {
                GroupUpdater.startUpdate(group, true)
            }
            // round 36: 更新 as a primary text pill on primary 12 %, apart from the card; the traffic
            // bar's track in surfaceContainerHighest
            val primary = itemView.context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
            updateButton.setTextColor(primary)
            updateButton.backgroundTintList = android.content.res.ColorStateList.valueOf(Glass.tint(primary, 12))
            updateButton.strokeWidth = 0
            subscriptionUpdateProgress.trackColor =
                itemView.context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainerHighest)

            optionsButton.setOnClickListener { showOptions(it) }
            optionsButton.isGone = true
            editButton.isGone = true
            if (group.id in GroupUpdater.updating) {

                subscriptionUpdateProgress.isVisible = true
                subscriptionUpdateProgress.setIndicatorColor(itemView.context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))

                if (!GroupUpdater.progress.containsKey(group.id)) {
                    subscriptionUpdateProgress.isIndeterminate = true
                } else {
                    subscriptionUpdateProgress.isIndeterminate = false
                    val progress = GroupUpdater.progress[group.id]!!
                    subscriptionUpdateProgress.max = progress.max
                    subscriptionUpdateProgress.progress = progress.progress
                }

                updateButton.isInvisible = true
                editButton.isGone = true
                optionsButton.isGone = true
            } else {
                subscriptionUpdateProgress.isInvisible = true // round 37: the row stays, all cards equal
                updateButton.isVisible = group.type == GroupType.SUBSCRIPTION
                editButton.isGone = group.ungrouped
            }

            if (group.type == GroupType.SUBSCRIPTION) {
                val subscription = group.subscription!!
                val text = mutableListOf<String>()
                if (subscription.bytesUsed > 0L || subscription.bytesRemaining > 0L) {
                    text.add(if (subscription.bytesRemaining > 0L) {
                        getString(
                            R.string.subscription_traffic, FormatFileSizeCompat.formatFileSize(
                                context, subscription.bytesUsed, DataStore.useIECUnit
                            ), FormatFileSizeCompat.formatFileSize(
                                context, subscription.bytesRemaining, DataStore.useIECUnit
                            )
                        )
                    } else {
                        getString(
                            R.string.subscription_used, FormatFileSizeCompat.formatFileSize(
                                context, subscription.bytesUsed, DataStore.useIECUnit
                            )
                        )
                    })
                }
                if (subscription.expiryDate > 0L) {
                    text.add(getString(
                        R.string.subscription_expire,
                        DateUtils.getRelativeTimeSpanString(context, subscription.expiryDate * 1000)
                            // hack for Chinese, "1月1日" -> "1 月 1 日","上午0:00" -> 上午 0:00"
                            .replace("^([1-9]|1[0-2])月([1-9]|1[0-9]|2[0-9]|3[0-1])日+".toRegex(), "$1 月 $2 日")
                            .replace("^上午(([1-9]|1[0-2]):([0-5][0-9]))+".toRegex(), "上午 $1")
                            .replace("^下午(([1-9]|1[0-2]):([0-5][0-9]))+".toRegex(), "下午 $1")
                    ))
                }
                // round 35: the used share in per cent next to the traffic; the bar turns to the
                // warning color above 80 %
                val percent = if (subscription.bytesRemaining > 0L) {
                    ((subscription.bytesUsed.toDouble() / (subscription.bytesUsed + subscription.bytesRemaining).toDouble()) * 100).toInt()
                } else -1
                if (percent >= 0 && text.isNotEmpty()) text[0] = text[0] + " · " + percent + "%"
                if (text.isNotEmpty()) {
                    groupTraffic.isVisible = true
                    groupTraffic.text = text.joinToString(" · ") // round 37: one line
                    groupStatus.setPadding(0)
                    if (proxyGroup.id !in GroupUpdater.updating && percent >= 0) {
                        subscriptionUpdateProgress.apply {
                            isVisible = true
                            setIndicatorColor(
                                context.getColorAttr(
                                    if (percent > 80) androidx.appcompat.R.attr.colorError else androidx.appcompat.R.attr.colorPrimary
                                )
                            )
                            setProgressCompat(percent, true)
                        }
                    }
                } else {
                    localLine()
                }
            } else {
                localLine()
            }

            runOnDefaultDispatcher {
                val size = SagerDatabase.proxyDao.countByGroup(group.id)
                // round 53: the last failed update, until one goes through
                val failure = if (group.type == GroupType.SUBSCRIPTION) SubscriptionFailure.get(group.id) else null
                onMainDispatcher {
                    try {
                        when (group.type) {
                            GroupType.BASIC -> {
                                if (size == 0L) {
                                    groupStatus.setText(R.string.group_status_empty)
                                } else {
                                    groupStatus.text = (requireActivity() as MainActivity).resources.getQuantityString(R.plurals.group_status_proxies, size.toInt(), size)
                                }
                            }
                            GroupType.SUBSCRIPTION -> {
                                groupStatus.text = when {
                                    size == 0L -> getString(R.string.group_status_empty_subscription)
                                    group.subscription!!.lastUpdated <= 0L -> context!!.resources.getQuantityString(R.plurals.group_status_proxies, size.toInt(), size)
                                    else -> (requireActivity() as MainActivity).resources.getQuantityString(R.plurals.group_status_proxies_subscription, size.toInt(), size,
                                        DateUtils.getRelativeTimeSpanString(context, group.subscription!!.lastUpdated * 1000)
                                            // hack for Chinese, "1月1日" -> "1 月 1 日","上午0:00" -> 上午 0:00"
                                            .replace("^([1-9]|1[0-2])月([1-9]|1[0-9]|2[0-9]|3[0-1])日+".toRegex(), "$1 月 $2 日")
                                            .replace("^上午(([1-9]|1[0-2]):([0-5][0-9]))+".toRegex(), "上午 $1")
                                            .replace("^下午(([1-9]|1[0-2]):([0-5][0-9]))+".toRegex(), "下午 $1")
                                    )
                                }
                            }
                        }
                        // round 53: 更新失败 and why, in the error color after the node count
                        if (failure != null && group.id !in GroupUpdater.updating) {
                            val text = getString(R.string.subscription_failure_card, failure.message(requireContext()))
                            groupStatus.text = SpannableStringBuilder(groupStatus.text).append(" · ").apply {
                                val start = length
                                append(text)
                                setSpan(
                                    ForegroundColorSpan(requireContext().getColorAttr(androidx.appcompat.R.attr.colorError)),
                                    start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                )
                            }
                        }
                    } catch (e: IllegalStateException) {
                        Logs.e(e.readableMessage)
                    }
                }
            }

        }
    }

}