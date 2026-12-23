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

import android.app.Activity
import android.content.Context
import android.util.Base64
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ui.ThemedActivity
import io.nekohasekai.sagernet.utils.Theme
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Round 31: an import that was refused, with the message shown to the user */
class SkinImportException(@StringRes val messageRes: Int, vararg val args: Any) : Exception() {
    fun message(context: Context): String = context.getString(messageRes, *args)
}

/**
 * Round 31 (皮肤): captures, applies, stores and shares [Skin]s.
 *
 * - The appearance settings are the real state; DataStore.uiCurrentSkinId only says which skin was
 *   applied last, and a skin counts as current while the settings still match it ([currentSkin]).
 * - User skins live in filesDir/skins/<id>.json, one file per skin, at most [MAX_USER_SKINS]. They are
 *   not part of the backup format yet (planned); uiCurrentSkinId is, as backups hold every setting.
 * - A shared skin is only parsed as data: org.json values checked one by one, never reflection.
 */
object SkinManager {

    const val MAX_USER_SKINS = 50
    const val CODE_PREFIX = "EXSKIN1:"
    const val MAX_CODE_LENGTH = 8192
    const val MAX_FILE_BYTES = 64 * 1024
    const val MAX_NAME_LENGTH = 40

    private val USER_ID_REGEX = Regex("^user\\.[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    private val validThemes = (Theme.RED..Theme.BLACK).toSet() + Theme.RENEKO

    private fun normalizeTheme(theme: Int) = if (theme in validThemes) theme else Theme.RENEKO

    // ------------------------------------------------------------------ current appearance

    /** the appearance as it is now, as a user skin named [name] */
    fun captureCurrent(name: String, id: String = newUserId()): Skin = Skin(
        id = id,
        name = name,
        appTheme = normalizeTheme(DataStore.appTheme),
        nightTheme = DataStore.nightTheme,
        dynamicColor = DataStore.uiDynamicColor,
        customColor = DataStore.uiCustomColor,
        paletteStyle = Appearance.paletteStyle.name,
        contrast = DataStore.uiContrast,
        amoled = DataStore.uiAmoled,
        background = Appearance.backgroundType.name,
        backgroundParallax = DataStore.uiBackgroundParallax,
        cardOpacity = Appearance.cardOpacityPercent,
        seasonalThemes = DataStore.uiSeasonalThemes,
    )

    /**
     * Writes every setting of [skin], marks it current and recreates [activity] once (as the night mode
     * row of the settings does: the night mode is applied first, then the screen is recreated).
     */
    fun apply(skin: Skin, activity: Activity?) {
        writeSettings(skin)
        DataStore.uiCurrentSkinId = skin.id
        Appearance.resetRandomPick()
        Theme.currentNightMode = skin.nightTheme
        Theme.applyNightTheme()
        if (activity == null) return
        if (activity is ThemedActivity) activity.recreateSmoothly() else ActivityCompat.recreate(activity)
    }

    /** the settings part of [apply] */
    internal fun writeSettings(skin: Skin) {
        DataStore.appTheme = normalizeTheme(skin.appTheme)
        DataStore.nightTheme = skin.nightTheme
        DataStore.uiDynamicColor = skin.dynamicColor
        DataStore.uiCustomColor = skin.customColor
        DataStore.uiPaletteStyle = skin.paletteStyle
        DataStore.uiContrast = skin.contrast
        DataStore.uiAmoled = skin.amoled
        DataStore.uiBackground = skin.background
        DataStore.uiBackgroundParallax = skin.backgroundParallax
        DataStore.uiCardOpacity = skin.cardOpacity.coerceIn(Appearance.CARD_OPACITY_MIN, Appearance.CARD_OPACITY_MAX)
        DataStore.uiSeasonalThemes = skin.seasonalThemes
    }

    /** the skin applied last, while the settings still match it; null = 自定义 */
    fun currentSkin(): Skin? {
        val id = DataStore.uiCurrentSkinId
        if (id.isEmpty()) return null
        val skin = BuiltinSkins.byId(id) ?: listUserSkins().firstOrNull { it.id == id } ?: return null
        return skin.takeIf { it.sameLook(captureCurrent("", id)) }
    }

    fun isCustomized() = currentSkin() == null

    /** the name to show for [skin] */
    fun displayName(context: Context, skin: Skin): String =
        if (skin.builtin && skin.nameRes != 0) context.getString(skin.nameRes) else skin.name

    // ------------------------------------------------------------------ user skins

    fun newUserId() = Skin.USER_PREFIX + UUID.randomUUID().toString()

    private val skinDir get() = File(app.filesDir, "skins")

    /** the file of a user skin; null for an id that is not one of ours (never a path from outside) */
    private fun fileOf(id: String): File? = if (USER_ID_REGEX.matches(id)) File(skinDir, "$id.json") else null

    fun listUserSkins(): List<Skin> {
        val files = skinDir.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: return emptyList()
        return files.sortedBy { it.lastModified() }.mapNotNull { file ->
            try {
                if (file.length() > MAX_FILE_BYTES) return@mapNotNull null
                val id = file.name.removeSuffix(".json")
                if (!USER_ID_REGEX.matches(id)) return@mapNotNull null
                parse(JSONObject(file.readText()), id, null)
            } catch (e: Exception) {
                Logs.w(e)
                null
            }
        }
    }

    /** saves (or replaces) a user skin; throws [SkinImportException] when there is no room */
    fun saveUserSkin(skin: Skin) {
        val file = fileOf(skin.id) ?: error("not a user skin id: ${skin.id}")
        if (!file.exists() && listUserSkins().size >= MAX_USER_SKINS) {
            throw SkinImportException(R.string.skin_error_too_many, MAX_USER_SKINS)
        }
        skinDir.mkdirs()
        val temp = File(skinDir, "${skin.id}.tmp")
        temp.writeText(skin.copy(builtin = false, nameRes = 0).toJson().toString(2))
        if (!temp.renameTo(file)) {
            file.writeText(temp.readText())
            temp.delete()
        }
    }

    fun renameUserSkin(skin: Skin, name: String) {
        // keep the file's place in the list (sorted by when it was first saved)
        val file = fileOf(skin.id) ?: return
        val modified = file.lastModified()
        saveUserSkin(skin.copy(name = cleanName(name, skin.name)))
        if (modified > 0) file.setLastModified(modified)
    }

    /** deletes a user skin; the appearance stays as it is, a deleted current skin turns into 自定义 */
    fun deleteUserSkin(id: String) {
        fileOf(id)?.delete()
        if (DataStore.uiCurrentSkinId == id) DataStore.uiCurrentSkinId = ""
    }

    fun cleanName(name: String, fallback: String): String {
        val cleaned = name.filter { !it.isISOControl() }.trim().take(MAX_NAME_LENGTH)
        return cleaned.ifEmpty { fallback }
    }

    // ------------------------------------------------------------------ sharing

    /** the skin as a share code: "EXSKIN1:" + Base64 of its JSON */
    fun exportCode(context: Context, skin: Skin): String {
        val json = skin.copy(name = displayName(context, skin)).toJson().toString()
        return CODE_PREFIX + Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    /** the skin as the content of an exported file (readable JSON) */
    fun exportFile(context: Context, skin: Skin): String =
        skin.copy(name = displayName(context, skin)).toJson().toString(2)

    /**
     * Reads a share code (or the JSON of an exported file, which [importFile] passes) as a new user
     * skin with a fresh id. Fails with a [SkinImportException] saying what is wrong.
     */
    fun importCode(code: String, defaultName: String): Result<Skin> = runCatching {
        val text = code.trim()
        if (text.length > MAX_CODE_LENGTH) throw SkinImportException(R.string.skin_error_too_large)
        if (!text.startsWith(CODE_PREFIX)) throw SkinImportException(R.string.skin_error_prefix)
        val bytes = try {
            Base64.decode(text.removePrefix(CODE_PREFIX).filter { !it.isWhitespace() }, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            throw SkinImportException(R.string.skin_error_format)
        }
        parseImported(String(bytes, Charsets.UTF_8), defaultName)
    }

    /** reads an imported file: a share code or the JSON of an exported skin, at most 64 KB */
    fun importFile(bytes: ByteArray, defaultName: String): Result<Skin> = runCatching {
        if (bytes.size > MAX_FILE_BYTES) throw SkinImportException(R.string.skin_error_too_large)
        val text = String(bytes, Charsets.UTF_8).trim().removePrefix("\uFEFF")
        if (text.startsWith(CODE_PREFIX)) return importCode(text, defaultName)
        parseImported(text, defaultName)
    }

    private fun parseImported(json: String, defaultName: String): Skin {
        val obj = try {
            JSONObject(json)
        } catch (_: Exception) {
            throw SkinImportException(R.string.skin_error_format)
        }
        return parse(obj, newUserId(), defaultName)
    }

    /**
     * Checks and reads a skin object. Missing fields take the settings' defaults; a newer schema, an
     * unknown palette style / background / contrast / night mode is refused naming the field; the card
     * opacity is clamped. [defaultName] null = a stored skin (lenient about its name).
     */
    private fun parse(obj: JSONObject, id: String, defaultName: String?): Skin {
        val version = obj.optInt("schemaVersion", Skin.SCHEMA_VERSION)
        if (version > Skin.SCHEMA_VERSION) throw SkinImportException(R.string.skin_error_version, version)
        if (version < 1) throw SkinImportException(R.string.skin_error_format)

        fun string(key: String, default: String): String {
            if (!obj.has(key) || obj.isNull(key)) return default
            return obj.get(key) as? String ?: throw SkinImportException(R.string.skin_error_field, key)
        }

        fun int(key: String, default: Int): Int {
            if (!obj.has(key) || obj.isNull(key)) return default
            return when (val value = obj.get(key)) {
                is Int -> value
                is Long -> value.toInt() // an ARGB color written as an unsigned number
                is Number -> value.toInt()
                else -> throw SkinImportException(R.string.skin_error_field, key)
            }
        }

        fun boolean(key: String, default: Boolean): Boolean {
            if (!obj.has(key) || obj.isNull(key)) return default
            return obj.get(key) as? Boolean ?: throw SkinImportException(R.string.skin_error_field, key)
        }

        val paletteStyle = string("paletteStyle", Appearance.PaletteStyle.TonalSpot.name)
        if (Appearance.PaletteStyle.entries.none { it.name == paletteStyle }) {
            throw SkinImportException(R.string.skin_error_field, "paletteStyle")
        }
        val background = string("background", Appearance.BackgroundType.NONE.name)
        if (Appearance.BackgroundType.entries.none { it.name == background }) {
            throw SkinImportException(R.string.skin_error_field, "background")
        }
        val contrastRaw: Any = if (!obj.has("contrast") || obj.isNull("contrast")) "0" else obj.get("contrast")
        val contrastNumber = when (contrastRaw) {
            is String -> contrastRaw.trim().toDoubleOrNull()
            is Number -> contrastRaw.toDouble()
            else -> null
        }
        val contrast = contrastNumber?.let { number ->
            Skin.CONTRAST_VALUES.firstOrNull { Skin.contrastValue(it) == number }
        } ?: throw SkinImportException(R.string.skin_error_field, "contrast")
        val nightTheme = int("nightTheme", 0)
        if (nightTheme !in Skin.NIGHT_THEME_VALUES) throw SkinImportException(R.string.skin_error_field, "nightTheme")

        val name = string("name", "")
        return Skin(
            id = id,
            name = if (defaultName == null) name.ifEmpty { id } else cleanName(name, defaultName),
            appTheme = normalizeTheme(int("appTheme", Theme.RENEKO)),
            nightTheme = nightTheme,
            dynamicColor = boolean("dynamicColor", false),
            customColor = int("customColor", 0),
            paletteStyle = paletteStyle,
            contrast = contrast,
            amoled = boolean("amoled", false),
            background = background,
            backgroundParallax = boolean("backgroundParallax", true),
            cardOpacity = int("cardOpacity", 100).coerceIn(Appearance.CARD_OPACITY_MIN, Appearance.CARD_OPACITY_MAX),
            seasonalThemes = boolean("seasonalThemes", true),
        )
    }
}
