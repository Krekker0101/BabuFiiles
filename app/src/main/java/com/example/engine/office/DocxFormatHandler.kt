package com.example.engine.office

import com.example.engine.common.FormatHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

data class DocxParagraphBlock(
    val id: String,
    val xmlIndex: Int, // -1 if newly added by user
    val text: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isHeading: Boolean = false,
    val isListItem: Boolean = false,
    val hasEmbeddedImage: Boolean = false,
    val isTableRowSummary: Boolean = false,
    val tableRowIndex: Int = -1,
    val tableCellTexts: List<String> = emptyList()
)

data class DocxDocState(
    val sourceFile: File,
    val displayName: String,
    val blocks: List<DocxParagraphBlock>,
    val mediaFiles: List<Pair<String, ByteArray>>
)

sealed interface DocxEditAction {
    data class UpdateText(val blockId: String, val text: String) : DocxEditAction
    data class ToggleBold(val blockId: String) : DocxEditAction
    data class ToggleItalic(val blockId: String) : DocxEditAction
    data class ToggleUnderline(val blockId: String) : DocxEditAction
    data class ToggleHeading(val blockId: String) : DocxEditAction
    data class ToggleList(val blockId: String) : DocxEditAction
    data class UpdateTableCell(val blockId: String, val colIdx: Int, val text: String) : DocxEditAction
    data object AddParagraph : DocxEditAction
    data class DeleteBlock(val blockId: String) : DocxEditAction
}

/**
 * Lightweight DOCX FormatHandler built directly on OOXML ZIP + DOM (no Apache POI).
 * Preserves all untouched ZIP parts, styles, drawings/images, and table structures when saving.
 */
class DocxFormatHandler : FormatHandler<DocxDocState, DocxEditAction> {

