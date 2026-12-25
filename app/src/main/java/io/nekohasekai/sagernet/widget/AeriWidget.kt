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

package io.nekohasekai.sagernet.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.ProfileSelectActivity

/**
 * round 48: 桌面小组件. Runs in the service process (":bg", see the manifest), so [serviceState] is
 * the state of the service itself, kept by BaseService.Data.changeState. The widget shows the
 * selected node, 已连接 / 未连接 and a toggle that starts or stops the service the way the quick
 * settings tile does (SagerNet.startService / stopService); a tap elsewhere opens the app. It is
 * redrawn on every state change and when another node is selected ([requestUpdate]), never on a
 * timer.
 */
class AeriWidget : AppWidgetProvider() {

    companion object {
        private const val ACTION_TOGGLE = "io.nekohasekai.sagernet.widget.AeriWidget.TOGGLE"

        /** round 48: the service's state in this (the service) process */
        @Volatile
        var serviceState = BaseService.State.Stopped
            private set

        private fun widgetIds(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context) ?: return IntArray(0)
            return try {
                manager.getAppWidgetIds(ComponentName(context, AeriWidget::class.java))
            } catch (e: Exception) {
                Logs.w(e)
                IntArray(0)
            }
        }

        /** round 48: from BaseService.Data.changeState, in the service process */
        fun onStateChanged(state: BaseService.State) {
            serviceState = state
            val context = app
            val ids = widgetIds(context)
            if (ids.isEmpty()) return
            runOnDefaultDispatcher { update(context, ids) }
        }

        /**
         * round 48: redraws the widgets from any process (another node selected): the update runs
         * in the service process, the one that knows the service's state.
         */
        fun requestUpdate(context: Context) {
            val ids = widgetIds(context)
            if (ids.isEmpty()) return
            context.sendBroadcast(
                Intent(context, AeriWidget::class.java)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            )
        }

        private fun update(context: Context, ids: IntArray) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            try {
                manager.updateAppWidget(ids, buildViews(context))
            } catch (e: Exception) {
                Logs.w(e)
            }
        }

        private fun pendingFlags() = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

        /** reads the selected node from the database: not on the main thread */
        private fun buildViews(context: Context): RemoteViews {
            val state = serviceState
            val profile = try {
                SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
            } catch (e: Exception) {
                Logs.w(e)
                null
            }
            val name = profile?.displayName()
            // round 53: the last URL test of the node (ConfigurationFragment: 1 = ok, 2 / 3 = failed)
            val latency = when {
                profile == null -> ""
                profile.status == 1 && profile.ping > 0 -> context.getString(R.string.widget_latency, profile.ping)
                profile.status == 2 || profile.status == 3 -> context.getString(R.string.widget_latency_failed)
                else -> ""
            }
            val active = state == BaseService.State.Connected || state == BaseService.State.Connecting
            return RemoteViews(context.packageName, R.layout.aeri_widget).apply {
                setTextViewText(R.id.aeri_widget_name, name ?: context.getString(R.string.widget_no_node))
                setTextViewText(
                    R.id.aeri_widget_state, context.getString(
                        when (state) {
                            BaseService.State.Connected -> R.string.widget_connected
                            BaseService.State.Connecting -> R.string.widget_connecting
                            BaseService.State.Stopping -> R.string.widget_stopping
                            else -> R.string.widget_disconnected
                        }
                    )
                )
                setTextColor(
                    R.id.aeri_widget_state, ContextCompat.getColor(
                        context,
                        if (state == BaseService.State.Connected) R.color.aeri_widget_accent
                        else R.color.aeri_widget_text_secondary
                    )
                )
                setTextViewText(R.id.aeri_widget_latency, latency)
                setTextColor(
                    R.id.aeri_widget_latency, ContextCompat.getColor(
                        context,
                        if (profile != null && profile.status == 1) R.color.aeri_widget_accent
                        else R.color.aeri_widget_text_secondary
                    )
                )
                // round 53: 切换 opens the node picker, which selects the node and reloads
                setOnClickPendingIntent(
                    R.id.aeri_widget_switch, PendingIntent.getActivity(
                        context, 1,
                        Intent(context, ProfileSelectActivity::class.java)
                            .putExtra(ProfileSelectActivity.EXTRA_SWITCH, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        pendingFlags()
                    )
                )
                setImageViewResource(
                    R.id.aeri_widget_toggle,
                    if (active) R.drawable.aeri_widget_toggle_on else R.drawable.aeri_widget_toggle_off
                )
                setOnClickPendingIntent(
                    R.id.aeri_widget_toggle, PendingIntent.getBroadcast(
                        context, 0,
                        Intent(context, AeriWidget::class.java).setAction(ACTION_TOGGLE),
                        pendingFlags()
                    )
                )
                setOnClickPendingIntent(R.id.aeri_widget_root, SagerNet.configureIntent(context))
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        runOnDefaultDispatcher {
            try {
                appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context))
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                pending.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TOGGLE) {
            super.onReceive(context, intent)
            return
        }
        // round 48: the quick settings tile's toggle (bg/TileService.kt)
        val state = serviceState
        try {
            when {
                state.canStop -> SagerNet.stopService()
                state == BaseService.State.Stopped -> SagerNet.startService()
            }
        } catch (e: Exception) {
            // e.g. a foreground service start the system does not allow at this moment
            Logs.w(e)
        }
    }
}
