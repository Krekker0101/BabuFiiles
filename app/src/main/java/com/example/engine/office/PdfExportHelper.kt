package com.example.engine.office

import android.content.Context
import com.example.R
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Basic offline PDF exporter for DOCX/XLSX/PPTX/Text documents using PdfBox-Android + Inter TTF
 * so Cyrillic and Tajik text exports cleanly without network or iText.
 */
object PdfExportHelper {

    suspend fun exportLinesToPdf(
        context: Context,
        title: String,
        lines: List<String>,
        outFile: File
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            PDDocument().use { doc ->
                val font = context.resources.openRawResource(R.font.inter).use { stream ->
                    PDType0Font.load(doc, stream)
                }

                val margin = 48f
                val pageWidth = PDRectangle.A4.width
                val pageHeight = PDRectangle.A4.height
                val maxWidth = pageWidth - margin * 2
                val fontSize = 11f
                val lineHeight = 16f

                val wrappedLines = mutableListOf<String>()
                wrappedLines += title
                wrappedLines += "—".repeat(24)
                for (raw in lines) {
                    val safeRaw = raw.replace('\t', ' ').replace(Regex("[\\p{Cntrl}&&[^\n]]"), " ")
                    if (safeRaw.isBlank()) {
                        wrappedLines += ""
                        continue
                    }
                    var cur = StringBuilder()
                    for (word in safeRaw.split(' ')) {
                        val candidate = if (cur.isEmpty()) word else "$cur $word"
                        val width = runCatching { font.getStringWidth(candidate) / 1000f * fontSize }.getOrDefault(candidate.length * 6f)
                        if (width > maxWidth && cur.isNotEmpty()) {
                            wrappedLines += cur.toString()
                            cur = StringBuilder(word)
                        } else {
                            cur = StringBuilder(candidate)
                        }
                    }
                    if (cur.isNotEmpty()) wrappedLines += cur.toString()
                }

                var page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                var cs = PDPageContentStream(doc, page)
                var y = pageHeight - margin

                cs.beginText()
                cs.setFont(font, fontSize)
                cs.newLineAtOffset(margin, y)

                for (line in wrappedLines) {
                    if (y < margin + lineHeight) {
                        cs.endText()
                        cs.close()
                        page = PDPage(PDRectangle.A4)
                        doc.addPage(page)
                        cs = PDPageContentStream(doc, page)
                        y = pageHeight - margin
                        cs.beginText()
                        cs.setFont(font, fontSize)
                        cs.newLineAtOffset(margin, y)
                    }
                    // Strip characters missing from font gracefully
                    val printable = line.filter { ch ->
                        runCatching { font.getStringWidth(ch.toString()); true }.getOrDefault(false)
                    }
                    cs.showText(printable)
                    cs.newLineAtOffset(0f, -lineHeight)
                    y -= lineHeight
                }

                cs.endText()
                cs.close()
                doc.save(outFile)
            }
        }
    }
}
