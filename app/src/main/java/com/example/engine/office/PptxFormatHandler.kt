package com.example.engine.office

import com.example.engine.common.FormatHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.util.zip.ZipFile

data class PptxTextItem(
    val shapeIndex: Int,
    val text: String
)

data class PptxSlideData(
    val sldId: String,
    val zipPath: String,
    val title: String,
    val textItems: List<PptxTextItem>,
    val dirty: Boolean = false
)

data class PptxDocState(
    val sourceFile: File,
    val displayName: String,
    val slides: List<PptxSlideData>,
    val deletedSlidePaths: Set<String> = emptySet(),
    val orderChanged: Boolean = false
)

sealed interface PptxEditAction {
    data class UpdateSlideText(val slideIdx: Int, val shapeIndex: Int, val text: String) : PptxEditAction
    data class MoveSlide(val fromIdx: Int, val toIdx: Int) : PptxEditAction
    data class DeleteSlide(val slideIdx: Int) : PptxEditAction
}

/**
 * Lightweight PPTX FormatHandler built directly on OOXML ZIP + DOM (no Apache POI).
 * Edits slide text, reorders slides via presentation.xml <p:sldIdLst>, and deletes slides
 * while preserving all themes, layouts, images, and diagrams intact.
 */
class PptxFormatHandler : FormatHandler<PptxDocState, PptxEditAction> {

    private val aNs = "http://schemas.openxmlformats.org/drawingml/2006/main"

    override suspend fun open(sourceFile: File, displayName: String): Result<PptxDocState> = withContext(Dispatchers.IO) {
        runCatching {
            ZipFile(sourceFile).use { zip ->
                val presBytes = XmlSafeHelper.readZipEntryBytes(zip, "ppt/presentation.xml")
                    ?: throw IllegalStateException("Missing ppt/presentation.xml")
                val presDoc = XmlSafeHelper.parseXml(presBytes)

                val relBytes = XmlSafeHelper.readZipEntryBytes(zip, "ppt/_rels/presentation.xml.rels")
                val relMap = mutableMapOf<String, String>()
                if (relBytes != null) {
                    val relDoc = XmlSafeHelper.parseXml(relBytes)
                    val rels = relDoc.getElementsByTagNameNS("*", "Relationship")
                    for (i in 0 until rels.length) {
                        val el = rels.item(i) as? Element ?: continue
                        relMap[el.getAttribute("Id")] = el.getAttribute("Target")
                    }
                }

                val sldIds = presDoc.getElementsByTagNameNS("*", "sldId")
                val slides = mutableListOf<PptxSlideData>()
                for (i in 0 until sldIds.length) {
                    val sldEl = sldIds.item(i) as? Element ?: continue
                    val id = sldEl.getAttribute("id")
                    val rId = sldEl.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { sldEl.getAttribute("r:id") }
                    val target = relMap[rId] ?: "slides/slide${i + 1}.xml"
                    val zipPath = if (target.startsWith("/")) target.drop(1) else if (target.startsWith("ppt/")) target else "ppt/$target"
                    val slideBytes = XmlSafeHelper.readZipEntryBytes(zip, zipPath) ?: continue
                    slides += parseSlide(id, zipPath, slideBytes, i + 1)
                }

                require(slides.isNotEmpty()) { "No slides found in PPTX" }
                PptxDocState(sourceFile = sourceFile, displayName = displayName, slides = slides)
            }
        }
    }

    override fun render(state: PptxDocState): String {
        return state.slides.mapIndexed { idx, s ->
            "--- Slide ${idx + 1} ---\n" + s.textItems.joinToString("\n") { it.text }
        }.joinToString("\n\n")
    }

    override fun edit(state: PptxDocState, action: PptxEditAction): PptxDocState {
        return when (action) {
            is PptxEditAction.UpdateSlideText -> {
                val list = state.slides.toMutableList()
                val slide = list.getOrNull(action.slideIdx) ?: return state
                val updatedItems = slide.textItems.map {
                    if (it.shapeIndex == action.shapeIndex) it.copy(text = action.text) else it
                }
                list[action.slideIdx] = slide.copy(
                    textItems = updatedItems,
                    title = updatedItems.firstOrNull()?.text?.ifBlank { slide.title } ?: slide.title,
                    dirty = true
                )
                state.copy(slides = list)
            }
            is PptxEditAction.MoveSlide -> {
                val list = state.slides.toMutableList()
                if (action.fromIdx !in list.indices || action.toIdx !in list.indices || action.fromIdx == action.toIdx) {
                    return state
                }
                val item = list.removeAt(action.fromIdx)
                list.add(action.toIdx, item)
                state.copy(slides = list, orderChanged = true)
            }
            is PptxEditAction.DeleteSlide -> {
                if (state.slides.size <= 1 || action.slideIdx !in state.slides.indices) return state
                val list = state.slides.toMutableList()
                val removed = list.removeAt(action.slideIdx)
                state.copy(
                    slides = list,
                    deletedSlidePaths = state.deletedSlidePaths + removed.zipPath,
                    orderChanged = true
                )
            }
        }
    }

