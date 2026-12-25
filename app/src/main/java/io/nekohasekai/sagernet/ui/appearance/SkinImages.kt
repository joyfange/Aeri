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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import android.media.ExifInterface
import android.os.Build
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Round 32 (皮肤背景图): the background images of skins and of the current look, stored by content
 * (filesDir/skin_images/<hash>.jpg, hash = first 32 hex digits of the SHA-256 of the file) so a skin,
 * the current look and a backup all refer to an image by its hash and one image is stored once.
 *
 * Every image is a JPEG of at most [MAX_BYTES] whose long side is at most [MAX_SIDE]: a picked image
 * is scaled down and re-encoded; a packaged one (.exskin, backup) is checked against both limits and
 * its pixel count before it is decoded and re-encoded (or, from a backup, stored as is when its bytes
 * match its hash).
 */
object SkinImages {

    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_SIDE = 1600
    private const val MAX_PIXELS = MAX_SIDE * MAX_SIDE
    /** a picked image may be large; its bounds are checked before it is decoded scaled down */
    private const val MAX_SOURCE_PIXELS = 100_000_000L

    private val HASH_REGEX = Regex("^[0-9a-f]{32}$")

    private val dir get() = File(app.filesDir, "skin_images")

    fun isHash(hash: String) = HASH_REGEX.matches(hash)

    /** the file of an image; null for anything that is not a hash (never a path from outside) */
    fun fileOf(hash: String): File? = if (isHash(hash)) File(dir, "$hash.jpg") else null

    fun exists(hash: String) = fileOf(hash)?.isFile == true

    fun bytes(hash: String): ByteArray? = fileOf(hash)?.takeIf { it.isFile && it.length() <= MAX_BYTES }?.readBytes()

    // ------------------------------------------------------------------ adding images

    /** the largest picked file read (Round 33) */
    private const val MAX_SOURCE_BYTES = 64 * 1024 * 1024

    /** formats the app can not be sure to decode on every device (the message names the fix) */
    private val UNSUPPORTED_TYPES = setOf("image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence", "image/avif", "image/svg+xml")
    private val COMMON_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif", "image/bmp", "image/x-ms-bmp")

