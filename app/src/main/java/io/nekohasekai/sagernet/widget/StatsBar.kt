/******************************************************************************
 *                                                                            *
 * Copyright (C) 2021 by nekohasekai <contact-sagernet@sekai.icu>             *
 * Copyright (C) 2021 by Max Lv <max.c.lv@gmail.com>                          *
 * Copyright (C) 2021 by Mygod Studio <contact-shadowsocks-android@mygod.be>  *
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

package io.nekohasekai.sagernet.widget

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.utils.FormatFileSizeCompat
import kotlinx.coroutines.Job

/**
 * Round 15: Re-NekoBox's ExpressiveConnectionDock as one control. A floating pill (16dp from the
 * sides, 12dp above the navigation bar) that always shows the connection state and the traffic
 * speed, with the round connect button ([ServiceButton], a child of this view) at its end.
 * The pill color follows the state like Re-NekoBox (surfaceContainer when idle, secondaryContainer
 * while connecting / stopping, primaryContainer when connected) and cross-fades between them.
 * Tapping the pill while connected runs the URL test; the button starts / stops the service.
 * The dock slides out while a list is scrolled down and back in when it is scrolled up.
 */
class StatsBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr), CoordinatorLayout.AttachedBehavior {

    private var testJob: Job? = null
    private val statusText: TextView by lazy { findViewById(R.id.status) }
    private val txText: TextView by lazy { findViewById(R.id.tx) }
    private val rxText: TextView by lazy { findViewById(R.id.rx) }
    // 完整方案: the second status line (时长 · 模式)
    private val detailText: TextView? by lazy { findViewById(R.id.status_detail) }
    // round 35: the halo behind the connect button, the speed pill
    private val halo: View? by lazy { findViewById(R.id.fab_halo) }

    private var haloAnimator: ValueAnimator? = null
    private var connected = false
    private var profileName: String? = null

    private val density = resources.displayMetrics.density
    private val baseMargin = (16 * density).toInt()
    // round 35: above the bottom navigation (64dp) of the main screen
    private val baseBottomMargin = (8 * density).toInt() + resources.getDimensionPixelSize(R.dimen.bottom_nav_height)

