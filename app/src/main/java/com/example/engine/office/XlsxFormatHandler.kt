package com.example.engine.office

import com.example.engine.common.FormatHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

data class XlsxCellData(
    val rowIndex: Int, // 0-based
    val colIndex: Int, // 0-based
    val rawInput: String, // e.g. "=SUM(A1:A3)" or "123.4" or "Hello"
    val displayValue: String,
    val formula: String? = null,
    val styleId: String? = null
)

data class XlsxSheetData(
    val name: String,
    val zipPath: String,
    val rowCount: Int,
    val colCount: Int,
    val cells: Map<Pair<Int, Int>, XlsxCellData>,
    val dirty: Boolean = false
)

data class XlsxDocState(
    val sourceFile: File,
    val displayName: String,
    val sheets: List<XlsxSheetData>,
    val activeSheetIndex: Int = 0
)

sealed interface XlsxEditAction {
    data class SelectSheet(val index: Int) : XlsxEditAction
    data class UpdateCell(val rowIndex: Int, val colIndex: Int, val newValue: String) : XlsxEditAction
    data object AddRow : XlsxEditAction
    data object AddColumn : XlsxEditAction
}

/**
 * Lightweight XLSX FormatHandler built directly on OOXML ZIP + DOM (no Apache POI).
 * Supports cell editing, adding rows/columns, preserving formulas/styles, and recalculating simple formulas.
 */
class XlsxFormatHandler : FormatHandler<XlsxDocState, XlsxEditAction> {

    private val mainNs = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"

    override suspend fun open(sourceFile: File, displayName: String): Result<XlsxDocState> = withContext(Dispatchers.IO) {
        runCatching {
            ZipFile(sourceFile).use { zip ->
                val wbBytes = XmlSafeHelper.readZipEntryBytes(zip, "xl/workbook.xml")
                    ?: throw IllegalStateException("Missing xl/workbook.xml")
                val wbDoc = XmlSafeHelper.parseXml(wbBytes)

                val relsBytes = XmlSafeHelper.readZipEntryBytes(zip, "xl/_rels/workbook.xml.rels")
                val relMap = parseRelationships(relsBytes)

                val sharedStrings = XmlSafeHelper.readZipEntryBytes(zip, "xl/sharedStrings.xml")
                    ?.let { parseSharedStrings(it) } ?: emptyList()

                val sheetNodes = wbDoc.getElementsByTagNameNS("*", "sheet")
                val sheets = mutableListOf<XlsxSheetData>()
                for (i in 0 until sheetNodes.length) {
                    val el = sheetNodes.item(i) as? Element ?: continue
                    val sheetName = el.getAttribute("name").ifBlank { "Sheet ${i + 1}" }
                    val rId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { el.getAttribute("r:id") }
                    val target = relMap[rId] ?: "worksheets/sheet${i + 1}.xml"
                    val zipPath = if (target.startsWith("/")) target.drop(1) else if (target.startsWith("xl/")) target else "xl/$target"
                    val sheetBytes = XmlSafeHelper.readZipEntryBytes(zip, zipPath) ?: continue
                    sheets += parseWorksheet(sheetName, zipPath, sheetBytes, sharedStrings)
                }

                require(sheets.isNotEmpty()) { "No readable sheets in XLSX" }
                XlsxDocState(sourceFile = sourceFile, displayName = displayName, sheets = sheets)
            }
        }
    }

    override fun render(state: XlsxDocState): String {
        val sheet = state.sheets.getOrNull(state.activeSheetIndex) ?: return ""
        val sb = StringBuilder()
        for (r in 0 until sheet.rowCount) {
            val rowStr = (0 until sheet.colCount).joinToString("\t") { c ->
                sheet.cells[r to c]?.displayValue.orEmpty()
            }
            sb.appendLine(rowStr)
        }
        return sb.toString()
    }

