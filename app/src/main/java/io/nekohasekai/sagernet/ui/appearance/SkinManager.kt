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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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
        backgroundImage = Appearance.backgroundImage() ?: "",
        backgroundDim = DataStore.uiBackgroundDim.let { if (it < 0) Appearance.BACKGROUND_DIM_AUTO else it.coerceAtMost(Appearance.BACKGROUND_DIM_MAX) },
        backgroundFocusX = DataStore.uiBackgroundFocusX.coerceIn(0, 100),
        backgroundFocusY = DataStore.uiBackgroundFocusY.coerceIn(0, 100),
        backgroundIntensity = DataStore.uiBackgroundIntensity.coerceIn(0, 100),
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
        SkinImages.collectGarbage(listUserSkins())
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
        DataStore.uiBackgroundImage = skin.backgroundImage.takeIf { SkinImages.exists(it) } ?: ""
        DataStore.uiBackgroundDim = skin.backgroundDim
        DataStore.uiBackgroundFocusX = skin.backgroundFocusX
        DataStore.uiBackgroundFocusY = skin.backgroundFocusY
        DataStore.uiBackgroundIntensity = skin.backgroundIntensity.coerceIn(0, 100)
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
                parse(JSONObject(file.readText()), id, null, keepImage = true)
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
        SkinImages.collectGarbage(listUserSkins())
    }

    /**
     * Round 32: a skin already there with the same look, so that importing one twice does not add it
     * twice: a built-in skin with that look, or a user skin with that look and name.
     */
    fun findDuplicate(skin: Skin): Skin? =
        BuiltinSkins.all.firstOrNull { it.sameLook(skin) }
            ?: listUserSkins().firstOrNull { it.sameLook(skin) && it.name == skin.name }

    fun cleanName(name: String, fallback: String): String {
        val cleaned = name.filter { !it.isISOControl() }.trim().take(MAX_NAME_LENGTH)
        return cleaned.ifEmpty { fallback }
    }

    // ------------------------------------------------------------------ sharing

    /** the skin as a share code: "EXSKIN1:" + Base64 of its JSON (without the background image) */
    fun exportCode(context: Context, skin: Skin): String {
        val json = skin.copy(name = displayName(context, skin), backgroundImage = "").toJson().toString()
        return CODE_PREFIX + Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    /** Round 32: whether the exported file of [skin] is a package (.exskin, with its image) */
    fun exportsPackage(skin: Skin) = skin.backgroundImage.isNotEmpty() && SkinImages.exists(skin.backgroundImage)

    /**
     * The content of an exported file: readable JSON, or for a skin with a background image a
     * .exskin package (a zip holding skin.json and background.jpg).
     */
    fun exportFile(context: Context, skin: Skin): ByteArray {
        val named = skin.copy(name = displayName(context, skin))
        val image = if (exportsPackage(skin)) SkinImages.bytes(skin.backgroundImage) else null
        if (image == null) return named.copy(backgroundImage = "").toJson().toString(2).toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(PACKAGE_SKIN))
            zip.write(named.toJson().toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(PACKAGE_IMAGE))
            zip.write(image)
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private const val PACKAGE_SKIN = "skin.json"
    private const val PACKAGE_IMAGE = "background.jpg"
    private val PACKAGE_IMAGES = setOf(PACKAGE_IMAGE, "background.jpeg", "background.png", "background.webp")
    private const val PACKAGE_MAX_ENTRIES = 4

    /** the most an imported file may hold: a package with its image */
    const val MAX_PACKAGE_BYTES = SkinImages.MAX_BYTES + MAX_FILE_BYTES + 64 * 1024

    private fun isZip(bytes: ByteArray) = bytes.size >= 4 &&
        bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    /**
     * Reads a .exskin package: only skin.json and one background image (no folders, nothing else,
     * every entry read with its own size limit), then checks the image (SkinImages.importPackaged).
     */
    private fun importPackage(bytes: ByteArray, defaultName: String): Skin {
        var json: String? = null
        var image: ByteArray? = null
        var entries = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > PACKAGE_MAX_ENTRIES || entry.isDirectory) throw SkinImportException(R.string.skin_error_package)
                when (entry.name) {
                    PACKAGE_SKIN -> {
                        if (json != null) throw SkinImportException(R.string.skin_error_package)
                        json = String(
                            SkinImages.readLimited(zip, MAX_FILE_BYTES, SkinImportException(R.string.skin_error_too_large)),
                            Charsets.UTF_8,
                        )
                    }
                    in PACKAGE_IMAGES -> {
                        if (image != null) throw SkinImportException(R.string.skin_error_package)
                        image = SkinImages.readLimited(
                            zip, SkinImages.MAX_BYTES,
                            SkinImportException(R.string.skin_image_error_large, SkinImages.MAX_BYTES / 1024 / 1024),
                        )
                    }
                    else -> throw SkinImportException(R.string.skin_error_package)
                }
            }
        }
        val skin = parseImported(json ?: throw SkinImportException(R.string.skin_error_package), defaultName)
        val hash = image?.let { SkinImages.importPackaged(it) } ?: ""
        return skin.copy(backgroundImage = hash)
    }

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

    /**
     * Reads an imported file: a .exskin package (Round 32), a share code or the JSON of an exported
     * skin (at most 64 KB).
     */
    fun importFile(bytes: ByteArray, defaultName: String): Result<Skin> = runCatching {
        if (isZip(bytes)) {
            if (bytes.size > MAX_PACKAGE_BYTES) throw SkinImportException(R.string.skin_error_too_large)
            return@runCatching importPackage(bytes, defaultName)
        }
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
        return parse(obj, newUserId(), defaultName, keepImage = false)
    }

    /**
     * Checks and reads a skin object. Missing fields take the settings' defaults; a newer schema, an
     * unknown palette style / background / contrast / night mode is refused naming the field; the card
     * opacity is clamped. [defaultName] null = a stored skin (lenient about its name).
     */
    private fun parse(obj: JSONObject, id: String, defaultName: String?, keepImage: Boolean): Skin {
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
            // an image comes only with a package or a stored skin, never from a hash in a share code
            backgroundImage = if (keepImage) string("backgroundImage", "").takeIf { SkinImages.isHash(it) } ?: "" else "",
            // round 33: missing in older skins and share codes -> the defaults
            backgroundDim = int("backgroundDim", Appearance.BACKGROUND_DIM_AUTO).let {
                if (it < 0) Appearance.BACKGROUND_DIM_AUTO else it.coerceAtMost(Appearance.BACKGROUND_DIM_MAX)
            },
            backgroundFocusX = int("backgroundFocusX", 50).coerceIn(0, 100),
            backgroundFocusY = int("backgroundFocusY", 50).coerceIn(0, 100),
            backgroundIntensity = int("backgroundIntensity", 100).coerceIn(0, 100),
        )
    }

    // ------------------------------------------------------------------ backup (Round 32)

    /** the user skins for a backup, one JSON text each */
    fun backupSkins(): List<String> = listUserSkins().map { it.toJson().toString() }

    /**
     * The background images the user skins and the current look use, hash to Base64, for a backup;
     * at most [BACKUP_IMAGES_MAX_BYTES] in all (the rest is left out and those skins come back
     * without their image).
     */
    fun backupImages(): Map<String, String> {
        val hashes = LinkedHashSet<String>()
        Appearance.backgroundImage()?.let { hashes.add(it) }
        // round 46: the whole 个性背景 gallery
        Wallpaper.image()?.let { hashes.add(it) }
        hashes.addAll(Wallpaper.keptImages().filter { SkinImages.exists(it) })
        listUserSkins().forEach { if (it.backgroundImage.isNotEmpty()) hashes.add(it.backgroundImage) }
        val images = LinkedHashMap<String, String>()
        var total = 0L
        for (hash in hashes) {
            val bytes = SkinImages.bytes(hash) ?: continue
            if (total + bytes.size > BACKUP_IMAGES_MAX_BYTES) continue
            total += bytes.size
            images[hash] = Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        return images
    }

    private const val BACKUP_IMAGES_MAX_BYTES = 32L * 1024 * 1024

    /**
     * Restores the user skins of a backup (kept by id, replacing a skin of the same id) and their
     * images (each checked against its hash and the image limits). Broken entries are skipped.
     */
    fun restoreBackup(skins: List<String>, images: Map<String, String>) {
        for ((hash, data) in images) {
            try {
                if (data.length > SkinImages.MAX_BYTES * 2) continue
                SkinImages.restore(hash, Base64.decode(data, Base64.DEFAULT))
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
        for (text in skins) {
            try {
                if (text.length > MAX_FILE_BYTES) continue
                val obj = JSONObject(text)
                val id = obj.optString("id").takeIf { USER_ID_REGEX.matches(it) } ?: newUserId()
                val skin = parse(obj, id, obj.optString("name").ifEmpty { id }, keepImage = true)
                saveUserSkin(skin.copy(backgroundImage = skin.backgroundImage.takeIf { SkinImages.exists(it) } ?: ""))
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }
}
