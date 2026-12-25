/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.ui

import android.os.Build
import androidx.annotation.StringRes
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.RuleSetManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.listByLineOrComma
import io.nekohasekai.sagernet.utils.PackageCache
import java.net.InetAddress

/**
 * round 52: 规则命中测试. Walks the enabled rules of the route page in their order the way
 * ConfigBuilder turns them into v2ray field rules (the conditions of one rule are ANDed; a rule with
 * rule sets becomes a domain rule and an IP rule that are alternatives of each other) and reports the
 * first rule that surely matches. Conditions that only the core can decide (geosite: / geoip: lists,
 * ports, protocols, the network, an IP rule for a domain that would have to be resolved) make the
 * rule "需核心判断": it is listed and the walk goes on. libexclavecore exposes no routing / geosite
 * lookup, so those lists are not evaluated here.
 */
object RouteMatchTester {

    /** three-valued logic of one condition */
    private enum class Tri { YES, NO, UNKNOWN }

    class Step(val rule: RuleEntity, @StringRes val reason: Int, val skipped: Boolean)

    class Result(
        /** rules before the match that the core decides, and rules skipped as the config builder does */
        val steps: List<Step>,
        val match: RuleEntity?,
    )

    /** the parsed input: a domain or an IP address */
    class Target(val domain: String?, val ip: ByteArray?)

    /** "https://www.Example.com:443/x" -> www.example.com; "[::1]:80" -> ::1; null when empty */
    fun parseTarget(input: String): Target? {
        var host = input.trim()
        if (host.isEmpty()) return null
        host = host.substringAfter("://")
        host = host.substringBefore('/').substringBefore('?').substringBefore('#')
        host = host.substringAfterLast('@')
        if (host.startsWith("[")) {
            host = host.substringAfter('[').substringBefore(']')
        } else if (host.count { it == ':' } == 1) {
            host = host.substringBefore(':')
        }
        host = host.trimEnd('.').lowercase()
        if (host.isEmpty()) return null
        parseIp(host)?.let { return Target(null, it) }
        if (host.contains(':') || host.any { it.isWhitespace() }) return null
        return Target(host, null)
    }