    private val idleColor = context.getColorAttr(R.attr.topBarPillColor)
    private val idleTextColor = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
    private val idleSubTextColor = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)

    private val shape = MaterialShapeDrawable(
        // 完整方案: the connect bar is a 72dp glass bar with 24dp corners
        ShapeAppearanceModel.builder().setAllCornerSizes(24 * resources.displayMetrics.density).build()
    ).apply {
        fillColor = ColorStateList.valueOf(idleColor)
        // round 34 (统一玻璃): the highlight outline of every floating surface, day and night
        setStroke(Glass.strokeWidth(context), Glass.highlight(context))
    }

    /** round 34: a state color at the card alpha of the screen */
    private fun glass(color: Int) = Glass.chrome(context, color) // round 40: never see-through

    private var currentColor = idleColor
    private var currentTextColor = idleTextColor
    private var currentSubTextColor = idleSubTextColor
    private var colorAnimator: ValueAnimator? = null

    private val dockBehavior = DockBehavior()
    override fun getBehavior(): CoordinatorLayout.Behavior<*> = dockBehavior

    init {
        background = shape
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            updateFloatingMargin(insets)
            insets
        }
    }

    /** The pill floats 12dp above the navigation bar and 16dp from the sides (margins, no padding). */
    private fun updateFloatingMargin(insets: WindowInsetsCompat) {
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val lp = layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val bottom = bars.bottom + baseBottomMargin
        val left = bars.left + baseMargin
        val right = bars.right + baseMargin
        if (lp.bottomMargin != bottom || lp.leftMargin != left || lp.rightMargin != right) {
            lp.bottomMargin = bottom
            lp.leftMargin = left
            lp.rightMargin = right
            lp.marginStart = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) right else left
            lp.marginEnd = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) left else right
            layoutParams = lp
        }
    }

    /** Bring the dock back (e.g. when another page is shown). */
    fun slideIn() = dockBehavior.slideIn(this)

    /** Move the dock out of the way (e.g. the end of a list is reached). */
    @Suppress("unused")
    fun slideOut() = Unit // round 37: the connect bar is fixed (it slid away at the list end)

    private fun animateColors(background: Int, text: Int, subText: Int) {
        colorAnimator?.cancel()
        val fromBackground = currentColor
        val fromText = currentTextColor
        val fromSubText = currentSubTextColor
        if (!isLaidOut) {
            applyColors(background, text, subText)
            return
        }
        val evaluator = ArgbEvaluator()
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedFraction
                applyColors(
                    evaluator.evaluate(f, fromBackground, background) as Int,
                    evaluator.evaluate(f, fromText, text) as Int,
                    evaluator.evaluate(f, fromSubText, subText) as Int,
                )
            }
            start()
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        halo?.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
        }
    }

    /** round 34: the node shown next to 已连接 */
    fun setProfileName(name: String?) {
        profileName = name?.takeIf { it.isNotBlank() }
        if (connected) setStatus(connectedText())
    }

    /** ● 已连接 · node (the automatic group reads 自动 instead of "Auto") */
    private fun connectedText(): CharSequence {
        val parts = arrayListOf("● " + context.getText(R.string.status_connected))
        profileName?.let { parts.add(if (it.equals("auto", ignoreCase = true)) context.getString(R.string.status_mode_auto) else it) }
        return parts.joinToString(" · ")
    }

    /** 完整方案: the second line, 00:12:36 · 规则 (the time since connecting and the route mode) */
    private fun updateDetail() {
        val parts = arrayListOf<String>()
        val since = io.nekohasekai.sagernet.ui.appearance.ConnectionQuiet.connectedSince
        if (connected && since > 0L) {
            val seconds = ((android.os.SystemClock.elapsedRealtime() - since) / 1000L).coerceAtLeast(0L)
            parts.add(String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60))
        }
        parts.add(context.getString(
            when (DataStore.routeMode) {
                io.nekohasekai.sagernet.RouteMode.GLOBAL -> R.string.route_mode_global
                io.nekohasekai.sagernet.RouteMode.DIRECT -> R.string.route_mode_direct
                else -> R.string.route_mode_rule
            }
        ))
        detailText?.text = parts.joinToString(" · ")
    }

    /**
     * Round 34: a slow halo around the connected button (scale 1 to 1.3, fading out), not while the
     * system's battery saver is on or animations are off.
     */
    private fun updateHalo() {
        val view = halo ?: return
        val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val animationsOff = android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
        val run = connected && isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && power?.isPowerSaveMode != true && !animationsOff
        if (!run) {
            haloAnimator?.cancel()
            haloAnimator = null
            view.alpha = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        if (haloAnimator != null) return
        haloAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                view.scaleX = 1f + 0.3f * f
                view.scaleY = 1f + 0.3f * f
                view.alpha = 0.32f * (1f - f)
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateHalo()
    }

    // round 46: the halo stops while the bar is hidden (分组, 路由, 我的) or the app is in the background
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateHalo()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateHalo()
    }

    private fun applyColors(background: Int, text: Int, subText: Int) {
        currentColor = background
        currentTextColor = text
        currentSubTextColor = subText
        shape.fillColor = ColorStateList.valueOf(glass(background))
        statusText.setTextColor(text)
        detailText?.setTextColor(subText)
        txText.setTextColor(text)
        rxText.setTextColor(text)
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        haloAnimator?.cancel()
        haloAnimator = null
        super.onDetachedFromWindow()
    }

    private fun setStatus(text: CharSequence) {
        statusText.text = text
        TooltipCompat.setTooltipText(this, text)
    }

    fun changeState(state: BaseService.State) {
        when (state) {
            BaseService.State.Connected -> {
                // round 34: the dock stays glass in every state; the button and the text tell them apart
                connected = true
                animateColors(idleColor, idleTextColor, idleSubTextColor)
                setStatus(connectedText())
                isEnabled = true
                isClickable = true
            }
            else -> {
                testJob?.cancel()
                connected = false
                updateTraffic(0, 0)
                animateColors(idleColor, idleTextColor, idleSubTextColor)
                setStatus(
                    "● " + context.getText(
                        when (state) {
                            BaseService.State.Connecting -> R.string.connecting
                            BaseService.State.Stopping -> R.string.stopping
                            else -> R.string.not_connected
                        }
                    )
                )
                // nothing to test: no ripple / click feedback on the pill itself
                isClickable = false
            }
        }
        updateDetail()
        updateHalo()
        slideIn()
    }

    @SuppressLint("SetTextI18n")
    fun updateTraffic(txRate: Long, rxRate: Long) {
        // round 35: the connected time ticks with the speed (once a second while connected); a test
        // result shown in the status line stays until the next state change
        if (connected) updateDetail()
        // 完整方案: upload and download in their own columns; "—" while not connected
        if (!connected) {
            txText.text = "—"
            rxText.text = "—"
            return
        }
        txText.text = context.getString(R.string.speed, FormatFileSizeCompat.formatFileSize(context, txRate, DataStore.useIECUnit))
        rxText.text = context.getString(R.string.speed, FormatFileSizeCompat.formatFileSize(context, rxRate, DataStore.useIECUnit))
    }

    fun testConnection() {
        testJob?.cancel()
        val activity = context.findActivity<MainActivity>()!!
        isEnabled = false
        setStatus(context.getText(R.string.connection_test_testing))
        testJob = runOnDefaultDispatcher {
            try {
                val elapsed = activity.urlTest()
                onMainDispatcher {
                    isEnabled = true
                    setStatus(
                        context.getString(
                            if (DataStore.connectionTestURL.startsWith("https://", ignoreCase = true)) {
                                R.string.connection_test_available
                            } else {
                                R.string.connection_test_available_http
                            }, elapsed
                        )
                    )
                }

            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    isEnabled = true
                    var msg = e.localizedMessage ?: e.readableMessage
                    when {
                        msg.contains("timeout") || msg.contains("deadline") -> {
                            msg = context.getString(R.string.connection_test_timeout)
                        }
                        msg.contains("refused") || msg.contains("closed pipe") -> {
                            msg = context.getString(R.string.connection_test_refused)
                        }
                    }
                    setStatus(context.getString(R.string.connection_test_error, msg))
                }
            }
        }
    }

    /** Slides the dock out while content is scrolled down and back in when it is scrolled up. */
    class DockBehavior : CoordinatorLayout.Behavior<StatsBar>() {
        private var hidden = false

        override fun onStartNestedScroll(
            coordinatorLayout: CoordinatorLayout, child: StatsBar, directTargetChild: View,
            target: View, axes: Int, type: Int,
        ): Boolean = false // 完整方案: the connect bar stays in place (the list leaves room for it)

        override fun onNestedScroll(
            coordinatorLayout: CoordinatorLayout, child: StatsBar, target: View,
            dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int,
            type: Int, consumed: IntArray,
        ) {
            val dy = dyConsumed + dyUnconsumed
            if (dy > 0) slideOut(child) else if (dy < 0) slideIn(child)
        }

        fun slideIn(child: View) {
            if (!hidden) return
            hidden = false
            child.animate().cancel()
            child.animate()
                .translationY(0f)
                .setInterpolator(DecelerateInterpolator())
                .setDuration(225L)
                .start()
        }

        fun slideOut(child: View) {
            if (hidden) return
            hidden = true
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            val distance = child.height + (lp?.bottomMargin ?: 0)
            child.animate().cancel()
            child.animate()
                .translationY(distance.toFloat())
                .setInterpolator(DecelerateInterpolator())
                .setDuration(175L)
                .start()
        }
    }

}
