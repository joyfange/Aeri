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

    class Choice(
        var seed: Int,
        var style: Appearance.PaletteStyle,
        var night: Int,
        var dim: Int,
        var focusX: Int,
        var focusY: Int,
    )

    const val CARD_OPACITY = 92
    private val FOCUS_STEPS = intArrayOf(0, 50, 100)

    /** the proposal for an image: its best color, Fidelity, light for a bright image, dark otherwise */
    fun propose(context: Context, analysis: SkinImages.Analysis?, focusX: Int = 50, focusY: Int = 50): Choice {
        val fallbackSeed = DataStore.uiCustomColor.takeIf { it != 0 }
            ?: Appearance.presetSeed(context, DataStore.appTheme) ?: 0xFF415F91.toInt()
        val bright = analysis?.bright ?: false
        return Choice(
            seed = analysis?.colors?.firstOrNull() ?: fallbackSeed,
            style = Appearance.PaletteStyle.Fidelity,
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
    fun apply(hash: String, choice: Choice) {
        DataStore.uiBackgroundImage = hash
        DataStore.uiDynamicColor = false
        DataStore.uiCustomColor = choice.seed or 0xFF000000.toInt()
        DataStore.uiPaletteStyle = choice.style.name
        DataStore.nightTheme = choice.night
        DataStore.uiBackgroundDim = choice.dim.coerceIn(0, Appearance.BACKGROUND_DIM_MAX)
        DataStore.uiBackgroundFocusX = choice.focusX.coerceIn(0, 100)
        DataStore.uiBackgroundFocusY = choice.focusY.coerceIn(0, 100)
        DataStore.uiCardOpacity = CARD_OPACITY
        io.nekohasekai.sagernet.utils.Theme.currentNightMode = choice.night
        io.nekohasekai.sagernet.utils.Theme.applyNightTheme()
    }

    fun show(
        context: Context,
        hash: String,
        analysis: SkinImages.Analysis?,
        initial: Choice,
        onApply: (Choice) -> Unit,
        onImageOnly: (() -> Unit)?,
        onCancel: () -> Unit,
    ) {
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

        val previewView = SkinPreviewView(context)
        content.addView(FrameLayout(context).apply { addView(previewView) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)))
        fun refresh() = previewView.bind(preview(hash, choice))

        // colors from the image
        val colors = analysis?.colors?.take(3).orEmpty().ifEmpty { listOf(choice.seed) }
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
        content.addView(radios(context, listOf(
            context.getString(R.string.skin_match_night_follow) to 0,
            context.getString(R.string.skin_match_night_light) to 2,
            context.getString(R.string.skin_match_night_dark) to 1,
        ), choice.night) {
            choice.night = it
            refresh()
        })

        // scrim
        val dimLabel = label(context.getString(R.string.skin_match_dim, choice.dim))
        content.addView(dimLabel)
        content.addView(Slider(context).apply {
            valueFrom = 0f
            valueTo = Appearance.BACKGROUND_DIM_MAX.toFloat()
            stepSize = 5f
            value = ((choice.dim.coerceIn(0, Appearance.BACKGROUND_DIM_MAX) / 5) * 5).toFloat()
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
        fun paintCells() {
            cells.forEachIndexed { index, cell ->
                val selected = FOCUS_STEPS[index % 3] == choice.focusX && FOCUS_STEPS[index / 3] == choice.focusY
                cell.background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    if (selected) setColor(primary) else {
                        setColor(0)
                        setStroke(dp(1), onSurfaceVariant)
                    }
                }
                cell.contentDescription = context.getString(R.string.skin_match_focus)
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
                width = dp(36)
                height = dp(26)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        paintCells()
        content.addView(grid)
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
        builder.show()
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
