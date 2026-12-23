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

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.slider.Slider
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

/**
 * Round 33: the panel shown after a background image is picked. It proposes a look that goes with
 * the image (seed color from the image, palette style, light / dark by the image's brightness, the
 * scrim, the focus point; card opacity 92 on apply) over a live preview, and applies it, only the
 * image, or nothing.
 */
object BackgroundMatch {

    data class Choice(
        var seed: Int,
        var style: Appearance.PaletteStyle,
        var night: Int,
        var dim: Int,
        var focusX: Int,
        var focusY: Int,
    )

    const val CARD_OPACITY = 96 // 完整方案 (round 36: 94)
    private val FOCUS_STEPS = intArrayOf(0, 50, 100)

    /** the proposal for an image: its best color, Fidelity, light for a bright image, dark otherwise */
    fun propose(context: Context, analysis: SkinImages.Analysis?, focusX: Int = 50, focusY: Int = 50): Choice {
        val fallbackSeed = DataStore.uiCustomColor.takeIf { it != 0 }
            ?: Appearance.presetSeed(context, DataStore.appTheme) ?: 0xFF415F91.toInt()
        val bright = analysis?.bright ?: false
        return Choice(
            seed = analysis?.colors?.firstOrNull() ?: fallbackSeed,
            // 完整方案: a grey image keeps a neutral scheme (it turned blue before)
            style = if (SkinImages.isNeutral(analysis?.colors?.firstOrNull() ?: fallbackSeed)) Appearance.PaletteStyle.Neutral
            else Appearance.PaletteStyle.Fidelity,
            night = if (bright) 2 else 1,
            dim = if (bright) Appearance.BACKGROUND_DIM_LIGHT else Appearance.BACKGROUND_DIM_DARK,
            focusX = focusX,
            focusY = focusY,
        )
    }

    /** the look [choice] gives, for the preview */
    fun preview(hash: String, choice: Choice): Skin = SkinManager.captureCurrent("", "").copy(
        dynamicColor = false,
        customColor = choice.seed or 0xFF000000.toInt(),
        paletteStyle = choice.style.name,
        nightTheme = choice.night,
        backgroundImage = hash,
        backgroundDim = choice.dim,
        backgroundFocusX = choice.focusX,
        backgroundFocusY = choice.focusY,
        cardOpacity = CARD_OPACITY,
    )

    /** writes [choice] and the image (the caller recreates the screen once) */
    fun apply(context: Context, hash: String, choice: Choice) {
        DataStore.uiBackgroundImage = hash
        writeSeed(context, choice.seed)
        DataStore.uiPaletteStyle = choice.style.name
        DataStore.uiBackgroundDim = choice.dim.coerceIn(0, Appearance.BACKGROUND_DIM_MAX)
        DataStore.uiBackgroundFocusX = choice.focusX.coerceIn(0, 100)
        DataStore.uiBackgroundFocusY = choice.focusY.coerceIn(0, 100)
        DataStore.uiCardOpacity = CARD_OPACITY
        writeNight(choice.night)
    }

    /**
     * Round 34 (调整搭配): only what was changed in the panel is written, so opening it and applying
     * as it is leaves the look alone (Round 33 turned dynamic colors off, set the cards to 92 %,
     * fixed an automatic scrim and dropped 省电模式时深色).
     */
    fun applyChanges(context: Context, initial: Choice, choice: Choice) {
        if (choice.seed != initial.seed) writeSeed(context, choice.seed)
        if (choice.style != initial.style) DataStore.uiPaletteStyle = choice.style.name
        if (choice.dim != initial.dim) DataStore.uiBackgroundDim = choice.dim.coerceIn(0, Appearance.BACKGROUND_DIM_MAX)
        if (choice.focusX != initial.focusX) DataStore.uiBackgroundFocusX = choice.focusX.coerceIn(0, 100)
        if (choice.focusY != initial.focusY) DataStore.uiBackgroundFocusY = choice.focusY.coerceIn(0, 100)
        if (choice.night != initial.night) writeNight(choice.night)
    }

