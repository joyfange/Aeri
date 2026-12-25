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

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.ktx.parseJson
import io.nekohasekai.sagernet.ktx.stripJson
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver
import java.util.regex.Pattern

/**
 * round 50: 完整 Clash / sing-box 配置导入.
 *
 * Reads the parts of a full Clash YAML or sing-box JSON config that the node parsers drop: the
 * proxy groups (→ balancer profiles), the rules (→ route rules) and the DNS servers (→ remote DNS).
 * Everything here is pure (snakeyaml, gson, Kotlin): no Android, no database. Writing the result
 * is [FullConfigApplier]'s job.
 */
object FullConfigImporter {

    // round 50: the balancer strategies Aeri has (arrays.xml balancer_strategy_value)
    const val STRATEGY_RANDOM = ""
    const val STRATEGY_LEAST_PING = "leastPing"

    /** round 50: at most this many route rules are created from one config */
    const val MAX_RULES = 300

    /** round 50: the destination field of a rule (one RuleEntity column) */
    enum class Field { DOMAIN, IP, PORT, SOURCE_PORT, SOURCE, NETWORK, PACKAGE }

    /** round 50: a group that becomes a balancer: [members] are node names, nested groups flattened */
    data class Group(
        val name: String,
        val type: String,
        val strategy: String,
        val members: List<String>,
        val probeUrl: String,
        val probeInterval: Int,
    )

    /** round 50: one source rule, already in v2ray syntax; [target] is the config's own outbound name */
    data class Rule(val field: Field, val value: String, val target: String)

    /** round 50: where a rule sends traffic, once resolved against what was imported */
    sealed class Target {
        object Direct : Target()
        object Block : Target()
        /** the profile the user selected (Aeri's 代理) */
        object Proxy : Target()
        data class Node(val name: String) : Target()
        data class Balancer(val name: String) : Target()
    }

    /** round 50: consecutive rules with the same field and target, merged into one route rule */
    data class RulePlan(val field: Field, val values: List<String>, val target: Target)

    data class MergeResult(val plans: List<RulePlan>, val droppedByCap: Int)

    data class Config(
        /** "clash" or "sing-box" */
        val format: String,
        val nodeNames: Set<String>,
        val groups: List<Group>,
        /** group name → Target.Direct / Target.Block (a select group whose default is DIRECT / REJECT) */
        val aliases: Map<String, Target>,
        /** select groups made only of other groups (and relay / provider-only groups): rules to them go to 代理 */
        val skippedGroups: List<String>,
        val rules: List<Rule>,
        /** rules of a kind Aeri can not express (logical, process path, ...) */
        val unsupportedRules: Int,
        /** RULE-SET / rule_set rules: providers are not downloaded */
        val ruleSetRules: Int,
        /** the MATCH / FINAL / route.final target, not imported */
        val finalTarget: String?,
        /** remote DNS servers, in Aeri's remote DNS syntax */
        val dns: List<String>,
    ) {
        fun hasContent() = groups.isNotEmpty() || rules.isNotEmpty() || dns.isNotEmpty()
        fun skippedRules() = unsupportedRules + ruleSetRules
    }

