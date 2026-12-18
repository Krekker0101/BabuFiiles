package com.example.engine.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.R
import com.example.domain.model.ScannerPageSize
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

sealed interface PdfAnnotationDraft {
    val pageIndex: Int

    data class Highlight(
        override val pageIndex: Int,
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float,
        val argb: Int = 0x55FFEB3B
    ) : PdfAnnotationDraft

    data class InkStroke(
        override val pageIndex: Int,
        val pointsNorm: List<Pair<Float, Float>>,
        val argb: Int = 0xFFD32F2F.toInt(),
        val strokeWidthNorm: Float = 0.005f
    ) : PdfAnnotationDraft

    data class TextNote(
        override val pageIndex: Int,
        val xNorm: Float,
        val yNorm: Float,
        val text: String,
        val argb: Int = 0xFF1B4965.toInt(),
        val fontSizePt: Float = 14f
    ) : PdfAnnotationDraft

    data class SignatureImage(
        override val pageIndex: Int,
        val pngBytes: ByteArray,
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float
    ) : PdfAnnotationDraft

    data class Stamp(
        override val pageIndex: Int,
        val xNorm: Float,
        val yNorm: Float,
        val label: String,
        val argb: Int = 0xFFC62828.toInt()
    ) : PdfAnnotationDraft
}

data class PdfSearchHit(
    val pageIndex: Int,
    val snippet: String
)

object PdfEngine {

    fun validatePdf(file: File): Boolean {
        if (!file.exists() || file.length() < 8) return false
        return runCatching {
            val header = ByteArray(5)
            file.inputStream().use { it.read(header) }
            String(header) == "%PDF-"
        }.getOrDefault(false)
    }