    private val wNs = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    override suspend fun open(sourceFile: File, displayName: String): Result<DocxDocState> = withContext(Dispatchers.IO) {
        runCatching {
            ZipFile(sourceFile).use { zip ->
                val docBytes = XmlSafeHelper.readZipEntryBytes(zip, "word/document.xml")
                    ?: throw IllegalStateException("Missing word/document.xml in DOCX")
                val xmlDoc = XmlSafeHelper.parseXml(docBytes)
                val body = findFirstElement(xmlDoc, "body")
                    ?: throw IllegalStateException("Invalid DOCX body")

                val blocks = mutableListOf<DocxParagraphBlock>()
                val children = body.childNodes
                var bodyElemIdx = 0
                for (i in 0 until children.length) {
                    val node = children.item(i)
                    if (node.nodeType != Node.ELEMENT_NODE) continue
                    val el = node as Element
                    when (el.localName) {
                        "p" -> {
                            blocks += parseParagraphElement(el, bodyElemIdx)
                        }
                        "tbl" -> {
                            val rows = directChildElements(el, "tr")
                            rows.forEachIndexed { rIdx, tr ->
                                val cells = directChildElements(tr, "tc").map { tc ->
                                    extractElementText(tc)
                                }
                                blocks += DocxParagraphBlock(
                                    id = "tbl_${bodyElemIdx}_$rIdx",
                                    xmlIndex = bodyElemIdx,
                                    text = cells.joinToString(" | "),
                                    isTableRowSummary = true,
                                    tableRowIndex = rIdx,
                                    tableCellTexts = cells
                                )
                            }
                        }
                    }
                    bodyElemIdx++
                }

                // Extract up to 8 embedded media thumbnails for inline visual preview
                val media = mutableListOf<Pair<String, ByteArray>>()
                val entries = zip.entries()
                while (entries.hasMoreElements() && media.size < 8) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.startsWith("word/media/") && e.size < 4 * 1024 * 1024) {
                        val bytes = XmlSafeHelper.readZipEntryBytes(zip, e.name)
                        if (bytes != null) media += e.name.substringAfterLast('/') to bytes
                    }
                }

                if (blocks.isEmpty()) {
                    blocks += DocxParagraphBlock(id = UUID.randomUUID().toString(), xmlIndex = -1, text = "")
                }

                DocxDocState(
                    sourceFile = sourceFile,
                    displayName = displayName,
                    blocks = blocks,
                    mediaFiles = media
                )
            }
        }
    }

    override fun render(state: DocxDocState): String =
        state.blocks.joinToString("\n") { it.text }

    override fun edit(state: DocxDocState, action: DocxEditAction): DocxDocState {
        val updated = when (action) {
            is DocxEditAction.UpdateText -> state.blocks.map {
                if (it.id == action.blockId) it.copy(text = action.text) else it
            }
            is DocxEditAction.ToggleBold -> state.blocks.map {
                if (it.id == action.blockId) it.copy(isBold = !it.isBold) else it
            }
            is DocxEditAction.ToggleItalic -> state.blocks.map {
                if (it.id == action.blockId) it.copy(isItalic = !it.isItalic) else it
            }
            is DocxEditAction.ToggleUnderline -> state.blocks.map {
                if (it.id == action.blockId) it.copy(isUnderline = !it.isUnderline) else it
            }
            is DocxEditAction.ToggleHeading -> state.blocks.map {
                if (it.id == action.blockId) it.copy(isHeading = !it.isHeading) else it
            }
            is DocxEditAction.ToggleList -> state.blocks.map {
                if (it.id == action.blockId) it.copy(isListItem = !it.isListItem) else it
            }
            is DocxEditAction.UpdateTableCell -> state.blocks.map {
                if (it.id == action.blockId && action.colIdx in it.tableCellTexts.indices) {
                    val mutable = it.tableCellTexts.toMutableList()
                    mutable[action.colIdx] = action.text
                    it.copy(tableCellTexts = mutable, text = mutable.joinToString(" | "))
                } else it
            }
            is DocxEditAction.AddParagraph -> state.blocks + DocxParagraphBlock(
                id = UUID.randomUUID().toString(),
                xmlIndex = -1,
                text = ""
            )
            is DocxEditAction.DeleteBlock -> {
                val filtered = state.blocks.filterNot { it.id == action.blockId }
                if (filtered.isEmpty()) listOf(DocxParagraphBlock(UUID.randomUUID().toString(), -1, "")) else filtered
            }
        }
        return state.copy(blocks = updated)
    }

    override suspend fun save(state: DocxDocState, tempOutFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val docBytes = ZipFile(state.sourceFile).use { zip ->
                XmlSafeHelper.readZipEntryBytes(zip, "word/document.xml")
                    ?: throw IllegalStateException("Missing word/document.xml")
            }
            val xmlDoc = XmlSafeHelper.parseXml(docBytes)
            val body = findFirstElement(xmlDoc, "body")
                ?: throw IllegalStateException("Missing w:body")

            val originalElements = mutableListOf<Element>()
            val children = body.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType == Node.ELEMENT_NODE) {
                    originalElements += node as Element
                }
            }

            val sectPr = originalElements.firstOrNull { it.localName == "sectPr" }
            val existingBlocksByIdx = state.blocks.filter { it.xmlIndex >= 0 }.groupBy { it.xmlIndex }
            val deletedOrigIndices = originalElements.indices.filter { idx ->
                val el = originalElements[idx]
                (el.localName == "p" || el.localName == "tbl") && idx !in existingBlocksByIdx
            }.toSet()

            // Update existing paragraphs and tables in-place while leaving drawings/sectPr untouched
            for ((idx, el) in originalElements.withIndex()) {
                if (idx in deletedOrigIndices) {
                    body.removeChild(el)
                    continue
                }
                val matching = existingBlocksByIdx[idx] ?: continue
                if (el.localName == "p") {
                    val block = matching.first()
                    updateParagraphElementInPlace(xmlDoc, el, block)
                } else if (el.localName == "tbl") {
                    val rows = directChildElements(el, "tr")
                    for (block in matching) {
                        val tr = rows.getOrNull(block.tableRowIndex) ?: continue
                        val cells = directChildElements(tr, "tc")
                        block.tableCellTexts.forEachIndexed { cIdx, cellText ->
                            val tc = cells.getOrNull(cIdx) ?: return@forEachIndexed
                            val firstP = directChildElements(tc, "p").firstOrNull()
                            if (firstP != null) {
                                replaceParagraphTextOnly(xmlDoc, firstP, cellText)
                            }
                        }
                    }
                }
            }

            // Append newly added paragraphs right before <w:sectPr>
            for (block in state.blocks.filter { it.xmlIndex < 0 }) {
                val newP = createParagraphElement(xmlDoc, block)
                if (sectPr != null) {
                    body.insertBefore(newP, sectPr)
                } else {
                    body.appendChild(newP)
                }
            }

            val newDocXml = XmlSafeHelper.serializeXml(xmlDoc)
            XmlSafeHelper.rewriteZipPreservingUntouched(
                originalZip = state.sourceFile,
                outFile = tempOutFile,
                replacements = mapOf("word/document.xml" to newDocXml)
            )
        }
    }

    private fun parseParagraphElement(p: Element, idx: Int): DocxParagraphBlock {
        val text = extractElementText(p)
        val pPr = directChildElements(p, "pPr").firstOrNull()
        val pStyleVal = pPr?.let { directChildElements(it, "pStyle").firstOrNull()?.getAttributeNS(wNs, "val") ?: directChildElements(it, "pStyle").firstOrNull()?.getAttribute("w:val") }
        val isHeading = pStyleVal?.contains("Heading", ignoreCase = true) == true ||
            pStyleVal?.contains("Title", ignoreCase = true) == true
        val isList = pPr?.let { directChildElements(it, "numPr").isNotEmpty() } == true

        val runs = directChildElements(p, "r")
        val firstRPr = runs.firstOrNull()?.let { directChildElements(it, "rPr").firstOrNull() }
        val isBold = firstRPr?.let { directChildElements(it, "b").isNotEmpty() } == true
        val isItalic = firstRPr?.let { directChildElements(it, "i").isNotEmpty() } == true
        val isUnderline = firstRPr?.let { directChildElements(it, "u").isNotEmpty() } == true
        val hasImage = p.getElementsByTagNameNS("*", "drawing").length > 0 || p.getElementsByTagName("w:drawing").length > 0

        return DocxParagraphBlock(
            id = "p_$idx",
            xmlIndex = idx,
            text = text,
            isBold = isBold,
            isItalic = isItalic,
            isUnderline = isUnderline,
            isHeading = isHeading,
            isListItem = isList,
            hasEmbeddedImage = hasImage
        )
    }

    private fun updateParagraphElementInPlace(doc: Document, p: Element, block: DocxParagraphBlock) {
        // Update pPr (heading / list) cleanly without wiping unrelated properties
        val pPr = directChildElements(p, "pPr").firstOrNull()
            ?: doc.createElementNS(wNs, "w:pPr").also { p.insertBefore(it, p.firstChild) }

        val existingStyle = directChildElements(pPr, "pStyle").firstOrNull()
        if (block.isHeading) {
            val st = existingStyle ?: doc.createElementNS(wNs, "w:pStyle").also { pPr.appendChild(it) }
            st.setAttributeNS(wNs, "w:val", "Heading1")
        } else if (existingStyle != null) {
            pPr.removeChild(existingStyle)
        }

        val existingNum = directChildElements(pPr, "numPr").firstOrNull()
        if (block.isListItem && existingNum == null) {
            val numPr = doc.createElementNS(wNs, "w:numPr")
            val ilvl = doc.createElementNS(wNs, "w:ilvl").apply { setAttributeNS(wNs, "w:val", "0") }
            val numId = doc.createElementNS(wNs, "w:numId").apply { setAttributeNS(wNs, "w:val", "1") }
            numPr.appendChild(ilvl)
            numPr.appendChild(numId)
            pPr.appendChild(numPr)
        } else if (!block.isListItem && existingNum != null) {
            pPr.removeChild(existingNum)
        }

        // Preserve any drawing/image runs untouched; only update text runs
        val runs = directChildElements(p, "r")
        val textRuns = runs.filter { r ->
            r.getElementsByTagNameNS("*", "drawing").length == 0 &&
                r.getElementsByTagName("w:drawing").length == 0 &&
                r.getElementsByTagNameNS("*", "pict").length == 0
        }

        if (textRuns.isEmpty()) {
            p.appendChild(createStyledRun(doc, block))
        } else {
            val primaryRun = textRuns.first()
            textRuns.drop(1).forEach { p.removeChild(it) }
            applyRunStyles(doc, primaryRun, block)
            setRunText(doc, primaryRun, block.text)
        }
    }

    private fun replaceParagraphTextOnly(doc: Document, p: Element, newText: String) {
        val runs = directChildElements(p, "r")
        if (runs.isEmpty()) {
            val r = doc.createElementNS(wNs, "w:r")
            setRunText(doc, r, newText)
            p.appendChild(r)
        } else {
            runs.drop(1).forEach { p.removeChild(it) }
            setRunText(doc, runs.first(), newText)
        }
    }

    private fun createParagraphElement(doc: Document, block: DocxParagraphBlock): Element {
        val p = doc.createElementNS(wNs, "w:p")
        updateParagraphElementInPlace(doc, p, block)
        return p
    }

    private fun createStyledRun(doc: Document, block: DocxParagraphBlock): Element {
        val r = doc.createElementNS(wNs, "w:r")
        applyRunStyles(doc, r, block)
        setRunText(doc, r, block.text)
        return r
    }

    private fun applyRunStyles(doc: Document, r: Element, block: DocxParagraphBlock) {
        val rPr = directChildElements(r, "rPr").firstOrNull()
            ?: doc.createElementNS(wNs, "w:rPr").also { r.insertBefore(it, r.firstChild) }

        toggleFlagElement(doc, rPr, "b", block.isBold)
        toggleFlagElement(doc, rPr, "i", block.isItalic)
        val existingU = directChildElements(rPr, "u").firstOrNull()
        if (block.isUnderline && existingU == null) {
            val u = doc.createElementNS(wNs, "w:u").apply { setAttributeNS(wNs, "w:val", "single") }
            rPr.appendChild(u)
        } else if (!block.isUnderline && existingU != null) {
            rPr.removeChild(existingU)
        }
    }

    private fun toggleFlagElement(doc: Document, parent: Element, localName: String, enabled: Boolean) {
        val existing = directChildElements(parent, localName).firstOrNull()
        if (enabled && existing == null) {
            parent.appendChild(doc.createElementNS(wNs, "w:$localName"))
        } else if (!enabled && existing != null) {
            parent.removeChild(existing)
        }
    }

    private fun setRunText(doc: Document, r: Element, text: String) {
        directChildElements(r, "t").forEach { r.removeChild(it) }
        val t = doc.createElementNS(wNs, "w:t").apply {
            setAttribute("xml:space", "preserve")
            textContent = text
        }
        r.appendChild(t)
    }

    private fun extractElementText(el: Element): String {
        val sb = StringBuilder()
        val list = el.getElementsByTagNameNS("*", "t")
        for (i in 0 until list.length) {
            sb.append(list.item(i).textContent ?: "")
        }
        return sb.toString()
    }

    private fun findFirstElement(doc: Document, localName: String): Element? {
        val list = doc.getElementsByTagNameNS("*", localName)
        return if (list.length > 0) list.item(0) as? Element else null
    }

    private fun directChildElements(parent: Element, localName: String): List<Element> {
        val res = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.localName == localName) {
                res += n as Element
            }
        }
        return res
    }
}
