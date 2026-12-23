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

    /** an image the user picked: scaled down to [MAX_SIDE], re-encoded; returns its hash */
    fun importPicked(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw SkinImportException(R.string.skin_image_error_read)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw SkinImportException(R.string.skin_image_error_read)
        if (bounds.outWidth.toLong() * bounds.outHeight > MAX_SOURCE_PIXELS) {
            throw SkinImportException(R.string.skin_image_error_too_big)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_SIDE)
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw SkinImportException(R.string.skin_image_error_read)
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) try {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        } else 0
        return store(fit(decoded, rotation))
    }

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
        val matrix = Matrix().apply {
            if (scale != 1f) postScale(scale, scale)
            if (rotation != 0) postRotate(rotation.toFloat())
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

    /** [bitmap] scaled to cover [width] x [height] (center crop), for drawing */
    fun coverMatrix(bitmap: Bitmap, width: Float, height: Float): Matrix {
        val scale = max(width / bitmap.width, height / bitmap.height)
        return Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                ((width - bitmap.width * scale) / 2f).roundToInt().toFloat(),
                ((height - bitmap.height * scale) / 2f).roundToInt().toFloat(),
            )
        }
    }

    // ------------------------------------------------------------------ cleanup

    /** deletes the images neither a user skin nor the current look refers to */
    fun collectGarbage(userSkins: List<Skin>) {
        try {
            val used = userSkins.map { it.backgroundImage }.toMutableSet()
            used.add(DataStore.uiBackgroundImage)
            dir.listFiles()?.forEach { file ->
                val hash = file.name.substringBefore('.')
                if (file.name.endsWith(".tmp") || (isHash(hash) && hash !in used)) file.delete()
            }
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    /** reads an entry of a package, failing with [tooLarge] past [limit] bytes */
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
