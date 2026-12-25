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

package io.nekohasekai.sagernet.fmt.internal

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import java.util.regex.PatternSyntaxException

/**
 * round 51: the members a load balancer would use, picked as ConfigBuilder.resolveChain picks them
 * (a group balancer: the group's nodes without those its 排除 regex matches, only those its 包含
 * regex matches, and without chains, balancers, v2ray custom configs and the group's own front /
 * landing proxy). The balancer settings warn before saving one that would have none, and its node
 * card says so instead of the balancer silently closing every connection.
 */
object BalancerMembers {

    /** the members of a group balancer, or null when one of its filters is not a valid regex */
    fun ofGroup(selfId: Long, groupId: Long, nameFilter: String, nameFilter1: String): List<ProxyEntity>? {
        val exclude: Regex?
        val include: Regex?
        try {
            exclude = nameFilter.takeIf { it.isNotEmpty() }?.let { Regex(it) }
            include = nameFilter1.takeIf { it.isNotEmpty() }?.let { Regex(it) }
        } catch (_: PatternSyntaxException) {
            return null
        }
        val hops = SagerDatabase.groupDao.getById(groupId)
            ?.let { setOf(it.frontProxy, it.landingProxy) } ?: emptySet()
        return SagerDatabase.proxyDao.getByGroup(groupId).filter { item ->
            if (item.id == selfId || item.id in hops) return@filter false
            when (item.type) {
                ProxyEntity.TYPE_BALANCER, ProxyEntity.TYPE_CHAIN -> return@filter false
                ProxyEntity.TYPE_CONFIG -> if (item.configBean?.type == "v2ray") return@filter false
            }
            val name = item.requireBean().name ?: ""
            (exclude == null || !exclude.containsMatchIn(name)) && (include == null || include.containsMatchIn(name))
        }
    }

    /** the members of [balancer] (a load balancer node), or null when a filter is not a valid regex */
    fun of(balancer: ProxyEntity): List<ProxyEntity>? {
        val bean = balancer.balancerBean ?: return emptyList()
        return if (bean.type == BalancerBean.TYPE_GROUP) {
            ofGroup(balancer.id, bean.groupId ?: 0L, bean.nameFilter ?: "", bean.nameFilter1 ?: "")
        } else {
            val proxies = bean.proxies ?: return emptyList()
            if (proxies.isEmpty()) emptyList()
            else SagerDatabase.proxyDao.getEntities(proxies).filter { it.id != balancer.id }
        }
    }

    /**
     * the member with the lowest latency of the latest results (the balancer's probes, written to
     * the nodes by ProxyInstance, or a URL test). The core does not tell which member it picks.
     */
    fun fastest(members: List<ProxyEntity>): ProxyEntity? =
        members.filter { it.status == 1 && it.ping > 0 }.minByOrNull { it.ping }
}