    suspend fun getPageCount(file: File): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }
    }

    suspend fun renderPageBitmap(
        file: File,
        pageIndex: Int,
        targetWidthPx: Int = 1280
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    require(pageIndex in 0 until renderer.pageCount) { "Invalid page index" }
                    renderer.openPage(pageIndex).use { page ->
                        val scale = targetWidthPx.toFloat() / page.width.coerceAtLeast(1)
                        val w = (page.width * scale).toInt().coerceIn(64, 2048)
                        val h = (page.height * scale).toInt().coerceIn(64, 2800)
                        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    }
                }
            }
        }
    }

    suspend fun searchText(file: File, query: String): Result<List<PdfSearchHit>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = query.trim()
            if (q.isEmpty()) return@runCatching emptyList()
            val hits = mutableListOf<PdfSearchHit>()
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val stripper = PDFTextStripper()
                for (i in 1..doc.numberOfPages) {
                    stripper.startPage = i
                    stripper.endPage = i
                    val text = stripper.getText(doc) ?: ""
                    val idx = text.indexOf(q, ignoreCase = true)
                    if (idx >= 0) {
                        val start = (idx - 28).coerceAtLeast(0)
                        val end = (idx + q.length + 40).coerceAtMost(text.length)
                        val snippet = text.substring(start, end).replace('\n', ' ').trim()
                        hits += PdfSearchHit(pageIndex = i - 1, snippet = snippet)
                    }
                }
            }
            hits
        }
    }

    suspend fun createBlankPdf(outFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.save(outFile)
            }
        }
    }

    /**
     * Applies annotations permanently into PDF pages using PdfBox-Android (Apache 2.0),
     * loading bundled Inter font so Cyrillic & Tajik Unicode text/stamps render cleanly.
     */
    suspend fun applyAnnotations(
        context: Context,
        sourceFile: File,
        outFile: File,
        annotations: List<PdfAnnotationDraft>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            PDDocument.load(sourceFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val font = runCatching {
                    context.resources.openRawResource(R.font.inter).use { stream ->
                        PDType0Font.load(doc, stream)
                    }
                }.getOrNull()

                val grouped = annotations.groupBy { it.pageIndex }
                for ((pageIdx, pageAnnots) in grouped) {
                    if (pageIdx !in 0 until doc.numberOfPages) continue
                    val page = doc.getPage(pageIdx)
                    val box = page.cropBox ?: page.mediaBox
                    val pw = box.width
                    val ph = box.height

                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        for (annot in pageAnnots) {
                            when (annot) {
                                is PdfAnnotationDraft.Highlight -> {
                                    val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.35f }
                                    cs.saveGraphicsState()
                                    cs.setGraphicsStateParameters(gs)
                                    val r = Color.red(annot.argb)
                                    val g = Color.green(annot.argb)
                                    val b = Color.blue(annot.argb)
                                    cs.setNonStrokingColor(r, g, b)
                                    val x = box.lowerLeftX + annot.leftNorm * pw
                                    val w = (annot.rightNorm - annot.leftNorm) * pw
                                    val y = box.lowerLeftY + (1f - annot.bottomNorm) * ph
                                    val h = (annot.bottomNorm - annot.topNorm) * ph
                                    cs.addRect(x, y, w, h)
                                    cs.fill()
                                    cs.restoreGraphicsState()
                                }

                                is PdfAnnotationDraft.InkStroke -> {
                                    if (annot.pointsNorm.size >= 2) {
                                        cs.saveGraphicsState()
                                        cs.setStrokingColor(
                                            Color.red(annot.argb),
                                            Color.green(annot.argb),
                                            Color.blue(annot.argb)
                                        )
                                        cs.setLineWidth((annot.strokeWidthNorm * pw).coerceAtLeast(1.2f))
                                        val first = annot.pointsNorm.first()
                                        cs.moveTo(box.lowerLeftX + first.first * pw, box.lowerLeftY + (1f - first.second) * ph)
                                        for (pt in annot.pointsNorm.drop(1)) {
                                            cs.lineTo(box.lowerLeftX + pt.first * pw, box.lowerLeftY + (1f - pt.second) * ph)
                                        }
                                        cs.stroke()
                                        cs.restoreGraphicsState()
                                    }
                                }

                                is PdfAnnotationDraft.TextNote -> {
                                    if (font != null) {
                                        cs.saveGraphicsState()
                                        cs.setNonStrokingColor(
                                            Color.red(annot.argb),
                                            Color.green(annot.argb),
                                            Color.blue(annot.argb)
                                        )
                                        cs.beginText()
                                        cs.setFont(font, annot.fontSizePt)
                                        cs.newLineAtOffset(
                                            box.lowerLeftX + annot.xNorm * pw,
                                            box.lowerLeftY + (1f - annot.yNorm) * ph
                                        )
                                        val safeText = annot.text.replace("\n", " ")
                                        cs.showText(safeText)
                                        cs.endText()
                                        cs.restoreGraphicsState()
                                    }
                                }

                                is PdfAnnotationDraft.SignatureImage -> {
                                    val bmp = BitmapFactory.decodeByteArray(annot.pngBytes, 0, annot.pngBytes.size)
                                    if (bmp != null) {
                                        val pdImage = LosslessFactory.createFromImage(doc, bmp)
                                        val x = box.lowerLeftX + annot.leftNorm * pw
                                        val w = (annot.rightNorm - annot.leftNorm) * pw
                                        val y = box.lowerLeftY + (1f - annot.bottomNorm) * ph
                                        val h = (annot.bottomNorm - annot.topNorm) * ph
                                        cs.drawImage(pdImage, x, y, w, h)
                                        bmp.recycle()
                                    }
                                }

                                is PdfAnnotationDraft.Stamp -> {
                                    val bmp = renderStampBitmap(annot.label, annot.argb)
                                    val pdImage = LosslessFactory.createFromImage(doc, bmp)
                                    val stampW = pw * 0.28f
                                    val stampH = stampW * (bmp.height.toFloat() / bmp.width.toFloat())
                                    val x = (box.lowerLeftX + annot.xNorm * pw - stampW / 2f).coerceIn(box.lowerLeftX, box.upperRightX - stampW)
                                    val y = (box.lowerLeftY + (1f - annot.yNorm) * ph - stampH / 2f).coerceIn(box.lowerLeftY, box.upperRightY - stampH)
                                    cs.drawImage(pdImage, x, y, stampW, stampH)
                                    bmp.recycle()
                                }
                            }
                        }
                    }
                }
                doc.save(outFile)
            }
        }
    }

    private fun renderStampBitmap(label: String, argb: Int): Bitmap {
        val w = 360
        val h = 110
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb
            textSize = 34f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        canvas.drawRoundRect(8f, 8f, w - 8f, h - 8f, 16f, 16f, borderPaint)
        val yPos = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label.uppercase(), w / 2f, yPos, textPaint)
        return bmp
    }

    suspend fun rotatePage(sourceFile: File, outFile: File, pageIndex: Int, deltaDegrees: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                PDDocument.load(sourceFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    val page = doc.getPage(pageIndex)
                    page.rotation = (page.rotation + deltaDegrees + 360) % 360
                    doc.save(outFile)
                }
            }
        }

    suspend fun deletePage(sourceFile: File, outFile: File, pageIndex: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                PDDocument.load(sourceFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    require(doc.numberOfPages > 1) { "Cannot delete the last remaining page" }
                    doc.removePage(pageIndex)
                    doc.save(outFile)
                }
            }
        }

    suspend fun reorderPages(sourceFile: File, outFile: File, newOrder: List<Int>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                PDDocument.load(sourceFile, MemoryUsageSetting.setupTempFileOnly()).use { src ->
                    val imported = newOrder.map { idx -> src.getPage(idx) }
                    PDDocument().use { dst ->
                        for (page in imported) {
                            dst.importPage(page)
                        }
                        dst.save(outFile)
                    }
                }
            }
        }

    suspend fun mergePdfs(firstFile: File, secondFile: File, outFile: File): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val merger = PDFMergerUtility()
                merger.addSource(firstFile)
                merger.addSource(secondFile)
                merger.destinationFileName = outFile.absolutePath
                merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
            }
        }

    suspend fun splitPdfRange(sourceFile: File, outFile: File, startPage0: Int, endPage0: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                PDDocument.load(sourceFile, MemoryUsageSetting.setupTempFileOnly()).use { src ->
                    val s = startPage0.coerceIn(0, src.numberOfPages - 1)
                    val e = endPage0.coerceIn(s, src.numberOfPages - 1)
                    PDDocument().use { dst ->
                        for (i in s..e) {
                            dst.importPage(src.getPage(i))
                        }
                        dst.save(outFile)
                    }
                }
            }
        }

    /**
     * Compiles scanned or gallery images into a new PDF or inserts them into an existing PDF
     * (at the end or after a selected page index), compressing with JPEG 70-85% for small file size.
     */
    suspend fun saveImagesToPdf(
        imageFilesAndSizes: List<Pair<File, ScannerPageSize>>,
        outFile: File,
        jpegQuality: Int = 80,
        existingPdfFile: File? = null,
        insertAfterPageIndex: Int? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val quality = jpegQuality.coerceIn(70, 85)
            val doc = if (existingPdfFile != null && existingPdfFile.exists()) {
                PDDocument.load(existingPdfFile, MemoryUsageSetting.setupTempFileOnly())
            } else {
                PDDocument()
            }

            doc.use { pdDoc ->
                val newPages = mutableListOf<PDPage>()
                for ((imgFile, pageSize) in imageFilesAndSizes) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(imgFile.absolutePath, options)
                    val imgW = options.outWidth.coerceAtLeast(1)
                    val imgH = options.outHeight.coerceAtLeast(1)

                    // Downscale if huge so 10-page PDF stays <= 5 MB and 2GB RAM stays safe
                    val maxDim = 1650
                    var sample = 1
                    while (imgW / sample > maxDim || imgH / sample > maxDim) {
                        sample *= 2
                    }
                    val loadOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = BitmapFactory.decodeFile(imgFile.absolutePath, loadOpts)
                        ?: throw IllegalStateException("Cannot decode scanned image")

                    val rect = if (pageSize == ScannerPageSize.AUTO) {
                        val baseW = 595.28f
                        val ratio = bmp.height.toFloat() / bmp.width.toFloat()
                        PDRectangle(baseW, baseW * ratio)
                    } else if (bmp.width > bmp.height && pageSize.widthPt < pageSize.heightPt) {
                        PDRectangle(pageSize.heightPt, pageSize.widthPt)
                    } else {
                        PDRectangle(pageSize.widthPt, pageSize.heightPt)
                    }

                    val page = PDPage(rect)
                    val baos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    bmp.recycle()
                    val jpegBytes = baos.toByteArray()
                    val pdImage = JPEGFactory.createFromByteArray(pdDoc, jpegBytes)

                    pdDoc.addPage(page)
                    PDPageContentStream(pdDoc, page).use { cs ->
                        val scale = minOf(rect.width / pdImage.width, rect.height / pdImage.height)
                        val drawW = pdImage.width * scale
                        val drawH = pdImage.height * scale
                        val x = (rect.width - drawW) / 2f
                        val y = (rect.height - drawH) / 2f
                        cs.drawImage(pdImage, x, y, drawW, drawH)
                    }
                    newPages += page
                }

                // If inserting after a specific page in an existing PDF, reorder pages cleanly
                if (existingPdfFile != null && insertAfterPageIndex != null && insertAfterPageIndex in 0 until (pdDoc.numberOfPages - newPages.size)) {
                    val originalCount = pdDoc.numberOfPages - newPages.size
                    val allPages = (0 until pdDoc.numberOfPages).map { pdDoc.getPage(it) }
                    val reordered = mutableListOf<PDPage>()
                    for (i in 0..insertAfterPageIndex) {
                        reordered += allPages[i]
                    }
                    reordered.addAll(newPages)
                    for (i in (insertAfterPageIndex + 1) until originalCount) {
                        reordered += allPages[i]
                    }
                    val tree = pdDoc.pages
                    for (p in allPages) {
                        tree.remove(p)
                    }
                    for (p in reordered) {
                        tree.add(p)
                    }
                }

                pdDoc.save(outFile)
            }
        }
    }
}
