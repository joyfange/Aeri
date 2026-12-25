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
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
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
import kotlin.math.sqrt

/**
 * Round 44: the 个性背景 page laid out as Bettbox's WallpaperView, section by section: 图片 (图库 with
 * the last three images, 独立保存个性设置), 效果 (a preview tile per effect), 取景 (when the screen
 * shows only part of the image), 画面调节 (壁纸遮罩, 顶部遮罩, 模糊), 不透明度 (卡片, 底部导航栏),
 * 应用范围 (显示页面, 页面遮罩), 自适应底色 and 移除壁纸; 重置 in the top bar once a value was moved.
 * Every slider runs from 0; with 自适应底色 on it stops at the least value the image allows (and the
 * cards and the bottom navigation at 50 %), as Bettbox's. A change is applied by recreating the
 * screen, as the other appearance settings.
 */
class WallpaperFragment : Fragment() {

    private lateinit var content: LinearLayout

    private val dark get() = Theme.usingNightMode()

    private var gallery: AlertDialog? = null
    private var pagesDialog: AlertDialog? = null
    private var confirmDialog: AlertDialog? = null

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
            // round 46: an id, so the place on the page is kept when a change recreates the screen
            id = R.id.wallpaper_scroll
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.post { showReset() }
    }

    override fun onDestroyView() {
        gallery?.dismiss()
        gallery = null
        confirmDialog?.dismiss()
        confirmDialog = null
        pagesDialog?.dismiss()
        pagesDialog = null
        resetItem?.let { item -> hostToolbar()?.menu?.removeItem(item.itemId) }
        resetItem = null
        super.onDestroyView()
    }

    /** the change shown: the screen is recreated with it (the page comes back after the recreation) */
    private fun apply() {
        Wallpaper.saveForCurrent()
        SkinImages.collectGarbage(SkinManager.listUserSkins())
        val activity = activity ?: return
        if (activity is ThemedActivity) activity.recreateSmoothly() else ActivityCompat.recreate(activity)
    }

    // ------------------------------------------------------------------ 重置 (top bar)

    private var resetItem: MenuItem? = null

    private fun hostToolbar() = (parentFragmentManager.fragments.firstOrNull { it is SettingsFragment } as? SettingsFragment)
        ?.takeIf { it.view != null }?.toolbar

    private fun showReset() {
        if (view == null) return
        val toolbar = hostToolbar() ?: return
        toolbar.menu.findItem(RESET_ID)?.let { toolbar.menu.removeItem(RESET_ID) }
        if (Wallpaper.image() == null || !Wallpaper.isAdjusted) return
        resetItem = toolbar.menu.add(0, RESET_ID, 0, R.string.wallpaper_reset).apply {
            setIcon(R.drawable.ic_wallpaper_replay)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener {
                Wallpaper.resetAll()
                apply()
                true
            }
        }
    }

    // ------------------------------------------------------------------ the page

    private fun build() {
        content.removeAllViews()
        val hash = Wallpaper.image()
        if (hash == null) {
            content.addView(empty())
            return
        }
        val context = requireContext()
        val look = Wallpaper.resolve(context, dark)

        // 图片
        content.addView(header(R.string.wallpaper_images, top = false))
        content.addView(section(
            galleryRow(hash),
            switchRow(R.drawable.ic_wallpaper_separate, R.string.wallpaper_separate, R.string.wallpaper_separate_desc, DataStore.uiWallpaperSeparate) {
                DataStore.uiWallpaperSeparate = it
                Wallpaper.saveForCurrent()
            },
        ))

        // 效果
        content.addView(header(R.string.wallpaper_effect))
        content.addView(section(effects(hash)))

        // 取景, only when the screen shows part of the image
        focusSection(hash)?.let {
            content.addView(header(R.string.wallpaper_focus))
            content.addView(section(it))
        }

        if (look == null) return
        val legible = DataStore.uiWallpaperLegible
        val floors = look.floors

        // 画面调节
        content.addView(header(R.string.wallpaper_adjust))
        content.addView(section(sliders(
            slider(R.string.wallpaper_fade, null, look.fade, 0, Wallpaper.FADE_MAX, DataStore.uiWallpaperFade >= 0, null) {
                DataStore.uiWallpaperFade = it
            },
            slider(R.string.wallpaper_title_fade, null, look.title, 0, Wallpaper.TITLE_MAX, DataStore.uiWallpaperTitle >= 0, getString(R.string.wallpaper_auto), stop = floors.title) {
                DataStore.uiWallpaperTitle = it
            },
            slider(R.string.wallpaper_blur, null, Wallpaper.blur(), 0, Wallpaper.BLUR_MAX, DataStore.uiWallpaperBlur >= 0, null, percent = false) {
                DataStore.uiWallpaperBlur = it
            },
        )))

        // 不透明度
        val least = if (legible) Wallpaper.LEGIBLE_MIN else 0
        content.addView(header(R.string.wallpaper_opacity))
        content.addView(section(sliders(
            slider(R.string.wallpaper_cards, null, look.card, least, 100, DataStore.uiWallpaperCard >= 0, null, stop = floors.card) {
                DataStore.uiWallpaperCard = it
            },
            slider(R.string.wallpaper_nav, null, look.nav, least, 100, DataStore.uiWallpaperNav >= 0, getString(R.string.wallpaper_follow), stop = floors.card) {
                DataStore.uiWallpaperNav = it
            },
        )))

        // 应用范围
        content.addView(header(R.string.wallpaper_scope))
        val scope = mutableListOf(pagesRow())
        if (Wallpaper.Page.OTHER !in Wallpaper.hiddenPages) {
            scope.add(sliders(
                slider(R.string.wallpaper_veil, getString(R.string.wallpaper_veil_desc), look.veil, 0, Wallpaper.VEIL_MAX, DataStore.uiWallpaperVeil >= 0, getString(R.string.wallpaper_auto), stop = floors.veil) {
                    DataStore.uiWallpaperVeil = it
                },
            ))
        }
        content.addView(section(*scope.toTypedArray()))

        // 自适应底色
        content.addView(space())
        content.addView(section(
            switchRow(R.drawable.ic_wallpaper_text, R.string.wallpaper_legible, R.string.wallpaper_legible_desc, legible) {
                DataStore.uiWallpaperLegible = it
                apply()
            },
        ))

        // 移除壁纸
        content.addView(space())
        content.addView(section(
            row(R.drawable.ic_wallpaper_hide, getString(R.string.wallpaper_remove), null, null) {
                Wallpaper.hide()
                apply()
            },
        ))
    }

    /** no wallpaper: Bettbox's NullStatus, with 图库 when there are images, else 选择图片 */
    private fun empty(): View {
        val context = requireContext()
        val hasImages = Wallpaper.history().isNotEmpty()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(96), dp(24), dp(24))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_round_image)
                imageTintList = ColorStateList.valueOf(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(TextView(context).apply {
                setText(R.string.wallpaper_empty)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(6))
            })
            addView(TextView(context).apply {
                setText(R.string.wallpaper_desc)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                gravity = Gravity.CENTER
            })
            addView(MaterialButton(context).apply {
                backgroundTintList = ColorStateList.valueOf(context.getColorAttr(com.google.android.material.R.attr.colorSecondaryContainer))
                val onTonal = context.getColorAttr(com.google.android.material.R.attr.colorOnSecondaryContainer)
                setTextColor(onTonal)
                iconTint = ColorStateList.valueOf(onTonal)
                if (hasImages) {
                    setText(R.string.wallpaper_gallery)
                    setIconResource(R.drawable.ic_wallpaper_gallery)
                } else {
                    setText(R.string.wallpaper_pick)
                    setIconResource(R.drawable.ic_round_add)
                }
                setOnClickListener {
                    Appearance.haptic(it)
                    if (hasImages) showGallery() else pickImage.launch("image/*")
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(20)
            })
        }
    }

    // ------------------------------------------------------------------ 图片

    /** 图库: the current image and the last two before it, stacked (Bettbox's _WallpaperGalleryItem) */
    private fun galleryRow(current: String): View {
        val context = requireContext()
        val files = (listOf(current) + Wallpaper.history().filter { it != current }).take(3)
        val ratio = screenRatio()
        val height = dp(40)
        val width = (height * ratio).roundToInt()
        val shift = dp(12)
        val stack = FrameLayout(context)
        val border = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainerLowest)
        for ((index, hash) in files.withIndex().reversed()) {
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(context.getColorAttr(android.R.attr.colorBackground))
                    setStroke(max(1, (1.5f * resources.displayMetrics.density).roundToInt()), border)
                }
                val inset = max(1, (1.5f * resources.displayMetrics.density).roundToInt())
                setPadding(inset, inset, inset, inset)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            stack.addView(image, FrameLayout.LayoutParams(width, height).apply { leftMargin = index * shift })
            loadThumb(hash, image)
        }
        return row(R.drawable.ic_wallpaper_gallery, getString(R.string.wallpaper_gallery), null, stack) { showGallery() }
    }

    private fun loadThumb(hash: String, image: ImageView, size: Int = 256) {
        runOnDefaultDispatcher {
            val bitmap = runCatching { SkinImages.thumbnail(hash, size) }.getOrNull()
            onMainDispatcher { if (bitmap != null) image.setImageBitmap(bitmap) }
        }
    }

    /**
     * 图库 (Bettbox's _WallpaperGallery): the add tile and the images, the one shown marked 使用中; a
     * tap shows an image, a long press starts choosing images to delete
     */
    private fun showGallery(selection: MutableSet<String>? = null) {
        val context = requireContext()
        val files = Wallpaper.history()
        val current = Wallpaper.image()
        val ratio = screenRatio()
        val columns = 3
        val spacing = dp(10)
        val grid = GridLayout(context).apply {
            columnCount = columns
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val metrics = resources.displayMetrics
        val available = min(metrics.widthPixels, dp(420)) - dp(48) - dp(32) - spacing * (columns - 1)
        val tileWidth = available / columns
        val tileHeight = (tileWidth / ratio).roundToInt()
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val outline = context.getColorAttr(com.google.android.material.R.attr.colorOutlineVariant)
        var index = 0
        fun params() = GridLayout.LayoutParams().apply {
            width = tileWidth
            height = tileHeight
            val column = index % columns
            setMargins(0, 0, if (column == columns - 1) 0 else spacing, spacing)
            index++
        }
        if (selection == null) grid.addView(FrameLayout(context).apply {
            contentDescription = getString(R.string.wallpaper_pick)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(ColorUtils.setAlphaComponent(primary, 0x0F))
                setStroke(max(1, dp(1)), ColorUtils.setAlphaComponent(primary, 0x4D))
            }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_round_add)
                imageTintList = ColorStateList.valueOf(primary)
            }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            setOnClickListener {
                Appearance.haptic(it)
                gallery?.dismiss()
                pickImage.launch("image/*")
            }
        }, params())
        for (hash in files) {
            val isCurrent = hash == current
            val checked = selection?.contains(hash)
            val marked = checked ?: isCurrent
            grid.addView(FrameLayout(context).apply {
                clipToOutline = true
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(context.getColorAttr(android.R.attr.colorBackground))
                }
                foreground = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    if (marked) setStroke(dp(2), primary) else setStroke(max(1, dp(1) / 2), outline)
                }
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                loadThumb(hash, image)
                if (isCurrent && selection == null) addView(TextView(context).apply {
                    setText(R.string.wallpaper_in_use)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(ColorUtils.setAlphaComponent(
                            context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainerLowest), 0xE6,
                        ))
                    }
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = dp(8)
                })
                if (checked == true) addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_check_circle_filled)
                    imageTintList = ColorStateList.valueOf(primary)
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(6)
                    marginEnd = dp(6)
                })
                setOnClickListener {
                    Appearance.haptic(it)
                    if (selection != null) {
                        if (!selection.add(hash)) selection.remove(hash)
                        gallery?.dismiss()
                        showGallery(selection)
                    } else if (!isCurrent) {
                        gallery?.dismiss()
                        Wallpaper.show(hash)
                        apply()
                    }
                }
                if (selection == null) setOnLongClickListener {
                    Appearance.haptic(it)
                    gallery?.dismiss()
                    showGallery(mutableSetOf(hash))
                    true
                }
            }, params())
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(NestedScrollView(context).apply { addView(grid) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val builder = MaterialAlertDialogBuilder(context).setView(body)
        if (selection == null) {
            builder.setTitle(getString(R.string.wallpaper_gallery_count, files.size, Wallpaper.MAX_IMAGES))
            builder.setNegativeButton(android.R.string.cancel, null)
            if (files.isNotEmpty()) builder.setNeutralButton(R.string.wallpaper_select) { _, _ -> showGallery(mutableSetOf()) }
        } else {
            builder.setTitle(getString(R.string.wallpaper_selected, selection.size))
            builder.setNeutralButton(if (selection.size == files.size) R.string.wallpaper_select_none else R.string.wallpaper_select_all) { _, _ ->
                showGallery(if (selection.size == files.size) mutableSetOf() else files.toMutableSet())
            }
            builder.setNegativeButton(android.R.string.cancel) { _, _ -> showGallery() }
            if (selection.isNotEmpty()) builder.setPositiveButton(R.string.delete) { _, _ ->
                confirmDialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.wallpaper_delete_title)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        selection.forEach { Wallpaper.forget(it) }
                        apply()
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> showGallery(selection) }
                    .show()
            }
        }
        gallery = builder.show()
    }

    // ------------------------------------------------------------------ 效果

    /** a tile per effect, each a preview of the screen with that effect (Bettbox's _WallpaperEffects) */
    private fun effects(hash: String): View {
        val context = requireContext()
        val ratio = screenRatio()
        val width = (sqrt(10000f * ratio) * resources.displayMetrics.density).roundToInt()
        val height = (width / ratio).roundToInt()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val selected = Wallpaper.effect
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val outline = context.getColorAttr(com.google.android.material.R.attr.colorOutlineVariant)
        var selectedIndex = 0
        for ((index, effect) in Wallpaper.Effect.entries.withIndex()) {
            val isSelected = effect == selected
            if (isSelected) selectedIndex = index
            val preview = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                clipToOutline = true
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(context.getColorAttr(android.R.attr.colorBackground))
                }
                foreground = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    if (isSelected) setStroke(dp(2), primary) else setStroke(max(1, dp(1) / 2), outline)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = getString(effect.labelRes)
                isClickable = true
                isFocusable = true
                addView(preview, LinearLayout.LayoutParams(width, height))
                addView(TextView(context).apply {
                    setText(effect.labelRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    setTextColor(if (isSelected) primary else context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(0, dp(8), 0, 0)
                })
                setOnClickListener {
                    Appearance.haptic(it)
                    if (effect != Wallpaper.effect) {
                        Wallpaper.pickEffect(effect)
                        apply()
                    }
                }
            }
            row.addView(tile, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) marginStart = dp(10)
            })
            val isDark = dark
            val page = context.getColorAttr(android.R.attr.colorBackground) or 0xFF000000.toInt()
            val card = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer) or 0xFF000000.toInt()
            runOnDefaultDispatcher {
                val bitmap = runCatching { effectPreview(hash, effect, isDark, width, height, page, card) }
                    .onFailure { Logs.w(it) }.getOrNull()
                onMainDispatcher { if (bitmap != null) preview.setImageBitmap(bitmap) }
            }
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            // the selected tile in the middle, as Bettbox's initial scroll offset
            post {
                val center = dp(16) + selectedIndex * (width + dp(10)) + width / 2
                scrollTo(max(0, center - this.width / 2), 0)
            }
        }
    }

    /** the screen as [effect] shows it: the image at the focus, its blur and colors, the masks and three sample cards */
    private fun effectPreview(hash: String, effect: Wallpaper.Effect, dark: Boolean, width: Int, height: Int, page: Int, card: Int): Bitmap? {
        val source = SkinImages.thumbnail(hash, 360) ?: return null
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(page)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (effect.saturation != 1f) paint.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(effect.saturation) })
        val image = if (effect.blur > 0) {
            // a blur: down to a few pixels and back up
            val factor = (1f + effect.blur / 2f).coerceAtLeast(1f)
            Bitmap.createScaledBitmap(
                source, max(1, (source.width / factor).roundToInt()), max(1, (source.height / factor).roundToInt()), true,
            )
        } else source
        canvas.drawBitmap(
            image,
            SkinImages.coverMatrix(image, width.toFloat(), height.toFloat(), DataStore.uiBackgroundFocusX, DataStore.uiBackgroundFocusY),
            paint,
        )
        val (positions, alphas) = Wallpaper.previewStops(effect, dark)
        val colors = IntArray(alphas.size) { ColorUtils.setAlphaComponent(page, (alphas[it] * 255).roundToInt()) }
        val mask = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), colors, positions, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), mask)
        // the sample: 82 % wide, 72 % high, in the lower part; a card, two side by side, a card
        val density = resources.displayMetrics.density
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(card, (effect.card(dark) * 255 + 50) / 100)
        }
        val boxWidth = width * 0.82f
        val boxHeight = height * 0.72f
        val left = (width - boxWidth) / 2
        val top = (height - boxHeight) * 0.75f
        val gap = 4 * density
        val radius = 5 * density
        val unit = (boxHeight - 2 * gap) / 10f
        val first = RectF(left, top, left + boxWidth, top + unit * 3)
        val middleTop = first.bottom + gap
        val half = (boxWidth - gap) / 2
        canvas.drawRoundRect(first, radius, radius, cardPaint)
        canvas.drawRoundRect(RectF(left, middleTop, left + half, middleTop + unit * 4), radius, radius, cardPaint)
        canvas.drawRoundRect(RectF(left + half + gap, middleTop, left + boxWidth, middleTop + unit * 4), radius, radius, cardPaint)
        val lastTop = middleTop + unit * 4 + gap
        canvas.drawRoundRect(RectF(left, lastTop, left + boxWidth, lastTop + unit * 3), radius, radius, cardPaint)
        return out
    }

    // ------------------------------------------------------------------ 取景

    /** the image with the part in view, to drag (Bettbox's _WallpaperFocus); null when the whole image is in view */
    private fun focusSection(hash: String): View? {
        val context = requireContext()
        val bitmap = SkinImages.thumbnail(hash, 720) ?: return null
        val ratio = screenRatio()
        val imageRatio = bitmap.width.toFloat() / max(1, bitmap.height)
        val fraction = if (imageRatio > ratio) ratio / imageRatio else imageRatio / ratio
        if (fraction >= 0.97f) return null
        val view = FocusView(context, bitmap, ratio)
        view.setFocus(DataStore.uiBackgroundFocusX, DataStore.uiBackgroundFocusY)
        view.onReleased = {
            if (view.focusX != DataStore.uiBackgroundFocusX || view.focusY != DataStore.uiBackgroundFocusY) {
                DataStore.uiBackgroundFocusX = view.focusX
                DataStore.uiBackgroundFocusY = view.focusY
                apply()
            }
        }
        // as large as fits in 320 x 200 dp, of the image's shape
        var w = dp(320).toFloat()
        var h = w / imageRatio
        if (h > dp(200)) {
            h = dp(200).toFloat()
            w = h * imageRatio
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(view, LinearLayout.LayoutParams(w.roundToInt(), h.roundToInt()))
            addView(TextView(context).apply {
                setText(R.string.wallpaper_focus_desc)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(0, dp(12), 0, 0)
            })
        }
    }

    // ------------------------------------------------------------------ sliders

    private fun sliders(vararg children: View) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
        children.forEach { addView(it) }
    }

    /**
     * Bettbox's _WallpaperSlider: the label (and a description), the value (自动 · 40 % while it is
     * automatic and has a [hint]), a reset button once set by hand, the slider from [from] to [to].
     * The slider does not go under [stop] (the least 自适应底色 allows). The value is saved and shown
     * when the finger leaves the slider; null puts it back on automatic.
     */
    private fun slider(
        title: Int,
        description: String?,
        value: Int,
        from: Int,
        to: Int,
        isCustom: Boolean,
        hint: String?,
        percent: Boolean = true,
        stop: Int = 0,
        onChange: (Int) -> Unit,
    ): View {
        val context = requireContext()
        val low = from.coerceIn(0, to - 1)
        val least = stop.coerceIn(low, to)
        fun format(v: Int) = if (percent) "$v%" else v.toString()
        val shown = value.coerceIn(least, to)
        val variant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val valueText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(variant)
            fontFeatureSettings = "tnum"
            text = if (isCustom || hint == null) format(shown) else "$hint · ${format(shown)}"
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(32)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    setText(title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(variant)
                })
                if (description != null) addView(TextView(context).apply {
                    text = description
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(variant)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
            addView(valueText)
            if (isCustom) addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_wallpaper_replay)
                imageTintList = ColorStateList.valueOf(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
                contentDescription = getString(R.string.wallpaper_reset)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(7), dp(7), dp(7), dp(7))
                setBackgroundResource(TypedValue().also {
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
                }.resourceId)
                setOnClickListener {
                    Appearance.haptic(it)
                    onChange(-1)
                    apply()
                }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        val bar = Slider(context).apply {
            valueFrom = low.toFloat()
            valueTo = to.toFloat()
            stepSize = 1f
            this.value = shown.toFloat()
            setLabelFormatter { format(it.roundToInt()) }
            addOnChangeListener { slider, v, fromUser ->
                if (!fromUser) return@addOnChangeListener
                // it stops at the least value the image allows
                if (v < least) {
                    slider.value = least.toFloat()
                    return@addOnChangeListener
                }
                valueText.text = format(v.roundToInt())
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                @SuppressLint("RestrictedApi")
                override fun onStartTrackingTouch(slider: Slider) = Unit

                @SuppressLint("RestrictedApi")
                override fun onStopTrackingTouch(slider: Slider) {
                    val picked = slider.value.roundToInt().coerceIn(least, to)
                    if (picked == shown) return
                    onChange(picked)
                    apply()
                }
            })
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
            addView(head)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // ------------------------------------------------------------------ rows

    /** a list row: icon, title (and summary), a trailing view and the chevron when it opens something */
    private fun row(icon: Int, title: String, summary: String?, trailing: View?, onClick: () -> Unit) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(16), dp(10), dp(12), dp(10))
        isClickable = true
        isFocusable = true
        setBackgroundResource(TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId)
        val variant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(variant)
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
            })
            if (summary != null) addView(TextView(context).apply {
                text = summary
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(variant)
                setPadding(0, dp(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4)
        })
        if (trailing != null) addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_round_chevron_right)
            imageTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(variant, 0x99))
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        setOnClickListener {
            Appearance.haptic(it)
            onClick()
        }
    }

    private fun switchRow(icon: Int, title: Int, summary: Int, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        val variant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val toggle = MaterialSwitch(context).apply { isChecked = checked }
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(variant)
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
            })
            addView(TextView(context).apply {
                setText(summary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(variant)
                setPadding(0, dp(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
        addView(toggle)
        isClickable = true
        isFocusable = true
        setOnClickListener { toggle.toggle() }
        toggle.setOnCheckedChangeListener { view, isChecked ->
            Appearance.haptic(view)
            onChange(isChecked)
        }
    }

    // ------------------------------------------------------------------ 应用范围

    /** 显示页面, with how many of the pages show the wallpaper */
    private fun pagesRow(): View {
        val context = requireContext()
        val total = Wallpaper.Page.entries.size
        val shown = total - Wallpaper.hiddenPages.size
        val count = TextView(context).apply {
            text = getString(R.string.wallpaper_pages_count, shown, total)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        return row(R.drawable.ic_round_layers, getString(R.string.wallpaper_shown_pages), null, count) { showPages() }
    }

    /** a switch per page (Bettbox's sheet of _WallpaperPageItem), applied when closed */
    private fun showPages() {
        val context = requireContext()
        val pages = Wallpaper.Page.entries
        val hidden = Wallpaper.hiddenPages.toMutableSet()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val icons = mapOf(
            Wallpaper.Page.NODES to R.drawable.ic_round_public,
            Wallpaper.Page.GROUPS to R.drawable.ic_round_folder_open,
            Wallpaper.Page.ROUTE to R.drawable.ic_maps_directions,
            Wallpaper.Page.ME to R.drawable.ic_baseline_person_24,
            Wallpaper.Page.OTHER to R.drawable.ic_action_settings,
        )
        for (page in pages) {
            val variant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
            val toggle = MaterialSwitch(context).apply { isChecked = page !in hidden }
            list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(24), dp(6), dp(20), dp(6))
                addView(ImageView(context).apply {
                    setImageResource(icons[page] ?: R.drawable.ic_round_layers)
                    imageTintList = ColorStateList.valueOf(variant)
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
                addView(TextView(context).apply {
                    setText(page.labelRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(toggle)
                isClickable = true
                setOnClickListener { toggle.toggle() }
                toggle.setOnCheckedChangeListener { view, isChecked ->
                    Appearance.haptic(view)
                    if (isChecked) hidden.remove(page) else hidden.add(page)
                    // round 46: kept at once, so a rotation does not lose it
                    Wallpaper.setHiddenPages(hidden)
                }
            })
        }
        val before = Wallpaper.hiddenPages
        pagesDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.wallpaper_shown_pages)
            .setView(list)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                pagesDialog = null
                if (hidden != before && isAdded && activity?.isChangingConfigurations != true) apply()
            }
            .show()
    }

    /**
     * the image (fit) with the part the screen shows as a frame of the screen's shape; dragging the
     * frame moves the focus (SkinImages.coverMatrix: percent of the free range on each axis)
     */
    @SuppressLint("ViewConstructor")
    private class FocusView(context: Context, private val bitmap: Bitmap, private val screenRatio: Float) : View(context) {
        var onReleased: (() -> Unit)? = null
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
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onReleased?.invoke()
            }
            return true
        }
    }

    // ------------------------------------------------------------------ views

    /** a section: one glass card holding its rows (Bettbox's generateSection) */
    private fun section(vararg rows: View) = MaterialCardView(requireContext()).apply {
        Glass.styleCard(this, 20)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            rows.forEach { addView(it) }
        })
    }

    private fun space() = View(requireContext()).apply { minimumHeight = dp(16) }

    private fun header(textRes: Int, top: Boolean = true) = TextView(requireContext()).apply {
        setText(textRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
        setPadding(dp(4), if (top) dp(22) else dp(8), dp(4), dp(10))
    }

    private fun screenRatio(): Float {
        val metrics = resources.displayMetrics
        return metrics.widthPixels.toFloat() / max(1, metrics.heightPixels)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val RESET_ID = 0x7EA11

        /** the summary of the 个性背景 rows: the effect, or 未设置 */
        fun summary(context: Context): String =
            if (Wallpaper.image() == null) context.getString(R.string.wallpaper_unset)
            else context.getString(Wallpaper.effect.labelRes)
    }
}
