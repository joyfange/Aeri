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

package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs

/**
 * round 52: 日志脱敏. Masks what identifies the user or their servers in a log line:
 * - secrets in URLs: the user info ("vless://<uuid>@host" -> "vless:// *** @host") and the values of
 *   token / password / key / secret / auth / uuid / psk query parameters ("?token=abc" -> "?token=***")
 * - UUIDs -> "xxxxxxxx-…"
 * - IPv4 1.2.3.4 -> 1.2.*.*, IPv6 2001:db8:1::2 -> 2001:db8:*:*
 * - the domains of the profiles' server addresses: "hk1.example.net" -> "***.net"
 * Other domains (the sites visited) are kept: they are what a log is read for.
 */
object LogMasker {

    private val URL_USERINFO = Regex("(\\b[a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\\s]+@")
    private val SECRET_PARAM = Regex(
        "([?&;](?:token|access_token|password|passwd|pass|pwd|key|secret|auth|uuid|psk)=)[^&\\s#\"']+",
        RegexOption.IGNORE_CASE
    )
    private val UUID = Regex("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")
    private val IPV4 = Regex("(?<![\\d.])(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}(?!\\.?\\d)")
    private val IPV6 = Regex("(?<![0-9A-Za-z:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![0-9A-Za-z:])")

    @Volatile
    private var serverRegex: Regex? = null

    @Volatile
    private var serversLoadedAt = 0L

    /** the server domains of every profile, as one pattern; refreshed at most once a minute */
    private fun servers(): Regex? {
        val now = System.currentTimeMillis()
        if (now - serversLoadedAt < 60_000L) return serverRegex
        serversLoadedAt = now
        serverRegex = try {
            val hosts = SagerDatabase.proxyDao.getAll().mapNotNullTo(HashSet()) { profile ->
                try {
                    profile.requireBean().serverAddress?.trim()?.lowercase()
                } catch (_: Exception) {
                    null
                }?.takeIf { it.contains('.') && it.any { c -> c.isLetter() } && !it.contains(':') }
            }
            if (hosts.isEmpty()) null else Regex(
                "(?<![\\w.-])(?:" + hosts.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![\\w-])",
                RegexOption.IGNORE_CASE
            )
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
        return serverRegex
    }

    private fun maskIpv6(text: String): String {
        val colons = text.count { it == ':' }
        // times (12:34:56) and the like are not addresses: an address has "::" or all eight groups
        if (!text.contains("::") && colons != 7) return text
        if (text == "::" || text == "::1" || text.length < 3) return text
        val head = text.split(':').filter { it.isNotEmpty() }.take(2)
        if (head.isEmpty()) return text
        return head.joinToString(":") + ":*:*"
    }

    fun mask(line: String): String {
        var text = line
        text = URL_USERINFO.replace(text) { it.groupValues[1] + "***@" }
        text = SECRET_PARAM.replace(text) { it.groupValues[1] + "***" }
        text = UUID.replace(text, "xxxxxxxx-…")
        servers()?.let { regex ->
            text = regex.replace(text) { "***." + it.value.substringAfterLast('.') }
        }
        text = IPV4.replace(text) { it.groupValues[1] + "." + it.groupValues[2] + ".*.*" }
        text = IPV6.replace(text) { maskIpv6(it.value) }
        return text
    }
}