    /** round 50: the Clash YAML loader RawUpdater.parseRaw has always used (no float tag, strict booleans) */
    fun loadClashYaml(text: String): Map<*, *>? {
        val options = DumperOptions()
        val yaml = Yaml(YAMLConstructor(LoaderOptions()), Representer(options), options, object : Resolver() {
            override fun addImplicitResolver(tag: Tag, regexp: Pattern, first: String?, limit: Int) {
                when (tag) {
                    Tag.FLOAT -> {}
                    Tag.BOOL -> super.addImplicitResolver(tag, Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$"), "tTfF", limit)
                    else -> super.addImplicitResolver(tag, regexp, first, limit)
                }
            }
        })
        return yaml.loadAs(text, Map::class.java)
    }

    /** round 50: a full Clash or sing-box config, or null when [text] is neither (or has only nodes) */
    fun parse(text: String): Config? {
        try {
            val yaml = loadClashYaml(text)
            if (yaml != null && yaml["proxies"] is List<*>) {
                return parseClash(yaml).takeIf { it.hasContent() }
            }
        } catch (_: Exception) {
        }
        try {
            val json = parseJson(stripJson(text, stripTrailingCommas = true))
            if (json.isJsonObject) {
                return parseSingBox(json.asJsonObject)?.takeIf { it.hasContent() }
            }
        } catch (_: Exception) {
        }
        return null
    }

    // ---------------------------------------------------------------- Clash

    private val CLASH_DIRECT = setOf("DIRECT")
    private val CLASH_REJECT = setOf("REJECT", "REJECT-DROP", "REJECT-TINY")
    private val CLASH_PARAMS = setOf("no-resolve", "src")
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun parseClash(yaml: Map<*, *>): Config {
        val nodeNames = LinkedHashSet<String>()
        (yaml["proxies"] as? List<*>)?.forEach { proxy ->
            ((proxy as? Map<*, *>)?.get("name"))?.toString()?.let { nodeNames.add(it) }
        }

        val rawGroups = LinkedHashMap<String, RawGroup>()
        (yaml["proxy-groups"] as? List<*>)?.forEach { item ->
            val group = item as? Map<*, *> ?: return@forEach
            val name = group["name"]?.toString() ?: return@forEach
            var members = (group["proxies"] as? List<*>)?.mapNotNull { it?.toString() } ?: listOf()
            if (group["include-all"] == true || group["include-all-proxies"] == true) {
                members = members + nodeNames.filter { it !in members }
            }
            // mihomo: filter / exclude-filter apply to the nodes a group takes in
            val filter = group["filter"]?.toString()?.let { safeRegex(it) }
            val exclude = group["exclude-filter"]?.toString()?.let { safeRegex(it) }
            if (filter != null || exclude != null) {
                members = members.filter { member ->
                    member !in nodeNames ||
                        ((filter == null || filter.containsMatchIn(member)) && (exclude == null || !exclude.containsMatchIn(member)))
                }
            }
            rawGroups[name] = RawGroup(
                name = name,
                type = group["type"]?.toString()?.lowercase() ?: "select",
                members = members,
                defaultMember = null,
                probeUrl = group["url"]?.toString() ?: "",
                probeInterval = group["interval"]?.toString()?.trim()?.toIntOrNull(),
            )
        }

        val groups = buildGroups(rawGroups, nodeNames, CLASH_DIRECT, CLASH_REJECT) { type ->
            when (type) {
                "url-test", "fallback" -> STRATEGY_LEAST_PING
                "load-balance" -> STRATEGY_RANDOM
                "select" -> STRATEGY_LEAST_PING
                else -> null // relay and unknown types
            }
        }

        val rules = ArrayList<Rule>()
        var unsupported = 0
        var ruleSets = 0
        var finalTarget: String? = null
        (yaml["rules"] as? List<*>)?.forEach { item ->
            val line = item?.toString()?.trim() ?: return@forEach
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(",").map { it.trim() }.toMutableList()
            val type = parts[0].uppercase()
            if (type == "MATCH" || type == "FINAL") {
                finalTarget = parts.getOrNull(1)
                return@forEach
            }
            if (type == "RULE-SET") {
                ruleSets++
                return@forEach
            }
            while (parts.size > 3 && parts.last().lowercase() in CLASH_PARAMS) parts.removeAt(parts.size - 1)
            if (parts.size < 3) {
                unsupported++
                return@forEach
            }
            val target = parts.last()
            val value = parts.subList(1, parts.size - 1).joinToString(",")
            val rule = clashRule(type, value, target)
            if (rule == null) unsupported++ else rules.add(rule)
        }

        return Config(
            format = "clash",
            nodeNames = nodeNames,
            groups = groups.groups,
            aliases = groups.aliases,
            skippedGroups = groups.skipped,
            rules = rules,
            unsupportedRules = unsupported,
            ruleSetRules = ruleSets,
            finalTarget = finalTarget,
            dns = clashDns(yaml["dns"] as? Map<*, *>),
        )
    }

    private fun clashRule(type: String, value: String, target: String): Rule? {
        if (value.isEmpty()) return null
        val mapped: Pair<Field, String> = when (type) {
            "DOMAIN" -> Field.DOMAIN to "full:$value"
            "DOMAIN-SUFFIX" -> Field.DOMAIN to "domain:${value.removePrefix(".")}"
            "DOMAIN-KEYWORD" -> Field.DOMAIN to "keyword:$value"
            "DOMAIN-REGEX" -> Field.DOMAIN to "regexp:$value"
            "GEOSITE" -> Field.DOMAIN to "geosite:${value.lowercase()}"
            "IP-CIDR", "IP-CIDR6" -> Field.IP to value
            "GEOIP" -> Field.IP to geoip(value)
            "SRC-IP-CIDR" -> Field.SOURCE to value
            "DST-PORT" -> Field.PORT to value.replace("/", ",")
            "SRC-PORT" -> Field.SOURCE_PORT to value.replace("/", ",")
            "NETWORK" -> {
                val network = value.lowercase()
                if (network != "tcp" && network != "udp") return null
                Field.NETWORK to network
            }
            // Android Clash clients match apps by package name under PROCESS-NAME
            "PROCESS-NAME" -> {
                if (!PACKAGE_NAME.matches(value) || value.endsWith(".exe", ignoreCase = true)) return null
                Field.PACKAGE to value
            }
            else -> return null // AND / OR / NOT, PROCESS-PATH, IP-ASN, IN-TYPE, ...
        }
        return Rule(mapped.first, mapped.second, target)
    }

    private fun geoip(code: String): String {
        val lower = code.lowercase()
        return if (lower == "lan" || lower == "private") "geoip:private" else "geoip:$lower"
    }

    private val PLAIN_IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?$")

    /** round 50: the first two nameservers Aeri's remote DNS understands */
    private fun clashDns(dns: Map<*, *>?): List<String> {
        val servers = (dns?.get("nameserver") as? List<*>)?.mapNotNull { it?.toString() } ?: return listOf()
        return servers.mapNotNull { dnsAddress(it) }.distinct().take(2)
    }

    /** round 50: https:// / tls:// / tcp:// / quic:// / a plain IP, without Clash's `#proxy` suffix */
    fun dnsAddress(server: String): String? {
        val address = server.substringBefore("#").trim()
        if (address.isEmpty()) return null
        val lower = address.lowercase()
        return when {
            lower.startsWith("https://") || lower.startsWith("tls://") ||
                lower.startsWith("tcp://") || lower.startsWith("quic://") -> address
            lower.startsWith("udp://") -> address.substring(6).takeIf { PLAIN_IP.matches(it) }
            PLAIN_IP.matches(address) -> address
            else -> null // system, dhcp://, rcode://, fakeip, hostnames of plain DNS
        }
    }

    // ---------------------------------------------------------------- groups (both formats)

    private class RawGroup(
        val name: String,
        val type: String,
        val members: List<String>,
        val defaultMember: String?,
        val probeUrl: String,
        val probeInterval: Int?,
    )

    private class Groups(val groups: List<Group>, val aliases: Map<String, Target>, val skipped: List<String>)

    private fun buildGroups(
        raw: Map<String, RawGroup>,
        nodeNames: Set<String>,
        direct: Set<String>,
        reject: Set<String>,
        strategyOf: (String) -> String?,
    ): Groups {
        fun flatten(name: String, visiting: MutableSet<String>, out: LinkedHashSet<String>) {
            if (name in nodeNames) {
                out.add(name)
                return
            }
            val group = raw[name] ?: return
            if (!visiting.add(name)) return
            group.members.forEach { flatten(it, visiting, out) }
            visiting.remove(name)
        }

        val groups = ArrayList<Group>()
        val aliases = LinkedHashMap<String, Target>()
        val skipped = ArrayList<String>()
        for (group in raw.values) {
            val strategy = strategyOf(group.type)
            if (strategy == null) {
                skipped.add(group.name)
                continue
            }
            val ordered = group.defaultMember?.takeIf { it in group.members }
                ?.let { listOf(it) + (group.members - it) } ?: group.members
            if (group.type == "select" || group.type == "selector") {
                // the default (first) choice of a select group decides where it sends traffic
                val first = ordered.firstOrNull()
                if (first != null && first in direct) {
                    aliases[group.name] = Target.Direct
                    continue
                }
                if (first != null && first in reject) {
                    aliases[group.name] = Target.Block
                    continue
                }
                if (ordered.none { it in nodeNames }) {
                    skipped.add(group.name)
                    continue
                }
            }
            val members = LinkedHashSet<String>()
            ordered.forEach { flatten(it, mutableSetOf(group.name), members) }
            if (members.isEmpty()) {
                when {
                    ordered.any { it in direct } -> aliases[group.name] = Target.Direct
                    ordered.any { it in reject } -> aliases[group.name] = Target.Block
                    else -> skipped.add(group.name) // e.g. only provider (use:) members
                }
                continue
            }
            groups.add(Group(
                name = group.name,
                type = group.type,
                strategy = strategy,
                members = members.toList(),
                probeUrl = group.probeUrl,
                probeInterval = group.probeInterval?.takeIf { it > 0 } ?: 300,
            ))
        }
        return Groups(groups, aliases, skipped)
    }

    private fun safeRegex(pattern: String): Regex? = try {
        Regex(pattern)
    } catch (_: Exception) {
        null
    }

    // ---------------------------------------------------------------- sing-box

    private val SING_BOX_GROUP_TYPES = setOf("selector", "urltest")
    private val SING_BOX_IGNORED_ACTIONS = setOf("sniff", "hijack-dns", "resolve", "route-options")

    fun parseSingBox(json: JsonObject): Config? {
        val outbounds = json.array("outbounds")?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            ?: return null
        val endpoints = json.array("endpoints")?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            ?: listOf()
        val nodeNames = LinkedHashSet<String>()
        val direct = mutableSetOf("DIRECT")
        val reject = mutableSetOf("REJECT")
        val rawGroups = LinkedHashMap<String, RawGroup>()
        for (outbound in outbounds + endpoints) {
            val tag = outbound.str("tag") ?: continue
            val type = outbound.str("type") ?: continue
            when (type) {
                "direct" -> direct.add(tag)
                "block" -> reject.add(tag)
                "dns" -> {}
                in SING_BOX_GROUP_TYPES -> rawGroups[tag] = RawGroup(
                    name = tag,
                    type = type,
                    members = outbound.strings("outbounds"),
                    defaultMember = outbound.str("default"),
                    probeUrl = outbound.str("url") ?: "",
                    probeInterval = outbound.str("interval")?.let { parseDuration(it) },
                )
                else -> nodeNames.add(tag)
            }
        }
        if (nodeNames.isEmpty()) return null

        val groups = buildGroups(rawGroups, nodeNames, direct, reject) { type ->
            when (type) {
                "urltest", "selector" -> STRATEGY_LEAST_PING
                else -> null
            }
        }
        // the direct / block outbound tags of this config are DIRECT / REJECT for its rules
        fun target(outbound: String) = when (outbound) {
            in direct -> "DIRECT"
            in reject -> "REJECT"
            else -> outbound
        }

        val route = json.obj("route")
        val rules = ArrayList<Rule>()
        var unsupported = 0
        var ruleSets = 0
        route?.array("rules")?.forEach { element ->
            val rule = element.takeIf { it.isJsonObject }?.asJsonObject ?: run {
                unsupported++
                return@forEach
            }
            val action = rule.str("action") ?: "route"
            if (action in SING_BOX_IGNORED_ACTIONS) return@forEach
            // the DNS hijack rule of older configs
            if (rule.str("protocol") == "dns" || rule.strings("protocol") == listOf("dns")) return@forEach
            if (rule.has("rule_set")) {
                ruleSets++
                return@forEach
            }
            val outbound = when (action) {
                "reject" -> "REJECT"
                "route" -> rule.str("outbound")?.let { target(it) }
                else -> null
            }
            if (outbound == null || rule.str("type") == "logical" || rule.bool("invert") == true) {
                unsupported++
                return@forEach
            }
            val parsed = singBoxRule(rule, outbound)
            if (parsed == null) unsupported++ else rules.addAll(parsed)
        }

        return Config(
            format = "sing-box",
            nodeNames = nodeNames,
            groups = groups.groups,
            aliases = groups.aliases,
            skippedGroups = groups.skipped,
            rules = rules,
            unsupportedRules = unsupported,
            ruleSetRules = ruleSets,
            finalTarget = route?.str("final"),
            dns = singBoxDns(json.obj("dns"), direct),
        )
    }

    private val SING_BOX_KNOWN_KEYS = setOf(
        "domain", "domain_suffix", "domain_keyword", "domain_regex", "geosite", "ip_cidr", "geoip",
        "ip_is_private", "port", "port_range", "source_ip_cidr", "source_port", "source_port_range",
        "network", "package_name", "outbound", "action", "type", "invert",
    )

    /**
     * round 50: sing-box ORs the destination fields (domain*, geosite, ip_cidr, geoip, ip_is_private)
     * and ANDs the rest; a route rule here holds one field, so only a rule with a single field group
     * is taken (its destination domains and IPs become two rules with the same target).
     */
    private fun singBoxRule(rule: JsonObject, target: String): List<Rule>? {
        if (rule.keySet().any { it !in SING_BOX_KNOWN_KEYS }) return null
        val destination = ArrayList<Rule>()
        rule.strings("domain").forEach { destination.add(Rule(Field.DOMAIN, "full:$it", target)) }
        rule.strings("domain_suffix").forEach { destination.add(Rule(Field.DOMAIN, "domain:${it.removePrefix(".")}", target)) }
        rule.strings("domain_keyword").forEach { destination.add(Rule(Field.DOMAIN, "keyword:$it", target)) }
        rule.strings("domain_regex").forEach { destination.add(Rule(Field.DOMAIN, "regexp:$it", target)) }
        rule.strings("geosite").forEach { destination.add(Rule(Field.DOMAIN, "geosite:${it.lowercase()}", target)) }
        rule.strings("ip_cidr").forEach { destination.add(Rule(Field.IP, it, target)) }
        rule.strings("geoip").forEach { destination.add(Rule(Field.IP, geoip(it), target)) }
        if (rule.bool("ip_is_private") == true) destination.add(Rule(Field.IP, "geoip:private", target))
        val ports = rule.strings("port") + rule.strings("port_range").map { it.replace(":", "-") }
        val sourcePorts = rule.strings("source_port") + rule.strings("source_port_range").map { it.replace(":", "-") }
        val fieldGroups = listOf(
            destination,
            ports.map { Rule(Field.PORT, it, target) },
            rule.strings("source_ip_cidr").map { Rule(Field.SOURCE, it, target) },
            sourcePorts.map { Rule(Field.SOURCE_PORT, it, target) },
            rule.strings("network").map { Rule(Field.NETWORK, it.lowercase(), target) },
            rule.strings("package_name").map { Rule(Field.PACKAGE, it, target) },
        ).filter { it.isNotEmpty() }
        return fieldGroups.singleOrNull()
    }

    private val SING_BOX_DNS_SKIP = setOf("local", "fakeip", "dhcp", "hosts", "resolved", "tailscale", "predefined")

    /** round 50: the first DNS server that does not go out directly */
    private fun singBoxDns(dns: JsonObject?, direct: Set<String>): List<String> {
        val servers = dns?.array("servers") ?: return listOf()
        for (element in servers) {
            val server = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            if (server.str("detour")?.let { it in direct } == true) continue
            val address = server.str("address")?.let { legacy ->
                if (legacy == "local" || legacy == "fakeip") null else dnsAddress(legacy)
            } ?: server.str("type")?.takeIf { it !in SING_BOX_DNS_SKIP }?.let { type ->
                val host = server.str("server") ?: return@let null
                val port = server.get("server_port")?.takeIf { it.isJsonPrimitive }?.asString
                val hostPort = if (port.isNullOrEmpty()) host else "$host:$port"
                when (type) {
                    "https", "h3" -> "https://$hostPort${server.str("path") ?: "/dns-query"}"
                    "tls" -> "tls://$hostPort"
                    "quic" -> "quic://$hostPort"
                    "tcp" -> "tcp://$hostPort"
                    "udp" -> hostPort.takeIf { PLAIN_IP.matches(it) }
                    else -> null
                }
            }
            if (address != null) return listOf(address)
        }
        return listOf()
    }

    /** round 50: sing-box durations ("30s", "3m", "1h", "1m30s") in seconds */
    fun parseDuration(text: String): Int? {
        val match = Regex("(\\d+)(ms|s|m|h)").findAll(text.trim()).toList()
        if (match.isEmpty()) return text.trim().toIntOrNull()
        var seconds = 0L
        for (m in match) {
            val value = m.groupValues[1].toLong()
            seconds += when (m.groupValues[2]) {
                "h" -> value * 3600
                "m" -> value * 60
                "s" -> value
                else -> 0L
            }
        }
        return seconds.toInt().takeIf { it > 0 }
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.bool(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.array(key: String): JsonArray? = get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    /** round 50: sing-box takes a single value or a list for most rule fields; numbers become text */
    private fun JsonObject.strings(key: String): List<String> {
        val element: JsonElement = get(key) ?: return listOf()
        val items = if (element.isJsonArray) element.asJsonArray.toList() else listOf(element)
        return items.filter { it.isJsonPrimitive }.map { it.asString }.filter { it.isNotEmpty() }
    }

    // ---------------------------------------------------------------- rules

    /**
     * round 50: where [name] (a rule target of the config) goes once imported. [importedGroups] are
     * the groups that did become balancers, [importedNodes] the nodes that did become profiles; a
     * name that is neither (a skipped group, a node that failed to parse) goes to 代理.
     */
    fun resolveTarget(
        config: Config,
        name: String,
        importedGroups: Set<String>,
        importedNodes: Set<String>,
    ): Target {
        if (name in CLASH_DIRECT) return Target.Direct
        if (name in CLASH_REJECT) return Target.Block
        config.aliases[name]?.let { return it }
        if (name in importedGroups) return Target.Balancer(name)
        if (name in importedNodes && name in config.nodeNames) return Target.Node(name)
        return Target.Proxy
    }

    /**
     * round 50: merges consecutive rules with the same field and resolved target into one route rule
     * (values within a field are ORed by the core, so the result matches the same traffic in the same
     * order). At most [cap] route rules; the source rules past it are counted in [MergeResult.droppedByCap].
     */
    fun mergeRules(rules: List<Rule>, cap: Int = MAX_RULES, resolve: (String) -> Target): MergeResult {
        val plans = ArrayList<RulePlan>()
        var values = LinkedHashSet<String>()
        var field: Field? = null
        var target: Target? = null
        var dropped = 0
        fun flush() {
            val f = field ?: return
            plans.add(RulePlan(f, values.toList(), target!!))
            values = LinkedHashSet()
            field = null
        }
        for (rule in rules) {
            val resolved = resolve(rule.target)
            if (rule.field == field && resolved == target) {
                values.add(rule.value)
                continue
            }
            flush()
            if (plans.size >= cap) {
                dropped++
                continue
            }
            field = rule.field
            target = resolved
            values.add(rule.value)
        }
        flush()
        return MergeResult(plans, dropped)
    }
}
