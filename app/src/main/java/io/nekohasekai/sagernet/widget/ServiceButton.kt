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

import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.view.PointerIcon
import android.view.View
import androidx.appcompat.widget.TooltipCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.BaseProgressIndicator
import com.google.android.material.progressindicator.DeterminateDrawable
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ServiceButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) :
    FloatingActionButton(context, attrs, defStyleAttr), DynamicAnimation.OnAnimationEndListener {
    companion object {
        private val springAnimator by lazy {
            DeterminateDrawable::class.java.getDeclaredField("springAnimation")
                .apply { isAccessible = true }
        }
    }

    /**
     * Round 36: one state of the button. The icon is the Symbols power icon in every state (the old
     * animated icons morphed into a paper plane); the state shows in the fill, the icon color and the
     * ring (turning while connecting, full once connected), for every connect button style.
     */
    private inner class AnimatedState(
        private val onStart: BaseProgressIndicator<*>.() -> Unit = { hideProgress() },
    ) {
        fun start() {
            setImageResource(R.drawable.ic_power)
            setColorFilter(iconColor())
            progress.onStart()
        }
    }

    private val iconStopped by lazy { AnimatedState() }
    private val iconConnecting by lazy {
        AnimatedState {
            hideProgress()
            delayedAnimation = (context as LifecycleOwner).lifecycleScope.launch {
                delay(context.resources.getInteger(android.R.integer.config_mediumAnimTime) + 100L)
                context.lifecycle.withStarted {
                    isIndeterminate = true
                    show()
                }
            }
        }
    }
    private val iconConnected by lazy {
        AnimatedState {
            delayedAnimation?.cancel()
            setProgressCompat(1, true)
        }
    }
    private val iconStopping by lazy { AnimatedState() }

    private var checked = false

    // round 34: three looks by color role: idle surfaceContainerHighest with an onSurfaceVariant
    // power icon, connecting / stopping primaryContainer, connected primary with an onPrimary icon
    private val idleFill by lazy { context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainerHighest) }
    private val idleIcon by lazy { context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant) }
    private val busyFill by lazy { context.getColorAttr(com.google.android.material.R.attr.colorPrimaryContainer) }
    private val busyIcon by lazy { context.getColorAttr(com.google.android.material.R.attr.colorOnPrimaryContainer) }
    private val activeFill by lazy { context.getColorAttr(androidx.appcompat.R.attr.colorPrimary) }
    private val activeIcon by lazy { context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary) }
    private var currentIcon = 0
    private fun iconColor() = if (currentIcon != 0) currentIcon else idleIcon
    private var delayedAnimation: Job? = null
    private lateinit var progress: BaseProgressIndicator<*>
    fun initProgress(progress: BaseProgressIndicator<*>) {
        this.progress = progress
        (springAnimator.get(progress.progressDrawable) as DynamicAnimation<*>).addEndListener(this)
    }

    override fun onAnimationEnd(
        animation: DynamicAnimation<out DynamicAnimation<*>>?, canceled: Boolean, value: Float,
        velocity: Float,
    ) {
        if (!canceled) progress.hide()
    }

    private fun hideProgress() {
        delayedAnimation?.cancel()
        progress.hide()
    }

    override fun onCreateDrawableState(extraSpace: Int): IntArray {
        val drawableState = super.onCreateDrawableState(extraSpace + 1)
        if (checked) View.mergeDrawableStates(drawableState, intArrayOf(android.R.attr.state_checked))
        return drawableState
    }

    fun changeState(state: BaseService.State, previousState: BaseService.State, animate: Boolean) {
        when (state) {
            BaseService.State.Connecting -> changeState(iconConnecting, animate)
            BaseService.State.Connected -> changeState(iconConnected, animate)
            BaseService.State.Stopping -> {
                changeState(iconStopping, animate && previousState == BaseService.State.Connected)
            }
            else -> changeState(iconStopped, animate)
        }
        checked = state == BaseService.State.Connected
        val busy = state == BaseService.State.Connecting || state == BaseService.State.Stopping
        currentIcon = when {
            checked -> activeIcon
            busy -> busyIcon
            else -> idleIcon
        }
        backgroundTintList = android.content.res.ColorStateList.valueOf(
            when {
                checked -> activeFill
                busy -> busyFill
                else -> idleFill
            }
        )
        refreshDrawableState()
        setColorFilter(iconColor()) // round 14 / 22: the icon color of the theme's connected button
        val description = context.getText(if (state.canStop) R.string.stop else R.string.connect)
        contentDescription = description
        TooltipCompat.setTooltipText(this, description)
        val enabled = state.canStop || state == BaseService.State.Stopped
        isEnabled = enabled
        if (Build.VERSION.SDK_INT >= 24) pointerIcon = PointerIcon.getSystemIcon(context,
            if (enabled) PointerIcon.TYPE_HAND else PointerIcon.TYPE_WAIT)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun changeState(icon: AnimatedState, animate: Boolean) {
        icon.start()
    }
}
