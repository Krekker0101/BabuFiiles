package com.example.ui.screens.pdf

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DocBoxApp
import com.example.data.db.PdfBookmarkEntity
import com.example.engine.common.SafeFileOps
import com.example.engine.pdf.PdfAnnotationDraft
import com.example.engine.pdf.PdfEngine
import com.example.engine.pdf.PdfSearchHit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class PdfToolMode {
    VIEW, HIGHLIGHT, DRAW, TEXT, SIGNATURE, STAMP
}

data class PdfUiState(
    val uriString: String = "",
    val displayName: String = "",
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val pageCount: Int = 0,
    val currentPage: Int = 0,
    val currentBitmap: Bitmap? = null,
    val thumbnails: Map<Int, Bitmap> = emptyMap(),
    val bookmarks: List<PdfBookmarkEntity> = emptyList(),
    val toolMode: PdfToolMode = PdfToolMode.VIEW,
    val pendingAnnotations: List<PdfAnnotationDraft> = emptyList(),
    val redoAnnotations: List<PdfAnnotationDraft> = emptyList(),
    val searchQuery: String = "",
    val searchHits: List<PdfSearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val statusMessage: String? = null,
    val activeStampLabel: String = "КОПИЯ"
)

class PdfViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp
    private val repo = app.documentRepository

    private val _uiState = MutableStateFlow(PdfUiState())
    val uiState: StateFlow<PdfUiState> = _uiState.asStateFlow()

    private var workingFile: File? = null
    private var loadedUri: Uri? = null

    fun load(uriString: String, displayName: String) {
        if (loadedUri?.toString() == uriString && workingFile?.exists() == true) return
        val uri = Uri.parse(uriString)
        loadedUri = uri
        _uiState.update { it.copy(uriString = uriString, displayName = displayName, isLoading = true, errorMessage = null) }

        viewModelScope.launch {
            repo.observeBookmarks(uriString).collectLatest { bms ->
                _uiState.update { it.copy(bookmarks = bms) }
            }
        }

        viewModelScope.launch {
            val copyRes = SafeFileOps.copyUriToWorkingFile(app, uri, prefix = "pdf_", suffix = ".pdf")
            copyRes.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message ?: "Cannot read PDF") }
                return@launch
            }
            val file = copyRes.getOrThrow()
            if (!PdfEngine.validatePdf(file)) {
                file.delete()
                _uiState.update { it.copy(isLoading = false, errorMessage = "Corrupted or non-PDF file") }
                return@launch
            }
            workingFile?.delete()
            workingFile = file
            refreshPagesAndRender(targetPage = 0)
        }
    }

    private suspend fun refreshPagesAndRender(targetPage: Int) {
        val file = workingFile ?: return
        val countRes = PdfEngine.getPageCount(file)
        countRes.onFailure { err ->
            _uiState.update { it.copy(isLoading = false, errorMessage = err.message ?: "Failed to render PDF") }
            return
        }
        val count = countRes.getOrThrow().coerceAtLeast(1)
        val safePage = targetPage.coerceIn(0, count - 1)
        val bmp = PdfEngine.renderPageBitmap(file, safePage, targetWidthPx = 1280).getOrNull()

        // Render thumbnails lazily (up to first 24 pages immediately for low RAM)
        val thumbs = mutableMapOf<Int, Bitmap>()
        val thumbLimit = minOf(count, 24)
        for (i in 0 until thumbLimit) {
            PdfEngine.renderPageBitmap(file, i, targetWidthPx = 140).getOrNull()?.let { thumbs[i] = it }
        }

        _uiState.update {
            it.copy(
                isLoading = false,
                errorMessage = null,
                pageCount = count,
                currentPage = safePage,
                currentBitmap = bmp,
                thumbnails = thumbs
            )
        }
    }

    fun selectPage(index: Int) {
        val file = workingFile ?: return
        val safe = index.coerceIn(0, (_uiState.value.pageCount - 1).coerceAtLeast(0))
        viewModelScope.launch {
            val bmp = PdfEngine.renderPageBitmap(file, safe, targetWidthPx = 1280).getOrNull()
            _uiState.update { it.copy(currentPage = safe, currentBitmap = bmp) }
            repo.updateLastPage(_uiState.value.uriString, safe)
        }
    }

    fun setToolMode(mode: PdfToolMode) {
        _uiState.update { it.copy(toolMode = mode) }
    }

    fun setActiveStamp(label: String) {
        _uiState.update { it.copy(activeStampLabel = label) }
    }

    fun addAnnotation(draft: PdfAnnotationDraft) {
        _uiState.update {
            it.copy(
                pendingAnnotations = it.pendingAnnotations + draft,
                redoAnnotations = emptyList()
            )
        }
    }

    fun undoAnnotation() {
        _uiState.update { st ->
            if (st.pendingAnnotations.isEmpty()) st
            else {
                val last = st.pendingAnnotations.last()
                st.copy(
                    pendingAnnotations = st.pendingAnnotations.dropLast(1),
                    redoAnnotations = st.redoAnnotations + last
                )
            }
        }
    }

    fun redoAnnotation() {
        _uiState.update { st ->
            if (st.redoAnnotations.isEmpty()) st
            else {
                val last = st.redoAnnotations.last()
                st.copy(
                    pendingAnnotations = st.pendingAnnotations + last,
                    redoAnnotations = st.redoAnnotations.dropLast(1)
                )
            }
        }
    }

    fun toggleBookmarkCurrentPage() {
        val st = _uiState.value
        val exists = st.bookmarks.any { it.pageIndex == st.currentPage }
        viewModelScope.launch {
            repo.toggleBookmark(st.uriString, st.currentPage, exists)
        }
    }

    fun updateSearchQuery(q: String) {
        _uiState.update { it.copy(searchQuery = q) }
    }

    fun runSearch() {
        val file = workingFile ?: return
        val q = _uiState.value.searchQuery.trim()
        if (q.isEmpty()) {
            _uiState.update { it.copy(searchHits = emptyList()) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            val res = PdfEngine.searchText(file, q)
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchHits = res.getOrDefault(emptyList())
                )
            }
        }
    }

    fun saveAnnotations(targetUri: Uri? = null, successMessage: String) {
        val src = workingFile ?: return
        val destUri = targetUri ?: loadedUri ?: return
        val annots = _uiState.value.pendingAnnotations
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val tempOut = File.createTempFile("pdf_save_", ".pdf", app.cacheDir)
            try {
                if (annots.isNotEmpty()) {
                    PdfEngine.applyAnnotations(app, src, tempOut, annots).getOrThrow()
                } else {
                    src.copyTo(tempOut, overwrite = true)
                }
                SafeFileOps.atomicWriteTempToUri(
                    context = app,
                    tempFile = tempOut,
                    targetUri = destUri,
                    validator = { PdfEngine.validatePdf(it) }
                ).getOrThrow()

                SafeFileOps.atomicReplaceLocalFile(tempOut, src) { PdfEngine.validatePdf(it) }
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        pendingAnnotations = emptyList(),
                        redoAnnotations = emptyList(),
                        statusMessage = successMessage
                    )
                }
                refreshPagesAndRender(_uiState.value.currentPage)
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message ?: "Save failed") }
            } finally {
                tempOut.delete()
            }
        }
    }

    fun rotateCurrentPage(degrees: Int) {
        mutatePdfStructure(_uiState.value.currentPage) { src, out ->
            PdfEngine.rotatePage(src, out, _uiState.value.currentPage, degrees)
        }
    }

    fun deletePage(pageIndex: Int) {
        mutatePdfStructure((pageIndex - 1).coerceAtLeast(0)) { src, out ->
            PdfEngine.deletePage(src, out, pageIndex)
        }
    }

    fun movePage(fromIdx: Int, toIdx: Int) {
        val count = _uiState.value.pageCount
        if (fromIdx !in 0 until count || toIdx !in 0 until count || fromIdx == toIdx) return
        val order = (0 until count).toMutableList()
        val item = order.removeAt(fromIdx)
        order.add(toIdx, item)
        mutatePdfStructure(toIdx) { src, out ->
            PdfEngine.reorderPages(src, out, order)
        }
    }

    fun mergeWithUri(otherPdfUri: Uri) {
        val src = workingFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val otherFile = SafeFileOps.copyUriToWorkingFile(app, otherPdfUri, prefix = "merge_", suffix = ".pdf")
                .getOrElse { err ->
                    _uiState.update { it.copy(isSaving = false, statusMessage = err.message) }
                    return@launch
                }
            val tempOut = File.createTempFile("merged_", ".pdf", app.cacheDir)
            try {
                if (!PdfEngine.validatePdf(otherFile)) throw IllegalStateException("Selected file is not a valid PDF")
                PdfEngine.mergePdfs(src, otherFile, tempOut).getOrThrow()
                SafeFileOps.atomicReplaceLocalFile(tempOut, src) { PdfEngine.validatePdf(it) }
                loadedUri?.let { uri ->
                    SafeFileOps.atomicWriteTempToUri(app, src, uri) { PdfEngine.validatePdf(it) }
                }
                _uiState.update { it.copy(isSaving = false, statusMessage = "PDF merged") }
                refreshPagesAndRender(_uiState.value.currentPage)
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message) }
            } finally {
                otherFile.delete()
                tempOut.delete()
            }
        }
    }

    fun splitRangeToUri(startPage1Based: Int, endPage1Based: Int, destUri: Uri, savedMsg: String) {
        val src = workingFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val tempOut = File.createTempFile("split_", ".pdf", app.cacheDir)
            try {
                PdfEngine.splitPdfRange(src, tempOut, startPage1Based - 1, endPage1Based - 1).getOrThrow()
                SafeFileOps.atomicWriteTempToUri(app, tempOut, destUri) { PdfEngine.validatePdf(it) }.getOrThrow()
                _uiState.update { it.copy(isSaving = false, statusMessage = savedMsg) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message) }
            } finally {
                tempOut.delete()
            }
        }
    }

    private fun mutatePdfStructure(nextPage: Int, block: suspend (src: File, out: File) -> Result<Unit>) {
        val src = workingFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val tempOut = File.createTempFile("pdf_mut_", ".pdf", app.cacheDir)
            try {
                block(src, tempOut).getOrThrow()
                SafeFileOps.atomicReplaceLocalFile(tempOut, src) { PdfEngine.validatePdf(it) }
                loadedUri?.let { uri ->
                    SafeFileOps.atomicWriteTempToUri(app, src, uri) { PdfEngine.validatePdf(it) }
                }
                _uiState.update { it.copy(isSaving = false) }
                refreshPagesAndRender(nextPage)
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSaving = false, statusMessage = t.message) }
            } finally {
                tempOut.delete()
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        workingFile?.delete()
    }
}
