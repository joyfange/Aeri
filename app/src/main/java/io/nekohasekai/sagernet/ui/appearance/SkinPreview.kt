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
    /** round 34: the selected card */
    val primaryContainer: Int = primary,
    val onPrimaryContainer: Int = onSurface,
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
                primaryContainer = pick(com.google.android.material.R.color.material_personalized_color_primary_container,
                    com.google.android.material.R.attr.colorPrimaryContainer, primary),
                onPrimaryContainer = pick(com.google.android.material.R.color.material_personalized_color_on_primary_container,
                    com.google.android.material.R.attr.colorOnPrimaryContainer, if (dark) Color.WHITE else Color.BLACK),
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
    private val textPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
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

        // round 34: the same material and card layout as the app: glass surfaces (card alpha, a
        // highlight outline), 24dp-like corners, the region badge, the selected bar, the dock
        val unit = min(w / 160f, h / 200f).coerceAtLeast(0.1f)
        val pad = 9f * unit
        val highlight = if (colors.dark) Color.argb(0x2E, 0xFF, 0xFF, 0xFF) else Color.argb(0x66, 0xFF, 0xFF, 0xFF)
        fun glass(color: Int) = ColorUtils.setAlphaComponent(color, Color.alpha(color) * cardAlpha / 255)
        fun surfaceRect(r: Float, fill: Int) {
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawRoundRect(rect, r, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.6f * unit
            paint.color = highlight
            canvas.drawRoundRect(rect, r, r, paint)
            paint.style = Paint.Style.FILL
        }

        // round 35 (界面重构): the new structure in small: the large title with three separate round
        // buttons, node rows (flag, name, details, latency with signal bars; the first selected with
        // a primary outline and a check), the connect card with the round button in the middle, its
        // status line and speed pill, and the bottom navigation with 节点 selected
        val onSurface = colors.onSurface
        // round 36: real words in the mini screen instead of bars standing for text
        fun text(value: String, x: Float, baseline: Float, size: Float, color: Int, bold: Boolean = false,
                 align: Paint.Align = Paint.Align.LEFT, maxWidth: Float = Float.MAX_VALUE) {
            textPaint.textSize = size
            textPaint.color = color
            textPaint.isFakeBoldText = bold
            textPaint.textAlign = align
            var shown = value
            while (shown.length > 1 && textPaint.measureText(shown) > maxWidth) shown = shown.dropLast(2) + "…"
            canvas.drawText(shown, x, baseline, textPaint)
        }
        fun bar(l: Float, t: Float, r: Float, b: Float, color: Int) {
            paint.style = Paint.Style.FILL
            paint.color = color
            rect.set(l, t, r, b)
            canvas.drawRoundRect(rect, (b - t) / 2f, (b - t) / 2f, paint)
        }
        fun glassCircle(cx: Float, cy: Float, r: Float) {
            paint.style = Paint.Style.FILL
            paint.color = glass(colors.container)
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.6f * unit
            paint.color = highlight
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.FILL
        }

        // title and round buttons
        val titleTop = pad + 2f * unit
        text(context.getString(R.string.nav_nodes), pad + 2f * unit, titleTop + 8f * unit, 10f * unit, onSurface, bold = true)
        text(context.getString(R.string.nodes_count, 49), pad + 2f * unit, titleTop + 14f * unit, 4.5f * unit, colors.onSurfaceVariant)
        val circleRadius = 6.5f * unit
        for (k in 0 until 3) {
            glassCircle(w - pad - circleRadius - k * (circleRadius * 2f + 3f * unit), titleTop + 6.5f * unit, circleRadius)
        }

        // bottom navigation and the connect card above it
        val navHeight = 22f * unit
        val navTop = h - navHeight
        rect.set(0f, navTop, w, h + 12f * unit)
        surfaceRect(12f * unit, glass(colors.container))
        val slot = w / 4f
        for (k in 0 until 4) {
            val cx = slot * k + slot / 2f
            if (k == 0) bar(cx - 8f * unit, navTop + 3.5f * unit, cx + 8f * unit, navTop + 11.5f * unit, ColorUtils.setAlphaComponent(colors.primary, 0x24))
            paint.color = if (k == 0) colors.primary else ColorUtils.setAlphaComponent(colors.onSurfaceVariant, 170)
            canvas.drawCircle(cx, navTop + 7.5f * unit, 2.6f * unit, paint)
            text(context.getString(NAV_LABELS[k]), cx, navTop + 17.5f * unit, 4f * unit, paint.color, align = Paint.Align.CENTER)
        }
        val connectHeight = 46f * unit
        val connectTop = navTop - 5f * unit - connectHeight
        rect.set(pad, connectTop, w - pad, connectTop + connectHeight)
        surfaceRect(12f * unit, glass(colors.container))
        val bcx = w / 2f
        val buttonRadius = 11f * unit
        val bcy = connectTop + 4f * unit + buttonRadius + 2f * unit
        paint.color = ColorUtils.setAlphaComponent(colors.primary, 0x30)
        canvas.drawCircle(bcx, bcy, buttonRadius * 1.3f, paint)
        paint.color = colors.primary
        canvas.drawCircle(bcx, bcy, buttonRadius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * unit
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = colors.onPrimary
        val glyph = buttonRadius * 0.45f
        rect.set(bcx - glyph, bcy - glyph, bcx + glyph, bcy + glyph)
        canvas.drawArc(rect, -60f, 300f, false, paint)
        canvas.drawLine(bcx, bcy - glyph * 1.15f, bcx, bcy - glyph * 0.15f, paint)
        paint.style = Paint.Style.FILL
        val statusY = bcy + buttonRadius * 1.3f + 3f * unit
        text("● " + context.getString(R.string.status_connected) + " · 00:12:36", bcx, statusY + 3.5f * unit, 4.5f * unit, onSurface,
            align = Paint.Align.CENTER)
        bar(bcx - 18f * unit, statusY + 6f * unit, bcx + 18f * unit, statusY + 12f * unit, glass(colors.container))
        text("↑ 12 KB/s · ↓ 1.2 MB/s", bcx, statusY + 10.5f * unit, 3.8f * unit, colors.onSurfaceVariant, align = Paint.Align.CENTER)

        // chips and node rows between the title and the connect card
        var top = titleTop + 19f * unit
        for (k in 0 until 3) {
            val l = pad + k * 25f * unit
            bar(l, top, l + 22f * unit, top + 8f * unit, if (k == 0) colors.primary else glass(colors.container))
        }
        top += 12f * unit
        val rowHeight = 20f * unit
        val gap = 4f * unit
        for (i in 0 until 3) {
            if (top + rowHeight > connectTop - 3f * unit) break
            val selected = i == 0
            rect.set(pad, top, w - pad, top + rowHeight)
            surfaceRect(6f * unit, glass(if (selected) colors.primaryContainer else colors.container))
            if (selected) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.1f * unit
                paint.color = colors.primary
                canvas.drawRoundRect(rect, 6f * unit, 6f * unit, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(w - pad - 3.5f * unit, top + 3.5f * unit, 1.8f * unit, paint)
            }
            val cy = top + rowHeight / 2f
            // flag + name, details
            val latencyWidth = 24f * unit
            text(NODE_NAMES[i], pad + 5f * unit, cy - 1f * unit, 5.2f * unit,
                if (selected) colors.onPrimaryContainer else onSurface, bold = true, maxWidth = w - 2 * pad - latencyWidth - 10f * unit)
            text(NODE_DETAILS[i], pad + 5f * unit, cy + 5.5f * unit, 3.8f * unit, colors.onSurfaceVariant)
            // latency and signal bars
            val latencyRight = w - pad - 6f * unit
            text(NODE_PINGS[i], latencyRight - 8f * unit, cy + 2f * unit, 5.2f * unit, colors.latency[i], bold = true,
                align = Paint.Align.RIGHT)
            paint.color = colors.latency[i]
            for (b in 0 until 3) {
                val bh = (b + 1) * 1.6f * unit
                val bl = latencyRight - 6f * unit + b * 2.2f * unit
                rect.set(bl, cy + 2.5f * unit - bh, bl + 1.4f * unit, cy + 2.5f * unit)
                if (b < 3 - i) canvas.drawRect(rect, paint)
            }
            top += rowHeight + gap
        }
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
        // round 36: the mini screen's sample nodes and tabs
        private val NODE_NAMES = arrayOf("🇯🇵 日本 · Tokyo 01", "🇸🇬 新加坡 03", "🇺🇸 美国 · LA")
        private val NODE_DETAILS = arrayOf("VLESS · REALITY · 443", "Trojan · WS · 443", "Hysteria2 · 8443")
        private val NODE_PINGS = arrayOf("27 ms", "246 ms", "612 ms")
        private val NAV_LABELS = intArrayOf(R.string.nav_nodes, R.string.menu_group, R.string.menu_route, R.string.nav_me)
    }
}
