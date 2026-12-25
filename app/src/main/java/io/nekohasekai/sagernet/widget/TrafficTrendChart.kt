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

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

/**
 * round 52: the small daily trend of 流量 趋势, drawn with Canvas (the app has no chart library):
 * per day two bars side by side, upload and download as separate series (never stacked or summed),
 * a baseline, the top value of the scale and a few day labels.
 */
class TrafficTrendChart @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val uploadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val downloadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
    }
    private val bar = RectF()

    private var uploads = LongArray(0)
    private var downloads = LongArray(0)
    private var labels: List<String> = emptyList()
    private var scaleLabel = ""

    fun setColors(upload: Int, download: Int, grid: Int, text: Int) {
        uploadPaint.color = upload
        downloadPaint.color = download
        gridPaint.color = grid
        textPaint.color = text
        invalidate()
    }

    /** one entry per day, oldest first; [scaleLabel] names the top of the scale */
    fun setData(labels: List<String>, uploads: LongArray, downloads: LongArray, scaleLabel: String) {
        this.labels = labels
        this.uploads = uploads
        this.downloads = downloads
        this.scaleLabel = scaleLabel
        invalidate()
    }

    /** the largest single value: the top of the scale */
    fun maxValue(): Long = maxOf(uploads.maxOrNull() ?: 0L, downloads.maxOrNull() ?: 0L)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = (128 * density).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(height, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = uploads.size
        if (count == 0 || downloads.size != count) return
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val top = paddingTop + textPaint.textSize + 6 * density
        val bottom = height - paddingBottom - textPaint.textSize - 8 * density
        if (right <= left || bottom <= top) return
        val max = maxValue().coerceAtLeast(1L).toFloat()

        // the top of the scale as a faint line, and the baseline
        val faint = gridPaint.alpha
        gridPaint.alpha = faint / 2
        canvas.drawLine(left, top, right, top, gridPaint)
        gridPaint.alpha = faint
        canvas.drawLine(left, bottom, right, bottom, gridPaint)
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(scaleLabel, left, top - 4 * density, textPaint)

        val slot = (right - left) / count
        val barWidth = minOf(slot * 0.34f, 14 * density)
        val gap = minOf(slot * 0.08f, 2 * density)
        val radius = minOf(barWidth / 2, 3 * density)
        val chartHeight = bottom - top
        for (i in 0 until count) {
            val center = left + slot * (i + 0.5f)
            val upHeight = if (uploads[i] > 0L) (chartHeight * uploads[i] / max).coerceAtLeast(density) else 0f
            val downHeight = if (downloads[i] > 0L) (chartHeight * downloads[i] / max).coerceAtLeast(density) else 0f
            if (upHeight > 0f) {
                bar.set(center - gap / 2 - barWidth, bottom - upHeight, center - gap / 2, bottom)
                canvas.drawRoundRect(bar, radius, radius, uploadPaint)
            }
            if (downHeight > 0f) {
                bar.set(center + gap / 2, bottom - downHeight, center + gap / 2 + barWidth, bottom)
                canvas.drawRoundRect(bar, radius, radius, downloadPaint)
            }
        }

        // day labels: all of them up to a week, else the first, the middle and the last
        textPaint.textAlign = Paint.Align.CENTER
        val baseline = bottom + textPaint.textSize + 4 * density
        for (i in labels.indices) {
            if (i >= count) break
            if (count > 7 && i != 0 && i != count - 1 && i != count / 2) continue
            val label = labels[i]
            val half = textPaint.measureText(label) / 2
            val x = (left + slot * (i + 0.5f)).coerceIn(left + half, maxOf(left + half, right - half))
            canvas.drawText(label, x, baseline, textPaint)
        }
    }
}
