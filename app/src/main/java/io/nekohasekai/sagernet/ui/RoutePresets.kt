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

import android.content.Context
import androidx.annotation.StringRes
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase

/**
 * round 49: 规则预设包 offered by the route page's "规则预设" action. Each pack is one or more
 * enabled rules; a domain list and an IP list are separate rules (in one rule they would both
 * have to match). All geosite lists used here are in the bundled v2fly domain-list-community.
 */
object RoutePresets {

    private const val PROXY = 0L
    private const val DIRECT = -1L
    private const val BLOCK = -2L

    class PackRule(@StringRes val name: Int, val domains: String = "", val ip: String = "", val outbound: Long)

    class Pack(@StringRes val title: Int, val rules: List<PackRule>)

    /** in priority order: blocking first, then the proxied services, then 国内直连 */
    val packs = listOf(
        Pack(
            R.string.route_preset_ads, listOf(
                PackRule(R.string.route_preset_ads, domains = "geosite:category-ads-all", outbound = BLOCK),
            )
        ),
        Pack(
            R.string.route_preset_ai, listOf(
                PackRule(
                    R.string.route_preset_ai,
                    domains = "geosite:openai\ngeosite:anthropic\ndomain:gemini.google.com",
                    outbound = PROXY,
                ),
            )
        ),
        Pack(
            R.string.route_preset_streaming, listOf(
                PackRule(
                    R.string.route_preset_streaming,
                    domains = "geosite:netflix\ngeosite:youtube\ngeosite:disney\ngeosite:spotify",
                    outbound = PROXY,
                ),
            )
        ),
        Pack(
            R.string.route_preset_cn, listOf(
                PackRule(R.string.route_preset_cn_domain, domains = "geosite:cn", outbound = DIRECT),
                PackRule(R.string.route_preset_cn_ip, ip = "geoip:cn\ngeoip:private", outbound = DIRECT),
            )
        ),
    )

    /**
     * round 49: adds the chosen packs at the top of the list, keeping [packs]' order among them; a pack
     * with a rule whose name already exists is skipped. Returns (rules added, packs skipped).
     */
    suspend fun apply(context: Context, chosen: List<Pack>): Pair<Int, Int> {
        val names = SagerDatabase.rulesDao.allRules().mapTo(HashSet()) { it.name }
        val rules = ArrayList<RuleEntity>()
        var skipped = 0
        for (pack in chosen) {
            val packRules = pack.rules.map {
                RuleEntity(
                    name = context.getString(it.name),
                    domains = it.domains,
                    ip = it.ip,
                    outbound = it.outbound,
                    enabled = true,
                )
            }
            if (packRules.any { it.name in names }) {
                skipped++
            } else {
                rules.addAll(packRules)
            }
        }
        // inserted at the top one by one, so in reverse
        for (rule in rules.asReversed()) ProfileManager.createRule(rule, top = true)
        return rules.size to skipped
    }

}
