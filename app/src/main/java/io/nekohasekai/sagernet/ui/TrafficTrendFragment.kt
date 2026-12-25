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
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.DailyTraffic
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutTrafficTrendBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.utils.FormatFileSizeCompat
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * round 52: the 趋势 tab of 流量. 今天 / 7 天 / 30 天 of proxied traffic from the daily store
 * (bg/DailyTraffic.kt; the database only has cumulative counters), the daily trend with upload and
 * download as two separate series, and each subscription's used / total and expiry
 * (Subscription-Userinfo of its last update).
 */
class TrafficTrendFragment : Fragment(R.layout.layout_traffic_trend) {

    private lateinit var binding: LayoutTrafficTrendBinding
    private val rangeButtons = ArrayList<MaterialButton>()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = LayoutTrafficTrendBinding.bind(view)
        ViewCompat.setOnApplyWindowInsetsListener(binding.trendScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(
                left = bars.left,
                right = bars.right,
                bottom = bars.bottom + bottomReserve(),
            )
            insets
        }
        Glass.styleCard(binding.trendCard)
        Glass.styleCard(binding.quotaCard)
        val context = view.context
        binding.trendChart.setColors(
            uploadColor(),
            downloadColor(),
            context.getColorAttr(com.google.android.material.R.attr.colorOutlineVariant),
            context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant),
        )
        binding.trendUpload.setTextColor(uploadColor())
        binding.trendDownload.setTextColor(downloadColor())
        setupRange(binding.trendRange)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun uploadColor() = requireContext().getColorAttr(com.google.android.material.R.attr.colorTertiary)
    private fun downloadColor() = requireContext().getColorAttr(androidx.appcompat.R.attr.colorPrimary)

    /** 今天 / 7 天 / 30 天 as the route page's mode chips: the selected one primary, the others glass */
    private fun setupRange(container: LinearLayout) {
        val context = container.context
        val density = resources.displayMetrics.density
        listOf(R.string.traffic_range_today, R.string.traffic_range_week, R.string.traffic_range_month)
            .forEachIndexed { index, title ->
                val button = MaterialButton(
                    context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    setText(title)
                    isCheckable = true
                    minHeight = (40 * density).toInt()
                    insetTop = 0
                    insetBottom = 0
                    strokeWidth = Glass.strokeWidth(context).toInt().coerceAtLeast(1)
                    setOnClickListener {
                        Appearance.haptic(it)
                        if (DataStore.trafficTrendRange != index) {
                            DataStore.trafficTrendRange = index
                            paintRange()
                            load()
                        } else {
                            paintRange()
                        }
                    }
                }
                rangeButtons.add(button)
                container.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = (8 * density).toInt()
                })
            }
        paintRange()
    }

    private fun paintRange() {
        val context = requireContext()
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val onPrimary = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val surface = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)
        val current = DataStore.trafficTrendRange.coerceIn(0, 2)
        rangeButtons.forEachIndexed { index, button ->
            val selected = index == current
            button.isChecked = selected
            button.backgroundTintList = ColorStateList.valueOf(if (selected) primary else Glass.fill(context, surface))
            button.setTextColor(if (selected) onPrimary else onSurfaceVariant)
            button.strokeColor = ColorStateList.valueOf(if (selected) Color.TRANSPARENT else Glass.highlight(context))
        }
    }

    private class Trend(
        val labels: List<String>,
        val uploads: LongArray,
        val downloads: LongArray,
        val savedAt: Long,
    )

    private class Quota(
        val name: String,
        val detail: String,
        /** used share in per cent, -1 without a total */
        val percent: Int,
        val expiry: String?,
        val expired: Boolean,
    )

    private fun load() {
        val context = requireContext()
        val days = when (DataStore.trafficTrendRange) {
            0 -> 1
            2 -> 30
            else -> 7
        }
        runOnDefaultDispatcher {
            val trend = try {
                val stored = DailyTraffic.read()
                val calendar = Calendar.getInstance()
                calendar.add(Calendar.DAY_OF_YEAR, -(days - 1))
                val labelFormat = SimpleDateFormat("M/d", Locale.getDefault())
                val labels = ArrayList<String>(days)
                val uploads = LongArray(days)
                val downloads = LongArray(days)
                for (i in 0 until days) {
                    val time = calendar.timeInMillis
                    stored[DailyTraffic.dayKey(time)]?.let {
                        uploads[i] = it[0]
                        downloads[i] = it[1]
                    }
                    labels.add(labelFormat.format(Date(time)))
                    calendar.add(Calendar.DAY_OF_YEAR, 1)
                }
                Trend(labels, uploads, downloads, DailyTraffic.file().lastModified())
            } catch (e: Exception) {
                Logs.w(e)
                Trend(emptyList(), LongArray(0), LongArray(0), 0L)
            }
            val quotas = try {
                loadQuotas(context)
            } catch (e: Exception) {
                Logs.w(e)
                emptyList()
            }
            onMainDispatcher {
                if (!isAdded || view == null) return@onMainDispatcher
                showTrend(trend)
                showQuotas(quotas)
            }
        }
    }

    private fun size(bytes: Long) = FormatFileSizeCompat.formatFileSize(requireContext(), bytes, DataStore.useIECUnit)

    private fun showTrend(trend: Trend) {
        val upload = trend.uploads.sum()
        val download = trend.downloads.sum()
        binding.trendUpload.text = getString(R.string.traffic_trend_upload, size(upload))
        binding.trendDownload.text = getString(R.string.traffic_trend_download, size(download))
        val max = maxOf(trend.uploads.maxOrNull() ?: 0L, trend.downloads.maxOrNull() ?: 0L)
        binding.trendChart.setData(trend.labels, trend.uploads, trend.downloads, size(max))
        binding.trendChart.contentDescription = binding.trendUpload.text.toString() + ", " + binding.trendDownload.text
        binding.trendNote.text = if (trend.savedAt > 0L) {
            getString(
                R.string.traffic_trend_note_saved,
                DateUtils.formatDateTime(
                    requireContext(), trend.savedAt,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE
                )
            )
        } else {
            getString(R.string.traffic_trend_note)
        }
    }

    private fun loadQuotas(context: Context): List<Quota> {
        val now = System.currentTimeMillis() / 1000L
        val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
        return SagerDatabase.groupDao.subscriptions().mapNotNull { group ->
            val subscription = group.subscription ?: return@mapNotNull null
            val used = subscription.bytesUsed ?: -1L
            val remaining = subscription.bytesRemaining ?: -1L
            // -1 is "not reported"; less than that is traffic used beyond the plan (as 订阅提醒 reads it)
            val total = if (used >= 0L && remaining != -1L) used + remaining.coerceAtLeast(0L) else 0L
            val iec = DataStore.useIECUnit
            val percent: Int
            val detail = when {
                total > 0L -> {
                    percent = (used * 100L / total).coerceIn(0L, 100L).toInt()
                    context.getString(
                        R.string.traffic_quota_used_total,
                        FormatFileSizeCompat.formatFileSize(context, used, iec),
                        FormatFileSizeCompat.formatFileSize(context, total, iec),
                        percent,
                    )
                }
                used > 0L -> {
                    percent = -1
                    context.getString(R.string.subscription_used, FormatFileSizeCompat.formatFileSize(context, used, iec))
                }
                else -> {
                    percent = -1
                    context.getString(R.string.traffic_quota_unknown)
                }
            }
            val expiryDate = subscription.expiryDate ?: -1L
            val expired = expiryDate in 1L..now
            val expiry = when {
                expiryDate <= 0L -> null
                expired -> context.getString(R.string.traffic_quota_expired, dateFormat.format(Date(expiryDate * 1000L)))
                else -> {
                    val left = ((expiryDate - now + 86399L) / 86400L).toInt()
                    context.resources.getQuantityString(
                        R.plurals.traffic_quota_expires_in, left, dateFormat.format(Date(expiryDate * 1000L)), left
                    )
                }
            }
            Quota(group.displayName(), detail, percent, expiry, expired)
        }
    }

    private fun showQuotas(quotas: List<Quota>) {
        val context = requireContext()
        val density = resources.displayMetrics.density
        val list = binding.quotaList
        list.removeAllViews()
        binding.quotaEmpty.isVisible = quotas.isEmpty()
        val onSurface = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val error = context.getColorAttr(androidx.appcompat.R.attr.colorError)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        for (quota in quotas) {
            list.addView(TextView(context).apply {
                text = quota.name
                textSize = 14f
                maxLines = 1
                setTextColor(onSurface)
                setPadding(0, (10 * density).toInt(), 0, 0)
            })
            list.addView(TextView(context).apply {
                text = quota.detail
                textSize = 12f
                setTextColor(onSurfaceVariant)
            })
            if (quota.percent >= 0) {
                list.addView(LinearProgressIndicator(context).apply {
                    trackThickness = (6 * density).toInt()
                    trackCornerRadius = (3 * density).toInt()
                    // the warning color above 80 %, as on the group cards
                    setIndicatorColor(if (quota.percent > 80) error else primary)
                    trackColor = Glass.tint(onSurfaceVariant, 18)
                    setProgressCompat(quota.percent, false)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (6 * density).toInt()
                })
            }
            quota.expiry?.let {
                list.addView(TextView(context).apply {
                    text = it
                    textSize = 12f
                    setTextColor(if (quota.expired) error else onSurfaceVariant)
                    setPadding(0, (4 * density).toInt(), 0, 0)
                })
            }
        }
    }
}
