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

package io.nekohasekai.sagernet.ui.appearance

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.sqrt

/** Theme colors a background is drawn with (Re-NekoBox: MaterialTheme.colorScheme). */
class BackgroundPalette(val primary: Int, val secondary: Int, val tertiary: Int, val dark: Boolean) {
    val colors = intArrayOf(primary, secondary, tertiary)

    companion object {
        fun of(context: Context): BackgroundPalette {
            val background = context.getColorAttr(android.R.attr.colorBackground)
            return BackgroundPalette(
                context.getColorAttr(androidx.appcompat.R.attr.colorPrimary),
                context.getColorAttr(com.google.android.material.R.attr.colorSecondary),
                context.getColorAttr(com.google.android.material.R.attr.colorTertiary),
                ColorUtils.calculateLuminance(background) < 0.5,
            )
        }
    }
}

/** One of Re-NekoBox's animated backgrounds (ui/background/<Name>Background.kt), drawn on a Canvas. */
abstract class BackgroundRenderer(val palette: BackgroundPalette, val density: Float) {
    /** Re-NekoBox rememberParallaxState(sensitivity) */
    open val parallaxSensitivity = 0.3f

    /** Re-NekoBox BackgroundStepEffect: called once per frame with the elapsed (scaled) time */
    open fun step(scaledMs: Float) {}

    /** [t] Re-NekoBox rememberAnimatedTime: animation time in ms, wrapping at one hour */
    abstract fun draw(canvas: Canvas, width: Float, height: Float, t: Float, tiltX: Float, tiltY: Float)
}

/**
 * Round 16: Re-NekoBox's 动态背景 (AnimatedBackground) as a View behind an activity's content: the
 * chosen background animates while the window is visible, with the accelerometer parallax
 * (rememberParallaxState: a spring towards the tilt since the screen was shown) and a fade-in.
 */
