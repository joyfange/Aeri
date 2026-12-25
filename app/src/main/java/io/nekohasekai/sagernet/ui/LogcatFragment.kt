/******************************************************************************
 * Copyright (C) 2021 by nekohasekai <contact-git@sekai.icu>                  *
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

package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.util.TypedValue
import android.os.Build
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.*
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutLogcatBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.ColorUtils
import io.nekohasekai.sagernet.utils.CrashHandler
import io.nekohasekai.sagernet.utils.LogMasker
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.widget.applyFloatingSearchStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader

class LogcatFragment : ToolbarFragment(R.layout.layout_logcat),
    Toolbar.OnMenuItemClickListener {

    lateinit var binding: LayoutLogcatBinding
    private val adapter = LogAdapter()

    // round 52: 搜索 / 暂停 / 脱敏. The rows are rendered from [store] with these settings.
    @Volatile
    private var query = ""

    @Volatile
    private var maskDisplay = false

    /** paused: new lines are still read into [store] but the list neither grows nor scrolls */
    @Volatile
    private var paused = false

    /** bumped (main thread) when the query or the masking changes: rows rendered for an older one are dropped */
    @Volatile
    private var viewVersion = 0

    /** the [totalLines] count the shown rows are rendered up to (main thread) */
    private var shownUntil = 0L

    private var searchView: SearchView? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = LayoutLogcatBinding.bind(view)
        toolbar.setTitle(R.string.menu_log)

        toolbar.inflateMenu(R.menu.logcat_menu)
        toolbar.setOnMenuItemClickListener(this)
        maskDisplay = DataStore.logMaskDisplay
        toolbar.menu.findItem(R.id.action_mask_display)?.isChecked = maskDisplay
        toolbar.menu.findItem(R.id.action_mask_export)?.isChecked = DataStore.logMaskExport
        updatePauseItem()
        toolbar.menu.findItem(R.id.action_search_logcat)?.let { item ->
            val search = item.actionView as? SearchView ?: return@let
            searchView = search
            search.applyFloatingSearchStyle()
            search.queryHint = getString(R.string.log_search_hint)
            search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?): Boolean {
                    search.clearFocus()
                    return true
                }

                override fun onQueryTextChange(text: String?): Boolean {
                    val newQuery = text?.trim() ?: ""
                    if (newQuery != query) {
                        query = newQuery
                        rebuild()
                    }
                    return true
                }
            })
        }

        // Round 24: the lines start at the top of the card. stackFromEnd pinned a short log to the
        // bottom of the page, which left the big blank area above it.
        binding.logsList.layoutManager = LinearLayoutManager(view.context)
        binding.logsList.itemAnimator = null
        binding.logsList.adapter = adapter
        binding.logsCard.setCardBackgroundColor(
            Appearance.cardColor(view.context, binding.logsCard.cardBackgroundColor.defaultColor)
        )
        updateEmpty()

        ViewCompat.setOnApplyWindowInsetsListener(binding.logsCard) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
            )
            // the card ends above the floating connection dock
            v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = bars.left + dp2px(16)
                rightMargin = bars.right + dp2px(16)
                bottomMargin = bars.bottom + dp2px(100)
            }
            insets
        }

        (requireActivity() as? MainActivity)?.onBackPressedCallback?.isEnabled = true
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchView = null
    }

    // The logcat reader runs only while this page is visible. It used to run from the first visit
    // until the app process died (one more reader per visit), waking up for every log line.
    @Volatile
    private var logcatProcess: Process? = null

    override fun onStart() {
        super.onStart()
        val context = requireContext()
        // Round 24: the page keeps what it has read for the life of the app ([store]) and, when it
        // opens again (a new page every time from the drawer) or comes back to the front, shows
        // those lines at once and reads only the lines logged since. Round 21
        // replayed `logcat -T 5000` and replaced the list with it, but that tail is counted over
        // every line of the app's processes before the tag filter, and the system's log buffer is
        // small and rotates, so it often held only a few dozen lines: the log seemed to vanish each
        // time the page was opened again.
        val cached = synchronized(store) { store.isNotEmpty() }
        if (cached && adapter.itemCount == 0) rebuild()
        val since = if (cached) readUntil else 0L
        runOnIoDispatcher {
            streamingLog(context, since)
        }
    }

    override fun onStop() {
        logcatProcess?.destroy()
        logcatProcess = null
        super.onStop()
    }

    private fun updateEmpty() {
        if (!::binding.isInitialized) return
        binding.logsEmpty.isVisible = adapter.itemCount == 0
        binding.logsEmpty.setText(if (query.isEmpty()) R.string.log_empty else R.string.log_search_empty)
    }

    private fun updatePauseItem() {
        toolbar.menu.findItem(R.id.action_pause_logcat)?.apply {
            setIcon(if (paused) R.drawable.ic_round_play_arrow_24 else R.drawable.ic_round_pause_24)
            setTitle(if (paused) R.string.log_resume else R.string.log_pause)
        }
        toolbar.subtitle = if (paused) getString(R.string.log_paused) else null
    }

    /**
     * round 52: the rows of [lines]: masked (脱敏) when asked, colored, and with a query only the
     * lines containing it, every match highlighted. Built off the main thread.
     */
    private fun render(context: Context, lines: List<String>, query: String, mask: Boolean): List<CharSequence> {
        val highlight = Glass.tint(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary), 35)
        val rows = ArrayList<CharSequence>(lines.size)
        for (raw in lines) {
            val line = if (mask) LogMasker.mask(raw) else raw
            val row: Spannable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ColorUtils.ansiEscapeToSpannable(context, line)
            } else {
                SpannableString(line)
            }
            if (query.isNotEmpty()) {
                val text = row.toString()
                var index = text.indexOf(query, ignoreCase = true)
                if (index < 0) continue
                while (index >= 0) {
                    row.setSpan(BackgroundColorSpan(highlight), index, index + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    index = text.indexOf(query, index + query.length, ignoreCase = true)
                }
            }
            rows.add(row)
        }
        return rows
    }

    /** round 52: renders the whole [store] again (a new query, masking switched, resumed) */
    private fun rebuild() {
        if (!::binding.isInitialized) return
        val context = context ?: return
        val version = ++viewVersion
        val currentQuery = query
        val mask = maskDisplay
        runOnIoDispatcher {
            val (lines, end) = synchronized(store) { store.toList() to totalLines }
            val rows = render(context, lines, currentQuery, mask)
            onMainDispatcher {
                if (!isAdded || view == null || version != viewVersion) return@onMainDispatcher
                if (end < shownUntil) {
                    // newer lines were added meanwhile: render again so that none is lost
                    rebuild()
                    return@onMainDispatcher
                }
                adapter.replace(rows)
                shownUntil = end
                updateEmpty()
                if (!paused && adapter.itemCount > 0) binding.logsList.scrollToPosition(adapter.itemCount - 1)
            }
        }
    }

    private suspend fun streamingLog(context: Context, since: Long) = onIoDispatcher {
        // the whole buffer the first time (logcat without -T dumps it, then follows), else the lines
        // since `since` (logcat's 'MM-DD hh:mm:ss.mmm' time, local time like its output)
        val tail = if (since > 0L) {
            listOf("-T", SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(since)))
        } else {
            emptyList()
        }
        val process: Process = try {
            ProcessBuilder(
                listOf("logcat") + tail + listOf(
                    "-v", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) "tag,color" else "tag",
                    "-s", arrayOf(
                        "AndroidRuntime:D",
                        "ProxyInstance:D",
                        "GuardedProcessPool:D",
                        "VpnService:D",
                        "Go:D",
                        "GoLog:D",
                        "exclave-core:D",
                        "libexclavecore:D",
                        "libnaive:D",
                        "Exclave:D",
                        "*:S",
                    ).joinToString(",")
                )
            ).start()
        } catch (_: Exception) {
            return@onIoDispatcher
        }
        logcatProcess?.destroy()
        logcatProcess = process
        if (!isStarted()) {
            // stopped before the process was up
            if (logcatProcess === process) logcatProcess = null
            process.destroy()
            return@onIoDispatcher
        }
        val stdout = BufferedReader(InputStreamReader(process.inputStream))
        val bufferedLogLines = arrayListOf<String>()
        var timeLastNotify = System.nanoTime()
        // The timeout is initially small so that the view gets populated immediately.
        var timeout = 1000000000L / 2
        try {
            while (true) {
                val line = stdout.readLine() ?: break
                if (logcatProcess !== process) break
                bufferedLogLines.add(line)
                val timeNow = System.nanoTime()
                if (
                    bufferedLogLines.size < (1 shl 14) - 1 &&
                    (timeNow - timeLastNotify) < timeout && stdout.ready()
                ) continue

                // Increase the timeout after the initial view has something in it.
                timeout = 1000000000L / 4
                timeLastNotify = timeNow

                val lines = if (bufferedLogLines.size > MAX_LINES) {
                    bufferedLogLines.subList(bufferedLogLines.size - MAX_LINES, bufferedLogLines.size)
                } else {
                    bufferedLogLines
                }
                // every line read so far was logged before now: the next reader starts here
                val readAt = System.currentTimeMillis()
                // round 52: the settings are read before rendering; rows of an older version are dropped
                val version = viewVersion
                val rows = if (paused) null else render(context, lines, query, maskDisplay)
                val end = synchronized(store) {
                    store.addAll(lines)
                    if (store.size > MAX_LINES) store.subList(0, store.size - MAX_LINES).clear()
                    readUntil = readAt
                    totalLines += lines.size
                    totalLines
                }
                bufferedLogLines.clear()
                if (rows == null) continue

                onMainDispatcher {
                    if (logcatProcess !== process || !isAdded) return@onMainDispatcher
                    // paused meanwhile, or rendered for an older query / masking (a rebuild follows)
                    if (paused || version != viewVersion || end <= shownUntil) return@onMainDispatcher
                    val list = binding.logsList
                    // follow new lines only while the list is at its end (reading older lines stays put)
                    val follow = !list.canScrollVertically(1)
                    adapter.append(rows)
                    shownUntil = end
                    updateEmpty()
                    if (follow && adapter.itemCount > 0) list.scrollToPosition(adapter.itemCount - 1)
                }
            }
        } catch (_: IOException) {
            // the stream is closed when the page stops
        } finally {
            process.destroy()
        }
    }

    private fun isStarted() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /**
     * Round 21: the shown lines. Old lines are dropped from the top once there are [MAX_LINES] of
     * them; the whole log used to be cleared when the text view reached 2048 (wrapped) lines, which
     * made the log vanish every few seconds while the core logged a lot.
     */
    private class LogAdapter : RecyclerView.Adapter<LogAdapter.Holder>() {
        private val lines = ArrayList<CharSequence>()

        fun append(rows: List<CharSequence>) {
            if (rows.isEmpty()) return
            val overflow = lines.size + rows.size - MAX_LINES
            if (overflow > 0) {
                val drop = minOf(overflow, lines.size)
                lines.subList(0, drop).clear()
                notifyItemRangeRemoved(0, drop)
            }
            val start = lines.size
            lines.addAll(if (rows.size > MAX_LINES) rows.subList(rows.size - MAX_LINES, rows.size) else rows)
            notifyItemRangeInserted(start, lines.size - start)
        }

        /** round 52: every row anew (search, masking, resume) */
        @SuppressLint("NotifyDataSetChanged")
        fun replace(rows: List<CharSequence>) {
            lines.clear()
            lines.addAll(if (rows.size > MAX_LINES) rows.subList(rows.size - MAX_LINES, rows.size) else rows)
            notifyDataSetChanged()
        }

        fun clear() {
            val count = lines.size
            lines.clear()
            notifyItemRangeRemoved(0, count)
        }

        override fun getItemCount() = lines.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                typeface = Typeface.MONOSPACE
                // round 24: Re-NekoBox's log text (11.5sp, 16sp lines); the 8sp lines were hard to read
                // round 51: 11sp at least (was 10.5sp)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setLineSpacing(0f, 1.2f)
                setPadding(0, dp2px(1), 0, dp2px(1))
                textDirection = View.TEXT_DIRECTION_LTR
            }
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = lines[position]
        }

        class Holder(val text: TextView) : RecyclerView.ViewHolder(text) {
            init {
                // a long press copies the line (the single selectable text view is gone)
                text.setOnLongClickListener {
                    val success = SagerNet.trySetPrimaryClip(text.text.toString())
                    Toast.makeText(
                        text.context,
                        if (success) R.string.copy_success else R.string.copy_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    true
                }
            }
        }
    }

    private companion object {
        const val MAX_LINES = 5000

        /** round 24: the lines read so far (raw), kept while the app runs */
        val store = ArrayList<String>()

        /** wall time up to which [store] holds the log; the next reader reads from there */
        @Volatile
        var readUntil = 0L

        /** round 52: how many lines were ever added to [store] (guarded by it); never goes back */
        var totalLines = 0L
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_pause_logcat -> {
                paused = !paused
                updatePauseItem()
                // resumed: the lines read while paused are shown at once
                if (!paused) rebuild()
            }
            R.id.action_mask_display -> {
                maskDisplay = !maskDisplay
                item.isChecked = maskDisplay
                DataStore.logMaskDisplay = maskDisplay
                rebuild()
            }
            R.id.action_mask_export -> {
                val mask = !DataStore.logMaskExport
                DataStore.logMaskExport = mask
                item.isChecked = mask
            }
            R.id.action_clear_logcat -> {
                runOnIoDispatcher {
                    val command = listOf("logcat", "-c")
                    val process = ProcessBuilder(command).start()
                    process.waitFor()
                    val end = synchronized(store) {
                        store.clear()
                        totalLines
                    }
                    onMainDispatcher {
                        if (isAdded) {
                            adapter.clear()
                            shownUntil = end
                            updateEmpty()
                        }
                    }
                }
            }
            R.id.action_send_logcat -> {
                val context = requireContext()
                // round 52: 脱敏 (on by default) masks the header and every logcat line of the file
                val mask = DataStore.logMaskExport
                runOnDefaultDispatcher {
                    val logFile = File.createTempFile("Aeri ",
                        ".log",
                        File(app.externalCacheDir, "log").also { it.mkdirs() })

                    var report = CrashHandler.buildReportHeader()

                    report += "Logcat: \n\n"

                    logFile.writeText(if (mask) report.split("\n").joinToString("\n") { LogMasker.mask(it) } else report)

                    try {
                        val input = Runtime.getRuntime().exec(arrayOf("logcat", "-d")).inputStream
                        if (mask) {
                            FileOutputStream(logFile, true).bufferedWriter().use { writer ->
                                input.bufferedReader().useLines { lines ->
                                    lines.forEach {
                                        writer.write(LogMasker.mask(it))
                                        writer.newLine()
                                    }
                                }
                            }
                        } else {
                            input.use(FileOutputStream(logFile, true))
                        }
                    } catch (e: IOException) {
                        Logs.w(e)
                        logFile.appendText("Export logcat error: " + CrashHandler.formatThrowable(e))
                    }

                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain")
                                .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                .putExtra(
                                    Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                                        context, BuildConfig.APPLICATION_ID + ".cache", logFile
                                    )
                                ), context.getString(androidx.appcompat.R.string.abc_shareactionprovider_share_with)
                        )
                    )
                }
            }
        }
        return true
    }
}