    private fun writeNight(night: Int) {
        DataStore.nightTheme = night
        io.nekohasekai.sagernet.utils.Theme.currentNightMode = night
        io.nekohasekai.sagernet.utils.Theme.applyNightTheme()
    }

    /**
     * the seed color; Round 34: below Android 12 the app has no generated schemes, so the preset
     * color theme closest to the seed is chosen too (else picking a color did nothing there)
     */
    private fun writeSeed(context: Context, seed: Int) {
        DataStore.uiDynamicColor = false
        DataStore.uiCustomColor = seed or 0xFF000000.toInt()
        if (!Appearance.schemeSupported) nearestPreset(context, seed)?.let { DataStore.appTheme = it }
    }

    /** the preset color theme closest to [seed] in hue, colorfulness and lightness (HCT) */
    @android.annotation.SuppressLint("RestrictedApi")
    fun nearestPreset(context: Context, seed: Int): Int? {
        val target = com.google.android.material.color.utilities.Hct.fromInt(seed)
        val ids = context.resources.getIntArray(R.array.material_color_ids)
        var best: Int? = null
        var bestDistance = Double.MAX_VALUE
        for (id in ids) {
            if (id <= 0 || id > io.nekohasekai.sagernet.utils.Theme.BLUE_GREY) continue
            val preset = Appearance.presetSeed(context, id) ?: continue
            val hct = com.google.android.material.color.utilities.Hct.fromInt(preset)
            val hue = Math.abs(target.hue - hct.hue).let { if (it > 180) 360 - it else it } / 180.0
            val colorful = minOf(target.chroma, hct.chroma) / 40.0
            val distance = hue * colorful.coerceAtMost(1.0) * 2.0 +
                Math.abs(target.chroma - hct.chroma) / 100.0 + Math.abs(target.tone - hct.tone) / 200.0
            if (distance < bestDistance) {
                bestDistance = distance
                best = id
            }
        }
        return best
    }

    fun show(
        context: Context,
        hash: String,
        analysis: SkinImages.Analysis?,
        initial: Choice,
        onApply: (Choice) -> Unit,
        onImageOnly: (() -> Unit)?,
        onCancel: () -> Unit,
    ): androidx.appcompat.app.AlertDialog {
        val choice = initial
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val onSurfaceVariant = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        fun label(text: String) = TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(onSurfaceVariant)
            setPadding(0, dp(14), 0, dp(6))
        }

