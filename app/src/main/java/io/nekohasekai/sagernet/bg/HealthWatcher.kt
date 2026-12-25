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

package io.nekohasekai.sagernet.bg

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.TunImplementation
import io.nekohasekai.sagernet.bg.test.V2RayTestInstance
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.LatencyHistory
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libexclavecore.Libexclavecore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * round 48: 自动切换节点. Runs in the service process while the service is connected (started and
 * stopped by [BaseService.Interface]): every 1 / 3 / 5 / 10 minutes it URL-tests the running node
 * through the running core. When that fails twice in a row, or answers slower than the threshold,
 * it URL-tests the other nodes of the same group (at most [MAX_CANDIDATES], as many at a time as
 * URL 测试 does) and switches to the fastest working one like a tap on its card while connected
 * (DataStore.selectedProxy, then a reload of the service), with a notification. A group with a
 * single node, a balancer or a chain is never switched, and switches are at least
 * [COOLDOWN_MS] apart. The settings are read on every round, so turning it on or off needs no
 * reconnect.
 */
class HealthWatcher(private val service: BaseService.Interface) {

    companion object {
        const val CHANNEL = "service-health"
        private const val NOTIFICATION_ID = 4801
        private const val MAX_CANDIDATES = 30
        private const val COOLDOWN_MS = 2 * 60 * 1000L
        private const val FAILURES_TO_SWITCH = 2

        /** round 48: per process, so the cooldown holds across the reload a switch causes */
        @Volatile
        private var lastSwitchAt = 0L
    }

    private var job: Job? = null
    private var failures = 0

    fun start() {
        if (job?.isActive == true) return
        failures = 0
        job = runOnDefaultDispatcher {
            while (true) {
                val minutes = DataStore.healthCheckInterval.takeIf { it in 1..60 } ?: 3
                // round 48: while turned off, look at the setting again every minute
                delay(if (DataStore.healthAutoSwitch) minutes * 60_000L else 60_000L)
                if (!DataStore.healthAutoSwitch) {
                    failures = 0
                    continue
                }
                try {
                    checkOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun isGroupNode(profile: ProxyEntity) =
        profile.type != ProxyEntity.TYPE_BALANCER && profile.type != ProxyEntity.TYPE_CHAIN

    /** round 48: a browser forwarder needs the app's screen, the URL test skips it as well */
    private fun usesBrowserForwarder(profile: ProxyEntity): Boolean {
        val bean = profile.requireBean() as? StandardV2RayBean ?: return false
        return when (bean.type) {
            "ws" -> bean.wsUseBrowserForwarder == true
            "splithttp" -> bean.shUseBrowserForwarder == true
            else -> false
        }
    }

    private suspend fun checkOnce() {
        val data = service.data
        if (data.state != BaseService.State.Connected) return
        val proxy = data.proxy ?: return
        val current = proxy.profile
        if (!isGroupNode(current)) return

        val link = DataStore.connectionTestURL
        val timeout = DataStore.connectionTestTimeout.takeIf { it in 500..60000 } ?: 5000
        val threshold = DataStore.healthLatencyThreshold.takeIf { it > 0 } ?: 1500

        val currentMs = try {
            withContext(Dispatchers.IO) {
                Libexclavecore.urlTest(proxy.v2rayPoint, "", link, timeout, DataStore.unifiedDelay)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.d("HealthWatcher: ${current.displayName()} failed: ${e.readableMessage}")
            -1
        }

        if (currentMs > 0) {
            failures = 0
            if (currentMs <= threshold) return
        } else {
            failures++
            if (failures < FAILURES_TO_SWITCH) return
        }
        if (System.currentTimeMillis() - lastSwitchAt < COOLDOWN_MS) return

        val groupNodes = SagerDatabase.proxyDao.getByGroup(current.groupId)
        if (groupNodes.size <= 1) return
        // round 48: the nodes known to work first, fastest first, then the rest
        val candidates = groupNodes
            .filter { it.id != current.id && isGroupNode(it) && !usesBrowserForwarder(it) }
            .sortedBy { if (it.status == 1 && it.ping > 0) it.ping else Int.MAX_VALUE }
            .take(MAX_CANDIDATES)
        if (candidates.isEmpty()) return

        val results = testAll(candidates, link, timeout)
        if (service.data.state != BaseService.State.Connected || service.data.proxy !== proxy) return
        service.data.binder.broadcast { it.observatoryResultsUpdated(current.groupId) }

        val best = results.minByOrNull { it.second } ?: return
        // round 48: a slow node is only left for a faster one
        if (currentMs > 0 && best.second >= currentMs) return

        lastSwitchAt = System.currentTimeMillis()
        failures = 0
        Logs.d("HealthWatcher: switching from ${current.displayName()} ($currentMs ms) to ${best.first.displayName()} (${best.second} ms)")
        DataStore.selectedProxy = best.first.id
        notifySwitched(best.first.displayName(), best.second)
        // round 48: the reload stops this watcher, so it runs outside of its job
        runOnMainDispatcher {
            if (DataStore.selectedProxy == best.first.id) service.forceLoad()
        }
    }

    /** round 48: URL-tests [candidates] like URL 测试 and saves each result on its node */
    private suspend fun testAll(
        candidates: List<ProxyEntity>, link: String, timeout: Int,
    ): List<Pair<ProxyEntity, Int>> {
        val queue = ConcurrentLinkedQueue(candidates)
        val results = ConcurrentHashMap<Long, Pair<ProxyEntity, Int>>()
        val concurrency = DataStore.connectionTestConcurrency.coerceIn(1, 32)
        val protectPath = if (DataStore.tunImplementation == TunImplementation.SYSTEM && DataStore.serviceMode == Key.MODE_VPN) {
            SagerNet.deviceStorage.noBackupFilesDir.toString() + "/protect_path"
        } else ""
        coroutineScope {
            repeat(concurrency) {
                launch {
                    while (true) {
                        val profile = queue.poll() ?: break
                        try {
                            val result = V2RayTestInstance(profile, link, timeout, protectPath).use {
                                it.doTest()
                            }
                            if (result > 0) {
                                profile.status = 1
                                profile.ping = result
                                profile.error = null
                                results[profile.id] = profile to result
                            } else {
                                profile.status = 3
                                profile.ping = 0
                                profile.error = app.getString(R.string.latency_not_measured)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            profile.status = 3
                            profile.error = e.readableMessage
                        }
                        // round 48: 测速历史 (the periodic check of the running node is not kept: at
                        // a 1 minute interval it would push the URL test results out of the 50 kept)
                        LatencyHistory.record(profile.groupId, profile.id, if (profile.status == 1) profile.ping else -1)
                        try {
                            SagerDatabase.proxyDao.updateProxy(profile)
                        } catch (e: Exception) {
                            Logs.w(e)
                        }
                    }
                }
            }
        }
        return results.values.toList()
    }

    @SuppressLint("MissingPermission")
    private fun notifySwitched(name: String, ms: Int) {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_service_active)
            .setContentTitle(app.getString(R.string.health_switch_title))
            .setContentText(app.getString(R.string.health_switched_to, name, ms))
            .setContentIntent(SagerNet.configureIntent(app))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        try {
            NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Logs.w(e)
        }
    }
}
