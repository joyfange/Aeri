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
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.utils.FormatFileSizeCompat
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * round 48: 订阅到期与流量提醒. After a subscription update (GroupUpdater) and once a day
 * (SubscriptionUpdater.ReminderTask) a subscription whose Subscription-Userinfo says it expires
 * within [EXPIRY_WINDOW_S] (or expired less than [EXPIRED_GRACE_S] ago) or has used at least
 * [QUOTA_PERCENT] % of its traffic gets a notification, at most once per group per day (the last
 * day each group was notified is kept as JSON in DataStore.subscriptionReminderNotified).
 */
object SubscriptionReminder {

    const val CHANNEL = "service-reminder"
    private const val NOTIFICATION_BASE = 4900
    private const val EXPIRY_WINDOW_S = 3 * 86400L
    private const val EXPIRED_GRACE_S = 7 * 86400L
    private const val QUOTA_PERCENT = 90L

    private val lock = Any()

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun checkAll() {
        if (!DataStore.subscriptionReminder) return
        for (group in SagerDatabase.groupDao.subscriptions()) {
            try {
                checkOne(group)
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    fun checkGroup(groupId: Long) {
        if (!DataStore.subscriptionReminder) return
        checkOne(SagerDatabase.groupDao.getById(groupId) ?: return)
    }

    private fun checkOne(group: ProxyGroup) {
        val subscription = group.subscription ?: return
        val messages = ArrayList<String>()

        val expiry = subscription.expiryDate ?: -1L
        if (expiry > 0L) {
            val left = expiry - System.currentTimeMillis() / 1000L
            if (left in -EXPIRED_GRACE_S..EXPIRY_WINDOW_S) {
                messages.add(
                    if (left <= 0L) {
                        app.getString(R.string.reminder_expired)
                    } else {
                        val days = ((left + 86399L) / 86400L).toInt()
                        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(expiry * 1000L))
                        app.resources.getQuantityString(R.plurals.reminder_expires_in, days, days, date)
                    }
                )
            }
        }

        val used = subscription.bytesUsed ?: -1L
        val remaining = subscription.bytesRemaining ?: -1L
        // -1 is "not reported"; less than that is traffic used beyond the plan
        if (used >= 0L && remaining != -1L) {
            val total = used + remaining.coerceAtLeast(0L)
            if (total > 0L) {
                val percent = used * 100L / total
                if (percent >= QUOTA_PERCENT) {
                    messages.add(
                        app.getString(
                            R.string.reminder_quota, percent.toInt(),
                            FormatFileSizeCompat.formatFileSize(app, remaining.coerceAtLeast(0L), DataStore.useIECUnit)
                        )
                    )
                }
            }
        }
        if (messages.isEmpty()) return

        val today = today()
        synchronized(lock) {
            val notified = try {
                JSONObject(DataStore.subscriptionReminderNotified.ifBlank { "{}" })
            } catch (_: Exception) {
                JSONObject()
            }
            val key = group.id.toString()
            if (notified.optString(key) == today) return
            if (!notify(group, messages.joinToString(app.getString(R.string.reminder_separator)))) return
            notified.put(key, today)
            DataStore.subscriptionReminderNotified = notified.toString()
        }
    }

    @SuppressLint("MissingPermission")
    private fun notify(group: ProxyGroup, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_service_active)
            .setContentTitle(app.getString(R.string.reminder_title, group.displayName()))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(SagerNet.configureIntent(app))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        return try {
            NotificationManagerCompat.from(app).notify(NOTIFICATION_BASE + (group.id % 100L).toInt(), notification)
            true
        } catch (e: SecurityException) {
            Logs.w(e)
            false
        }
    }
}
