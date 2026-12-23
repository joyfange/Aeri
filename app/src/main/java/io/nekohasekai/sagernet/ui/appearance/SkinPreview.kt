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

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColorUtilitiesHelper
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme
import kotlin.math.abs
import kotlin.math.min

/** Round 31: the colors a skin preview is drawn with */
class SkinPreviewColors(
    val primary: Int,
    val onPrimary: Int,
    val secondary: Int,
    val tertiary: Int,
    val surface: Int,
    val container: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val latency: IntArray,
    val dark: Boolean,
) {
    companion object {

        /** night as the system has it (the app's own night mode may differ) */
        private fun systemNight() =
            (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        fun darkOf(skin: Skin) = when (skin.nightTheme) {
            1 -> true
            2 -> false
            else -> systemNight()
        }

        /** Round 32: computed colors by look, so a page of previews is generated once */
        private val cache = LruCache<String, SkinPreviewColors>(96)

        private fun cacheKey(skin: Skin, dark: Boolean) = buildString {
            append(skin.appTheme).append('/').append(dark).append('/').append(skin.dynamicColor)
            append('/').append(skin.customColor).append('/').append(skin.paletteStyle)
            append('/').append(Skin.contrastValue(skin.contrast)).append('/').append(skin.amoled)
        }

        /** drops the cached colors (the wallpaper colors may have changed) */
        fun clearCache() = cache.evictAll()

        /**
         * The colors [skin] gives the app, resolved the way the app itself gets them (Round 32): the
         * color theme's XML style (or the Material You style) in the skin's night mode, with the
         * generated scheme laid over it exactly when Appearance.applyColors would lay one (Android 12+,
         * a custom seed, palette style or contrast), then the AMOLED overlay at night. Safe to call off
         * the main thread.
         */
        @SuppressLint("RestrictedApi")
        fun of(context: Context, skin: Skin): SkinPreviewColors {
            val dark = darkOf(skin)
            val key = cacheKey(skin, dark)
            cache.get(key)?.let { return it }

            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            }
            val schemeSupported = Appearance.schemeSupported
            val dynamic = schemeSupported && skin.dynamicColor
            val appTheme = skin.appTheme.takeIf { it != Theme.DYNAMIC } ?: Theme.RENEKO
            val styleRes = when {
                dynamic -> Theme.getTheme(Theme.DYNAMIC)
                appTheme == Theme.BLACK -> if (dark) R.style.Theme_SagerNet_Black else R.style.Theme_SagerNet_LightBlack
                else -> Theme.getTheme(appTheme)
            }
            val themed = ContextThemeWrapper(context.createConfigurationContext(config), styleRes)

            // the generated scheme, only where Appearance.applyColors uses one
            val generated: Map<Int, Int> = if (schemeSupported && !dynamic) {
                val style = Appearance.PaletteStyle.entries.firstOrNull { it.name == skin.paletteStyle }
                    ?: Appearance.PaletteStyle.TonalSpot
                val level = Skin.contrastValue(skin.contrast).coerceIn(-1.0, 1.0)
                val seed = when {
                    skin.customColor != 0 -> skin.customColor
                    style != Appearance.PaletteStyle.TonalSpot || abs(level) > 0.01 -> Appearance.presetSeed(context, appTheme)
                    else -> null
                }
                if (seed == null) emptyMap() else try {
                    MaterialColorUtilitiesHelper.createColorResourcesIdsToColorValues(Appearance.scheme(seed, dark, style, level))
                } catch (e: Exception) {
                    Logs.w(e)
                    emptyMap<Int, Int>()
                }
            } else emptyMap()
            if (skin.amoled && dark) themed.theme.applyStyle(R.style.ThemeOverlay_SagerNet_Amoled, true)

            fun attr(attr: Int, fallback: Int): Int = try {
                val value = TypedValue()
                if (themed.theme.resolveAttribute(attr, value, true)) themed.getColorAttr(attr) else fallback
            } catch (e: Exception) {
                fallback
            }
            fun pick(resource: Int, attr: Int, fallback: Int) = generated[resource] ?: attr(attr, fallback)

            val primary = pick(
                com.google.android.material.R.color.material_personalized_color_primary,
                androidx.appcompat.R.attr.colorPrimary, 0xFF415F91.toInt(),
            )
            val amoled = skin.amoled && dark
            val surface = if (amoled) attr(com.google.android.material.R.attr.colorSurface, Color.BLACK) else pick(
                com.google.android.material.R.color.material_personalized_color_surface,
                com.google.android.material.R.attr.colorSurface,
                if (dark) 0xFF121316.toInt() else 0xFFFAF9FD.toInt(),
            )
            val container = if (amoled) attr(com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF1B1B1E.toInt()) else pick(
                com.google.android.material.R.color.material_personalized_color_surface_container_high,
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                if (dark) 0xFF292A2D.toInt() else 0xFFE9E7EC.toInt(),
            )
            val latencyFallback = if (dark) {
                intArrayOf(0xFF5BC663.toInt(), 0xFFE79703.toInt(), 0xFFFF7F73.toInt())
            } else {
                intArrayOf(0xFF046F1C.toInt(), 0xFF845502.toInt(), 0xFFB7191C.toInt())
            }
            val latencyAttrs = intArrayOf(R.attr.latencyFastColor, R.attr.latencyMediumColor, R.attr.latencySlowColor)
            val latency = IntArray(3) { i ->
                val color = attr(latencyAttrs[i], latencyFallback[i])
                // the node list harmonizes them with the wallpaper primary under Material You (LatencyColors)
                if (dynamic) MaterialColors.harmonize(color, primary) else color
            }
            return SkinPreviewColors(
                primary = primary,
                onPrimary = pick(com.google.android.material.R.color.material_personalized_color_on_primary,
                    com.google.android.material.R.attr.colorOnPrimary,
                    if (ColorUtils.calculateLuminance(primary) > 0.5) Color.BLACK else Color.WHITE),
                secondary = pick(com.google.android.material.R.color.material_personalized_color_secondary,
                    com.google.android.material.R.attr.colorSecondary, primary),
                tertiary = pick(com.google.android.material.R.color.material_personalized_color_tertiary,
                    com.google.android.material.R.attr.colorTertiary, primary),
                surface = surface,
                container = container,
                onSurface = pick(com.google.android.material.R.color.material_personalized_color_on_surface,
                    com.google.android.material.R.attr.colorOnSurface, if (dark) Color.WHITE else Color.BLACK),
                onSurfaceVariant = pick(com.google.android.material.R.color.material_personalized_color_on_surface_variant,
                    com.google.android.material.R.attr.colorOnSurfaceVariant, if (dark) Color.LTGRAY else Color.DKGRAY),
                latency = latency,
                dark = dark,
            ).also { cache.put(key, it) }
        }
    }
}

