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

package io.nekohasekai.sagernet.ui.appearance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.annotation.StringRes
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.getColorAttr
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Round 42: 个性背景, the wallpaper of the app, after Bettbox's wallpaper settings
 * (lib/common/wallpaper.dart): a gallery of up to 12 images, six effects that set the wallpaper
 * mask, the blur, the top mask and the card opacity, sliders for each of them and for the bottom
 * navigation and the page mask, 自适应底色 (the masks and cards never go under what the image needs
 * for readable text), 取景 (the part of the image in view), the pages it shows on, and 独立保存个性设置
 * (each image keeps its own settings). It replaces the skins, the animated backgrounds and the
 * image match panel.
 *
 * Every percentage set to -1 is 自动: the value of the effect (by light / dark mode).
 */
object Wallpaper {

    enum class Effect(@StringRes val labelRes: Int) {
        CLEAR(R.string.wallpaper_effect_clear),
        MUTED(R.string.wallpaper_effect_muted),
        BLUR(R.string.wallpaper_effect_blur),
        FADE(R.string.wallpaper_effect_fade),
        TOP(R.string.wallpaper_effect_top),
        ORIGINAL(R.string.wallpaper_effect_original),
        ;

        /** the wallpaper mask, percent of the page color over the image */
        fun fade(dark: Boolean) = when (this) {
            CLEAR -> if (dark) 22 else 10
            MUTED -> 30
            BLUR -> if (dark) 50 else 36
            FADE -> if (dark) 78 else 74
            TOP -> 0
            ORIGINAL -> if (dark) 30 else 0
        }

        val blur get() = when (this) {
            BLUR -> 16
            TOP -> 4
            else -> 0
        }

        /** the card opacity, percent */
        fun card(dark: Boolean) = when (this) {
            CLEAR, MUTED -> if (dark) 74 else 78
            BLUR -> 74
            FADE -> 80
            TOP -> 100
            ORIGINAL -> if (dark) 66 else 72
        }

        val saturation get() = if (this == MUTED) 0.35f else 1f

        /** the contrast the top bar's text needs over the image */
        val titleContrast get() = if (this == CLEAR || this == MUTED) 3.5 else 4.5

        /** the top mask by default */
        fun title(fade: Int) = when (this) {
            FADE -> 0
            BLUR -> min(25, fade)
            else -> fade
        }
    }

    /** the pages the wallpaper can be shown on; OTHER also takes the page mask */
    enum class Page(@StringRes val labelRes: Int) {
        NODES(R.string.wallpaper_page_nodes),
        GROUPS(R.string.wallpaper_page_groups),
        ROUTE(R.string.wallpaper_page_route),
        ME(R.string.wallpaper_page_me),
        OTHER(R.string.wallpaper_page_other),
    }

    const val MAX_IMAGES = 12
    const val FADE_MAX = 95
    const val BLUR_MAX = 30
    const val TITLE_MAX = 100
    const val CARD_MIN = 30
    const val NAV_MIN = 50
    const val VEIL_AUTO = 60
    const val VEIL_MAX = 90

    /** how far below its automatic value 自适应底色 lets a value go at most (Bettbox's floor slack) */
    private const val FLOOR_SLACK = 20

    /** the share of the screen height taken by the status bar and the top bar */
    const val HEAD = 0.12f

    val effect: Effect get() = Effect.entries.firstOrNull { it.name == DataStore.uiWallpaperEffect } ?: Effect.CLEAR

    /** the hash of the wallpaper shown, null when there is none */
    fun image(): String? = DataStore.uiBackgroundImage.takeIf { it.isNotEmpty() && SkinImages.exists(it) }

    fun fadeAuto(dark: Boolean) = effect.fade(dark)
    fun blurAuto() = effect.blur
    fun titleAuto(dark: Boolean) = effect.title(fade(dark))
    fun cardAuto(dark: Boolean) = effect.card(dark)

