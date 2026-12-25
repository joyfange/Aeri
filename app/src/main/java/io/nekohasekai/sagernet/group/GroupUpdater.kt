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

package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.SubscriptionType
import io.nekohasekai.sagernet.bg.SubscriptionReminder
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import libexclavecore.HTTPClient
import libexclavecore.HTTPResponse
import libexclavecore.Libexclavecore
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

@Suppress("EXPERIMENTAL_API_USAGE")
abstract class GroupUpdater {

    abstract suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    )

    /**
     * Round 30: the HTTP client every subscription download goes through. The body is capped at
     * [SUBSCRIPTION_MAX_BYTES] (a broken or hostile server answering with an endless body used to be
     * read whole into memory until the app ran out of it).
     */
    protected fun newSubscriptionClient(subscription: SubscriptionBean): HTTPClient = Libexclavecore.newHttpClient().apply {
        // upstream (0.17.86): a pinned certificate hash / skipping certificate verification per subscription
        if (subscription.pinnedCertificateSha256.isNotEmpty()) {
            pinCertificateSha256(subscription.pinnedCertificateSha256)
        }
        if (subscription.allowInsecure) {
            insecureSkipVerify()
        }
        if (SagerNet.started && DataStore.startedProfile > 0) {
            useUDS(SagerNet.deviceStorage.noBackupFilesDir.toString() + "/ipc.sock")
        }
        setMaxContentLength(SUBSCRIPTION_MAX_BYTES)
    }

    /**
     * Round 30: runs one request on a fresh [newSubscriptionClient], reads the (capped) body while the
     * client is open, and always closes the client afterwards (it was never closed before, leaking its
     * transport on every update). The returned response keeps its body and headers.
     */
    protected fun fetchWithSubscriptionClient(
        subscription: SubscriptionBean,
        build: libexclavecore.HTTPRequest.() -> Unit,
    ): HTTPResponse {
        val client = newSubscriptionClient(subscription)
        try {
            val response = client.newRequest().apply(build).execute()
            try {
                response.getContent() // read the body now; GetContent keeps it for later calls
            } catch (e: Exception) {
                // round 47: the cap of the core says so in English; say it in the user's words
                if (e.message?.contains("response body too large") == true) {
                    error(app.getString(R.string.subscription_too_large))
                }
                throw e
            }
            return response
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Round 47: a local (content://) subscription read with the same cap as a download
     * ([SUBSCRIPTION_MAX_BYTES]); a bigger file fails with subscription_too_large instead of being
     * read whole into memory. Null when the file can not be opened.
     */
    protected fun readSubscriptionFile(uri: android.net.Uri): ByteArray? =
        app.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > SUBSCRIPTION_MAX_BYTES) error(app.getString(R.string.subscription_too_large))
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }

    /**
     * Round 30: the name filters left nothing of a subscription that did have nodes. Updating would
     * delete every node of the group, so an automatic update keeps the group as it is and fails with a
     * message, and an update by the user asks first.
     */
    protected suspend fun checkNameFilterKeepsNodes(
        proxyGroup: ProxyGroup,
        parsedCount: Int,
        filteredCount: Int,
        userInterface: GroupManager.Interface?,
        byUser: Boolean,
    ) {
        if (parsedCount == 0 || filteredCount > 0) return
        if (SagerDatabase.proxyDao.countByGroup(proxyGroup.id) == 0L) return
        if (byUser && userInterface != null &&
            userInterface.confirm(app.getString(R.string.subscription_filter_removes_all_confirm, parsedCount))
        ) return
        // round 53: its own type so that the failure reads as 过滤后没有节点
        throw SubscriptionFailure.FilterEmptyException(app.getString(R.string.subscription_filter_removes_all, parsedCount))
    }

    data class Progress(
        var max: Int
    ) {
        var progress by AtomicInteger()
    }

    companion object {

        const val SUBSCRIPTION_MAX_BYTES = 32L * 1024 * 1024

        val updating = Collections.synchronizedSet<Long>(mutableSetOf())
        val progress = Collections.synchronizedMap<Long, Progress>(mutableMapOf())

        fun startUpdate(proxyGroup: ProxyGroup, byUser: Boolean) {
            runOnDefaultDispatcher {
                executeUpdate(proxyGroup, byUser)
            }
        }

        suspend fun executeUpdate(proxyGroup: ProxyGroup, byUser: Boolean): Boolean {
            return coroutineScope {
                if (!updating.add(proxyGroup.id)) cancel()
                GroupManager.postReload(proxyGroup.id)

                val subscription = proxyGroup.subscription!!
                val connected = SagerNet.started && DataStore.startedProfile > 0
                val userInterface = GroupManager.userInterface

                if (subscription.updateWhenConnectedOnly && !connected) {
                    if (!byUser || userInterface == null) {
                        finishUpdate(proxyGroup)
                        cancel()
                    } else {
                        if (!userInterface.confirm(app.getString(R.string.update_subscription_warning))) {
                            finishUpdate(proxyGroup)
                            cancel()
                        }
                    }
                }

                try {
                    when (subscription.type) {
                        SubscriptionType.RAW -> RawUpdater
                        SubscriptionType.SIP008 -> SIP008Updater
                        SubscriptionType.AGE -> AgeUpdater
                        else -> error("unsupported")
                    }.doUpdate(proxyGroup, subscription, userInterface, byUser)
                    // round 53: the card no longer shows the last failure
                    if (SubscriptionFailure.clear(proxyGroup.id)) GroupManager.postReload(proxyGroup.id)
                    // round 48: 订阅到期与流量提醒 with the userinfo just fetched
                    try {
                        SubscriptionReminder.checkGroup(proxyGroup.id)
                    } catch (e: Exception) {
                        Logs.w(e)
                    }
                    true
                } catch (e: Throwable) {
                    Logs.w(e)
                    // round 53: a short reason, kept for the group card until the next good update
                    val failure = if (e is CancellationException) null else SubscriptionFailure.classify(e)
                    if (failure != null) SubscriptionFailure.record(proxyGroup.id, failure)
                    if (byUser && userInterface != null) {
                        userInterface.onUpdateFailure(
                            proxyGroup,
                            failure?.let {
                                app.getString(R.string.subscription_failure_snackbar, proxyGroup.displayName(), it.message(app))
                            } ?: e.readableMessage
                        )
                    }
                    finishUpdate(proxyGroup)
                    false
                }
            }
        }


        suspend fun finishUpdate(proxyGroup: ProxyGroup) {
            updating.remove(proxyGroup.id)
            progress.remove(proxyGroup.id)
            GroupManager.postUpdate(proxyGroup)
        }

    }

}