    override suspend fun save(state: PptxDocState, tempOutFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val replacements = mutableMapOf<String, ByteArray>()
            ZipFile(state.sourceFile).use { zip ->
                if (state.orderChanged) {
                    val presBytes = XmlSafeHelper.readZipEntryBytes(zip, "ppt/presentation.xml")!!
                    val presDoc = XmlSafeHelper.parseXml(presBytes)
                    val sldIdLst = presDoc.getElementsByTagNameNS("*", "sldIdLst").item(0) as? Element
                    if (sldIdLst != null) {
                        val existing = mutableMapOf<String, Element>()
                        val nodes = sldIdLst.getElementsByTagNameNS("*", "sldId")
                        for (i in 0 until nodes.length) {
                            val el = nodes.item(i) as? Element ?: continue
                            existing[el.getAttribute("id")] = el
                        }
                        while (sldIdLst.firstChild != null) {
                            sldIdLst.removeChild(sldIdLst.firstChild)
                        }
                        for (slide in state.slides) {
                            existing[slide.sldId]?.let { sldIdLst.appendChild(it) }
                        }
                    }
                    replacements["ppt/presentation.xml"] = XmlSafeHelper.serializeXml(presDoc)
                }

                for (slide in state.slides) {
                    if (!slide.dirty) continue
                    val slideBytes = XmlSafeHelper.readZipEntryBytes(zip, slide.zipPath) ?: continue
                    val slideDoc = XmlSafeHelper.parseXml(slideBytes)
                    val spNodes = slideDoc.getElementsByTagNameNS("*", "sp")
                    for (item in slide.textItems) {
                        val sp = spNodes.item(item.shapeIndex) as? Element ?: continue
                        val txBody = sp.getElementsByTagNameNS("*", "txBody").item(0) as? Element ?: continue
                        updateTxBodyText(slideDoc, txBody, item.text)
                    }
                    replacements[slide.zipPath] = XmlSafeHelper.serializeXml(slideDoc)
                }
            }

            XmlSafeHelper.rewriteZipPreservingUntouched(
                originalZip = state.sourceFile,
                outFile = tempOutFile,
                replacements = replacements
            )
        }
    }

    private fun parseSlide(sldId: String, zipPath: String, bytes: ByteArray, index1: Int): PptxSlideData {
        val doc = XmlSafeHelper.parseXml(bytes)
        val spNodes = doc.getElementsByTagNameNS("*", "sp")
        val items = mutableListOf<PptxTextItem>()
        for (i in 0 until spNodes.length) {
            val sp = spNodes.item(i) as? Element ?: continue
            val txBody = sp.getElementsByTagNameNS("*", "txBody").item(0) as? Element ?: continue
            val paragraphs = txBody.getElementsByTagNameNS("*", "p")
            val pTexts = mutableListOf<String>()
            for (pIdx in 0 until paragraphs.length) {
                val p = paragraphs.item(pIdx) as? Element ?: continue
                val tNodes = p.getElementsByTagNameNS("*", "t")
                val sb = StringBuilder()
                for (tIdx in 0 until tNodes.length) {
                    sb.append(tNodes.item(tIdx).textContent ?: "")
                }
                pTexts += sb.toString()
            }
            val joined = pTexts.joinToString("\n").trimEnd()
            if (joined.isNotBlank() || sp.getElementsByTagNameNS("*", "t").length > 0) {
                items += PptxTextItem(shapeIndex = i, text = joined)
            }
        }
        val title = items.firstOrNull { it.text.isNotBlank() }?.text?.lines()?.firstOrNull() ?: "Slide $index1"
        return PptxSlideData(sldId = sldId, zipPath = zipPath, title = title, textItems = items)
    }

    private fun updateTxBodyText(doc: org.w3c.dom.Document, txBody: Element, newText: String) {
        val pNodes = txBody.getElementsByTagNameNS("*", "p")
        val templateRPr = (txBody.getElementsByTagNameNS("*", "rPr").item(0) as? Element)?.cloneNode(true)
        val firstP = pNodes.item(0) as? Element
        val templatePPr = firstP?.getElementsByTagNameNS("*", "pPr")?.item(0)?.cloneNode(true)

        val toRemove = mutableListOf<Element>()
        for (i in 0 until pNodes.length) {
            (pNodes.item(i) as? Element)?.let { toRemove += it }
        }
        toRemove.forEach { if (it.parentNode == txBody) txBody.removeChild(it) }

        val lines = newText.split('\n').ifEmpty { listOf("") }
        for (line in lines) {
            val p = doc.createElementNS(aNs, "a:p")
            if (templatePPr != null) p.appendChild(templatePPr.cloneNode(true))
            val r = doc.createElementNS(aNs, "a:r")
            if (templateRPr != null) r.appendChild(templateRPr.cloneNode(true))
            val t = doc.createElementNS(aNs, "a:t").apply { textContent = line }
            r.appendChild(t)
            p.appendChild(r)
            txBody.appendChild(p)
        }
    }
}
