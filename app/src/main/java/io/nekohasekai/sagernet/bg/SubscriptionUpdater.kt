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

package io.nekohasekai.sagernet.bg

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionFailure
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

object SubscriptionUpdater {

    private const val WORK_NAME = "SubscriptionUpdater"
    // round 48: 订阅到期与流量提醒 once a day, also for subscriptions without automatic update
    private const val REMINDER_WORK_NAME = "SubscriptionReminder"
    // round 53: the waits before the retries of an automatic update
    private val RETRY_DELAYS = longArrayOf(30_000L, 120_000L)

    /**
     * round 47: an interval of 0 (or less) is no automatic update: it was raised to WorkManager's
     * 15 minutes and every run then found the subscription due, so it was fetched every 15 minutes
     */
    private fun autoUpdates(subscription: SubscriptionBean?) =
        subscription != null && subscription.autoUpdate && subscription.autoUpdateDelay > 0

    suspend fun reconfigureUpdater() {
        RemoteWorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
        RemoteWorkManager.getInstance(app).enqueueUniquePeriodicWork(
            REMINDER_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequest.Builder(ReminderTask::class.java, 1, TimeUnit.DAYS).build()
        )

        val subscriptions = SagerDatabase.groupDao.subscriptions()
            .filter { autoUpdates(it.subscription) }
        if (subscriptions.isEmpty()) return

        // PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS
        var minDelay = subscriptions.minByOrNull { it.subscription!!.autoUpdateDelay }!!.subscription!!.autoUpdateDelay.toLong()
        val now = System.currentTimeMillis() / 1000L
        var minInitDelay = subscriptions.minOf { now - it.subscription!!.lastUpdated - (minDelay * 60) }
        if (minDelay < 15) minDelay = 15
        if (minInitDelay > 60) minInitDelay = 60

        RemoteWorkManager.getInstance(app).enqueueUniquePeriodicWork(
            WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequest.Builder(UpdateTask::class.java, minDelay, TimeUnit.MINUTES)
                .apply {
                    if (minInitDelay > 0) setInitialDelay(minInitDelay, TimeUnit.SECONDS)
                }
                .build()
        )
        Logs.d("reconfigureUpdater, interval: $minDelay min" + if (minInitDelay > 0) ", initial delay: $minInitDelay s" else "")
    }

    class UpdateTask(
        appContext: Context, params: WorkerParameters
    ) : CoroutineWorker(appContext, params) {

        val nm = NotificationManagerCompat.from(applicationContext)

        val notification = NotificationCompat.Builder(applicationContext, "service-subscription")
            .setWhen(0)
            .setTicker(applicationContext.getString(R.string.forward_success))
            .setContentTitle(applicationContext.getString(R.string.subscription_update))
            .setSmallIcon(R.drawable.ic_service_active)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        override suspend fun doWork(): Result {
            var subscriptions = SagerDatabase.groupDao.subscriptions()
                .filter { autoUpdates(it.subscription) }
            if (!(SagerNet.started && DataStore.startedProfile > 0)) {
                subscriptions = subscriptions.filter { !it.subscription!!.updateWhenConnectedOnly }
            }

            if (subscriptions.isNotEmpty()) for (profile in subscriptions) {
                val subscription = profile.subscription!!

                if (((System.currentTimeMillis() / 1000).toInt() - subscription.lastUpdated) < subscription.autoUpdateDelay * 60) {
                    continue
                }

                notification.setContentText(
                    applicationContext.getString(
                        R.string.subscription_update_message, profile.displayName()
                    )
                )
                nm.notify(2, notification.build())

                // round 53: a network or server error is tried again after 30 s and after 2 min
                var group = profile
                for (attempt in 0..RETRY_DELAYS.size) {
                    if (GroupUpdater.executeUpdate(group, false)) break
                    val failure = SubscriptionFailure.get(group.id)
                    if (attempt == RETRY_DELAYS.size || failure == null || !failure.retryable) break
                    Logs.d("subscription ${group.displayName()} failed (${failure.kind}), retry in ${RETRY_DELAYS[attempt] / 1000} s")
                    delay(RETRY_DELAYS[attempt])
                    group = SagerDatabase.groupDao.getById(group.id) ?: break
                }
            }

            nm.cancel(2)

            // round 48: the groups not updated in this run are checked too (once per group a day)
            try {
                SubscriptionReminder.checkAll()
            } catch (e: Exception) {
                Logs.w(e)
            }

            return Result.success()
        }
    }

    /** round 48: the daily 订阅到期与流量提醒 (the setting is read by SubscriptionReminder) */
    class ReminderTask(
        appContext: Context, params: WorkerParameters
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            try {
                SubscriptionReminder.checkAll()
            } catch (e: Exception) {
                Logs.w(e)
            }
            return Result.success()
        }
    }

}