        // round 34: a portrait preview (the screen's own shape), so the focus point reads right
        val previewView = SkinPreviewView(context)
        content.addView(FrameLayout(context).apply {
            addView(previewView, FrameLayout.LayoutParams(dp(124), dp(232), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(232)))
        fun refresh() = previewView.bind(preview(hash, choice))

        // colors from the image
        // round 34: the color in use is offered too, so the current choice is always marked
        val fromImage = analysis?.colors?.take(3).orEmpty()
        val colors = if (choice.seed in fromImage || fromImage.isEmpty()) fromImage.ifEmpty { listOf(choice.seed) }
        else listOf(choice.seed) + fromImage
        content.addView(label(context.getString(R.string.skin_match_colors)))
        val swatches = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun drawSwatches() {
            swatches.removeAllViews()
            for (color in colors) {
                swatches.addView(FrameLayout(context).apply {
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        Appearance.haptic(it)
                        choice.seed = color
                        drawSwatches()
                        refresh()
                    }
                    addView(SwatchView(context, color, color == choice.seed, 48))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                })
            }
        }
        drawSwatches()
        content.addView(swatches)

        // palette style
        content.addView(label(context.getString(R.string.skin_match_style)))
        content.addView(radios(context, listOf(
            context.getString(R.string.skin_match_style_fidelity) to Appearance.PaletteStyle.Fidelity,
            context.getString(R.string.skin_match_style_tonal) to Appearance.PaletteStyle.TonalSpot,
        ), choice.style) {
            choice.style = it
            refresh()
        })

        // light / dark
        content.addView(label(context.getString(R.string.skin_match_night)))
        val nights = arrayListOf(
            context.getString(R.string.skin_match_night_follow) to 0,
            context.getString(R.string.skin_match_night_light) to 2,
            context.getString(R.string.skin_match_night_dark) to 1,
        )
        // round 34: 省电模式时深色 (3) is offered when it is the current setting, so it stays marked
        if (choice.night == 3) nights.add(context.getString(R.string.skin_match_night_battery) to 3)
        content.addView(radios(context, nights, choice.night) {
            choice.night = it
            refresh()
        })

        // scrim
        val dimLabel = label(context.getString(R.string.skin_match_dim, choice.dim))
        content.addView(dimLabel)
        content.addView(Slider(context).apply {
            // round 38: from 45 %, the least the scrim gets anyway (45-80 in 5 % steps)
            valueFrom = Appearance.BACKGROUND_DIM_LIGHT.toFloat()
            valueTo = Appearance.BACKGROUND_DIM_MAX.toFloat()
            stepSize = 5f
            value = ((choice.dim.coerceIn(Appearance.BACKGROUND_DIM_LIGHT, Appearance.BACKGROUND_DIM_MAX) / 5) * 5).toFloat()
            setLabelFormatter { "${it.roundToInt()}%" }
            addOnChangeListener { slider, v, fromUser ->
                val snapped = v.roundToInt()
                if (fromUser && snapped != choice.dim) Appearance.haptic(slider)
                choice.dim = snapped
                dimLabel.text = context.getString(R.string.skin_match_dim, snapped)
                if (!fromUser) return@addOnChangeListener
                refresh()
            }
        })

        // focus point, a 3 x 3 grid
        content.addView(label(context.getString(R.string.skin_match_focus)))
        val grid = GridLayout(context).apply {
            columnCount = 3
            rowCount = 3
        }
        val cells = ArrayList<View>()
        val positions = context.resources.getStringArray(R.array.skin_match_focus_positions)
        fun paintCells() {
            cells.forEachIndexed { index, cell ->
                val selected = FOCUS_STEPS[index % 3] == choice.focusX && FOCUS_STEPS[index / 3] == choice.focusY
                // round 34: 48dp cells, the mark drawn 8dp inside; named for TalkBack
                cell.background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    if (selected) setColor(primary) else {
                        setColor(0)
                        setStroke(dp(1), onSurfaceVariant)
                    }
                }, dp(8))
                cell.isSelected = selected
                cell.contentDescription = context.getString(R.string.skin_match_focus) + " " + positions.getOrElse(index) { "" }
            }
        }
        for (index in 0 until 9) {
            val cell = View(context).apply {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    Appearance.haptic(it)
                    choice.focusX = FOCUS_STEPS[index % 3]
                    choice.focusY = FOCUS_STEPS[index / 3]
                    paintCells()
                    refresh()
                }
            }
            cells.add(cell)
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = dp(48)
                height = dp(48)
            })
        }
        paintCells()
        content.addView(grid)
        if (!Appearance.schemeSupported) content.addView(TextView(context).apply {
            setText(R.string.skin_match_hint_preset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(onSurfaceVariant)
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(TextView(context).apply {
            setText(R.string.skin_match_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(onSurfaceVariant)
            setPadding(0, dp(12), 0, 0)
        })
        refresh()

        var decided = false
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.skin_match_title)
            .setView(NestedScrollView(context).apply { addView(content) })
            .setPositiveButton(R.string.skin_match_apply) { _, _ ->
                decided = true
                onApply(choice)
            }
            .setNegativeButton(R.string.ui_cancel, null)
        if (onImageOnly != null) {
            builder.setNeutralButton(R.string.skin_match_image_only) { _, _ ->
                decided = true
                onImageOnly()
            }
        }
        builder.setOnDismissListener { if (!decided) onCancel() }
        return builder.show()
    }

    private fun <T> radios(context: Context, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit): View {
        val group = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        options.forEachIndexed { index, (text, value) ->
            group.addView(RadioButton(context).apply {
                id = View.generateViewId()
                this.text = text
                isChecked = value == selected
                setOnCheckedChangeListener { button, checked ->
                    if (checked) {
                        Appearance.haptic(button)
                        onSelect(value)
                    }
                }
            }, RadioGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) marginStart = (12 * context.resources.displayMetrics.density).roundToInt()
            })
        }
        return group
    }
}
