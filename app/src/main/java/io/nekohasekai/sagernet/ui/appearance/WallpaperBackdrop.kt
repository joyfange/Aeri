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

package io.nekohasekai.sagernet.ui.appearance

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.ThemedActivity
import java.lang.ref.WeakReference

/**
 * Round 43: the background of a dialog or a menu over the wallpaper (as Bettbox's): the part of the
 * wallpaper behind it, exactly as the screen draws it there (not the cards under it, so its text
 * stays readable), under the card surface at the screen's card opacity, in a rounded rect.
 */
class WallpaperBackdrop private constructor(
    background: AnimatedBackgroundView,
    private val radius: Float,
    private val fill: Int,
    private val outlineColor: Int,
    private val outlineWidth: Float,
    private val paddingVertical: Int,
) : Drawable() {

    private val source = WeakReference(background)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = outlineColor
        strokeWidth = outlineWidth
    }
    private val rect = RectF()
    private val path = Path()
    private val sourceLocation = IntArray(2)
    private val hostLocation = IntArray(2)

    /** the view this drawable is drawn in (through any wrapping drawable, such as an inset) */
    private fun host(): View? {
        var callback = callback
        while (callback is Drawable) callback = callback.callback
        return callback as? View
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        rect.set(bounds)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val background = source.get()
        val host = host()
        canvas.save()
        canvas.clipPath(path)
        if (background != null && host != null && background.isShown) {
            background.getLocationOnScreen(sourceLocation)
            host.getLocationOnScreen(hostLocation)
            canvas.save()
            canvas.translate((sourceLocation[0] - hostLocation[0]).toFloat(), (sourceLocation[1] - hostLocation[1]).toFloat())
            background.drawWallpaper(canvas)
            canvas.restore()
            canvas.drawRect(rect, fillPaint)
        } else {
            // no wallpaper on this page: the surface, opaque
            fillPaint.alpha = 255
            canvas.drawRect(rect, fillPaint)
            fillPaint.color = fill
        }
        canvas.restore()
        if (outlineWidth > 0f) {
            val inset = outlineWidth / 2
            rect.inset(inset, inset)
            canvas.drawRoundRect(rect, radius - inset, radius - inset, strokePaint)
        }
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = 1f
    }

    override fun getPadding(padding: Rect): Boolean {
        if (paddingVertical <= 0) return false
        padding.set(0, paddingVertical, 0, paddingVertical)
        return true
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = android.graphics.Color.alpha(fill) * alpha.coerceIn(0, 255) / 255
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** the backdrop for a dialog or menu on the screen of [context], null when no wallpaper is drawn there */
        fun of(context: Context, radiusDp: Float, paddingVerticalDp: Int = 0): WallpaperBackdrop? {
            var current: Context? = context
            var activity: ThemedActivity? = null
            while (current is ContextWrapper) {
                if (current is ThemedActivity) {
                    activity = current
                    break
                }
                current = current.baseContext
            }
            val background = activity?.backgroundView ?: return null
            if (background.wallpaperFrame == null) return null
            val density = context.resources.displayMetrics.density
            val surface = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh) or 0xFF000000.toInt()
            // menus and dialogs a little more solid than the cards, never under 64 %
            val alpha = maxOf(activity.cardAlpha, 163)
            return WallpaperBackdrop(
                background,
                radiusDp * density,
                ColorUtils.setAlphaComponent(surface, alpha),
                Glass.highlight(context),
                Glass.strokeWidth(context),
                (paddingVerticalDp * density + 0.5f).toInt(),
            )
        }
    }
}
