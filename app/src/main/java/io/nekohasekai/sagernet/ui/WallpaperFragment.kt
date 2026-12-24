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

package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.Glass
import io.nekohasekai.sagernet.ui.appearance.SkinImages
import io.nekohasekai.sagernet.ui.appearance.SkinImportException
import io.nekohasekai.sagernet.ui.appearance.SkinManager
import io.nekohasekai.sagernet.ui.appearance.Wallpaper
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Round 42: the 个性背景 page (after Bettbox's wallpaper settings): 图片 (the gallery), 效果, 画面调节
 * (wallpaper mask, blur, top mask, cards, bottom navigation, page mask), 自适应底色, 取景, 显示页面 and
 * 独立保存个性设置. A change is applied by recreating the screen, as the other appearance settings.
 */
class WallpaperFragment : Fragment() {

    private lateinit var content: LinearLayout

    private val dark get() = Theme.usingNightMode()

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = requireContext().applicationContext
        Toast.makeText(app, R.string.ui_reading_image, Toast.LENGTH_SHORT).show()
        runOnDefaultDispatcher {
            val result = runCatching { SkinImages.importPicked(app, uri) }
            onMainDispatcher {
                result.onSuccess { hash ->
                    Wallpaper.show(hash)
                    apply()
                }.onFailure { e ->
                    Logs.w(e)
                    val message = (e as? SkinImportException)?.message(app)
                        ?: if (e is OutOfMemoryError) app.getString(R.string.skin_image_error_too_big)
                        else app.getString(R.string.ui_failed_read_image)
                    Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        val scroll = NestedScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom + dp(108))
            insets
        }
        build()
        return scroll
    }

    /** the change shown: the screen is recreated with it (the page comes back after the recreation) */
    private fun apply() {
        Wallpaper.saveForCurrent()
        SkinImages.collectGarbage(SkinManager.listUserSkins())
        val activity = activity ?: return
        if (activity is ThemedActivity) activity.recreateSmoothly() else ActivityCompat.recreate(activity)
    }

    // ------------------------------------------------------------------ the page

    private fun build() {
        content.removeAllViews()
        val hash = Wallpaper.image()

        content.addView(header(R.string.wallpaper_images, top = false))
        content.addView(gallery(hash))
        if (hash == null) {
            content.addView(note(getString(R.string.wallpaper_empty_hint)))
            return
        }

        content.addView(header(R.string.wallpaper_effect))
        content.addView(card().apply { addView(effects()) })

        content.addView(header(R.string.wallpaper_adjust))
        // round 43: with 自适应底色 on, the sliders stop where text would no longer be readable
        val floors = Wallpaper.minimums(requireContext(), dark)
        content.addView(card().apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
                addView(slider(R.string.wallpaper_fade, DataStore.uiWallpaperFade, Wallpaper.fadeAuto(dark), 0, Wallpaper.FADE_MAX) {
                    DataStore.uiWallpaperFade = it
                })
                addView(slider(R.string.wallpaper_blur, DataStore.uiWallpaperBlur, Wallpaper.blurAuto(), 0, Wallpaper.BLUR_MAX, percent = false) {
                    DataStore.uiWallpaperBlur = it
                })
                addView(slider(R.string.wallpaper_title_fade, DataStore.uiWallpaperTitle, Wallpaper.titleAuto(dark), floors?.title ?: 0, Wallpaper.TITLE_MAX) {
                    DataStore.uiWallpaperTitle = it
                })
                addView(slider(R.string.wallpaper_cards, DataStore.uiWallpaperCard, Wallpaper.cardAuto(dark), max(Wallpaper.CARD_MIN, floors?.card ?: 0), 100) {
                    DataStore.uiWallpaperCard = it
                })
                addView(slider(
                    R.string.wallpaper_nav, DataStore.uiWallpaperNav, Wallpaper.card(dark).coerceAtLeast(92), max(Wallpaper.NAV_MIN, floors?.card ?: 0), 100,
                    autoText = getString(R.string.wallpaper_follow),
                ) {
                    DataStore.uiWallpaperNav = it
                })
                addView(slider(R.string.wallpaper_veil, DataStore.uiWallpaperVeil, Wallpaper.VEIL_AUTO, floors?.veil ?: 0, Wallpaper.VEIL_MAX) {
                    DataStore.uiWallpaperVeil = it
                })
                addView(MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                    setText(R.string.wallpaper_reset)
                    setOnClickListener {
                        Appearance.haptic(it)
                        Wallpaper.pickEffect(Wallpaper.effect)
                        DataStore.uiWallpaperNav = -1
                        DataStore.uiWallpaperVeil = -1
                        apply()
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.END
                    marginEnd = dp(8)
                })
            })
        })

        if (floors != null) content.addView(note(getString(R.string.wallpaper_floor_hint)))

        content.addView(header(R.string.wallpaper_more))
        content.addView(card().apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(switchRow(R.string.wallpaper_legible, R.string.wallpaper_legible_desc, DataStore.uiWallpaperLegible) {
                    DataStore.uiWallpaperLegible = it
                    apply()
                })
                addView(row(R.string.wallpaper_focus, getString(R.string.wallpaper_focus_desc)) { showFocus(hash) })
                addView(row(R.string.wallpaper_pages, pagesSummary()) { showPages() })
                addView(switchRow(R.string.wallpaper_separate, R.string.wallpaper_separate_desc, DataStore.uiWallpaperSeparate) {
                    DataStore.uiWallpaperSeparate = it
                    Wallpaper.saveForCurrent()
                })
            })
        })
    }

    // ------------------------------------------------------------------ 图片

    private fun gallery(current: String?): View {
        val context = requireContext()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, dp(4), 0)
        }
        val tileWidth = dp(72)
        val tileHeight = dp(128)
        fun tile(selected: Boolean) = MaterialCardView(context).apply {
            radius = dp(14).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(Glass.fill(context, context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)))
            strokeColor = if (selected) context.getColorAttr(androidx.appcompat.R.attr.colorPrimary) else Glass.highlight(context)
            strokeWidth = if (selected) dp(3) else max(1, Glass.strokeWidth(context).toInt())
            isClickable = true
            isFocusable = true
        }
        fun params() = LinearLayout.LayoutParams(tileWidth, tileHeight).apply { marginEnd = dp(10) }

        // 选择图片
        row.addView(tile(false).apply {
            contentDescription = getString(R.string.wallpaper_pick)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_round_add)
                    imageTintList = android.content.res.ColorStateList.valueOf(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
                }, LinearLayout.LayoutParams(dp(28), dp(28)))
                addView(TextView(context).apply {
                    setText(R.string.wallpaper_pick)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(dp(4), dp(6), dp(4), 0)
                })
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setOnClickListener {
                Appearance.haptic(it)
                pickImage.launch("image/*")
            }
        }, params())

        // 无
        if (current != null) row.addView(tile(false).apply {
            contentDescription = getString(R.string.wallpaper_remove)
            addView(TextView(context).apply {
                setText(R.string.wallpaper_none)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setOnClickListener {
                Appearance.haptic(it)
                Wallpaper.hide()
                apply()
            }
        }, params())

        for (hash in Wallpaper.history()) {
            val selected = hash == current
            row.addView(tile(selected).apply {
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                if (selected) addView(TextView(context).apply {
                    setText(R.string.wallpaper_in_use)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary))
                    setBackgroundColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2), 0, dp(2))
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                runOnDefaultDispatcher {
                    val bitmap = runCatching { SkinImages.thumbnail(hash, 256) }.getOrNull()
                    onMainDispatcher { if (bitmap != null) image.setImageBitmap(bitmap) }
                }
                setOnClickListener {
                    Appearance.haptic(it)
                    if (!selected) {
                        Wallpaper.show(hash)
                        apply()
                    }
                }
                setOnLongClickListener {
                    Appearance.haptic(it)
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.wallpaper_delete_title)
                        .setPositiveButton(R.string.delete) { _, _ ->
                            Wallpaper.forget(hash)
                            apply()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                }
            }, params())
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(row)
        }
    }

    // ------------------------------------------------------------------ 效果

    private fun effects(): View {
        val context = requireContext()
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val current = Wallpaper.effect
        for (effect in Wallpaper.Effect.entries) {
            group.addView(Chip(context, null, com.google.android.material.R.attr.chipStyle).apply {
                setText(effect.labelRes)
                isCheckable = true
                isCheckedIconVisible = false
                isChecked = effect == current
                setOnClickListener {
                    Appearance.haptic(it)
                    if (effect != Wallpaper.effect) {
                        Wallpaper.pickEffect(effect)
                        apply()
                    } else {
                        isChecked = true
                    }
                }
            })
        }
        return group
    }

    // ------------------------------------------------------------------ 画面调节

    /**
     * a slider row: [value] -1 is 自动 (shown at [auto], or [autoText]); the change is saved and
     * shown when the finger leaves the slider
     */
    private fun slider(
        title: Int,
        value: Int,
        auto: Int,
        from: Int,
        to: Int,
        percent: Boolean = true,
        autoText: String = getString(R.string.wallpaper_auto),
        onChange: (Int) -> Unit,
    ): View {
        val context = requireContext()
        // a Slider needs valueFrom under valueTo
        val from = from.coerceIn(0, to - 1)
        fun format(v: Int) = if (percent) "$v%" else v.toString()
        val shown = (if (value < 0) auto else value).coerceIn(from, to)
        val valueText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            text = if (value < 0) "$autoText · ${format(shown)}" else format(shown)
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(TextView(context).apply {
                setText(title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(valueText)
        }
        val bar = Slider(context).apply {
            valueFrom = from.toFloat()
            valueTo = to.toFloat()
            stepSize = 1f
            this.value = shown.toFloat()
            setLabelFormatter { format(it.roundToInt()) }
            addOnChangeListener { _, v, fromUser ->
                if (fromUser) valueText.text = format(v.roundToInt())
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                @SuppressLint("RestrictedApi")
                override fun onStartTrackingTouch(slider: Slider) = Unit

                @SuppressLint("RestrictedApi")
                override fun onStopTrackingTouch(slider: Slider) {
                    val picked = slider.value.roundToInt().coerceIn(from, to)
                    if (picked == shown) return
                    onChange(picked)
                    apply()
                }
            })
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
    }

    // ------------------------------------------------------------------ rows

    private fun row(title: Int, summary: String, onClick: () -> Unit) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        isClickable = true
        isFocusable = true
        setBackgroundResource(TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId)
        addView(TextView(context).apply {
            setText(title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
        })
        addView(TextView(context).apply {
            text = summary
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(2), 0, 0)
        })
        setOnClickListener {
            Appearance.haptic(it)
            onClick()
        }
    }

    private fun switchRow(title: Int, summary: Int, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(12), dp(14), dp(12))
        val toggle = MaterialSwitch(context).apply { isChecked = checked }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
            })
            addView(TextView(context).apply {
                setText(summary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(0, dp(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle)
        isClickable = true
        isFocusable = true
        setOnClickListener { toggle.toggle() }
        toggle.setOnCheckedChangeListener { view, isChecked ->
            Appearance.haptic(view)
            onChange(isChecked)
        }
    }

    // ------------------------------------------------------------------ 显示页面

    private fun pagesSummary(): String {
        val hidden = Wallpaper.hiddenPages
        val shown = Wallpaper.Page.entries.filter { it !in hidden }
        return when {
            shown.size == Wallpaper.Page.entries.size -> getString(R.string.wallpaper_pages_all)
            shown.isEmpty() -> getString(R.string.wallpaper_none)
            else -> shown.joinToString(" · ") { getString(it.labelRes) }
        }
    }

    private fun showPages() {
        val context = requireContext()
        val pages = Wallpaper.Page.entries
        val hidden = Wallpaper.hiddenPages
        val checked = BooleanArray(pages.size) { pages[it] !in hidden }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.wallpaper_pages)
            .setMultiChoiceItems(pages.map { getString(it.labelRes) }.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                Wallpaper.setHiddenPages(pages.filterIndexed { index, _ -> !checked[index] }.toSet())
                apply()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ 取景

    private fun showFocus(hash: String) {
        val context = requireContext()
        val bitmap = SkinImages.thumbnail(hash, 720) ?: return
        val metrics = resources.displayMetrics
        val view = FocusView(context, bitmap, metrics.widthPixels.toFloat() / max(1, metrics.heightPixels))
        view.setFocus(DataStore.uiBackgroundFocusX, DataStore.uiBackgroundFocusY)
        val frame = FrameLayout(context).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.wallpaper_focus)
            .setMessage(R.string.wallpaper_focus_desc)
            .setView(frame)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                DataStore.uiBackgroundFocusX = view.focusX
                DataStore.uiBackgroundFocusY = view.focusY
                apply()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * the image (fit) with the part the screen shows as a frame of the screen's shape; dragging the
     * frame moves the focus (SkinImages.coverMatrix: percent of the free range on each axis)
     */
    @SuppressLint("ViewConstructor")
    private class FocusView(context: Context, private val bitmap: Bitmap, private val screenRatio: Float) : View(context) {
        var focusX = 50
            private set
        var focusY = 50
            private set
        private val image = RectF()
        private val box = RectF()
        private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val shade = Paint().apply { color = 0x88000000.toInt() }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * context.resources.displayMetrics.density
            color = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        }
        private var lastX = 0f
        private var lastY = 0f

        fun setFocus(x: Int, y: Int) {
            focusX = x.coerceIn(0, 100)
            focusY = y.coerceIn(0, 100)
            invalidate()
        }

        private fun layoutRects() {
            val scale = min(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            image.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            // the screen's shape, as large as fits in the image
            var bw = w
            var bh = bw / screenRatio
            if (bh > h) {
                bh = h
                bw = bh * screenRatio
            }
            val left = image.left + (w - bw) * focusX / 100f
            val top = image.top + (h - bh) * focusY / 100f
            box.set(left, top, left + bw, top + bh)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width == 0 || height == 0) return
            layoutRects()
            canvas.drawBitmap(bitmap, null, image, imagePaint)
            canvas.save()
            canvas.clipOutRectCompat(box)
            canvas.drawRect(image, shade)
            canvas.restore()
            canvas.drawRect(box, stroke)
        }

        private fun Canvas.clipOutRectCompat(rect: RectF) {
            if (android.os.Build.VERSION.SDK_INT >= 26) clipOutRect(rect)
            else @Suppress("DEPRECATION") clipRect(rect, android.graphics.Region.Op.DIFFERENCE)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastX = event.x
                    lastY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutRects()
                    val freeX = image.width() - box.width()
                    val freeY = image.height() - box.height()
                    if (freeX > 1f) focusX = (focusX + (event.x - lastX) / freeX * 100f).roundToInt().coerceIn(0, 100)
                    if (freeY > 1f) focusY = (focusY + (event.y - lastY) / freeY * 100f).roundToInt().coerceIn(0, 100)
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                }
            }
            return true
        }
    }

    // ------------------------------------------------------------------ views

    private fun card() = MaterialCardView(requireContext()).apply { Glass.styleCard(this, 20) }

    private fun header(textRes: Int, top: Boolean = true) = TextView(requireContext()).apply {
        setText(textRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
        setPadding(dp(4), if (top) dp(22) else dp(8), dp(4), dp(10))
    }

    private fun note(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        setPadding(dp(4), dp(12), dp(4), 0)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** the summary of the 个性背景 rows: the effect, or 未设置 */
        fun summary(context: Context): String =
            if (Wallpaper.image() == null) context.getString(R.string.wallpaper_unset)
            else context.getString(Wallpaper.effect.labelRes)
    }
}