    /**
     * An image the user picked: scaled down to [MAX_SIDE], rotated upright, re-encoded; returns its hash.
     *
     * Round 33: the file is opened once and read whole (at most 64 MB), as cloud galleries and some
     * providers return nothing for a second stream; bounds, decoding and EXIF all read those bytes.
     * Android 9+ decodes with ImageDecoder first (HEIC / HEIF / AVIF / WebP), BitmapFactory after;
     * every decode result is checked, and the failure says whether the format is unsupported, the
     * file could not be read or the image is too large. Failures log the type and bounds, not the Uri.
     */
    fun importPicked(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val type = try {
            resolver.getType(uri)?.lowercase()
        } catch (_: Exception) {
            null
        }
        // round 34: what goes to the log, cleaned (no path or name can reach it)
        val logType = type?.filter { it in 'a'..'z' || it in '0'..'9' || it in "/+.-*" }?.take(40)
        // round 34: a file of known length is read into one array of that size (no second copy as
        // ByteArrayOutputStream.toByteArray made, about 128 MB at the 64 MB limit); out of memory is
        // reported as too big instead of crashing
        val knownLength = try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) {
            -1L
        }
        if (knownLength > MAX_SOURCE_BYTES) throw SkinImportException(R.string.skin_image_error_too_big)
        val bytes = try {
            resolver.openInputStream(uri)?.use {
                if (knownLength > 0) readExactly(it, knownLength.toInt())
                else readLimited(it, MAX_SOURCE_BYTES, SkinImportException(R.string.skin_image_error_too_big))
            }
        } catch (e: SkinImportException) {
            throw e
        } catch (_: OutOfMemoryError) {
            throw SkinImportException(R.string.skin_image_error_too_big)
        } catch (e: Exception) {
            Logs.w("skin image: cannot read, type=$logType: ${e.javaClass.simpleName}")
            null
        }
        if (bytes == null || bytes.isEmpty()) {
            Logs.w("skin image: empty stream, type=$logType")
            throw SkinImportException(R.string.skin_image_error_read)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (_: Exception) {
        }
        val boundsMime = bounds.outMimeType?.lowercase()
        val boundsKnown = bounds.outWidth > 0 && bounds.outHeight > 0
        if (boundsKnown && bounds.outWidth.toLong() * bounds.outHeight > MAX_SOURCE_PIXELS) {
            throw SkinImportException(R.string.skin_image_error_too_big)
        }

        var tooBig = false
        var bitmap: Bitmap? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            bitmap = try {
                decodeWithImageDecoder(bytes) { tooBig = true }
            } catch (e: Exception) {
                if (!tooBig) Logs.w("skin image: ImageDecoder failed, type=$logType bounds=${boundsMime?.filter { it in 'a'..'z' || it in '0'..'9' || it in "/+.-" }?.take(40)} ${bounds.outWidth}x${bounds.outHeight}: ${e.javaClass.simpleName}")
                null
            }
            if (tooBig) throw SkinImportException(R.string.skin_image_error_too_big)
        }
        var rotation = 0
        if (bitmap == null && boundsKnown) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_SIDE)
            }
            bitmap = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (e: OutOfMemoryError) {
                throw SkinImportException(R.string.skin_image_error_too_big)
            } catch (_: Exception) {
                null
            }
            // ImageDecoder applies the EXIF orientation itself; BitmapFactory does not
            if (bitmap != null) rotation = exifRotation(bytes)
        }
        if (bitmap == null) {
            Logs.w("skin image: cannot decode, type=$logType bounds=${boundsMime?.filter { it in 'a'..'z' || it in '0'..'9' || it in "/+.-" }?.take(40)} ${bounds.outWidth}x${bounds.outHeight}")
            val format = type ?: boundsMime
            // round 34: a generic or missing type (image/*, application/octet-stream) is not proof of
            // a wrong format: then only what the bounds read says counts
            val specific = format?.takeIf { it.startsWith("image/") && it != "image/*" }
            val unsupported = specific in UNSUPPORTED_TYPES || boundsMime in UNSUPPORTED_TYPES ||
                (specific != null && specific !in COMMON_TYPES) ||
                (boundsMime != null && boundsMime !in COMMON_TYPES)
            throw SkinImportException(if (unsupported) R.string.skin_image_error_format else R.string.skin_image_error_read)
        }
        return store(fit(bitmap, rotation))
    }

    /** ImageDecoder (Android 9+), software bitmap, sampled down to about [MAX_SIDE]; null when it fails */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(bytes: ByteArray, onTooBig: () -> Unit): Bitmap? {
        val source = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
        return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            if (width <= 0 || height <= 0) throw IllegalStateException("no size")
            if (width.toLong() * height > MAX_SOURCE_PIXELS) {
                onTooBig()
                throw IllegalStateException("too large")
            }
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val sample = sampleSize(width, height, MAX_SIDE)
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }
    }

    private fun exifRotation(bytes: ByteArray): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return 0
        return try {
            when (ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                // round 34: mirrored orientations, as a rotation plus a horizontal flip (fit)
                ExifInterface.ORIENTATION_TRANSPOSE -> 90 + MIRROR
                ExifInterface.ORIENTATION_TRANSVERSE -> 270 + MIRROR
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> MIRROR
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180 + MIRROR
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
    }

    /** added to a rotation: also flip horizontally (after rotating) */
    private const val MIRROR = 1000

    /**
     * An image from a skin package: refused when larger than [MAX_BYTES], when its long side is over
     * [MAX_SIDE] or its pixel count over [MAX_SIDE]², or when it does not decode; re-encoded.
     */
    fun importPackaged(bytes: ByteArray): String {
        checkPackaged(bytes)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw SkinImportException(R.string.skin_image_error_read)
        return store(fit(decoded, 0))
    }

    /** an image from a backup: kept as is when its bytes are the image of [hash] and pass the checks */
    fun restore(hash: String, bytes: ByteArray): Boolean {
        val file = fileOf(hash) ?: return false
        if (file.isFile) return true
        if (hashOf(bytes) != hash) return false
        checkPackaged(bytes)
        write(file, bytes)
        return true
    }

    private fun checkPackaged(bytes: ByteArray) {
        if (bytes.size > MAX_BYTES) throw SkinImportException(R.string.skin_image_error_large, MAX_BYTES / 1024 / 1024)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) throw SkinImportException(R.string.skin_image_error_read)
        if (max(w, h) > MAX_SIDE || w.toLong() * h > MAX_PIXELS) {
            throw SkinImportException(R.string.skin_image_error_side, MAX_SIDE)
        }
    }

    private fun sampleSize(width: Int, height: Int, target: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= target) sample *= 2
        return sample
    }

    /** rotated upright and scaled so that the long side is at most [MAX_SIDE], on an opaque base */
    private fun fit(source: Bitmap, rotation: Int): Bitmap {
        val longSide = max(source.width, source.height)
        val scale = if (longSide > MAX_SIDE) MAX_SIDE.toFloat() / longSide else 1f
        val mirror = rotation >= MIRROR
        val degrees = rotation % MIRROR
        val matrix = Matrix().apply {
            if (scale != 1f) postScale(scale, scale)
            if (degrees != 0) postRotate(degrees.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val transformed = if (matrix.isIdentity) source else {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
                if (it != source) source.recycle()
            }
        }
        if (!transformed.hasAlpha()) return transformed
        // JPEG has no alpha: flatten transparent images on black
        val opaque = Bitmap.createBitmap(transformed.width, transformed.height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply {
            drawColor(Color.BLACK)
            drawBitmap(transformed, 0f, 0f, null)
        }
        transformed.recycle()
        return opaque
    }

    /** encodes [bitmap] as a JPEG of at most [MAX_BYTES] and stores it; returns its hash */
    private fun store(bitmap: Bitmap): String {
        try {
            var quality = 90
            var bytes: ByteArray
            while (true) {
                bytes = ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    out.toByteArray()
                }
                if (bytes.size <= MAX_BYTES || quality <= 50) break
                quality -= 10
            }
            if (bytes.size > MAX_BYTES) throw SkinImportException(R.string.skin_image_error_large, MAX_BYTES / 1024 / 1024)
            val hash = hashOf(bytes)
            val file = fileOf(hash)!!
            if (!file.isFile) write(file, bytes)
            return hash
        } finally {
            bitmap.recycle()
        }
    }

    private fun write(file: File, bytes: ByteArray) {
        dir.mkdirs()
        val temp = File(dir, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            file.writeBytes(bytes)
            temp.delete()
        }
    }

    private fun hashOf(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(32)

    // ------------------------------------------------------------------ reading images

    private val thumbnails = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    @Volatile
    private var backgroundHash: String? = null
    @Volatile
    private var background: Bitmap? = null

    /** a small copy of an image for previews (long side around [maxSide]), cached */
    fun thumbnail(hash: String, maxSide: Int = 480): Bitmap? {
        val key = "$hash/$maxSide"
        thumbnails.get(key)?.let { return it }
        val bitmap = decode(hash, maxSide) ?: return null
        thumbnails.put(key, bitmap)
        return bitmap
    }

    /** round 46: lets the decoded background go (the wallpaper was removed or changed) */
    fun releaseBackground() {
        background = null
        backgroundHash = null
    }

    /** the image of the current look's background, decoded once */
    fun backgroundBitmap(hash: String): Bitmap? {
        if (backgroundHash == hash) background?.let { return it }
        val bitmap = decode(hash, MAX_SIDE) ?: return null
        background = bitmap
        backgroundHash = hash
        return bitmap
    }

    private fun decode(hash: String, maxSide: Int): Bitmap? {
        val file = fileOf(hash)?.takeIf { it.isFile } ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.path, options)
        } catch (e: Throwable) {
            Logs.w(e)
            null
        }
    }

    /**
     * [bitmap] scaled to cover [width] x [height]; Round 33: cropped around the focus point
     * ([focusX], [focusY] in percent of the image, 50/50 = center crop), for drawing
     */
    fun coverMatrix(bitmap: Bitmap, width: Float, height: Float, focusX: Int = 50, focusY: Int = 50): Matrix {
        val scale = max(width / bitmap.width, height / bitmap.height)
        val fx = focusX.coerceIn(0, 100) / 100f
        val fy = focusY.coerceIn(0, 100) / 100f
        return Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                ((width - bitmap.width * scale) * fx).roundToInt().toFloat(),
                ((height - bitmap.height * scale) * fy).roundToInt().toFloat(),
            )
        }
    }

    /** Round 33: what the match panel proposes from an image */
    class Analysis(val colors: List<Int>, val luminance: Double) {
        /**
         * Round 34: mean relative luminance 0.2 (about L* 52, grey #7C) and up counts as a bright
         * image; 0.5 (grey #BC) left most daylight photos "dark"
         */
        val bright get() = luminance >= BRIGHT_LUMINANCE
    }

    const val BRIGHT_LUMINANCE = 0.2

    /** 完整方案: a color with almost no hue (HCT chroma under 10), from a grey / black-and-white image */
    @android.annotation.SuppressLint("RestrictedApi")
    fun isNeutral(color: Int) = com.google.android.material.color.utilities.Hct.fromInt(color).chroma < 10.0

    /**
     * A color taken from an image as a seed (round 36, 完整方案):
     * - a grey pick stays as it is (its hue is noise: raising its chroma turned grey images blue)
     * - otherwise colorfulness is kept between 36 and 60 (HCT chroma) and the tone between 40 and 70
     * - the brown / mustard / olive zone (hue 40-100) is left: hues under 70 move to 30 (a warm
     *   coral), the others to 130 (a fresh green), at tone 60 or more, so the scheme never turns dirty
     */
    @android.annotation.SuppressLint("RestrictedApi")
    fun cleanSeed(color: Int): Int {
        val hct = com.google.android.material.color.utilities.Hct.fromInt(color)
        if (hct.chroma < 10.0) return color
        var hue = hct.hue
        val chroma = hct.chroma.coerceIn(36.0, 60.0)
        var tone = hct.tone.coerceIn(40.0, 70.0)
        if (hue in 40.0..100.0) {
            hue = if (hue < 70.0) 30.0 else 130.0
            tone = tone.coerceAtLeast(60.0)
        }
        return com.google.android.material.color.utilities.Hct.from(hue, chroma, tone).toInt()
    }

    /** the seed color candidates (best first) and the mean relative luminance of an image */
    fun analyze(hash: String): Analysis? {
        val bitmap = decode(hash, 256) ?: return null
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            var sum = 0.0
            for (pixel in pixels) sum += androidx.core.graphics.ColorUtils.calculateLuminance(pixel or 0xFF000000.toInt())
            Analysis(ColorExtraction.fromPixels(pixels, 3).map { cleanSeed(it) }.distinct(), if (pixels.isEmpty()) 0.5 else sum / pixels.size)
        } catch (e: Exception) {
            Logs.w(e)
            null
        } finally {
            bitmap.recycle()
        }
    }

    // ------------------------------------------------------------------ cleanup

    /** deletes the images neither a user skin nor the current look refers to */
    fun collectGarbage(userSkins: List<Skin>) {
        try {
            val used = userSkins.map { it.backgroundImage }.toMutableSet()
            used.add(DataStore.uiBackgroundImage)
            used.addAll(Wallpaper.keptImages()) // round 42: the 个性背景 gallery
            dir.listFiles()?.forEach { file ->
                val hash = file.name.substringBefore('.')
                if (file.name.endsWith(".tmp") || (isHash(hash) && hash !in used)) file.delete()
            }
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    /** reads an entry of a package, failing with [tooLarge] past [limit] bytes */
    /** [length] bytes (a provider that sends fewer gives what it sent; more is cut off) */
    private fun readExactly(input: java.io.InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == length) bytes else bytes.copyOf(offset)
    }

    fun readLimited(input: java.io.InputStream, limit: Int, tooLarge: SkinImportException): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > limit) throw tooLarge
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }
}
