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
 * along with this program. If not, see <https://www.gnu.org/licenses/>.      *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.FullConfigApplier
import io.nekohasekai.sagernet.group.FullConfigImporter
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** round 50: "检测到完整配置": which parts of a full Clash / sing-box config to import besides its nodes */
object FullConfigDialog {

    /** round 50: an all-false [FullConfigApplier.Options] for 仅导入节点, null when the dialog was cancelled */
    val NODES_ONLY = FullConfigApplier.Options(groups = false, rules = false, dns = false, replace = false)

    private const val ITEM_GROUPS = 0
    private const val ITEM_RULES = 1
    private const val ITEM_DNS = 2
    private const val ITEM_REPLACE = 3

    /** round 50: call off the main thread (it reads the rules and profiles of the last import) */
    suspend fun ask(context: Context, config: FullConfigImporter.Config, nodeGroup: ProxyGroup): FullConfigApplier.Options? {
        val planned = FullConfigApplier.plannedRules(config, withGroups = true)
        val previous = FullConfigApplier.previous(nodeGroup)

        val items = ArrayList<String>()
        val kinds = ArrayList<Int>()
        val checked = ArrayList<Boolean>()
        if (config.groups.isNotEmpty()) {
            items.add(
                if (config.skippedGroups.isEmpty()) context.getString(R.string.full_config_groups, config.groups.size)
                else context.getString(R.string.full_config_groups_skipped, config.groups.size, config.skippedGroups.size)
            )
            kinds.add(ITEM_GROUPS)
            checked.add(true)
        }
        if (planned.plans.isNotEmpty()) {
            val finalTarget = config.finalTarget
            items.add(
                if (finalTarget.isNullOrEmpty()) context.getString(R.string.full_config_rules, planned.plans.size)
                else context.getString(R.string.full_config_rules_final, planned.plans.size, finalTarget)
            )
            kinds.add(ITEM_RULES)
            checked.add(true)
        }
        if (config.dns.isNotEmpty()) {
            items.add(context.getString(R.string.full_config_dns, config.dns.joinToString(", ")))
            kinds.add(ITEM_DNS)
            checked.add(false)
        }
        if (!previous.isEmpty() && (config.groups.isNotEmpty() || planned.plans.isNotEmpty())) {
            items.add(context.getString(R.string.full_config_replace, previous.rules.size, previous.balancers.size))
            kinds.add(ITEM_REPLACE)
            checked.add(true)
        }
        if (items.isEmpty()) return NODES_ONLY
        val state = checked.toBooleanArray()

        return suspendCancellableCoroutine { continuation ->
            var resumed = false
            fun tryResume(value: FullConfigApplier.Options?) {
                if (!resumed) {
                    resumed = true
                    continuation.resume(value)
                }
            }
            fun chosen(kind: Int) = kinds.indexOf(kind).let { it >= 0 && state[it] }
            runOnMainDispatcher {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.full_config_detected)
                    .setMultiChoiceItems(items.toTypedArray(), state) { _, which, isChecked ->
                        state[which] = isChecked
                    }
                    .setPositiveButton(R.string.full_config_import) { _, _ ->
                        tryResume(FullConfigApplier.Options(
                            groups = chosen(ITEM_GROUPS),
                            rules = chosen(ITEM_RULES),
                            dns = chosen(ITEM_DNS),
                            replace = chosen(ITEM_REPLACE),
                        ))
                    }
                    .setNegativeButton(R.string.full_config_nodes_only) { _, _ -> tryResume(NODES_ONLY) }
                    .setOnCancelListener { tryResume(null) }
                    .show()
            }
        }
    }

    /** round 50: "已导入 N 节点、M 策略组、K 条规则（跳过 X 条）" */
    fun summary(context: Context, nodes: Int, result: FullConfigApplier.Result): String {
        val text = context.getString(
            R.string.full_config_summary, nodes, result.groups, result.rules, result.skippedRules, result.ruleSetRules,
        )
        return result.dns?.let { context.getString(R.string.full_config_summary_dns, text, it.replace("\n", ", ")) } ?: text
    }

    fun isNodesOnly(options: FullConfigApplier.Options) = !options.groups && !options.rules && !options.dns
}
