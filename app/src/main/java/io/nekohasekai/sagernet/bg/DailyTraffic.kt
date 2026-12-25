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

import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/**
 * round 52: 每日流量. The database keeps cumulative counters only (per app, per profile), so the
 * proxied upload / download of each local day is kept in filesDir/traffic/daily.json:
 * {"days": {"2026-12-25": [upload, download], ...}}, the last [KEEP_DAYS] days.
 *
 * The service process adds what ProxyInstance.outboundStats() reads from the core (the bytes since
 * its previous read) to the day of the read, and writes the file at most once an hour and when the
 * proxy stops. The UI only reads it, so the current day can lag by up to an hour.
 */
object DailyTraffic {

    private const val FLUSH_INTERVAL = 60 * 60 * 1000L
    private const val KEEP_DAYS = 62

    private val lock = Any()

    /** bytes not written yet, by day: [upload, download] */
    private val pending = HashMap<String, LongArray>()
    private var lastFlush = 0L

    fun file() = File(File(app.filesDir, "traffic"), "daily.json")

    fun dayKey(time: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(time))

    /** service process: proxied bytes since the previous read of the core's counters */
    fun add(uplink: Long, downlink: Long) {
        if (uplink <= 0L && downlink <= 0L) return
        val now = System.currentTimeMillis()
        val due = synchronized(lock) {
            val day = pending.getOrPut(dayKey(now)) { LongArray(2) }
            day[0] += uplink.coerceAtLeast(0L)
            day[1] += downlink.coerceAtLeast(0L)
            if (lastFlush == 0L) lastFlush = now
            now - lastFlush >= FLUSH_INTERVAL
        }
        if (due) {
            synchronized(lock) { lastFlush = now }
            runOnDefaultDispatcher { flush() }
        }
    }

    /** writes the pending bytes (hourly, and when the proxy stops) */
    fun flush() {
        synchronized(lock) {
            lastFlush = System.currentTimeMillis()
            if (pending.isEmpty()) return
            try {
                val days = readFile()
                for ((key, value) in pending) {
                    val day = days.getOrPut(key) { LongArray(2) }
                    day[0] += value[0]
                    day[1] += value[1]
                }
                while (days.size > KEEP_DAYS) days.remove(days.firstKey())
                val json = JSONObject()
                for ((key, value) in days) json.put(key, JSONArray().put(value[0]).put(value[1]))
                val target = file()
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, target.name + ".tmp")
                temp.writeText(JSONObject().put("days", json).toString())
                if (!temp.renameTo(target)) {
                    target.writeText(temp.readText())
                    temp.delete()
                }
                pending.clear()
            } catch (e: Exception) {
                // e.g. before the first unlock (credential storage): kept for the next write
                Logs.w(e)
            }
        }
    }

    /** day ("yyyy-MM-dd") to [upload, download], oldest first */
    fun read(): TreeMap<String, LongArray> = synchronized(lock) {
        try {
            readFile()
        } catch (e: Exception) {
            Logs.w(e)
            TreeMap()
        }
    }

    private fun readFile(): TreeMap<String, LongArray> {
        val days = TreeMap<String, LongArray>()
        val target = file()
        if (!target.isFile) return days
        val json = try {
            JSONObject(target.readText()).optJSONObject("days")
        } catch (e: Exception) {
            Logs.w("traffic/daily.json is broken, starting over", e)
            null
        } ?: return days
        for (key in json.keys()) {
            val value = json.optJSONArray(key) ?: continue
            days[key] = longArrayOf(value.optLong(0), value.optLong(1))
        }
        return days
    }
}
