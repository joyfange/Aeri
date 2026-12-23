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

import androidx.annotation.StringRes
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme
import org.json.JSONObject

/**
 * Round 31 (皮肤): a skin is a snapshot of the appearance settings (DataStore Key.UI_* and the color
 * theme / night mode), nothing more. Applying one writes the snapshot back (SkinManager.apply); the
 * scheme engine, backgrounds and settings rows are the round 16-17 ones.
 *
 * Not part of a skin (personal preferences): display scale, font size, haptics, the random background
 * interval and its last pick.
 */
data class Skin(
    val schemaVersion: Int = SCHEMA_VERSION,
    /** "builtin.<name>" for the built-in skins, "user.<uuid>" for saved ones */
    val id: String,
    /** the name of a user skin; a built-in skin's name is [nameRes] */
    val name: String,
    val builtin: Boolean = false,
    @StringRes val nameRes: Int = 0,
    // the snapshot, one field per setting
    /** Theme.* id, the color theme used when runtime schemes are unavailable (before Android 12) */
    val appTheme: Int,
    /** DataStore.nightTheme: 0 follow the system, 1 dark, 2 light */
    val nightTheme: Int,
    val dynamicColor: Boolean,
    /** ARGB seed, 0 = the color theme's preset seed */
    val customColor: Int,
    /** Appearance.PaletteStyle name */
    val paletteStyle: String,
    /** DataStore.uiContrast: "-1", "0", "0.5" or "1" */
    val contrast: String,
    val amoled: Boolean,
    /** Appearance.BackgroundType name */
    val background: String,
    val backgroundParallax: Boolean,
    /** percent, Appearance.CARD_OPACITY_MIN..CARD_OPACITY_MAX */
    val cardOpacity: Int,
    val seasonalThemes: Boolean,
    /** Round 32: hash of the background image (SkinImages), "" = none; drawn instead of [background] */
    val backgroundImage: String = "",
    /** Round 33: percent of surface color over the image, 0..80, -1 = by night mode (25 / 35) */
    val backgroundDim: Int = Appearance.BACKGROUND_DIM_AUTO,
    /** Round 33: the focus point of the image, percent (50/50 = center) */
    val backgroundFocusX: Int = 50,
    val backgroundFocusY: Int = 50,
) {

    /** true when both hold the same appearance (id and name aside) */
    fun sameLook(other: Skin) = appTheme == other.appTheme &&
        nightTheme == other.nightTheme &&
        dynamicColor == other.dynamicColor &&
        customColor == other.customColor &&
        paletteStyle == other.paletteStyle &&
        contrastValue(contrast) == contrastValue(other.contrast) &&
        amoled == other.amoled &&
        background == other.background &&
        backgroundParallax == other.backgroundParallax &&
        cardOpacity == other.cardOpacity &&
        seasonalThemes == other.seasonalThemes &&
        backgroundImage == other.backgroundImage &&
        backgroundDim == other.backgroundDim &&
        backgroundFocusX == other.backgroundFocusX &&
        backgroundFocusY == other.backgroundFocusY

    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("id", id)
        put("name", name)
        put("appTheme", appTheme)
        put("nightTheme", nightTheme)
        put("dynamicColor", dynamicColor)
        put("customColor", customColor)
        put("paletteStyle", paletteStyle)
        put("contrast", contrast)
        put("amoled", amoled)
        put("background", background)
        put("backgroundParallax", backgroundParallax)
        put("cardOpacity", cardOpacity)
        put("seasonalThemes", seasonalThemes)
        if (backgroundImage.isNotEmpty()) put("backgroundImage", backgroundImage)
        put("backgroundDim", backgroundDim)
        put("backgroundFocusX", backgroundFocusX)
        put("backgroundFocusY", backgroundFocusY)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val BUILTIN_PREFIX = "builtin."
        const val USER_PREFIX = "user."

        val CONTRAST_VALUES = listOf("-1", "0", "0.5", "1")

        fun contrastValue(contrast: String) = contrast.toDoubleOrNull() ?: 0.0

        /** DataStore.nightTheme values: 0 follow the system, 1 dark, 2 light, 3 battery saver */
        val NIGHT_THEME_VALUES = 0..3
    }
}