    /** literal IPv4 / IPv6 only (never a DNS lookup) */
    private fun parseIp(text: String): ByteArray? {
        if (IPV4.matches(text)) {
            val parts = text.split('.').map { it.toInt() }
            if (parts.any { it > 255 }) return null
            return ByteArray(4) { parts[it].toByte() }
        }
        if (text.contains(':') && IPV6_CHARS.matches(text)) {
            return try {
                InetAddress.getByName(text).address
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    private fun inCidr(ip: ByteArray, cidr: String): Boolean {
        val address = parseIp(cidr.substringBefore('/').trim()) ?: return false
        if (address.size != ip.size) return false
        val bits = address.size * 8
        val prefix = if (cidr.contains('/')) {
            cidr.substringAfter('/').trim().toIntOrNull() ?: return false
        } else {
            bits
        }
        if (prefix !in 0..bits) return false
        var left = prefix
        for (i in address.indices) {
            if (left <= 0) break
            val mask = if (left >= 8) 0xFF else (0xFF shl (8 - left)) and 0xFF
            if ((address[i].toInt() and mask) != (ip[i].toInt() and mask)) return false
            left -= 8
        }
        return true
    }

    private fun isPrivate(ip: ByteArray) = PRIVATE.any { inCidr(ip, it) }

    private fun matchDomainEntry(domain: String, raw: String): Tri {
        val entry = raw.trim()
        val lower = entry.lowercase()
        return when {
            lower.startsWith("geosite:") || lower.startsWith("ext:") || lower.startsWith("ext-domain:") -> Tri.UNKNOWN
            lower.startsWith("full:") -> yes(domain == lower.removePrefix("full:"))
            lower.startsWith("domain:") -> {
                val value = lower.removePrefix("domain:")
                yes(domain == value || domain.endsWith(".$value"))
            }
            lower.startsWith("keyword:") -> yes(domain.contains(lower.removePrefix("keyword:")))
            lower.startsWith("dotless:") -> yes(!domain.contains('.') && domain.contains(lower.removePrefix("dotless:")))
            lower.startsWith("regexp:") -> try {
                // v2ray (Go regexp MatchString) looks for the pattern anywhere in the domain
                yes(Regex(entry.substring("regexp:".length)).containsMatchIn(domain))
            } catch (_: Exception) {
                Tri.NO
            }
            // a plain string is a substring match in v2ray
            else -> yes(domain.contains(lower))
        }
    }

    private fun matchIpEntry(ip: ByteArray, raw: String): Tri {
        val lower = raw.trim().lowercase()
        return when {
            lower == "geoip:private" -> yes(isPrivate(ip))
            lower == "geoip:!private" -> yes(!isPrivate(ip))
            lower.startsWith("geoip:") || lower.startsWith("ext:") || lower.startsWith("ext-ip:") -> Tri.UNKNOWN
            else -> yes(inCidr(ip, lower))
        }
    }

    private fun yes(value: Boolean) = if (value) Tri.YES else Tri.NO

    private fun any(values: List<Tri>): Tri = when {
        values.any { it == Tri.YES } -> Tri.YES
        values.any { it == Tri.UNKNOWN } -> Tri.UNKNOWN
        else -> Tri.NO
    }

    /** a domain list / IP list condition, with the reason when the core decides */
    private class Cond(val value: Tri, val reason: Int)

    private fun domainCond(target: Target, entries: List<String>): Cond {
        val domain = target.domain ?: return Cond(Tri.NO, 0) // a bare IP carries no domain
        return Cond(any(entries.map { matchDomainEntry(domain, it) }), R.string.route_test_reason_geo)
    }

    private fun ipCond(target: Target, entries: List<String>): Cond {
        val ip = target.ip
        if (ip == null) {
            // a domain meets IP conditions only once the core resolves it (IPIfNonMatch / IPOnDemand)
            return if (DataStore.domainStrategy == "AsIs") Cond(Tri.NO, 0) else Cond(Tri.UNKNOWN, R.string.route_test_reason_resolve)
        }
        return Cond(any(entries.map { matchIpEntry(ip, it) }), R.string.route_test_reason_geo)
    }

    /**
     * Runs off the main thread (database, package list, rule set files).
     * @param packageInput a package name or a UID, may be empty
     */
    fun test(target: Target, packageInput: String): Result {
        val rules = SagerDatabase.rulesDao.enabledRules()
        val steps = ArrayList<Step>()
        val isVpn = DataStore.serviceMode == Key.MODE_VPN
        val pkg = packageInput.trim()
        var targetUid: Int? = null
        if (pkg.isNotEmpty()) {
            PackageCache.awaitLoadSync()
            targetUid = pkg.toIntOrNull() ?: PackageCache[pkg]
        }
        val ruleSetCache = HashMap<String, RuleSetManager.RuleSet?>()

        for (rule in rules) {
            // the config builder skips these rules (with an alert) instead of applying them
            if (rule.outbound > 0L && ProfileManager.getProfile(rule.outbound) == null) {
                steps.add(Step(rule, R.string.route_outbound_invalid, true))
                continue
            }
            var uidCond: Cond? = null
            if (rule.packages.isNotEmpty() || rule.customPackageNames.isNotEmpty()) {
                if (!isVpn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    steps.add(Step(rule, R.string.route_test_reason_proxy_mode, true))
                    continue
                }
                PackageCache.awaitLoadSync()
                val names = rule.customPackageNames.ifEmpty { rule.packages }
                val uids = names.mapNotNull { it.toIntOrNull() ?: PackageCache[it] }
                if (uids.isEmpty()) continue // every app of the rule is uninstalled: skipped by the builder
                uidCond = when {
                    pkg.isEmpty() -> Cond(Tri.UNKNOWN, R.string.route_test_reason_app)
                    targetUid != null -> Cond(yes(targetUid in uids), 0)
                    else -> Cond(yes(pkg in names), 0)
                }
            }
            val others = when {
                rule.port.isNotEmpty() || rule.sourcePort.isNotEmpty() || rule.network.isNotEmpty() ||
                        rule.source.isNotEmpty() || rule.protocol.isNotEmpty() || rule.attrs.isNotEmpty() ->
                    Cond(Tri.UNKNOWN, R.string.route_test_reason_conditions)
                rule.ssid.isNotEmpty() || rule.networkType.isNotEmpty() -> Cond(Tri.UNKNOWN, R.string.route_test_reason_network)
                else -> null
            }
            val ownDomains = rule.domains.listByLineOrComma()
            val ownIps = rule.ip.listByLineOrComma()

            // one v2ray field rule: every present condition must hold
            fun fieldRule(domains: List<String>, ips: List<String>): Cond? {
                val conds = ArrayList<Cond>()
                if (domains.isNotEmpty()) conds.add(domainCond(target, domains))
                if (ips.isNotEmpty()) conds.add(ipCond(target, ips))
                uidCond?.let { conds.add(it) }
                others?.let { conds.add(it) }
                if (conds.isEmpty()) return null
                conds.firstOrNull { it.value == Tri.NO }?.let { return it }
                conds.firstOrNull { it.value == Tri.UNKNOWN }?.let { return it }
                return Cond(Tri.YES, 0)
            }

            val fieldRules = ArrayList<Cond>()
            if (rule.ruleSets.isBlank()) {
                fieldRule(ownDomains, ownIps)?.let { fieldRules.add(it) }
            } else {
                val sets = RuleSetManager.parseUrls(rule.ruleSets).mapNotNull { entry ->
                    ruleSetCache.getOrPut(entry) {
                        // the copy on disk only: a test never downloads
                        try {
                            RuleSetManager.fileOf(entry).takeIf { it.isFile }?.let { RuleSetManager.parseFile(it) }
                        } catch (e: Exception) {
                            Logs.w(e)
                            null
                        }
                    }
                }
                if (sets.isEmpty()) {
                    if (ownDomains.isNotEmpty() || ownIps.isNotEmpty()) fieldRule(ownDomains, ownIps)?.let { fieldRules.add(it) }
                } else {
                    val setDomains = sets.flatMap { it.domains }
                    val setIps = sets.flatMap { it.ips }
                    if (setDomains.isNotEmpty() || ownDomains.isNotEmpty()) {
                        fieldRule(ownDomains + setDomains, emptyList())?.let { fieldRules.add(it) }
                    }
                    if (setIps.isNotEmpty() || ownIps.isNotEmpty()) {
                        fieldRule(emptyList(), ownIps + setIps)?.let { fieldRules.add(it) }
                    }
                }
            }
            when {
                fieldRules.any { it.value == Tri.YES } -> return Result(steps, rule)
                fieldRules.any { it.value == Tri.UNKNOWN } -> steps.add(
                    Step(rule, fieldRules.first { it.value == Tri.UNKNOWN }.reason, false)
                )
            }
        }
        return Result(steps, null)
    }

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val IPV6_CHARS = Regex("^[0-9a-f:.]+$")

    /** geoip:private, as in v2ray's geoip list */
    private val PRIVATE = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16", "198.18.0.0/15",
        "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4", "255.255.255.255/32",
        "::/128", "::1/128", "fc00::/7", "fe80::/10", "ff00::/8",
    )
}
