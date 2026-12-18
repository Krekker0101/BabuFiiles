package com.example

import com.example.domain.model.DocFormat
import com.example.domain.model.ScannerPageSize
import com.example.engine.archive.ArchiveEngine
import com.example.engine.archive.PasswordRequiredException
import com.example.engine.archive.SecurityBlockedException
import com.example.engine.common.BatchRenameEngine
import com.example.engine.office.*
import com.example.engine.scanner.DocumentDetector
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocBoxEnginesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `zip slip traversal paths are strictly blocked`() {
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.validateSafeRelativePath("../evil.txt")
        }
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.validateSafeRelativePath("folder/../../etc/passwd")
        }
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.validateSafeRelativePath("/absolute/root.txt")
        }
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.validateSafeRelativePath("C:\\windows\\system32\\cmd.exe")
        }
        assertEquals("docs/отчёт.txt", ArchiveEngine.validateSafeRelativePath("docs\\отчёт.txt"))
    }

    @Test
    fun `zip bomb limits block oversized or high-ratio entries`() {
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.checkZipBombLimits(
                entryCount = 1,
                totalDeclaredBytes = 1024L,
                entryCompressed = 2000L,
                entryUncompressed = 500_000_000L
            )
        }
        assertThrows(SecurityBlockedException::class.java) {
            ArchiveEngine.checkZipBombLimits(
                entryCount = 1,
                totalDeclaredBytes = 10_000_000L,
                entryCompressed = 2048L,
                entryUncompressed = 2_000_000L // ~976x ratio
            )
        }
    }

    @Test
    fun `aes encrypted zip with cyrillic filenames extracts safely`() = runBlocking {
        val srcFile = tmp.newFile("документ_тест.txt").apply {
            writeText("Привет Тоҷикистон", StandardCharsets.UTF_8)
        }
        val zipOut = tmp.newFile("protected.zip")
        zipOut.delete()
        val zf = ZipFile(zipOut).apply {
            charset = StandardCharsets.UTF_8
            setPassword("secret123".toCharArray())
        }
        val params = ZipParameters().apply {
            fileNameInZip = "папка/документ_тест.txt"
            isEncryptFiles = true
            encryptionMethod = EncryptionMethod.AES
            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
        }
        zf.addFile(srcFile, params)

        val destDir = tmp.newFolder("out")
        val wrongRes = ArchiveEngine.extractToLocalDir(zipOut, DocFormat.ZIP, destDir, null, null)
        assertTrue(wrongRes.isFailure)
        assertTrue(wrongRes.exceptionOrNull() is PasswordRequiredException)

        val okRes = ArchiveEngine.extractToLocalDir(zipOut, DocFormat.ZIP, destDir, null, "secret123")
        assertTrue(okRes.isSuccess)
        val extracted = File(destDir, "папка/документ_тест.txt")
        assertTrue(extracted.exists())
        assertEquals("Привет Тоҷикистон", extracted.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun `docx handler edits text and styles while preserving untouched media`() = runBlocking {
        val docxFile = tmp.newFile("sample.docx")
        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Hello DocBox</w:t></w:r></w:p>
                <w:sectPr/>
              </w:body>
            </w:document>""".trimIndent()
        val fakeImageBytes = byteArrayOf(1, 2, 3, 4, 5, 6)

        ZipOutputStream(FileOutputStream(docxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(docXml.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("word/media/image1.png"))
            zos.write(fakeImageBytes)
            zos.closeEntry()
        }

        val handler = DocxFormatHandler()
        var state = handler.open(docxFile, "sample.docx").getOrThrow()
        assertEquals("Hello DocBox", state.blocks.first().text)
        val id = state.blocks.first().id
        state = handler.edit(state, DocxEditAction.UpdateText(id, "Новый заголовок"))
        state = handler.edit(state, DocxEditAction.ToggleBold(id))
        state = handler.edit(state, DocxEditAction.ToggleHeading(id))

        val saved = tmp.newFile("saved.docx")
        handler.save(state, saved).getOrThrow()

        val reopened = handler.open(saved, "saved.docx").getOrThrow()
        assertEquals("Новый заголовок", reopened.blocks.first().text)
        assertTrue(reopened.blocks.first().isBold)
        assertTrue(reopened.blocks.first().isHeading)
        // Untouched image entry preserved byte-for-byte
        java.util.zip.ZipFile(saved).use { z ->
            val imgBytes = XmlSafeHelper.readZipEntryBytes(z, "word/media/image1.png")
            assertArrayEquals(fakeImageBytes, imgBytes)
        }
    }

    @Test
    fun `xlsx handler edits cells adds rows and recalculates simple formulas`() = runBlocking {
        val xlsxFile = tmp.newFile("budget.xlsx")
        val wbXml = """<?xml version="1.0" encoding="UTF-8"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets>
            </workbook>""".trimIndent()
        val relsXml = """<?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            </Relationships>""".trimIndent()
        val sheetXml = """<?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1"><c r="A1"><v>10</v></c></row>
                <row r="2"><c r="A2"><v>25</v></c></row>
                <row r="3"><c r="A3"><f>SUM(A1:A2)</f><v>35</v></c></row>
              </sheetData>
            </worksheet>""".trimIndent()

        ZipOutputStream(FileOutputStream(xlsxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("xl/workbook.xml")); zos.write(wbXml.toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels")); zos.write(relsXml.toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml")); zos.write(sheetXml.toByteArray()); zos.closeEntry()
        }

        val handler = XlsxFormatHandler()
        var state = handler.open(xlsxFile, "budget.xlsx").getOrThrow()
        state = handler.edit(state, XlsxEditAction.UpdateCell(1, 0, "40")) // A2 = 40
        state = handler.edit(state, XlsxEditAction.UpdateCell(3, 0, "=A1+A2*2")) // A4 = 10 + 80 = 90

        val saved = tmp.newFile("budget_saved.xlsx")
        handler.save(state, saved).getOrThrow()

        val reopened = handler.open(saved, "budget_saved.xlsx").getOrThrow()
        val cells = reopened.sheets.first().cells
        assertEquals("50", cells[2 to 0]?.displayValue)
        assertEquals("SUM(A1:A2)", cells[2 to 0]?.formula)
        assertEquals("90", cells[3 to 0]?.displayValue)
    }

    @Test
    fun `pptx handler edits text and reorders slides`() = runBlocking {
        val pptxFile = tmp.newFile("deck.pptx")
        val presXml = """<?xml version="1.0" encoding="UTF-8"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst>
                <p:sldId id="256" r:id="rId1"/>
                <p:sldId id="257" r:id="rId2"/>
              </p:sldIdLst>
            </p:presentation>""".trimIndent()
        val relsXml = """<?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="slide" Target="slides/slide1.xml"/>
              <Relationship Id="rId2" Type="slide" Target="slides/slide2.xml"/>
            </Relationships>""".trimIndent()
        fun slideXml(text: String) = """<?xml version="1.0" encoding="UTF-8"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
            </p:sld>""".trimIndent()

        ZipOutputStream(FileOutputStream(pptxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("ppt/presentation.xml")); zos.write(presXml.toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("ppt/_rels/presentation.xml.rels")); zos.write(relsXml.toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("ppt/slides/slide1.xml")); zos.write(slideXml("First").toByteArray()); zos.closeEntry()
            zos.putNextEntry(ZipEntry("ppt/slides/slide2.xml")); zos.write(slideXml("Second").toByteArray()); zos.closeEntry()
        }

        val handler = PptxFormatHandler()
        var state = handler.open(pptxFile, "deck.pptx").getOrThrow()
        state = handler.edit(state, PptxEditAction.UpdateSlideText(0, 0, "Updated First"))
        state = handler.edit(state, PptxEditAction.MoveSlide(0, 1))

        val saved = tmp.newFile("deck_saved.pptx")
        handler.save(state, saved).getOrThrow()
        val reopened = handler.open(saved, "deck_saved.pptx").getOrThrow()
        assertEquals("Second", reopened.slides[0].textItems.first().text)
        assertEquals("Updated First", reopened.slides[1].textItems.first().text)
    }

    @Test
    fun `document detector finds white A4 rectangle on dark surface`() {
        val w = 240
        val h = 320
        val y = ByteArray(w * h) { 25 } // dark desk
        // Draw crisp A4-like bright sheet (width=140, height=198 -> ratio ~0.707)
        for (ry in 60 until 258) {
            for (rx in 50 until 190) {
                y[ry * w + rx] = 235.toByte()
            }
        }
        val res = DocumentDetector.analyzeLuminanceFrame(y, w, h, w, 0)
        assertNotNull(res.quad)
        assertEquals(ScannerPageSize.A4, res.detectedSize)
    }

    @Test
    fun `corrupted files fail cleanly without crashing`() = runBlocking {
        val badDocx = tmp.newFile("corrupt.docx").apply { writeText("NOT A ZIP FILE") }
        val res = DocxFormatHandler().open(badDocx, "corrupt.docx")
        assertTrue(res.isFailure)
    }

    @Test
    fun `batch rename sanitizes illegal chars and splits extensions safely`() {
        assertEquals("2025_Q1_scan", BatchRenameEngine.sanitizeSegment(" 2025/Q1:scan "))
        assertEquals("report" to ".pdf", BatchRenameEngine.splitNameAndExt("report.pdf"))
        assertEquals("archive.tar" to ".gz", BatchRenameEngine.splitNameAndExt("archive.tar.gz"))
        assertEquals(".hidden" to "", BatchRenameEngine.splitNameAndExt(".hidden"))
        assertEquals("README" to "", BatchRenameEngine.splitNameAndExt("README"))
    }
}