/**
 * The 8 built-in skins (not stored). Each also names the closest preset color theme, used by itself
 * before Android 12 where a custom seed color can not be applied.
 */
object BuiltinSkins {

    private fun builtin(
        name: String,
        @StringRes nameRes: Int,
        appTheme: Int,
        customColor: Int,
        paletteStyle: Appearance.PaletteStyle,
        contrast: String,
        amoled: Boolean,
        background: Appearance.BackgroundType,
        cardOpacity: Int,
        dynamicColor: Boolean,
        nightTheme: Int,
        seasonalThemes: Boolean = false,
    ) = Skin(
        id = Skin.BUILTIN_PREFIX + name,
        name = name,
        builtin = true,
        nameRes = nameRes,
        appTheme = appTheme,
        nightTheme = nightTheme,
        dynamicColor = dynamicColor,
        customColor = customColor,
        paletteStyle = paletteStyle.name,
        contrast = contrast,
        amoled = amoled,
        background = background.name,
        backgroundParallax = true,
        cardOpacity = cardOpacity,
        seasonalThemes = seasonalThemes,
    )

    private const val FOLLOW = 0
    private const val DARK = 1
    private const val LIGHT = 2

    val all: List<Skin> = listOf(
        // #3B82F6 blue -> Blue
        builtin("minimal", R.string.skin_builtin_minimal, Theme.BLUE, 0xFF3B82F6.toInt(),
            Appearance.PaletteStyle.TonalSpot, "0", false, Appearance.BackgroundType.NONE, 100, false, FOLLOW),
        // #22D3EE cyan -> Cyan
        builtin("amoled", R.string.skin_builtin_amoled, Theme.CYAN, 0xFF22D3EE.toInt(),
            Appearance.PaletteStyle.TonalSpot, "0.5", true, Appearance.BackgroundType.NONE, 100, false, DARK),
        // #38BDF8 sky blue -> Light Blue
        builtin("glass", R.string.skin_builtin_glass, Theme.LIGHT_BLUE, 0xFF38BDF8.toInt(),
            Appearance.PaletteStyle.Fidelity, "0", false, Appearance.BackgroundType.MESH, 72, false, FOLLOW),
        // #A855F7 violet -> Deep Purple
        builtin("cyber", R.string.skin_builtin_cyber, Theme.DEEP_PURPLE, 0xFFA855F7.toInt(),
            Appearance.PaletteStyle.Vibrant, "0.5", true, Appearance.BackgroundType.GRID, 80, false, DARK),
        // #3F6212 olive -> Light Green
        builtin("paper", R.string.skin_builtin_paper, Theme.LIGHT_GREEN, 0xFF3F6212.toInt(),
            Appearance.PaletteStyle.Neutral, "0", false, Appearance.BackgroundType.NONE, 100, false, LIGHT),
        // #16A34A green -> Green
        builtin("forest", R.string.skin_builtin_forest, Theme.GREEN, 0xFF16A34A.toInt(),
            Appearance.PaletteStyle.TonalSpot, "0", false, Appearance.BackgroundType.CIRCLES, 88, false, FOLLOW),
        // #EA580C orange -> Deep Orange
        builtin("lava", R.string.skin_builtin_lava, Theme.DEEP_ORANGE, 0xFFEA580C.toInt(),
            Appearance.PaletteStyle.Expressive, "0", true, Appearance.BackgroundType.LAVA, 76, false, DARK),
        // wallpaper colors (Android 12+); the default color theme before that
        builtin("dynamic", R.string.skin_builtin_dynamic, Theme.RENEKO, 0,
            Appearance.PaletteStyle.TonalSpot, "0", false, Appearance.BackgroundType.RANDOM, 85, true, FOLLOW,
            seasonalThemes = true),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
}