    override fun edit(state: XlsxDocState, action: XlsxEditAction): XlsxDocState {
        return when (action) {
            is XlsxEditAction.SelectSheet -> state.copy(
                activeSheetIndex = action.index.coerceIn(0, (state.sheets.size - 1).coerceAtLeast(0))
            )
            is XlsxEditAction.UpdateCell -> {
                val sheets = state.sheets.toMutableList()
                val sheet = sheets.getOrNull(state.activeSheetIndex) ?: return state
                val newCells = sheet.cells.toMutableMap()
                val prev = newCells[action.rowIndex to action.colIndex]
                val trimmed = action.newValue.trim()
                val updatedCell = if (trimmed.startsWith("=") && trimmed.length > 1) {
                    XlsxCellData(
                        rowIndex = action.rowIndex,
                        colIndex = action.colIndex,
                        rawInput = trimmed,
                        displayValue = trimmed,
                        formula = trimmed.drop(1),
                        styleId = prev?.styleId
                    )
                } else {
                    XlsxCellData(
                        rowIndex = action.rowIndex,
                        colIndex = action.colIndex,
                        rawInput = action.newValue,
                        displayValue = action.newValue,
                        formula = null,
                        styleId = prev?.styleId
                    )
                }
                newCells[action.rowIndex to action.colIndex] = updatedCell
                val recalculated = recalculateFormulas(newCells)
                sheets[state.activeSheetIndex] = sheet.copy(
                    rowCount = maxOf(sheet.rowCount, action.rowIndex + 1),
                    colCount = maxOf(sheet.colCount, action.colIndex + 1),
                    cells = recalculated,
                    dirty = true
                )
                state.copy(sheets = sheets)
            }
            is XlsxEditAction.AddRow -> {
                val sheets = state.sheets.toMutableList()
                val sheet = sheets.getOrNull(state.activeSheetIndex) ?: return state
                sheets[state.activeSheetIndex] = sheet.copy(rowCount = sheet.rowCount + 1, dirty = true)
                state.copy(sheets = sheets)
            }
            is XlsxEditAction.AddColumn -> {
                val sheets = state.sheets.toMutableList()
                val sheet = sheets.getOrNull(state.activeSheetIndex) ?: return state
                sheets[state.activeSheetIndex] = sheet.copy(colCount = sheet.colCount + 1, dirty = true)
                state.copy(sheets = sheets)
            }
        }
    }

