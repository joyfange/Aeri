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

package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.BalancerBean
import io.nekohasekai.sagernet.group.FullConfigImporter.Field
import io.nekohasekai.sagernet.group.FullConfigImporter.Target

/**
 * round 50: writes what [FullConfigImporter] read from a full config: balancer profiles, route rules
 * and the remote DNS. Imported rules and balancers are named "[<group name>] …" after the group that
 * holds the nodes, so a later import into the same group can replace them.
 */
object FullConfigApplier {

    data class Options(val groups: Boolean, val rules: Boolean, val dns: Boolean, val replace: Boolean)

    data class Result(val groups: Int, val rules: Int, val skippedRules: Int, val ruleSetRules: Int, val dns: String?)

    /** round 50: what a previous import into the same node group left */
    data class Previous(val rules: List<RuleEntity>, val balancers: List<ProxyEntity>) {
        fun isEmpty() = rules.isEmpty() && balancers.isEmpty()
    }

    private const val HASH_KEY_PREFIX = "fullConfigImported."

    fun prefix(nodeGroup: ProxyGroup) = "[${nodeGroup.displayName()}] "

    fun previous(nodeGroup: ProxyGroup): Previous {
        val prefix = prefix(nodeGroup)
        val rules = SagerDatabase.rulesDao.allRules().filter { it.name.startsWith(prefix) }
        val balancers = SagerDatabase.groupDao.allGroups().filter { it.type == GroupType.BASIC }.flatMap { group ->
            SagerDatabase.proxyDao.getByGroup(group.id).filter {
                it.type == ProxyEntity.TYPE_BALANCER && it.displayName().startsWith(prefix)
            }
        }
        return Previous(rules, balancers)
    }

    /** round 50: the route rules a config gives when its groups are imported (for the dialog's count) */
    fun plannedRules(config: FullConfigImporter.Config, withGroups: Boolean): FullConfigImporter.MergeResult {
        val groups = if (withGroups) config.groups.map { it.name }.toSet() else emptySet()
        return FullConfigImporter.mergeRules(config.rules) {
            FullConfigImporter.resolveTarget(config, it, groups, config.nodeNames)
        }
    }

    /** round 50: a subscription asks again only when its groups / rules / DNS changed since the last answer */
    fun alreadyAnswered(nodeGroup: ProxyGroup, config: FullConfigImporter.Config): Boolean =
        DataStore.configurationStore.getString(HASH_KEY_PREFIX + nodeGroup.id) == hash(config)

    fun rememberAnswer(nodeGroup: ProxyGroup, config: FullConfigImporter.Config) {
        DataStore.configurationStore.putString(HASH_KEY_PREFIX + nodeGroup.id, hash(config))
    }

    private fun hash(config: FullConfigImporter.Config) =
        Integer.toHexString(listOf(config.groups, config.aliases, config.rules, config.dns).toString().hashCode())

    /**
     * round 50: [nodes] are the profiles the config's nodes became (matched by name). Balancers go to
     * [balancerGroupId] (a basic group: a subscription update would delete them from its own group);
     * with [byGroupFilter] they select the subscription's nodes by name instead of by id, so they keep
     * working when an update re-creates a node.
     */
    suspend fun apply(
        config: FullConfigImporter.Config,
        options: Options,
        nodeGroup: ProxyGroup,
        nodes: List<ProxyEntity>,
        balancerGroupId: Long,
        byGroupFilter: Boolean,
    ): Result {
        val prefix = prefix(nodeGroup)
        if (options.replace && (options.groups || options.rules)) {
            val previous = previous(nodeGroup)
            if (options.rules) ProfileManager.deleteRules(previous.rules)
            if (options.groups) previous.balancers.forEach { ProfileManager.deleteProfile(it.groupId, it.id) }
        }

        val nodeByName = LinkedHashMap<String, ProxyEntity>()
        nodes.forEach { nodeByName.putIfAbsent(it.displayName(), it) }

        val balancerIds = LinkedHashMap<String, Long>()
        if (options.groups) {
            for (group in config.groups) {
                val members = group.members.mapNotNull { nodeByName[it] }
                if (members.isEmpty()) continue
                val bean = BalancerBean().apply {
                    name = prefix + group.name
                    strategy = group.strategy
                    probeUrl = group.probeUrl
                    probeInterval = group.probeInterval
                    if (byGroupFilter) {
                        type = BalancerBean.TYPE_GROUP
                        groupId = nodeGroup.id
                        nameFilter1 = if (members.size == nodes.size) "" else {
                            members.joinToString("|", "^(?:", ")$") { Regex.escape(it.requireBean().name ?: "") }
                        }
                    } else {
                        type = BalancerBean.TYPE_LIST
                        proxies = members.map { it.id }
                    }
                }
                balancerIds[group.name] = ProfileManager.createProfile(balancerGroupId, bean).id
            }
        }

        var ruleCount = 0
        var skipped = config.skippedRules()
        if (options.rules) {
            val merged = FullConfigImporter.mergeRules(config.rules) {
                FullConfigImporter.resolveTarget(config, it, balancerIds.keys, nodeByName.keys)
            }
            skipped += merged.droppedByCap
            merged.plans.forEachIndexed { index, plan ->
                val outbound = when (val target = plan.target) {
                    Target.Direct -> -1L
                    Target.Block -> -2L
                    Target.Proxy -> 0L
                    is Target.Node -> nodeByName[target.name]?.id ?: 0L
                    is Target.Balancer -> balancerIds[target.name] ?: 0L
                }
                val rule = RuleEntity(
                    name = "$prefix${index + 1}. ${plan.field.name.lowercase()} → ${label(plan.target)}",
                    enabled = true,
                    outbound = outbound,
                ).apply {
                    when (plan.field) {
                        Field.DOMAIN -> domains = plan.values.joinToString("\n")
                        Field.IP -> ip = plan.values.joinToString("\n")
                        Field.PORT -> port = plan.values.joinToString(",")
                        Field.SOURCE_PORT -> sourcePort = plan.values.joinToString(",")
                        Field.SOURCE -> source = plan.values.joinToString("\n")
                        Field.NETWORK -> network = plan.values.distinct().joinToString(",")
                        // not necessarily installed: matched by name when the VPN starts
                        Field.PACKAGE -> customPackageNames = plan.values
                    }
                }
                ProfileManager.createRule(rule)
                ruleCount++
            }
        }

        var dns: String? = null
        if (options.dns && config.dns.isNotEmpty()) {
            dns = config.dns.joinToString("\n")
            DataStore.remoteDns = dns
        }
        return Result(
            groups = balancerIds.size,
            rules = ruleCount,
            skippedRules = if (options.rules) skipped else 0,
            ruleSetRules = if (options.rules) config.ruleSetRules else 0,
            dns = dns,
        )
    }

    private fun label(target: Target) = when (target) {
        Target.Direct -> "DIRECT"
        Target.Block -> "REJECT"
        Target.Proxy -> "PROXY"
        is Target.Node -> target.name
        is Target.Balancer -> target.name
    }
}
