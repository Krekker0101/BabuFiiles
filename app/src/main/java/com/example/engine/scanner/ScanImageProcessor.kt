package com.example.engine.scanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.NormalizedQuad
import com.example.domain.model.ScanFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Offline perspective warp, rotation, and photocopy filters (Color, Grayscale, B&W Copy, Enhance Text).
 */
object ScanImageProcessor {

    suspend fun processScanToFile(
        rawImageFile: File,
        outFile: File,
        quad: NormalizedQuad,
        rotationDegrees: Int,
        filter: ScanFilter,
        jpegQuality: Int = 82
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val src = decodeBoundedBitmap(rawImageFile, maxDim = 1800)
                ?: throw IllegalStateException("Cannot decode captured image")

            val warped = warpPerspective(src, quad)
            if (warped !== src) src.recycle()

            val rotated = if (rotationDegrees % 360 != 0) {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val r = Bitmap.createBitmap(warped, 0, 0, warped.width, warped.height, m, true)
                if (r !== warped) warped.recycle()
                r
            } else {
                warped
            }

            val filtered = applyFilter(rotated, filter)
            if (filtered !== rotated) rotated.recycle()

            FileOutputStream(outFile).use { fos ->
                filtered.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(70, 95), fos)
                fos.flush()
            }
            filtered.recycle()
        }
    }

    fun decodeBoundedBitmap(file: File, maxDim: Int = 1600): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    fun warpPerspective(src: Bitmap, quad: NormalizedQuad): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()

        val tlX = quad.topLeft.x * w
        val tlY = quad.topLeft.y * h
        val trX = quad.topRight.x * w
        val trY = quad.topRight.y * h
        val brX = quad.bottomRight.x * w
        val brY = quad.bottomRight.y * h
        val blX = quad.bottomLeft.x * w
        val blY = quad.bottomLeft.y * h

        val topW = hypot((trX - tlX).toDouble(), (trY - tlY).toDouble())
        val botW = hypot((brX - blX).toDouble(), (brY - blY).toDouble())
        val leftH = hypot((blX - tlX).toDouble(), (blY - tlY).toDouble())
        val rightH = hypot((brX - trX).toDouble(), (brY - trY).toDouble())

        val dstW = max(topW, botW).toInt().coerceIn(200, 1650)
        val dstH = max(leftH, rightH).toInt().coerceIn(200, 2200)

        val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val dstPts = floatArrayOf(0f, 0f, dstW.toFloat(), 0f, dstW.toFloat(), dstH.toFloat(), 0f, dstH.toFloat())

        val matrix = Matrix()
        val ok = matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        if (!ok) return src.copy(Bitmap.Config.ARGB_8888, false)

        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    fun applyFilter(src: Bitmap, filter: ScanFilter): Bitmap {
        return when (filter) {
            ScanFilter.COLOR -> src
            ScanFilter.GRAYSCALE -> applyColorMatrix(src, ColorMatrix().apply { setSaturation(0f) })
            ScanFilter.BW_COPY -> applyAdaptiveThresholdBw(src)
            ScanFilter.ENHANCE_TEXT -> applyTextAndShadowEnhance(src)
        }
    }

    private fun applyColorMatrix(src: Bitmap, cm: ColorMatrix): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    /**
     * Bradley-Roth integral image adaptive thresholding: removes uneven lighting & shadows
     * cleanly offline to produce a crisp black-and-white photocopy look.
     */
    private fun applyAdaptiveThresholdBw(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val gray = IntArray(w * h)
        val integral = LongArray(w * h)

        for (y in 0 until h) {
            var rowSum = 0L
            for (x in 0 until w) {
                val idx = y * w + x
                val p = pixels[idx]
                val lum = (77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)) shr 8
                gray[idx] = lum
                rowSum += lum
                integral[idx] = if (y == 0) rowSum else integral[(y - 1) * w + x] + rowSum
            }
        }

        val radius = max(12, min(w, h) / 24)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[y2 * w + x2] -
                    (if (y1 > 0) integral[(y1 - 1) * w + x2] else 0L) -
                    (if (x1 > 0) integral[y2 * w + (x1 - 1)] else 0L) +
                    (if (y1 > 0 && x1 > 0) integral[(y1 - 1) * w + (x1 - 1)] else 0L)

                val idx = y * w + x
                // 13% darker than local window mean => ink, otherwise pure paper white
                out[idx] = if (gray[idx] * count * 100L < sum * 87L) 0xFF141414.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Lifts paper background shadows to bright white while boosting contrast on colored/dark ink.
     */
    private fun applyTextAndShadowEnhance(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val lum = IntArray(w * h)
        val integral = LongArray(w * h)
        for (y in 0 until h) {
            var rowSum = 0L
            for (x in 0 until w) {
                val idx = y * w + x
                val p = pixels[idx]
                val l = (77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)) shr 8
                lum[idx] = l
                rowSum += l
                integral[idx] = if (y == 0) rowSum else integral[(y - 1) * w + x] + rowSum
            }
        }

        val radius = max(16, min(w, h) / 18)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[y2 * w + x2] -
                    (if (y1 > 0) integral[(y1 - 1) * w + x2] else 0L) -
                    (if (x1 > 0) integral[y2 * w + (x1 - 1)] else 0L) +
                    (if (y1 > 0 && x1 > 0) integral[(y1 - 1) * w + (x1 - 1)] else 0L)
                val localMean = (sum / count).toFloat().coerceAtLeast(30f)

                val idx = y * w + x
                val p = pixels[idx]
                // Normalize illumination against local background paper brightness
                val gain = (245f / localMean).coerceIn(0.9f, 2.2f)
                val r = (((p shr 16) and 0xFF) * gain).toInt()
                val g = (((p shr 8) and 0xFF) * gain).toInt()
                val b = ((p and 0xFF) * gain).toInt()

                // Slight S-curve contrast boost
                val cr = ((r - 128) * 1.25f + 128f).toInt().coerceIn(0, 255)
                val cg = ((g - 128) * 1.25f + 128f).toInt().coerceIn(0, 255)
                val cb = ((b - 128) * 1.25f + 128f).toInt().coerceIn(0, 255)
                out[idx] = (0xFF shl 24) or (cr shl 16) or (cg shl 8) or cb
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
