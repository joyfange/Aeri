/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify       *
 * it under the terms of the GNU General Public License as published by       *
 * the Free Software Foundation, either version 3 of the License, or          *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.widget

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable

/**
 * 完整方案: [inner] drawn at [size] pixels (the top bar's action icons are 22dp; the Symbols icons
 * are 24dp). Tint, alpha, color filter and state go to [inner].
 */
class SizedDrawable(val inner: Drawable, private val size: Int) : Drawable(), Drawable.Callback {

    init {
        inner.callback = this
    }

    override fun draw(canvas: Canvas) = inner.draw(canvas)
    override fun onBoundsChange(bounds: Rect) {
        inner.bounds = bounds
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) {
        inner.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        inner.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun getOpacity() = inner.opacity
    override fun setTintList(tint: ColorStateList?) = inner.setTintList(tint)
    override fun setTintMode(tintMode: PorterDuff.Mode?) = inner.setTintMode(tintMode)
    override fun isStateful() = inner.isStateful
    override fun onStateChange(state: IntArray): Boolean = inner.setState(state)
    override fun mutate(): Drawable {
        inner.mutate()
        return this
    }

    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = scheduleSelf(what, `when`)
    override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
}