    fun fade(dark: Boolean) = DataStore.uiWallpaperFade.takeIf { it >= 0 }?.coerceIn(0, FADE_MAX) ?: fadeAuto(dark)
    fun blur() = DataStore.uiWallpaperBlur.takeIf { it >= 0 }?.coerceIn(0, BLUR_MAX) ?: blurAuto()
    fun title(dark: Boolean) = DataStore.uiWallpaperTitle.takeIf { it >= 0 }?.coerceIn(0, TITLE_MAX) ?: titleAuto(dark)
    fun card(dark: Boolean) = DataStore.uiWallpaperCard.takeIf { it >= 0 }?.coerceIn(CARD_MIN, 100) ?: cardAuto(dark)

    /** the bottom navigation and connect bar opacity, null = 跟随卡片 */
    fun nav(): Int? = DataStore.uiWallpaperNav.takeIf { it >= 0 }?.coerceIn(NAV_MIN, 100)
    fun veil() = DataStore.uiWallpaperVeil.takeIf { it >= 0 }?.coerceIn(0, VEIL_MAX) ?: VEIL_AUTO

    /** an effect picked: its own values again (the sliders back on 自动) */
    fun pickEffect(picked: Effect) {
        DataStore.uiWallpaperEffect = picked.name
        DataStore.uiWallpaperFade = -1
        DataStore.uiWallpaperBlur = -1
        DataStore.uiWallpaperTitle = -1
        DataStore.uiWallpaperCard = -1
        saveForCurrent()
    }

    // ------------------------------------------------------------------ pages

    val hiddenPages: Set<Page>
        get() = DataStore.uiWallpaperHiddenPages.split(',').mapNotNull { name -> Page.entries.firstOrNull { it.name == name } }.toSet()

    fun setHiddenPages(pages: Set<Page>) {
        DataStore.uiWallpaperHiddenPages = pages.joinToString(",") { it.name }
    }

    // ------------------------------------------------------------------ gallery

    /** the gallery, newest first: the images still on disk, the current one included */
    fun history(): List<String> {
        val list = DataStore.uiWallpaperHistory.split(',').filter { SkinImages.isHash(it) && SkinImages.exists(it) }.toMutableList()
        image()?.let { if (it !in list) list.add(0, it) }
        return list.distinct().take(MAX_IMAGES)
    }

    private fun writeHistory(list: List<String>) {
        DataStore.uiWallpaperHistory = list.distinct().take(MAX_IMAGES).joinToString(",")
    }

    /** shows [hash] (a new image or one of the gallery) */
    fun show(hash: String) {
        val previous = image()
        if (previous == hash) return
        if (DataStore.uiWallpaperSeparate) {
            saveForCurrent()
            val saved = savedLooks()[hash]
            if (saved != null) applyLook(saved) else {
                DataStore.uiBackgroundFocusX = 50
                DataStore.uiBackgroundFocusY = 50
            }
        } else {
            DataStore.uiBackgroundFocusX = 50
            DataStore.uiBackgroundFocusY = 50
        }
        DataStore.uiBackgroundImage = hash
        writeHistory(listOf(hash) + history().filter { it != hash })
        saveForCurrent()
    }

    /** no wallpaper (the gallery keeps the image) */
    fun hide() {
        saveForCurrent()
        val list = history()
        DataStore.uiBackgroundImage = ""
        writeHistory(list)
    }

    /** removes [hash] from the gallery (and from the screen when it is shown) */
    fun forget(hash: String) {
        if (image() == hash) DataStore.uiBackgroundImage = ""
        writeHistory(history().filter { it != hash })
        val saved = savedLooks().toMutableMap()
        if (saved.remove(hash) != null) writeSavedLooks(saved)
    }

    /** the images the gallery keeps (SkinImages.collectGarbage leaves them) */
    fun keptImages(): Set<String> = DataStore.uiWallpaperHistory.split(',').filter { SkinImages.isHash(it) }.toSet()

    // ------------------------------------------------------------------ 独立保存个性设置