    override suspend fun save(state: XlsxDocState, tempOutFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val replacements = mutableMapOf<String, ByteArray>()
            ZipFile(state.sourceFile).use { zip ->
                for (sheet in state.sheets) {
                    if (!sheet.dirty) continue
                    val bytes = XmlSafeHelper.readZipEntryBytes(zip, sheet.zipPath) ?: continue
                    val doc = XmlSafeHelper.parseXml(bytes)
                    applySheetEditsToXml(doc, sheet)
                    replacements[sheet.zipPath] = XmlSafeHelper.serializeXml(doc)
                }
            }
            XmlSafeHelper.rewriteZipPreservingUntouched(
                originalZip = state.sourceFile,
                outFile = tempOutFile,
                replacements = replacements
            )
        }
    }

    private fun applySheetEditsToXml(doc: Document, sheet: XlsxSheetData) {
        val sheetDataEl = doc.getElementsByTagNameNS("*", "sheetData").item(0) as? Element ?: return
        // Update <dimension ref="..."/> if present so Excel/LibreOffice stay consistent
        val dimEl = doc.getElementsByTagNameNS("*", "dimension").item(0) as? Element
        if (dimEl != null && sheet.rowCount > 0 && sheet.colCount > 0) {
            val lastRef = "${colIndexToLetters(sheet.colCount - 1)}${sheet.rowCount}"
            dimEl.setAttribute("ref", "A1:$lastRef")
        }

        val existingRows = mutableMapOf<Int, Element>()
        val children = sheetDataEl.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.localName == "row") {
                val el = n as Element
                val rNum = el.getAttribute("r").toIntOrNull()
                if (rNum != null) existingRows[rNum - 1] = el
            }
        }

        val cellsByRow = sheet.cells.values.groupBy { it.rowIndex }
        for (rIdx in 0 until sheet.rowCount) {
            val rowCells = cellsByRow[rIdx].orEmpty()
            if (rowCells.isEmpty()) continue
            val rowEl = existingRows[rIdx] ?: doc.createElementNS(mainNs, "row").also {
                it.setAttribute("r", (rIdx + 1).toString())
                sheetDataEl.appendChild(it)
            }

            val existingCellEls = mutableMapOf<String, Element>()
            val rChildren = rowEl.childNodes
            for (j in 0 until rChildren.length) {
                val cn = rChildren.item(j)
                if (cn.nodeType == Node.ELEMENT_NODE && cn.localName == "c") {
                    val cel = cn as Element
                    existingCellEls[cel.getAttribute("r")] = cel
                }
            }

            for (cell in rowCells.sortedBy { it.colIndex }) {
                val ref = "${colIndexToLetters(cell.colIndex)}${cell.rowIndex + 1}"
                val cEl = existingCellEls[ref] ?: doc.createElementNS(mainNs, "c").also {
                    it.setAttribute("r", ref)
                    if (cell.styleId != null) it.setAttribute("s", cell.styleId)
                    rowEl.appendChild(it)
                }

                // Clear old <f>, <v>, <is> children cleanly
                while (cEl.firstChild != null) {
                    cEl.removeChild(cEl.firstChild)
                }

                if (cell.formula != null) {
                    cEl.removeAttribute("t")
                    val fEl = doc.createElementNS(mainNs, "f").apply { textContent = cell.formula }
                    cEl.appendChild(fEl)
                    val numeric = cell.displayValue.toDoubleOrNull()
                    if (numeric != null) {
                        val vEl = doc.createElementNS(mainNs, "v").apply { textContent = formatNumber(numeric) }
                        cEl.appendChild(vEl)
                    }
                } else {
                    val num = cell.rawInput.trim().toDoubleOrNull()
                    if (num != null && cell.rawInput.isNotBlank()) {
                        cEl.removeAttribute("t")
                        val vEl = doc.createElementNS(mainNs, "v").apply { textContent = cell.rawInput.trim() }
                        cEl.appendChild(vEl)
                    } else if (cell.rawInput.isNotEmpty()) {
                        cEl.setAttribute("t", "inlineStr")
                        val isEl = doc.createElementNS(mainNs, "is")
                        val tEl = doc.createElementNS(mainNs, "t").apply {
                            setAttribute("xml:space", "preserve")
                            textContent = cell.rawInput
                        }
                        isEl.appendChild(tEl)
                        cEl.appendChild(isEl)
                    } else {
                        cEl.removeAttribute("t")
                    }
                }
            }
        }
    }

    private fun parseRelationships(bytes: ByteArray?): Map<String, String> {
        if (bytes == null) return emptyMap()
        val doc = XmlSafeHelper.parseXml(bytes)
        val map = mutableMapOf<String, String>()
        val rels = doc.getElementsByTagNameNS("*", "Relationship")
        for (i in 0 until rels.length) {
            val el = rels.item(i) as? Element ?: continue
            val id = el.getAttribute("Id")
            val target = el.getAttribute("Target")
            if (id.isNotBlank() && target.isNotBlank()) map[id] = target
        }
        return map
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val doc = XmlSafeHelper.parseXml(bytes)
        val list = mutableListOf<String>()
        val siNodes = doc.getElementsByTagNameNS("*", "si")
        for (i in 0 until siNodes.length) {
            val si = siNodes.item(i) as? Element ?: continue
            val tNodes = si.getElementsByTagNameNS("*", "t")
            val sb = StringBuilder()
            for (j in 0 until tNodes.length) {
                sb.append(tNodes.item(j).textContent ?: "")
            }
            list += sb.toString()
        }
        return list
    }

    private fun parseWorksheet(
        name: String,
        zipPath: String,
        bytes: ByteArray,
        sharedStrings: List<String>
    ): XlsxSheetData {
        val doc = XmlSafeHelper.parseXml(bytes)
        val cells = mutableMapOf<Pair<Int, Int>, XlsxCellData>()
        var maxRow = 0
        var maxCol = 0

        val cNodes = doc.getElementsByTagNameNS("*", "c")
        for (i in 0 until cNodes.length) {
            val cEl = cNodes.item(i) as? Element ?: continue
            val ref = cEl.getAttribute("r")
            val (r, c) = parseCellRef(ref) ?: continue
            maxRow = maxOf(maxRow, r + 1)
            maxCol = maxOf(maxCol, c + 1)

            val type = cEl.getAttribute("t")
            val styleId = cEl.getAttribute("s").takeIf { it.isNotBlank() }
            val fText = firstChildLocal(cEl, "f")?.textContent?.takeIf { it.isNotBlank() }
            val vText = firstChildLocal(cEl, "v")?.textContent.orEmpty()
            val isText = firstChildLocal(cEl, "is")?.let { isEl ->
                val tList = isEl.getElementsByTagNameNS("*", "t")
                buildString { for (k in 0 until tList.length) append(tList.item(k).textContent ?: "") }
            }.orEmpty()

            val resolvedValue = when (type) {
                "s" -> {
                    val idx = vText.toIntOrNull()
                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else vText
                }
                "inlineStr" -> isText
                "b" -> if (vText == "1") "TRUE" else "FALSE"
                else -> vText
            }

            val rawInput = if (fText != null) "=$fText" else resolvedValue
            cells[r to c] = XlsxCellData(
                rowIndex = r,
                colIndex = c,
                rawInput = rawInput,
                displayValue = resolvedValue,
                formula = fText,
                styleId = styleId
            )
        }

        val recalculated = recalculateFormulas(cells)
        return XlsxSheetData(
            name = name,
            zipPath = zipPath,
            rowCount = maxOf(maxRow, 8),
            colCount = maxOf(maxCol, 5),
            cells = recalculated
        )
    }

    /**
     * Evaluates simple formulas: SUM, AVERAGE, MIN, MAX, COUNT, and basic binary arithmetic (+ - * /)
     * referencing cells/ranges like =SUM(A1:A5) or =A1+B2*1.1.
     */
    fun recalculateFormulas(cells: Map<Pair<Int, Int>, XlsxCellData>): Map<Pair<Int, Int>, XlsxCellData> {
        val result = cells.toMutableMap()
        // Two passes handle simple one-level dependent formulas cleanly
        repeat(2) {
            for ((key, cell) in result.entries.toList()) {
                val f = cell.formula ?: continue
                val computed = evaluateFormula(f, result)
                if (computed != null) {
                    result[key] = cell.copy(displayValue = formatNumber(computed))
                }
            }
        }
        return result
    }

    private fun evaluateFormula(formulaRaw: String, cells: Map<Pair<Int, Int>, XlsxCellData>): Double? {
        val f = formulaRaw.trim().removePrefix("=").trim()
        val funcMatch = Regex("^(SUM|AVERAGE|AVG|MIN|MAX|COUNT)\\((.+)\\)$", RegexOption.IGNORE_CASE).matchEntire(f)
        if (funcMatch != null) {
            val fn = funcMatch.groupValues[1].uppercase(Locale.US)
            val arg = funcMatch.groupValues[2].trim()
            val nums = extractNumbersFromArgs(arg, cells)
            if (nums.isEmpty() && fn != "COUNT") return 0.0
            return when (fn) {
                "SUM" -> nums.sum()
                "AVERAGE", "AVG" -> nums.average()
                "MIN" -> nums.minOrNull() ?: 0.0
                "MAX" -> nums.maxOrNull() ?: 0.0
                "COUNT" -> nums.size.toDouble()
                else -> null
            }
        }

        // Replace cell refs like A1, B12 with numeric values and evaluate simple arithmetic
        val substituted = Regex("\\b([A-Z]{1,3})(\\d+)\\b").replace(f.uppercase(Locale.US)) { m ->
            val coord = parseCellRef(m.value)
            val v = coord?.let { cells[it]?.displayValue?.toDoubleOrNull() } ?: 0.0
            v.toString()
        }
        return evalSimpleArithmetic(substituted)
    }

    private fun extractNumbersFromArgs(arg: String, cells: Map<Pair<Int, Int>, XlsxCellData>): List<Double> {
        val list = mutableListOf<Double>()
        for (part in arg.split(',', ';')) {
            val p = part.trim()
            if (p.contains(":")) {
                val sides = p.split(':')
                if (sides.size == 2) {
                    val start = parseCellRef(sides[0].trim())
                    val end = parseCellRef(sides[1].trim())
                    if (start != null && end != null) {
                        for (r in minOf(start.first, end.first)..maxOf(start.first, end.first)) {
                            for (c in minOf(start.second, end.second)..maxOf(start.second, end.second)) {
                                cells[r to c]?.displayValue?.toDoubleOrNull()?.let { list += it }
                            }
                        }
                    }
                }
            } else {
                val coord = parseCellRef(p)
                if (coord != null) {
                    cells[coord]?.displayValue?.toDoubleOrNull()?.let { list += it }
                } else {
                    p.toDoubleOrNull()?.let { list += it }
                }
            }
        }
        return list
    }

    private fun evalSimpleArithmetic(expr: String): Double? {
        val clean = expr.replace(" ", "")
        if (clean.isEmpty()) return null
        return runCatching {
            object {
                var pos = -1
                var ch = 0
                fun nextChar() { ch = if (++pos < clean.length) clean[pos].code else -1 }
                fun eat(charToEat: Int): Boolean {
                    while (ch == ' '.code) nextChar()
                    if (ch == charToEat) { nextChar(); return true }
                    return false
                }
                fun parse(): Double {
                    nextChar()
                    val x = parseExpression()
                    if (pos < clean.length) throw IllegalArgumentException("Unexpected char")
                    return x
                }
                fun parseExpression(): Double {
                    var x = parseTerm()
                    while (true) {
                        when {
                            eat('+'.code) -> x += parseTerm()
                            eat('-'.code) -> x -= parseTerm()
                            else -> return x
                        }
                    }
                }
                fun parseTerm(): Double {
                    var x = parseFactor()
                    while (true) {
                        when {
                            eat('*'.code) -> x *= parseFactor()
                            eat('/'.code) -> {
                                val d = parseFactor()
                                if (d == 0.0) throw ArithmeticException("Div by 0")
                                x /= d
                            }
                            else -> return x
                        }
                    }
                }
                fun parseFactor(): Double {
                    if (eat('+'.code)) return parseFactor()
                    if (eat('-'.code)) return -parseFactor()
                    val startPos = pos
                    return if (eat('('.code)) {
                        val x = parseExpression()
                        eat(')'.code)
                        x
                    } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                        while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                        clean.substring(startPos, pos).toDouble()
                    } else {
                        throw IllegalArgumentException("Bad factor")
                    }
                }
            }.parse()
        }.getOrNull()
    }

    private fun firstChildLocal(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.localName == localName) return n as Element
        }
        return null
    }

    private fun formatNumber(value: Double): String {
        return if (value % 1.0 == 0.0 && value < 1e12 && value > -1e12) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }

    companion object {
        fun colIndexToLetters(colIndex: Int): String {
            var n = colIndex
            val sb = StringBuilder()
            while (n >= 0) {
                sb.append(('A'.code + (n % 26)).toChar())
                n = (n / 26) - 1
            }
            return sb.reverse().toString()
        }

        fun parseCellRef(ref: String): Pair<Int, Int>? {
            val m = Regex("^([A-Za-z]{1,3})(\\d+)$").matchEntire(ref.trim()) ?: return null
            val colLetters = m.groupValues[1].uppercase(Locale.US)
            val rowNum = m.groupValues[2].toIntOrNull() ?: return null
            var col = 0
            for (ch in colLetters) {
                col = col * 26 + (ch - 'A' + 1)
            }
            return (rowNum - 1) to (col - 1)
        }
    }
}
