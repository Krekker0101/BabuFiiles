package com.example.ui.screens.office

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DocBoxApp
import com.example.domain.model.DocFormat
import com.example.domain.model.ScannerPageSize
import com.example.engine.common.SafeFileOps
import com.example.engine.office.*
import com.example.engine.pdf.PdfEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.lingala.zip4j.ZipFile
import java.io.File

sealed interface EditorContent {
    data class Text(val state: TextDocState) : EditorContent
    data class Docx(val state: DocxDocState, val selectedBlockId: String? = null) : EditorContent
    data class Xlsx(val state: XlsxDocState, val selectedRow: Int = 0, val selectedCol: Int = 0) : EditorContent
    data class Pptx(val state: PptxDocState, val activeSlideIdx: Int = 0) : EditorContent
    data class ImageDoc(val state: ImageDocState) : EditorContent
    data class LegacyReadOnly(val previewText: String, val format: DocFormat) : EditorContent
}

data class OfficeEditorUiState(
    val uriString: String = "",
    val displayName: String = "",
    val format: DocFormat = DocFormat.UNKNOWN,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val content: EditorContent? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasPendingDraftPrompt: Boolean = false,
    val statusMessage: String? = null
)

class OfficeEditorViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp
    private val repo = app.documentRepository

    private val _uiState = MutableStateFlow(OfficeEditorUiState())
    val uiState: StateFlow<OfficeEditorUiState> = _uiState.asStateFlow()

    private val textHandlerMap = mutableMapOf<DocFormat, TextCodeFormatHandler>()
    private val docxHandler = DocxFormatHandler()
    private val xlsxHandler = XlsxFormatHandler()
    private val pptxHandler = PptxFormatHandler()
    private val imageHandler = ImageFormatHandler()

    private val undoStack = ArrayDeque<EditorContent>()
    private val redoStack = ArrayDeque<EditorContent>()

    private var workingFile: File? = null
    private var loadedUri: Uri? = null
    private var pendingRestorableDraft: String? = null
    private var autosaveJob: Job? = null

    fun load(uriString: String, displayName: String, formatName: String) {
        if (loadedUri?.toString() == uriString && workingFile?.exists() == true) return
        val uri = Uri.parse(uriString)
        loadedUri = uri
        val fmt = runCatching { DocFormat.valueOf(formatName) }.getOrDefault(
            DocFormat.fromFileNameAndMime(displayName, null)
        )

        _uiState.update {
            it.copy(uriString = uriString, displayName = displayName, format = fmt, isLoading = true, errorMessage = null)
        }

        viewModelScope.launch {
            val maxBytes = if (fmt.isTextCode || fmt == DocFormat.DOCX || fmt == DocFormat.XLSX || fmt == DocFormat.PPTX) {
                SafeFileOps.MAX_OFFICE_EDIT_BYTES
            } else {
                SafeFileOps.MAX_GENERAL_FILE_BYTES
            }
            val copyRes = SafeFileOps.copyUriToWorkingFile(app, uri, prefix = "ed_", suffix = ".${fmt.shortLabel.lowercase()}", maxBytes = maxBytes)
            copyRes.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
                return@launch
            }
            val file = copyRes.getOrThrow()
            workingFile?.delete()
            workingFile = file
            undoStack.clear()
            redoStack.clear()

            val loaded: Result<EditorContent> = when {
                fmt.isTextCode -> {
                    val h = textHandlerMap.getOrPut(fmt) { TextCodeFormatHandler(fmt) }
                    h.open(file, displayName).map { EditorContent.Text(it) }
                }
                fmt == DocFormat.DOCX -> docxHandler.open(file, displayName).map {
                    EditorContent.Docx(it, it.blocks.firstOrNull()?.id)
                }
                fmt == DocFormat.XLSX -> xlsxHandler.open(file, displayName).map { EditorContent.Xlsx(it) }
                fmt == DocFormat.PPTX -> pptxHandler.open(file, displayName).map { EditorContent.Pptx(it) }
                fmt == DocFormat.IMAGE -> imageHandler.open(file, displayName).map { EditorContent.ImageDoc(it) }
                fmt.isLegacyOffice -> LegacyOfficeReader.extractReadablePreview(file, fmt).map {
                    EditorContent.LegacyReadOnly(it, fmt)
                }
                else -> Result.failure(IllegalStateException("Unsupported format for inline editing"))
            }

            loaded.onSuccess { editorContent ->
                val savedDraft = if (fmt.isTextCode) repo.getDraft(uriString) else null
                pendingRestorableDraft = savedDraft?.draftContent?.takeIf {
                    editorContent is EditorContent.Text && it != editorContent.state.text
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        content = editorContent,
                        hasPendingDraftPrompt = pendingRestorableDraft != null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = err.message ?: "Cannot parse document")
                }
            }
        }
    }

    fun restoreDraft() {
        val draft = pendingRestorableDraft ?: return
        val cur = _uiState.value.content as? EditorContent.Text ?: return
        applyMutation(cur.copy(state = cur.state.copy(text = draft)))
        pendingRestorableDraft = null
        _uiState.update { it.copy(hasPendingDraftPrompt = false) }
    }

    fun discardDraft() {
        pendingRestorableDraft = null
        _uiState.update { it.copy(hasPendingDraftPrompt = false) }
        viewModelScope.launch { repo.clearDraft(_uiState.value.uriString) }
    }

    fun editText(newText: String) {
        val cur = _uiState.value.content as? EditorContent.Text ?: return
        val h = textHandlerMap.getOrPut(cur.state.format) { TextCodeFormatHandler(cur.state.format) }
        val next = h.edit(cur.state, TextEditAction.ReplaceText(newText))
        applyMutation(cur.copy(state = next))
        scheduleAutosave(newText)
    }

    fun selectDocxBlock(blockId: String) {
        val cur = _uiState.value.content as? EditorContent.Docx ?: return
        _uiState.update { it.copy(content = cur.copy(selectedBlockId = blockId)) }
    }

    fun editDocx(action: DocxEditAction) {
        val cur = _uiState.value.content as? EditorContent.Docx ?: return
        val next = docxHandler.edit(cur.state, action)
        val sel = if (action is DocxEditAction.AddParagraph) next.blocks.lastOrNull()?.id else cur.selectedBlockId
        applyMutation(cur.copy(state = next, selectedBlockId = sel))
    }

    fun selectXlsxCell(row: Int, col: Int) {
        val cur = _uiState.value.content as? EditorContent.Xlsx ?: return
        _uiState.update { it.copy(content = cur.copy(selectedRow = row, selectedCol = col)) }
    }

    fun editXlsx(action: XlsxEditAction) {
        val cur = _uiState.value.content as? EditorContent.Xlsx ?: return
        val next = xlsxHandler.edit(cur.state, action)
        applyMutation(cur.copy(state = next))
    }

    fun selectPptxSlide(idx: Int) {
        val cur = _uiState.value.content as? EditorContent.Pptx ?: return
        _uiState.update {
            it.copy(content = cur.copy(activeSlideIdx = idx.coerceIn(0, (cur.state.slides.size - 1).coerceAtLeast(0))))
        }
    }

    fun editPptx(action: PptxEditAction) {
        val cur = _uiState.value.content as? EditorContent.Pptx ?: return
        val next = pptxHandler.edit(cur.state, action)
        val nextIdx = when (action) {
            is PptxEditAction.MoveSlide -> action.toIdx.coerceIn(0, next.slides.lastIndex)
            is PptxEditAction.DeleteSlide -> cur.activeSlideIdx.coerceIn(0, next.slides.lastIndex)
            else -> cur.activeSlideIdx
        }
        applyMutation(cur.copy(state = next, activeSlideIdx = nextIdx))
    }

    fun editImage(action: ImageEditAction) {
        val cur = _uiState.value.content as? EditorContent.ImageDoc ?: return
        val next = imageHandler.edit(cur.state, action)
        applyMutation(cur.copy(state = next))
    }

    fun undo() {
        val cur = _uiState.value.content ?: return
        if (undoStack.isEmpty()) return
        redoStack.addLast(cur)
        val prev = undoStack.removeLast()
        _uiState.update {
            it.copy(content = prev, canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty())
        }
    }

    fun redo() {
        val cur = _uiState.value.content ?: return
        if (redoStack.isEmpty()) return
        undoStack.addLast(cur)
        val next = redoStack.removeLast()
        _uiState.update {
            it.copy(content = next, canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty())
        }
    }

    private fun applyMutation(nextContent: EditorContent) {
        val prev = _uiState.value.content
        if (prev != null) {
            if (undoStack.size >= 40) undoStack.removeFirst()
            undoStack.addLast(prev)
        }
        redoStack.clear()
        _uiState.update {
            it.copy(content = nextContent, canUndo = undoStack.isNotEmpty(), canRedo = false)
        }
    }

    private fun scheduleAutosave(text: String) {
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(800)
            repo.saveDraft(_uiState.value.uriString, text)
        }
    }

    fun save(targetUri: Uri? = null, successMessage: String) {
        val content = _uiState.value.content ?: return
        val destUri = targetUri ?: loadedUri ?: return
        val srcFile = workingFile ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val tempOut = File.createTempFile("save_", ".tmp", app.cacheDir)
            try {
                val saveRes = when (content) {
                    is EditorContent.Text -> textHandlerMap.getOrPut(content.state.format) {
                        TextCodeFormatHandler(content.state.format)
                    }.save(content.state, tempOut)
                    is EditorContent.Docx -> docxHandler.save(content.state, tempOut)
                    is EditorContent.Xlsx -> xlsxHandler.save(content.state, tempOut)
                    is EditorContent.Pptx -> pptxHandler.save(content.state, tempOut)
                    is EditorContent.ImageDoc -> imageHandler.save(content.state, tempOut)
                    is EditorContent.LegacyReadOnly -> Result.failure(IllegalStateException("Read-only format"))
                }
                saveRes.getOrThrow()

                val isOoxml = content is EditorContent.Docx || content is EditorContent.Xlsx || content is EditorContent.Pptx
                val validator: (File) -> Boolean = { f ->
                    f.exists() && (!isOoxml || (f.length() > 0 && runCatching { ZipFile(f).isValidZipFile }.getOrDefault(false)))
                }

                SafeFileOps.atomicWriteTempToUri(app, tempOut, destUri, validator).getOrThrow()
                SafeFileOps.atomicReplaceLocalFile(tempOut, srcFile, validator)
                repo.clearDraft(_uiState.value.uriString)
                _uiState.update { it.copy(isSaving = false, statusMessage = successMessage) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message ?: "Save failed") }
            } finally {
                tempOut.delete()
            }
        }
    }

    fun exportToPdf(destUri: Uri, savedMsg: String) {
        val content = _uiState.value.content ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val tempPdf = File.createTempFile("exp_", ".pdf", app.cacheDir)
            try {
                when (content) {
                    is EditorContent.ImageDoc -> {
                        val processedImg = File.createTempFile("imgpdf_", ".jpg", app.cacheDir)
                        try {
                            imageHandler.save(content.state, processedImg).getOrThrow()
                            PdfEngine.saveImagesToPdf(listOf(processedImg to ScannerPageSize.A4), tempPdf, 84).getOrThrow()
                        } finally {
                            processedImg.delete()
                        }
                    }
                    else -> {
                        val rendered = when (content) {
                            is EditorContent.Text -> content.state.text
                            is EditorContent.Docx -> docxHandler.render(content.state)
                            is EditorContent.Xlsx -> xlsxHandler.render(content.state)
                            is EditorContent.Pptx -> pptxHandler.render(content.state)
                            is EditorContent.LegacyReadOnly -> content.previewText
                            is EditorContent.ImageDoc -> ""
                        }
                        PdfExportHelper.exportLinesToPdf(
                            context = app,
                            title = _uiState.value.displayName,
                            lines = rendered.lines(),
                            outFile = tempPdf
                        ).getOrThrow()
                    }
                }
                SafeFileOps.atomicWriteTempToUri(app, tempPdf, destUri) { PdfEngine.validatePdf(it) }.getOrThrow()
                _uiState.update { it.copy(isSaving = false, statusMessage = savedMsg) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message ?: "PDF export failed") }
            } finally {
                tempPdf.delete()
            }
        }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        workingFile?.delete()
    }
}