    class Look(
        val effect: String,
        val fade: Int,
        val blur: Int,
        val title: Int,
        val card: Int,
        val nav: Int,
        val focusX: Int,
        val focusY: Int,
    ) {
        fun toJson() = JSONObject().apply {
            put("effect", effect)
            put("fade", fade)
            put("blur", blur)
            put("title", title)
            put("card", card)
            put("nav", nav)
            put("focusX", focusX)
            put("focusY", focusY)
        }

        companion object {
            fun fromJson(json: JSONObject) = Look(
                json.optString("effect"),
                json.optInt("fade", -1),
                json.optInt("blur", -1),
                json.optInt("title", -1),
                json.optInt("card", -1),
                json.optInt("nav", -1),
                json.optInt("focusX", 50),
                json.optInt("focusY", 50),
            )
        }
    }

    private fun currentLook() = Look(
        effect.name,
        DataStore.uiWallpaperFade,
        DataStore.uiWallpaperBlur,
        DataStore.uiWallpaperTitle,
        DataStore.uiWallpaperCard,
        DataStore.uiWallpaperNav,
        DataStore.uiBackgroundFocusX,
        DataStore.uiBackgroundFocusY,
    )

    private fun applyLook(look: Look) {
        DataStore.uiWallpaperEffect = look.effect
        DataStore.uiWallpaperFade = look.fade
        DataStore.uiWallpaperBlur = look.blur
        DataStore.uiWallpaperTitle = look.title
        DataStore.uiWallpaperCard = look.card
        DataStore.uiWallpaperNav = look.nav
        DataStore.uiBackgroundFocusX = look.focusX.coerceIn(0, 100)
        DataStore.uiBackgroundFocusY = look.focusY.coerceIn(0, 100)
    }

