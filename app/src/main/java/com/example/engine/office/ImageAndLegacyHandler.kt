package com.example.engine.office

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.example.domain.model.DocFormat
import com.example.engine.common.FormatHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ImageDocState(
    val sourceFile: File,
    val displayName: String,
    val workingBitmapPath: String,
    val rotationDegrees: Int = 0,
    val cropLeftNorm: Float = 0f,
    val cropTopNorm: Float = 0f,
    val cropRightNorm: Float = 1f,
    val cropBottomNorm: Float = 1f
)

sealed interface ImageEditAction {
    data object Rotate90 : ImageEditAction
    data class SetCrop(val left: Float, val top: Float, val right: Float, val bottom: Float) : ImageEditAction
    data object ResetCrop : ImageEditAction
}

class ImageFormatHandler : FormatHandler<ImageDocState, ImageEditAction> {
    override suspend fun open(sourceFile: File, displayName: String): Result<ImageDocState> = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid or corrupted image" }
            ImageDocState(
                sourceFile = sourceFile,
                displayName = displayName,
                workingBitmapPath = sourceFile.absolutePath
            )
        }
    }

    override fun render(state: ImageDocState): String = "${state.displayName} (${state.rotationDegrees}°)"

    override fun edit(state: ImageDocState, action: ImageEditAction): ImageDocState = when (action) {
        is ImageEditAction.Rotate90 -> state.copy(rotationDegrees = (state.rotationDegrees + 90) % 360)
        is ImageEditAction.SetCrop -> state.copy(
            cropLeftNorm = action.left.coerceIn(0f, 0.9f),
            cropTopNorm = action.top.coerceIn(0f, 0.9f),
            cropRightNorm = action.right.coerceIn(action.left + 0.05f, 1f),
            cropBottomNorm = action.bottom.coerceIn(action.top + 0.05f, 1f)
        )
        is ImageEditAction.ResetCrop -> state.copy(
            cropLeftNorm = 0f, cropTopNorm = 0f, cropRightNorm = 1f, cropBottomNorm = 1f
        )
    }

    override suspend fun save(state: ImageDocState, tempOutFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(state.sourceFile.absolutePath, bounds)
            while (bounds.outWidth / opts.inSampleSize > 2200 || bounds.outHeight / opts.inSampleSize > 2200) {
                opts.inSampleSize *= 2
            }
            var bmp = BitmapFactory.decodeFile(state.sourceFile.absolutePath, opts)
                ?: throw IllegalStateException("Cannot decode image")

            if (state.rotationDegrees != 0) {
                val m = Matrix().apply { postRotate(state.rotationDegrees.toFloat()) }
                val rot = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rot !== bmp) bmp.recycle()
                bmp = rot
            }

            val x = (state.cropLeftNorm * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val y = (state.cropTopNorm * bmp.height).toInt().coerceIn(0, bmp.height - 1)
            val w = ((state.cropRightNorm - state.cropLeftNorm) * bmp.width).toInt().coerceIn(1, bmp.width - x)
            val h = ((state.cropBottomNorm - state.cropTopNorm) * bmp.height).toInt().coerceIn(1, bmp.height - y)
            if (x > 0 || y > 0 || w < bmp.width || h < bmp.height) {
                val cropped = Bitmap.createBitmap(bmp, x, y, w, h)
                if (cropped !== bmp) bmp.recycle()
                bmp = cropped
            }

            val isPng = state.displayName.lowercase().endsWith(".png")
            val fmt = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            FileOutputStream(tempOutFile).use { fos ->
                bmp.compress(fmt, 88, fos)
                fos.flush()
            }
            bmp.recycle()
        }
    }
}

/**
 * Best-effort offline readable text preview for legacy binary DOC/XLS/PPT files.
 */
object LegacyOfficeReader {
    suspend fun extractReadablePreview(file: File, format: DocFormat): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.length() > 0) { "Empty legacy file" }
            require(file.length() <= 20L * 1024L * 1024L) { "Legacy file too large" }
            val bytes = file.readBytes()
            val chunks = mutableListOf<String>()
            val sb = StringBuilder()
            var i = 0
            while (i + 1 < bytes.size) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt() and 0xFF
                val ch = ((hi shl 8) or lo).toChar()
                val isReadable = (ch in ' '..'~') || (ch in '\u0400'..'\u04FF') || ch == '\n'
                if (isReadable) {
                    sb.append(ch)
                    i += 2
                } else {
                    if (sb.length >= 6) {
                        val s = sb.toString().trim()
                        if (s.any { it.isLetterOrDigit() }) chunks += s
                    }
                    sb.clear()
                    i += 1
                }
            }
            if (chunks.isEmpty()) {
                "Binary ${format.shortLabel} document (${file.length() / 1024} KB). Open in an external Office viewer for full rendering."
            } else {
                chunks.distinct().take(120).joinToString("\n\n")
            }
        }
    }
}