@SuppressLint("ViewConstructor")
class AnimatedBackgroundView(
    context: Context,
    val type: Appearance.BackgroundType,
    private val parallax: Boolean,
    /** round 32: a still background image (center crop), shown instead of an animated background */
    private val image: Bitmap? = null,
    /** round 33: percent of surface color over the image */
    private val imageDim: Int = 0,
    /** round 33: the focus point of the image, percent */
    private val focusX: Int = 50,
    private val focusY: Int = 50,
    /** round 33: strength of the animated background, percent */
    private val intensity: Int = 100,
    /** round 42: 个性背景, drawn instead of [image] when given */
    private val wallpaper: Wallpaper.Frame? = null,
) : View(context), SensorEventListener {

    /** round 42: the wallpaper's masks (Wallpaper.stops), made for the view's height */
    private val maskPaint = Paint()
    private val veilPaint = Paint().apply { color = wallpaper?.pageColor ?: 0 }
    private var veil = false

    /** round 55: 0..1, how much of the page mask is drawn (eased in and out with the page change) */
    private var veilAmount = 0f
    private var veilAnimator: ValueAnimator? = null

    /** round 43: the wallpaper as this view draws it, for the backdrop of dialogs and menus */
    val wallpaperFrame: Wallpaper.Frame? get() = wallpaper

    /** round 43: draws the wallpaper (image, masks, page mask) in this view's coordinates */
    fun drawWallpaper(canvas: Canvas) {
        val frame = wallpaper ?: return
        val bitmap = frame.bitmap
        if (bitmap.isRecycled || width <= 0 || height <= 0) return
        canvas.drawBitmap(
            bitmap,
            SkinImages.coverMatrix(bitmap, width.toFloat(), height.toFloat(), frame.focusX, frame.focusY),
            imagePaint,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), maskPaint)
        if (veilAmount > 0f && frame.veilAlpha > 0) {
            veilPaint.alpha = (frame.veilAlpha * veilAmount).toInt().coerceIn(0, 255)
            canvas.drawPaint(veilPaint)
        }
    }

    /** round 42: the page mask of the pages other than the four tabs (页面遮罩) */
    fun setVeil(on: Boolean, animate: Boolean = false) {
        if (veil == on) return
        veil = on
        veilAnimator?.cancel()
        veilAnimator = null
        val target = if (on) 1f else 0f
        // round 55: eased over the page fade instead of a cut (the wallpaper seemed to be redrawn)
        if (!animate || !isAttachedToWindow || (wallpaper?.veilAlpha ?: 0) <= 0) {
            veilAmount = target
            invalidate()
            return
        }
        veilAnimator = ValueAnimator.ofFloat(veilAmount, target).apply {
            duration = VEIL_DURATION_MS
            addUpdateListener {
                veilAmount = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val frame = wallpaper ?: return
        if (h <= 0) return
        val colors = IntArray(frame.alphas.size) {
            ColorUtils.setAlphaComponent(frame.pageColor, (frame.alphas[it] * 255f).toInt().coerceIn(0, 255))
        }
        maskPaint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, h.toFloat(), colors, frame.positions, android.graphics.Shader.TileMode.CLAMP,
        )
    }

    /**
     * Round 33: 0 = disconnected, 1 = the proxy is connected. While connected the animated background
     * shows at half its strength and moves at half speed, and an image's scrim is 10 points higher;
     * the change is animated ([setConnected]).
     */
    private var quiet = 0f
    private var quietAnimator: ValueAnimator? = null
    private val windowColor = context.getColorAttr(android.R.attr.colorBackground)
    private val fadePaint = Paint().apply { color = windowColor }

    fun setConnected(connected: Boolean, animate: Boolean) {
        val target = if (connected) 1f else 0f
        quietAnimator?.cancel()
        quietAnimator = null
        if (!animate || !isAttachedToWindow) {
            quiet = target
            invalidate()
            return
        }
        if (quiet == target) return
        quietAnimator = ValueAnimator.ofFloat(quiet, target).apply {
            duration = QUIET_DURATION_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                quiet = it.animatedValue as Float
                // the animated background redraws itself every frame; an image needs a redraw
                if (!running) invalidate()
            }
            start()
        }
    }

    private val surfaceColor = context.getColorAttr(com.google.android.material.R.attr.colorSurface)
    /** round 33: the scrim over the image, its alpha changing with [quiet] (Round 33 task 4) */
    private val dimPaint = Paint().apply { color = surfaceColor }

    // round 34: strength 0 draws nothing and runs no frames (saves battery)
    private val renderer: BackgroundRenderer? = if (image != null || intensity <= 0) null else
        Backgrounds.create(type, BackgroundPalette.of(context), resources.displayMetrics.density)
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var time = 0f
    private var lastFrame = 0L
    private var running = false

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var listening = false
    private var calibrated = false
    private var baselineX = 0f
    private var baselineY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var tiltX = 0f
    private var tiltY = 0f
    private var velocityX = 0f
    private var velocityY = 0f

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // round 55: drawn at once (it faded in from nothing over 400 ms on every screen and every
        // recreation: the window color flashed before the wallpaper)
        updateRunning()
    }

    override fun onDetachedFromWindow() {
        quietAnimator?.cancel()
        quietAnimator = null
        veilAnimator?.cancel()
        veilAnimator = null
        running = false
        stopSensor()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateRunning()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateRunning()
    }

    private fun updateRunning() {
        val shouldRun = renderer != null && isAttachedToWindow &&
            windowVisibility == VISIBLE && visibility == VISIBLE
        if (shouldRun == running) return
        running = shouldRun
        if (shouldRun) {
            lastFrame = 0L
            startSensor()
            postInvalidateOnAnimation()
        } else {
            stopSensor()
        }
    }

    private fun startSensor() {
        if (!parallax || listening) return
        val manager = sensorManager ?: return
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        calibrated = false
        listening = manager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopSensor() {
        if (!listening) return
        sensorManager?.unregisterListener(this)
        listening = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!calibrated) {
            baselineX = event.values[0]
            baselineY = event.values[1]
            calibrated = true
        }
        val sensitivity = renderer?.parallaxSensitivity ?: 0.3f
        val x = (event.values[0] - baselineX) * sensitivity
        val y = -(event.values[1] - baselineY) * sensitivity
        val dx = x - targetX
        val dy = y - targetY
        if (sqrt(dx * dx + dy * dy) > TILT_TARGET_THRESHOLD) {
            targetX = x
            targetY = y
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Spring(DampingRatioMediumBouncy, StiffnessLow) towards the tilt target */
    private fun stepSpring(dtMs: Float) {
        if (!parallax) return
        var remaining = dtMs / 1000f
        while (remaining > 0f) {
            val dt = minOf(remaining, 0.016f)
            remaining -= dt
            velocityX += (-SPRING_STIFFNESS * (tiltX - targetX) - SPRING_DAMPING * velocityX) * dt
            velocityY += (-SPRING_STIFFNESS * (tiltY - targetY) - SPRING_DAMPING * velocityY) * dt
            tiltX += velocityX * dt
            tiltY += velocityY * dt
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (wallpaper != null) {
            drawWallpaper(canvas)
            return
        }
        if (image != null) {
            if (!image.isRecycled && width > 0 && height > 0) {
                canvas.drawBitmap(image, SkinImages.coverMatrix(image, width.toFloat(), height.toFloat(), focusX, focusY), imagePaint)
                val dim = (imageDim + QUIET_DIM_EXTRA * quiet).coerceIn(0f, 100f)
                if (dim > 0f) {
                    dimPaint.alpha = (dim * 255f / 100f).toInt().coerceIn(0, 255)
                    canvas.drawPaint(dimPaint)
                }
            }
            return
        }
        val renderer = renderer ?: return
        val now = SystemClock.uptimeMillis()
        val delta = if (lastFrame == 0L) 0f else (now - lastFrame).coerceIn(0L, 64L).toFloat()
        lastFrame = now
        // round 33: half speed while connected (the parallax spring keeps real time)
        val scaled = delta * (1f - QUIET_SPEED_CUT * quiet)
        time = (time + scaled) % ANIMATED_TIME_WRAP_MS
        if (delta > 0f) {
            renderer.step(scaled)
            stepSpring(delta)
        }
        val w = width.toFloat()
        val h = height.toFloat()
        if (w > 0f && h > 0f) {
            canvas.save()
            canvas.clipRect(0f, 0f, w, h)
            renderer.draw(canvas, w, h, time, tiltX, tiltY)
            canvas.restore()
            // round 33: strength, and half of it while connected: fade towards the window color
            val strength = intensity.coerceIn(0, 100) / 100f * (1f - QUIET_STRENGTH_CUT * quiet)
            if (strength < 1f) {
                fadePaint.alpha = ((1f - strength) * 255f).toInt().coerceIn(0, 255)
                canvas.drawRect(0f, 0f, w, h, fadePaint)
            }
        }
        if (running) postInvalidateOnAnimation()
    }

    companion object {
        private const val TILT_TARGET_THRESHOLD = 0.02f
        private const val ANIMATED_TIME_WRAP_MS = 3_600_000f
        // round 33: connected = quieter
        private const val QUIET_DURATION_MS = 900L
        private const val VEIL_DURATION_MS = 180L
        private const val QUIET_STRENGTH_CUT = 0.5f
        private const val QUIET_SPEED_CUT = 0.5f
        private const val QUIET_DIM_EXTRA = 10f
        private const val SPRING_STIFFNESS = 200f
        // 2 * dampingRatio(0.5) * sqrt(stiffness)
        private val SPRING_DAMPING = 2f * 0.5f * sqrt(SPRING_STIFFNESS)
    }
}