    private fun savedLooks(): Map<String, Look> = try {
        val text = DataStore.uiWallpaperSaved
        if (text.isBlank()) emptyMap() else {
            val json = JSONObject(text)
            json.keys().asSequence().filter { SkinImages.isHash(it) }.associateWith { Look.fromJson(json.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        Logs.w(e)
        emptyMap()
    }

    private fun writeSavedLooks(looks: Map<String, Look>) {
        DataStore.uiWallpaperSaved = JSONObject().apply { looks.forEach { (hash, look) -> put(hash, look.toJson()) } }.toString()
    }

    /** with 独立保存个性设置 on, the settings of the image shown are kept for it */
    fun saveForCurrent() {
        if (!DataStore.uiWallpaperSeparate) return
        val hash = image() ?: return
        val looks = savedLooks().filterKeys { it in keptImages() || it == hash }.toMutableMap()
        looks[hash] = currentLook()
        writeSavedLooks(looks)
    }

    // ------------------------------------------------------------------ drawing

    /** what the wallpaper view draws, worked out once for a screen */
    class Frame(
        val bitmap: Bitmap,
        val focusX: Int,
        val focusY: Int,
        /** the page color the masks are made of (opaque) */
        val pageColor: Int,
        /** the mask from top to bottom: positions 0..1 and alphas 0..1 */
        val positions: FloatArray,
        val alphas: FloatArray,
        /** alpha 0..255 of the cards, of the bars (bottom navigation, connect bar, top buttons), of the page mask */
        val cardAlpha: Int,
        val chromeAlpha: Int,
        val veilAlpha: Int,
    )

    private var processedKey: String? = null
    private var processed: Bitmap? = null

    /** the frame of the wallpaper shown, null when there is none (or its image cannot be read) */
    fun frame(context: Context, dark: Boolean): Frame? {
        val hash = image() ?: return null
        val source = SkinImages.backgroundBitmap(hash) ?: return null
        val effect = effect
        val blur = blur()
        val bitmap = processedBitmap(hash, source, blur, effect.saturation)
        val page = context.getColorAttr(android.R.attr.colorBackground) or 0xFF000000.toInt()
        val fade = fade(dark)
        var veil = veil()
        var title = title(dark)
        var cardOpacity = card(dark)
        val floors = minimums(context, dark)
        if (floors != null) {
            veil = max(veil, floors.veil)
            title = max(title, floors.title)
            cardOpacity = max(cardOpacity, floors.card)
        }
        val (positions, alphas) = stops(effect, fade / 100f, title / 100f)
        val cardAlpha = (cardOpacity.coerceIn(0, 100) * 255 + 50) / 100
        val chromeAlpha = nav()?.let { (max(it, floors?.card ?: 0) * 255 + 50) / 100 } ?: max(cardAlpha, 235)
        return Frame(
            bitmap, DataStore.uiBackgroundFocusX, DataStore.uiBackgroundFocusY, page,
            positions, alphas, cardAlpha, chromeAlpha, (veil * 255 + 50) / 100,
        )
    }

    /**
     * Round 43: with 自适应底色 on, the least top mask, card opacity and page mask the image allows
     * (percent; the sliders stop there, as Bettbox's), null when it is off or cannot be worked out
     */
    fun minimums(context: Context, dark: Boolean): Floors? {
        if (!DataStore.uiWallpaperLegible) return null
        val hash = image() ?: return null
        val page = context.getColorAttr(android.R.attr.colorBackground) or 0xFF000000.toInt()
        val card = context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer) or 0xFF000000.toInt()
        val text = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface) or 0xFF000000.toInt()
        val floors = floors(hash, effect, page, card, text, fade(dark)) ?: return null
        return Floors(
            limit(floors.title, titleAuto(dark)),
            limit(floors.card, cardAuto(dark)),
            limit(floors.veil, VEIL_AUTO),
        )
    }

    /** a floor is used up to 20 points under the automatic value (Bettbox's _limitOf) */
    private fun limit(floor: Int, auto: Int) = max(0, min(floor, auto - FLOOR_SLACK))

    /** Bettbox's _overlayStops: the top mask over the top bar, then the wallpaper mask */
    private fun stops(effect: Effect, fade: Float, top: Float): Pair<FloatArray, FloatArray> {
        val positions = ArrayList<Float>()
        val alphas = ArrayList<Float>()
        fun stop(at: Float, alpha: Float) {
            val position = at.coerceIn(0f, 1f)
            // a gradient needs ascending positions
            if (positions.isNotEmpty() && position < positions.last()) return
            positions.add(position)
            alphas.add(alpha.coerceIn(0f, 1f))
        }
        stop(0f, top)
        stop(HEAD, top)
        when (effect) {
            Effect.CLEAR, Effect.MUTED -> {
                stop(HEAD + 0.085f, fade + (top - fade) * 0.45f)
                stop(HEAD + 0.17f, fade)
            }
            Effect.TOP -> {
                stop(HEAD + 0.21f, max(0.8f, top))
                stop(HEAD + 0.35f, 1f)
            }
            else -> stop(max(0.62f, HEAD + 0.3f), fade)
        }
        stop(1f, if (effect == Effect.TOP) 1f else fade)
        return positions.toFloatArray() to alphas.toFloatArray()
    }

    class Floors(val title: Int, val card: Int, val veil: Int)

    /**
     * 自适应底色 (Bettbox's _requiredAlpha): from a small copy of the image, the mask over the top
     * bar, the card opacity and the page mask the text needs (98 % of the pixels readable)
     */
    private fun floors(hash: String, effect: Effect, page: Int, card: Int, text: Int, fade: Int): Floors? {
        val sample = SkinImages.thumbnail(hash, 64) ?: return null
        return try {
            val width = sample.width
            val height = sample.height
            val pixels = IntArray(width * height)
            sample.getPixels(pixels, 0, width, 0, 0, width, height)
            if (effect.saturation != 1f) for (i in pixels.indices) pixels[i] = saturate(pixels[i], effect.saturation)
            val headRows = max(1, (height * HEAD).roundToInt())
            val top = pixels.copyOfRange(0, headRows * width).toList()
            val body = pixels.copyOfRange(min(pixels.size, headRows * width), pixels.size).toList()
            val titleFloor = required(top, page, text, effect.titleContrast)
            // the cards and the page mask sit on the image under the wallpaper mask
            val masked = body.map { mix(it, page, fade / 100f) }
            val cardFloor = required(masked, card, text, 4.5)
            val veilFloor = required(masked, page, text, 4.5)
            Floors((titleFloor * 100).roundToInt(), (cardFloor * 100).roundToInt(), (veilFloor * 100).roundToInt())
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
    }

    private fun required(pixels: List<Int>, cover: Int, text: Int, contrast: Double): Float {
        if (pixels.isEmpty()) return 0f
        val textLuminance = luminance(text) + 0.05
        val lighter = luminance(cover) + 0.05 > textLuminance
        fun legible(pixel: Int, alpha: Float): Boolean {
            val l = luminance(mix(pixel, cover, alpha)) + 0.05
            return if (lighter) l >= textLuminance * contrast else l * contrast <= textLuminance
        }
        val values = FloatArray(pixels.size)
        for ((index, pixel) in pixels.withIndex()) {
            if (legible(pixel, 0f)) continue
            var low = 0f
            var high = 1f
            repeat(7) {
                val middle = (low + high) / 2
                if (legible(pixel, middle)) high = middle else low = middle
            }
            values[index] = high
        }
        values.sort()
        return values[((values.size - 1) * 0.98).toInt()]
    }

    private fun mix(from: Int, to: Int, alpha: Float): Int {
        fun channel(a: Int, b: Int) = (a + (b - a) * alpha).roundToInt().coerceIn(0, 255)
        return Color.rgb(
            channel(Color.red(from), Color.red(to)),
            channel(Color.green(from), Color.green(to)),
            channel(Color.blue(from), Color.blue(to)),
        )
    }

    private fun linear(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Int) =
        0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color))

