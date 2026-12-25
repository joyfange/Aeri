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

package io.nekohasekai.sagernet.group

import android.content.Context
import com.google.gson.JsonParseException
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.readableMessage
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * round 53: why a subscription update failed, in a few words for the group card and the snackbar.
 * The last failure of each group is kept in [DataStore.subscriptionUpdateFailures] until an update
 * of it succeeds; [retryable] failures are retried by the automatic update (SubscriptionUpdater).
 */
class SubscriptionFailure(val kind: Kind, val code: Int = 0, val detail: String = "") {

    enum class Kind { NETWORK, TIMEOUT, CERTIFICATE, HTTP, TOO_LARGE, WEB_PAGE, PARSE, NO_NODES, FILTER_EMPTY, OTHER }

    /** round 53: the name filters left nothing (see GroupUpdater.checkNameFilterKeepsNodes) */
    class FilterEmptyException(message: String) : IllegalStateException(message)

    /** a network error or a server error, which may pass by itself */
    val retryable get() = kind == Kind.NETWORK || kind == Kind.TIMEOUT || (kind == Kind.HTTP && code >= 500)

    fun message(context: Context): String = when (kind) {
        Kind.NETWORK -> context.getString(R.string.subscription_failure_network)
        Kind.TIMEOUT -> context.getString(R.string.subscription_failure_timeout)
        Kind.CERTIFICATE -> context.getString(R.string.subscription_failure_certificate)
        Kind.HTTP -> when {
            code == 401 || code == 403 -> context.getString(R.string.subscription_failure_http_auth, code)
            code == 404 || code == 410 -> context.getString(R.string.subscription_failure_http_not_found, code)
            code >= 500 -> context.getString(R.string.subscription_failure_http_server, code)
            else -> context.getString(R.string.subscription_failure_http_client, code)
        }
        Kind.TOO_LARGE -> context.getString(R.string.subscription_failure_too_large)
        Kind.WEB_PAGE -> context.getString(R.string.subscription_failure_web_page)
        Kind.PARSE -> context.getString(R.string.subscription_failure_parse)
        Kind.NO_NODES -> context.getString(R.string.subscription_failure_no_nodes)
        Kind.FILTER_EMPTY -> context.getString(R.string.subscription_failure_filter_empty)
        Kind.OTHER -> detail.take(80).ifBlank { context.getString(R.string.subscription_failure_unknown) }
    }

    companion object {

        private val HTTP_STATUS = Regex("""\bHTTP (\d{3})\b""")
        private val TIMEOUT_WORDS = listOf("timeout", "timed out", "deadline exceeded")
        private val CERTIFICATE_WORDS = listOf("x509", "certificate", "tls:", "handshake")
        private val NETWORK_WORDS = listOf(
            "dial tcp", "dial udp", "no such host", "lookup ", "connection refused", "connection reset",
            "network is unreachable", "no route to host", "broken pipe", "unexpected eof", "eof",
            "proxyconnect", "i/o", "socket", "unreachable",
        )

        fun classify(e: Throwable): SubscriptionFailure {
            val message = e.readableMessage
            val lower = message.lowercase()
            if (e is FilterEmptyException) return SubscriptionFailure(Kind.FILTER_EMPTY, detail = message)
            when (message) {
                app.getString(R.string.subscription_too_large) -> return SubscriptionFailure(Kind.TOO_LARGE)
                app.getString(R.string.subscription_returned_web_page) -> return SubscriptionFailure(Kind.WEB_PAGE)
                app.getString(R.string.no_proxies_found),
                app.getString(R.string.no_proxies_found_in_subscription) -> return SubscriptionFailure(Kind.NO_NODES)
            }
            if (lower.contains("response body too large")) return SubscriptionFailure(Kind.TOO_LARGE)
            // the core answers a status other than 200 with "HTTP 404 Not Found: <body>"
            HTTP_STATUS.find(message)?.let {
                return SubscriptionFailure(Kind.HTTP, it.groupValues[1].toInt(), message)
            }
            return when {
                e is SocketTimeoutException || TIMEOUT_WORDS.any { lower.contains(it) } ->
                    SubscriptionFailure(Kind.TIMEOUT, detail = message)
                e is SSLException || CERTIFICATE_WORDS.any { lower.contains(it) } ->
                    SubscriptionFailure(Kind.CERTIFICATE, detail = message)
                e is UnknownHostException || e is ConnectException || e is NoRouteToHostException ||
                    NETWORK_WORDS.any { lower.contains(it) } -> SubscriptionFailure(Kind.NETWORK, detail = message)
                e is JsonParseException || e is IllegalArgumentException || e is NumberFormatException ||
                    e.javaClass.name.contains("yaml", ignoreCase = true) -> SubscriptionFailure(Kind.PARSE, detail = message)
                e is IOException -> SubscriptionFailure(Kind.NETWORK, detail = message)
                else -> SubscriptionFailure(Kind.OTHER, detail = message)
            }
        }

        private val lock = Any()

        private fun load(): JSONObject = try {
            DataStore.subscriptionUpdateFailures.takeIf { it.isNotBlank() }?.let { JSONObject(it) } ?: JSONObject()
        } catch (e: Exception) {
            Logs.w(e)
            JSONObject()
        }

        /** the last failure of the group, or null when its last update went through */
        fun get(groupId: Long): SubscriptionFailure? = synchronized(lock) {
            val entry = load().optJSONObject(groupId.toString()) ?: return null
            val kind = Kind.entries.find { it.name == entry.optString("kind") } ?: return null
            SubscriptionFailure(kind, entry.optInt("code"), entry.optString("detail"))
        }

        fun record(groupId: Long, failure: SubscriptionFailure) = synchronized(lock) {
            val all = load()
            all.put(groupId.toString(), JSONObject().apply {
                put("kind", failure.kind.name)
                put("code", failure.code)
                put("detail", failure.detail.take(200))
                put("time", System.currentTimeMillis() / 1000)
            })
            DataStore.subscriptionUpdateFailures = all.toString()
        }

        /** true when there was a failure to clear */
        fun clear(groupId: Long): Boolean = synchronized(lock) {
            val all = load()
            if (all.remove(groupId.toString()) == null) return false
            DataStore.subscriptionUpdateFailures = all.toString()
            true
        }
    }

}