/**
 * Round 31: a miniature of the app in a skin's colors (connect button, three nodes with latency
 * badges, the traffic line) over one still frame of its background. Drawn once into a bitmap per size
 * and skin, never animated, so a grid of them costs nothing while scrolling.
 */
class SkinPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var skin: Skin? = null
    /** the background to draw instead of the skin's own (the current preview shows today's pick) */
    private var backgroundOverride: Appearance.BackgroundType? = null
    private var colors: SkinPreviewColors? = null
    /** the still background frame, at a reduced size (null without a background) */
    private var frame: Bitmap? = null
    private var frameRendered = false
    private var withBackground = false
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val clip = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(skin: Skin, background: Appearance.BackgroundType? = null) {
        if (this.skin == skin && backgroundOverride == background && colors != null) return
        this.skin = skin
        backgroundOverride = background
        colors = SkinPreviewColors.of(context, skin)
        recycleFrame()
        invalidate()
    }

    private fun recycleFrame() {
        frame?.recycle()
        frame = null
        frameRendered = false
        withBackground = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recycleFrame()
        clip.reset()
        val corner = 16f * density
        clip.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), corner, corner, Path.Direction.CW)
    }

    override fun onDetachedFromWindow() {
        recycleFrame()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val skin = skin ?: return
        val colors = colors ?: return
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (!frameRendered) {
            frameRendered = true
            frame = renderFrame(skin, colors)
            withBackground = frame != null
        }

        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(colors.surface)
        frame?.let { bitmap ->
            rect.set(0f, 0f, w, h)
            canvas.drawBitmap(bitmap, null, rect, framePaint)
        }
        val cardAlpha = if (withBackground) {
            (skin.cardOpacity.coerceIn(Appearance.CARD_OPACITY_MIN, Appearance.CARD_OPACITY_MAX) * 255 + 50) / 100
        } else 255

        val unit = min(w / 160f, h / 200f).coerceAtLeast(0.1f)
        val pad = 10f * unit

        // connect button
        val buttonRadius = 18f * unit
        val cx = w / 2f
        val cy = pad + buttonRadius + 4f * unit
        paint.style = Paint.Style.FILL
        paint.color = colors.primary
        canvas.drawCircle(cx, cy, buttonRadius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f * unit
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = colors.onPrimary
        val glyph = buttonRadius * 0.45f
        rect.set(cx - glyph, cy - glyph, cx + glyph, cy + glyph)
        canvas.drawArc(rect, -60f, 300f, false, paint)
        canvas.drawLine(cx, cy - glyph * 1.15f, cx, cy - glyph * 0.15f, paint)
        paint.style = Paint.Style.FILL

        // three nodes, each with a latency badge of one tier
        val rowHeight = 24f * unit
        val gap = 6f * unit
        var top = cy + buttonRadius + 10f * unit
        for (i in 0 until 3) {
            if (top + rowHeight > h - 22f * unit) break
            rect.set(pad, top, w - pad, top + rowHeight)
            paint.color = ColorUtils.setAlphaComponent(colors.container, Color.alpha(colors.container) * cardAlpha / 255)
            canvas.drawRoundRect(rect, 8f * unit, 8f * unit, paint)
            val textHeight = 5f * unit
            val nameLeft = pad + 8f * unit
            val badgeWidth = BADGE_WIDTHS[i] * unit
            val nameRight = nameLeft + (w - 2 * pad - badgeWidth - 24f * unit) * NAME_WIDTHS[i]
            rect.set(nameLeft, top + rowHeight / 2f - textHeight / 2f, nameRight, top + rowHeight / 2f + textHeight / 2f)
            paint.color = ColorUtils.setAlphaComponent(colors.onSurface, 210)
            canvas.drawRoundRect(rect, textHeight / 2f, textHeight / 2f, paint)
            val badgeRight = w - pad - 8f * unit
            val badgeHeight = 12f * unit
            rect.set(badgeRight - badgeWidth, top + rowHeight / 2f - badgeHeight / 2f, badgeRight, top + rowHeight / 2f + badgeHeight / 2f)
            paint.color = ColorUtils.setAlphaComponent(colors.latency[i], 60)
            canvas.drawRoundRect(rect, badgeHeight / 2f, badgeHeight / 2f, paint)
            paint.color = colors.latency[i]
            canvas.drawCircle(rect.left + 6f * unit, rect.centerY(), 3f * unit, paint)
            rect.set(rect.left + 11f * unit, rect.centerY() - 2f * unit, rect.right - 5f * unit, rect.centerY() + 2f * unit)
            canvas.drawRoundRect(rect, 2f * unit, 2f * unit, paint)
            top += rowHeight + gap
        }

        // traffic numbers at the bottom
        val bottom = h - pad
        val lineHeight = 5f * unit
        paint.color = colors.secondary
        rect.set(pad, bottom - lineHeight, pad + (w - 2 * pad) * 0.3f, bottom)
        canvas.drawRoundRect(rect, lineHeight / 2f, lineHeight / 2f, paint)
        paint.color = colors.tertiary
        rect.set(w - pad - (w - 2 * pad) * 0.3f, bottom - lineHeight, w - pad, bottom)
        canvas.drawRoundRect(rect, lineHeight / 2f, lineHeight / 2f, paint)
        canvas.restore()
    }

    /**
     * One still frame of the skin's background (never animated), at half the view's size or less, in
     * RGB_565: null when the skin has no background.
     */
    private fun renderFrame(skin: Skin, colors: SkinPreviewColors): Bitmap? {
        // round 32: the background image comes first, as in the app
        if (skin.backgroundImage.isNotEmpty()) {
            val image = SkinImages.thumbnail(skin.backgroundImage)
            if (image != null) return try {
                val scale = min(0.5f, FRAME_MAX_SIDE / maxOf(width, height).toFloat())
                val fw = (width * scale).toInt().coerceAtLeast(1)
                val fh = (height * scale).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(fw, fh, Bitmap.Config.RGB_565).also { bitmap ->
                    val canvas = Canvas(bitmap)
                    canvas.drawBitmap(
                        image,
                        SkinImages.coverMatrix(image, fw.toFloat(), fh.toFloat(), skin.backgroundFocusX, skin.backgroundFocusY),
                        framePaint,
                    )
                    // round 33: the scrim, as the app draws it
                    val dim = Appearance.backgroundDim(skin.backgroundDim, colors.dark)
                    if (dim > 0) canvas.drawColor(ColorUtils.setAlphaComponent(colors.surface, (dim * 255 + 50) / 100))
                }
            } catch (e: Throwable) {
                Logs.w(e)
                null
            }
        }
        val type = backgroundOverride ?: Appearance.BackgroundType.entries.firstOrNull { it.name == skin.background }
            ?: Appearance.BackgroundType.NONE
        if (type == Appearance.BackgroundType.NONE || type == Appearance.BackgroundType.RANDOM) return null
        val scale = min(0.5f, FRAME_MAX_SIDE / maxOf(width, height).toFloat())
        val fw = (width * scale).toInt().coerceAtLeast(1)
        val fh = (height * scale).toInt().coerceAtLeast(1)
        return try {
            val renderer = Backgrounds.create(
                type, BackgroundPalette(colors.primary, colors.secondary, colors.tertiary, colors.dark), density * scale
            ) ?: return null
            val bitmap = Bitmap.createBitmap(fw, fh, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.drawColor(colors.surface)
            // let backgrounds that build up over time (particles, fireworks) get going
            repeat(STILL_FRAME_STEPS) { renderer.step(16f) }
            renderer.draw(canvas, fw.toFloat(), fh.toFloat(), STILL_FRAME_TIME, 0f, 0f)
            // round 33: the background's strength, as the app fades it
            val strength = skin.backgroundIntensity.coerceIn(0, 100)
            if (strength < 100) canvas.drawColor(ColorUtils.setAlphaComponent(colors.surface, (100 - strength) * 255 / 100))
            bitmap
        } catch (e: Throwable) {
            Logs.w(e)
            null
        }
    }

    companion object {
        private const val STILL_FRAME_STEPS = 90
        private const val STILL_FRAME_TIME = 6_000f
        private const val FRAME_MAX_SIDE = 360f
        private val BADGE_WIDTHS = floatArrayOf(26f, 30f, 34f)
        private val NAME_WIDTHS = floatArrayOf(1f, 0.76f, 0.9f)
    }
}