    private fun saturate(color: Int, value: Float): Int {
        val grey = 0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)
        fun channel(c: Int) = (grey + (c - grey) * value).roundToInt().coerceIn(0, 255)
        return Color.rgb(channel(Color.red(color)), channel(Color.green(color)), channel(Color.blue(color)))
    }

    /** the image with its blur and saturation, made once per image and setting */
    private fun processedBitmap(hash: String, source: Bitmap, blur: Int, saturation: Float): Bitmap {
        if (blur <= 0 && saturation == 1f) return source
        val key = "$hash/$blur/$saturation"
        processed?.let { if (processedKey == key && !it.isRecycled) return it }
        val result = try {
            // blurred on a copy a quarter of the size, drawn back scaled up (filtered)
            val scale = if (blur > 0) 0.25f else 1f
            val width = max(1, (source.width * scale).roundToInt())
            val height = max(1, (source.height * scale).roundToInt())
            val small = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(small).apply {
                scale(width.toFloat() / source.width, height.toFloat() / source.height)
                drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    if (saturation != 1f) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) })
                })
            }
            if (blur > 0) boxBlur(small, max(1, (blur * 0.7f).roundToInt()))
            small
        } catch (e: Throwable) {
            Logs.w(e)
            source
        }
        processed = result
        processedKey = key
        return result
    }

    /** three box blur passes each way, close to a gaussian blur of [radius] */
    private fun boxBlur(bitmap: Bitmap, radius: Int) {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val buffer = IntArray(pixels.size)
        repeat(3) {
            pass(pixels, buffer, width, height, radius, horizontal = true)
            pass(buffer, pixels, width, height, radius, horizontal = false)
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun pass(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        val window = radius * 2 + 1
        for (line in 0 until lines) {
            fun at(i: Int): Int {
                val p = i.coerceIn(0, length - 1)
                return if (horizontal) input[line * width + p] else input[p * width + line]
            }
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val c = at(i)
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            for (i in 0 until length) {
                val index = if (horizontal) line * width + i else i * width + line
                output[index] = (0xFF shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
                val add = at(i + radius + 1)
                val remove = at(i - radius)
                r += ((add shr 16) and 0xFF) - ((remove shr 16) and 0xFF)
                g += ((add shr 8) and 0xFF) - ((remove shr 8) and 0xFF)
                b += (add and 0xFF) - (remove and 0xFF)
            }
        }
    }
}
