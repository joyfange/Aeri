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

package io.nekohasekai.sagernet.database

import android.os.Looper
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * round 48: 测速历史与节点评分, without a database schema change. Every URL test result of a node
 * (the latency, or -1 for a failure) is appended to a rolling history of its group, one JSON file
 * per group: filesDir/latency/<groupId>.json, {"<profileId>": [[time ms, latency], ...]}, keeping
 * the last [MAX_ENTRIES] results of the last 7 days per node.
 *
 * Both processes write (URL 测试 in the app, 自动切换节点 in the service): every write runs on one
 * background thread per process, takes a file lock and merges into what is on disk. The app keeps
 * an in-memory copy per group for the node cards ([summary] never touches the disk); [preload]
 * re-reads a group whose file changed.
 */
object LatencyHistory {

    private const val MAX_ENTRIES = 50
    private const val MAX_AGE_MS = 7 * 24 * 3600 * 1000L
    const val MIN_SAMPLES = 3

    class Entry(val time: Long, val ms: Int)

    /** [average] is null when no test of the last 7 days succeeded */
    class Summary(val samples: Int, val average: Int?, val failurePercent: Int)

    private class GroupHistory(val modified: Long, val nodes: HashMap<Long, ArrayList<Entry>>)

    private val cache = ConcurrentHashMap<Long, GroupHistory>()
    /** writes not on disk yet, per group (a re-read would drop them from the cards meanwhile) */
    private val pending = HashMap<Long, Int>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "LatencyHistory") }

    private fun dir() = File(app.filesDir, "latency")
    private fun file(groupId: Long) = File(dir(), "$groupId.json")

    private fun isMainThread() = Looper.myLooper() == Looper.getMainLooper()

    /** round 48: [ms] is the latency of a successful test, or -1 for a failed one */
    fun record(groupId: Long, profileId: Long, ms: Int) {
        if (groupId <= 0L || profileId <= 0L) return
        val entry = Entry(System.currentTimeMillis(), if (ms > 0) ms else -1)
        // shown on the card at once, the file follows on the writer thread
        cache[groupId]?.let { history ->
            synchronized(history) {
                history.nodes.getOrPut(profileId) { ArrayList() }.add(entry)
                prune(history.nodes)
            }
        }
        synchronized(pending) {
            pending[groupId] = (pending[groupId] ?: 0) + 1
        }
        writer.execute {
            try {
                write(groupId, profileId, entry)
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                synchronized(pending) {
                    val count = (pending[groupId] ?: 1) - 1
                    if (count > 0) {
                        pending[groupId] = count
                    } else {
                        pending.remove(groupId)
                    }
                    Unit
                }
            }
        }
    }

    /**
     * round 48: loads the history of [groupId] for the cards, again when another process changed
     * it. On the main thread the read is moved to the writer thread (shown on the next bind).
     */
    fun preload(groupId: Long) {
        if (isMainThread()) {
            writer.execute { loadIfChanged(groupId) }
        } else {
            loadIfChanged(groupId)
        }
    }

    private fun loadIfChanged(groupId: Long) {
        try {
            val file = file(groupId)
            val modified = if (file.exists()) file.lastModified() else 0L
            val cached = cache[groupId]
            if (cached != null && (cached.modified == modified || synchronized(pending) { pending.containsKey(groupId) })) return
            cache[groupId] = GroupHistory(modified, read(file))
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    /** round 48: the stability line of a card, from memory only; null below [MIN_SAMPLES] */
    fun summary(groupId: Long, profileId: Long): Summary? {
        val history = cache[groupId] ?: return null
        val since = System.currentTimeMillis() - MAX_AGE_MS
        val entries = synchronized(history) {
            history.nodes[profileId]?.filter { it.time >= since }
        } ?: return null
        if (entries.size < MIN_SAMPLES) return null
        val successes = entries.filter { it.ms > 0 }
        val average = if (successes.isEmpty()) null else successes.sumOf { it.ms.toLong() }.div(successes.size).toInt()
        val failures = entries.size - successes.size
        return Summary(entries.size, average, (failures * 100 + entries.size / 2) / entries.size)
    }

    /** round 48: the results of a node, newest first (reads the file: not on the main thread) */
    fun entries(groupId: Long, profileId: Long): List<Entry> {
        loadIfChanged(groupId)
        val history = cache[groupId] ?: return emptyList()
        val since = System.currentTimeMillis() - MAX_AGE_MS
        return synchronized(history) {
            history.nodes[profileId]?.filter { it.time >= since }?.sortedByDescending { it.time }
        } ?: emptyList()
    }

    private fun prune(nodes: HashMap<Long, ArrayList<Entry>>) {
        val since = System.currentTimeMillis() - MAX_AGE_MS
        val iterator = nodes.entries.iterator()
        while (iterator.hasNext()) {
            val list = iterator.next().value
            list.removeAll { it.time < since }
            if (list.size > MAX_ENTRIES) list.subList(0, list.size - MAX_ENTRIES).clear()
            if (list.isEmpty()) iterator.remove()
        }
    }

    private fun read(file: File): HashMap<Long, ArrayList<Entry>> {
        val nodes = HashMap<Long, ArrayList<Entry>>()
        if (!file.exists()) return nodes
        val json = try {
            JSONObject(file.readText())
        } catch (e: Exception) {
            Logs.w(e)
            return nodes
        }
        for (key in json.keys()) {
            val id = key.toLongOrNull() ?: continue
            val array = json.optJSONArray(key) ?: continue
            val list = ArrayList<Entry>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONArray(i) ?: continue
                list.add(Entry(item.optLong(0), item.optInt(1, -1)))
            }
            list.sortBy { it.time }
            nodes[id] = list
        }
        return nodes
    }

    private fun write(groupId: Long, profileId: Long, entry: Entry) {
        val dir = dir()
        dir.mkdirs()
        val file = file(groupId)
        RandomAccessFile(File(dir, "$groupId.lock"), "rw").use { lockFile ->
            val lock = lockFile.channel.lock()
            try {
                val nodes = read(file)
                nodes.getOrPut(profileId) { ArrayList() }.add(entry)
                prune(nodes)
                val json = JSONObject()
                for ((id, list) in nodes) {
                    val array = JSONArray()
                    for (item in list) array.put(JSONArray().put(item.time).put(item.ms))
                    json.put(id.toString(), array)
                }
                val temp = File(dir, "$groupId.json.tmp")
                temp.writeText(json.toString())
                if (!temp.renameTo(file)) {
                    file.writeText(json.toString())
                    temp.delete()
                }
                cache[groupId] = GroupHistory(file.lastModified(), nodes)
            } finally {
                lock.release()
            }
        }
    }
}
