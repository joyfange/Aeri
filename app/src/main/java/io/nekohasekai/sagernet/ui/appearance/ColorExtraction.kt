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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.QuantizerCelebi
import com.google.android.material.color.utilities.Score

/**
 * Round 16: 从图片提取颜色 (Re-NekoBox ThemeCustomization): the theme seed candidates of an image,
 * quantized and scored the way Material You picks wallpaper colors.
 */
object ColorExtraction {

    /** Score's answer when an image has no usable color (Google Blue) */
    private const val NO_COLOR = 0

    /**
     * Round 34: the file is read once (Round 33's import rules: at most 64 MB, ImageDecoder first on
     * Android 9+ for HEIC / AVIF, every result checked), then decoded small.
     */
    fun extract(context: Context, uri: Uri, maxColors: Int = 5): List<Int> {
        val bytes = context.contentResolver.openInputStream(uri)?.use {
            SkinImages.readLimited(it, 64 * 1024 * 1024, SkinImportException(io.nekohasekai.sagernet.R.string.skin_image_error_too_big))
        } ?: throw IllegalStateException("unreadable image")
        var decoded: Bitmap? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decoded = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    var sample = 1
                    while (info.size.width / (sample * 2) >= 128 && info.size.height / (sample * 2) >= 128) sample *= 2
                    if (sample > 1) decoder.setTargetSampleSize(sample)
                }
            } catch (_: Exception) {
                null
            }
        }
        if (decoded == null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("unreadable image")
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 128 && bounds.outHeight / (sample * 2) >= 128) sample *= 2
            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: throw IllegalStateException("unreadable image")
        }
        val source = decoded ?: throw IllegalStateException("unreadable image")
        val bitmap = if (source.width > 256 || source.height > 256) {
            val scale = 256f / maxOf(source.width, source.height)
            Bitmap.createScaledBitmap(
                source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true
            ).also { if (it !== source) source.recycle() }
        } else source
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        bitmap.recycle()
        return fromPixels(pixels, maxColors)
    }

    /**
     * Round 33: the seed colors of already decoded pixels (QuantizerCelebi + Score).
     * Round 34: an image without usable color (grey scale, Score fell back to Google Blue) gives a
     * neutral grey of its own lightness; fewer candidates than asked are filled with lighter / darker
     * tones of the first one, so the panel always offers [maxColors].
     */
    @SuppressLint("RestrictedApi")
    fun fromPixels(pixels: IntArray, maxColors: Int): List<Int> {
        if (pixels.isEmpty()) return emptyList()
        val quantized = QuantizerCelebi.quantize(pixels, 128)
        val scored = Score.score(quantized, maxColors, NO_COLOR, true).filter { it != NO_COLOR }.distinct()
        val result = ArrayList<Int>(maxColors)
        if (scored.isEmpty()) {
            var tone = 0.0
            for (pixel in pixels) tone += Hct.fromInt(pixel or 0xFF000000.toInt()).tone
            tone /= pixels.size
            // a touch of blue grey, so a neutral palette still has some color (chroma 6)
            result.add(Hct.from(250.0, 6.0, tone.coerceIn(35.0, 65.0)).toInt())
        } else {
            result.addAll(scored.take(maxColors))
        }
        val first = Hct.fromInt(result[0])
        var step = 1
        while (result.size < maxColors && step <= 6) {
            val tone = first.tone + (if (step % 2 == 1) 15.0 else -15.0) * ((step + 1) / 2)
            if (tone in 15.0..85.0) {
                val color = Hct.from(first.hue, first.chroma, tone).toInt()
                if (color !in result) result.add(color)
            }
            step++
        }
        return result
    }
}
