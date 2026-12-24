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
import android.content.res.Configuration
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.getColorAttr

/**
 * Round 34: the one material of the app's floating surfaces (top bar, tabs, dock, cards, badges):
 * a surface color at the card alpha of the screen (opaque without a background, see
 * Appearance.cardAlpha, so nothing changes then) with a 1dp highlight outline and no shadow; and the
 * five corner sizes. Skins change colors and backgrounds only, never these.
 */
object Glass {

    // corner ladder (dp): pill = height / 2
    const val RADIUS_LARGE = 28
    const val RADIUS_CARD = 24
    const val RADIUS_MEDIUM = 16
    const val RADIUS_SMALL = 10

    /** a role color at [percent] % (badges: 12-14 %) */
    fun tint(color: Int, percent: Int): Int =
        ColorUtils.setAlphaComponent(color, Color.alpha(color) * percent.coerceIn(0, 100) / 100)

    /** [color] at the card alpha of [context]'s screen */
    fun fill(context: Context, color: Int): Int = Appearance.cardColor(context, color)

    /**
     * Round 40: the fill of the app's chrome (top bar buttons, the connect bar, the bottom
     * navigation): the card opacity, but never under 92 %. At a low card opacity (30 %) the bar and
     * the navigation turned see-through and the node list showed through their text.
     */
    fun chrome(context: Context, color: Int): Int {
        val alpha = Appearance.chromeAlpha(context) // round 42: 底部导航栏 of 个性背景
        return if (alpha >= 255) color else androidx.core.graphics.ColorUtils.setAlphaComponent(color, Color.alpha(color) * alpha / 255)
    }

    fun night(context: Context) =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** the highlight outline of chrome surfaces: white 40 % by day, 18 % at night */
    fun highlight(context: Context): Int =
        if (night(context)) Color.argb(0x2E, 0xFF, 0xFF, 0xFF) else Color.argb(0x66, 0xFF, 0xFF, 0xFF)

    fun strokeWidth(context: Context): Float = context.resources.displayMetrics.density

    /**
     * Round 35: a card of the new structure (group, rule, settings cards): uniform corners, the
     * surface at the card alpha, the highlight outline, no shadow
     */
    fun styleCard(card: com.google.android.material.card.MaterialCardView, radiusDp: Int = 20) {
        val context = card.context
        val radius = radiusDp * context.resources.displayMetrics.density
        if (card.radius != radius || card.shapeAppearanceModel.topLeftCornerSize != card.shapeAppearanceModel.bottomLeftCornerSize) {
            card.shapeAppearanceModel = card.shapeAppearanceModel.toBuilder().setAllCornerSizes(radius).build()
        }
        card.cardElevation = 0f
        card.setCardBackgroundColor(fill(context, context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer)))
        card.strokeColor = highlight(context)
        card.strokeWidth = strokeWidth(context).toInt().coerceAtLeast(1)
    }

    /** round 43: an opaque card on a screen with a wallpaper takes the card alpha, flat, with the highlight outline */
    fun glassify(card: com.google.android.material.card.MaterialCardView) {
        val context = card.context
        if (Appearance.cardAlpha(context) >= 255) return
        val color = card.cardBackgroundColor.defaultColor
        if (Color.alpha(color) < 255) return
        card.setCardBackgroundColor(fill(context, color))
        card.cardElevation = 0f
        if (card.strokeWidth == 0) {
            card.strokeColor = highlight(context)
            card.strokeWidth = strokeWidth(context).toInt().coerceAtLeast(1)
        }
    }
}
