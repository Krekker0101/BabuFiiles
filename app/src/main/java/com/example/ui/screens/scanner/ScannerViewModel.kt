package com.example.ui.screens.scanner

import android.app.Application
import android.graphics.Bitmap
import android.graphics.PointF
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DocBoxApp
import com.example.domain.model.DocFormat
import com.example.domain.model.NormalizedQuad
import com.example.domain.model.ScanFilter
import com.example.domain.model.ScannedPage
import com.example.domain.model.ScannerPageSize
import com.example.engine.common.SafeFileOps
import com.example.engine.pdf.PdfEngine
import com.example.engine.scanner.DocumentDetector
import com.example.engine.scanner.ScanImageProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class ScannerStage {
    CAMERA,
    REVIEW_AND_CROP
}

data class ScannerUiState(
    val stage: ScannerStage = ScannerStage.CAMERA,
    val autoCaptureEnabled: Boolean = true,
    val batchMode: Boolean = false,
    val flashEnabled: Boolean = false,
    val liveQuad: NormalizedQuad? = null,
    val detectedSize: ScannerPageSize = ScannerPageSize.A4,
    val stabilityProgress: Float = 0f,
    val isSharp: Boolean = false,
    val pages: List<ScannedPage> = emptyList(),
    val activePageIndex: Int = 0,
    val activePreviewBitmap: Bitmap? = null,
    val activeRawBitmap: Bitmap? = null,
    val showCornerEditor: Boolean = false,
    val jpegQuality: Int = 80,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val existingPdfTargetUri: Uri? = null,
    val existingPdfPageCount: Int = 0
)

class ScannerViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp
    private val repo = app.documentRepository

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val scanDir = File(app.cacheDir, "scans_${System.currentTimeMillis()}").apply { mkdirs() }
    private var lastStableQuad: NormalizedQuad? = null
    private var stableStartMs: Long = 0L
    private var lastAutoCaptureMs: Long = 0L

    fun toggleAutoCapture() {
        _uiState.update { it.copy(autoCaptureEnabled = !it.autoCaptureEnabled, stabilityProgress = 0f) }
    }

    fun toggleBatchMode() {
        _uiState.update { it.copy(batchMode = !it.batchMode) }
    }

    fun toggleFlash() {
        _uiState.update { it.copy(flashEnabled = !it.flashEnabled) }
    }

    fun setStage(stage: ScannerStage) {
        _uiState.update { it.copy(stage = stage) }
    }

    /**
     * Called from CameraX ImageAnalysis on background thread.
     * Returns true when auto-capture threshold (~1000 ms steady & sharp) is reached.
     */
    fun onFrameAnalyzed(
        yBytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        rotationDegrees: Int
    ): Boolean {
        if (_uiState.value.stage != ScannerStage.CAMERA || _uiState.value.isBusy) return false
        val res = DocumentDetector.analyzeLuminanceFrame(yBytes, width, height, rowStride, rotationDegrees)
        val quad = res.quad
        val now = System.currentTimeMillis()
        var triggerCapture = false
        var progress = 0f

        if (quad != null && res.isSharp && _uiState.value.autoCaptureEnabled) {
            val prev = lastStableQuad
            if (prev != null && DocumentDetector.isQuadStable(prev, quad)) {
                val elapsed = now - stableStartMs
                progress = (elapsed / 1000f).coerceIn(0f, 1f)
                if (elapsed >= 1000L && (now - lastAutoCaptureMs) > 2500L) {
                    triggerCapture = true
                    lastAutoCaptureMs = now
                    stableStartMs = now
                }
            } else {
                lastStableQuad = quad
                stableStartMs = now
            }
        } else {
            lastStableQuad = quad
            stableStartMs = now
        }

        _uiState.update {
            it.copy(
                liveQuad = quad,
                detectedSize = res.detectedSize,
                isSharp = res.isSharp,
                stabilityProgress = progress
            )
        }
        return triggerCapture
    }

    fun createTempCaptureFile(): File = File(scanDir, "raw_${UUID.randomUUID()}.jpg")

    fun onPhotoCaptured(rawFile: File, fallbackQuad: NormalizedQuad? = null, sizeGuess: ScannerPageSize? = null) {
        val quad = fallbackQuad ?: _uiState.value.liveQuad ?: NormalizedQuad.defaultInset(0.08f)
        val size = sizeGuess ?: _uiState.value.detectedSize
        val pageId = UUID.randomUUID().toString()
        val processedFile = File(scanDir, "proc_$pageId.jpg")

        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = ScanImageProcessor.processScanToFile(
                rawImageFile = rawFile,
                outFile = processedFile,
                quad = quad,
                rotationDegrees = 0,
                filter = ScanFilter.ENHANCE_TEXT,
                jpegQuality = _uiState.value.jpegQuality
            )
            res.onSuccess {
                val newPage = ScannedPage(
                    id = pageId,
                    rawImagePath = rawFile.absolutePath,
                    processedImagePath = processedFile.absolutePath,
                    quad = quad,
                    rotationDegrees = 0,
                    filter = ScanFilter.ENHANCE_TEXT,
                    detectedSize = size
                )
                val updatedPages = _uiState.value.pages + newPage
                val newIdx = updatedPages.lastIndex
                val nextStage = if (_uiState.value.batchMode) ScannerStage.CAMERA else ScannerStage.REVIEW_AND_CROP
                _uiState.update {
                    it.copy(
                        pages = updatedPages,
                        activePageIndex = newIdx,
                        stage = nextStage,
                        isBusy = false,
                        stabilityProgress = 0f
                    )
                }
                if (nextStage == ScannerStage.REVIEW_AND_CROP) {
                    loadActiveBitmaps()
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, statusMessage = err.message ?: "Scan error") }
            }
        }
    }

    fun importFromPhotoUri(uri: Uri) {
        viewModelScope.launch {
            val raw = createTempCaptureFile()
            SafeFileOps.copyUriToWorkingFile(app, uri, prefix = "pick_", suffix = ".jpg").onSuccess { tmp ->
                tmp.copyTo(raw, overwrite = true)
                tmp.delete()
                onPhotoCaptured(raw, NormalizedQuad.defaultInset(0.05f), ScannerPageSize.A4)
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun selectPage(index: Int) {
        if (index !in _uiState.value.pages.indices) return
        _uiState.update { it.copy(activePageIndex = index, showCornerEditor = false) }
        loadActiveBitmaps()
    }

    fun toggleCornerEditor() {
        _uiState.update { it.copy(showCornerEditor = !it.showCornerEditor) }
    }

    fun updateActiveCorners(newQuad: NormalizedQuad) {
        val page = _uiState.value.pages.getOrNull(_uiState.value.activePageIndex) ?: return
        reprocessActivePage(page.copy(quad = newQuad))
    }

    fun setFilter(filter: ScanFilter) {
        val page = _uiState.value.pages.getOrNull(_uiState.value.activePageIndex) ?: return
        reprocessActivePage(page.copy(filter = filter))
    }

    fun rotateActive90() {
        val page = _uiState.value.pages.getOrNull(_uiState.value.activePageIndex) ?: return
        reprocessActivePage(page.copy(rotationDegrees = (page.rotationDegrees + 90) % 360))
    }

    fun setPageSize(size: ScannerPageSize) {
        val idx = _uiState.value.activePageIndex
        val pages = _uiState.value.pages.toMutableList()
        val p = pages.getOrNull(idx) ?: return
        pages[idx] = p.copy(detectedSize = size)
        _uiState.update { it.copy(pages = pages) }
    }

    fun movePage(delta: Int) {
        val idx = _uiState.value.activePageIndex
        val target = idx + delta
        val list = _uiState.value.pages.toMutableList()
        if (target !in list.indices) return
        val item = list.removeAt(idx)
        list.add(target, item)
        _uiState.update { it.copy(pages = list, activePageIndex = target) }
    }

    fun deleteActivePage() {
        val idx = _uiState.value.activePageIndex
        val list = _uiState.value.pages.toMutableList()
        if (idx !in list.indices) return
        list.removeAt(idx)
        if (list.isEmpty()) {
            _uiState.update { it.copy(pages = emptyList(), stage = ScannerStage.CAMERA, activePreviewBitmap = null, activeRawBitmap = null) }
        } else {
            _uiState.update { it.copy(pages = list, activePageIndex = idx.coerceAtMost(list.lastIndex)) }
            loadActiveBitmaps()
        }
    }

    fun setJpegQuality(q: Int) {
        _uiState.update { it.copy(jpegQuality = q.coerceIn(70, 85)) }
    }

    private fun reprocessActivePage(updated: ScannedPage) {
        val idx = _uiState.value.activePageIndex
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            ScanImageProcessor.processScanToFile(
                rawImageFile = File(updated.rawImagePath),
                outFile = File(updated.processedImagePath),
                quad = updated.quad,
                rotationDegrees = updated.rotationDegrees,
                filter = updated.filter,
                jpegQuality = _uiState.value.jpegQuality
            ).onSuccess {
                val list = _uiState.value.pages.toMutableList()
                if (idx in list.indices) list[idx] = updated
                _uiState.update { it.copy(pages = list, isBusy = false, showCornerEditor = false) }
                loadActiveBitmaps()
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
            }
        }
    }

    fun loadActiveBitmaps() {
        val page = _uiState.value.pages.getOrNull(_uiState.value.activePageIndex) ?: return
        viewModelScope.launch {
            val proc = ScanImageProcessor.decodeBoundedBitmap(File(page.processedImagePath), maxDim = 1280)
            val raw = ScanImageProcessor.decodeBoundedBitmap(File(page.rawImagePath), maxDim = 1280)
            _uiState.update { it.copy(activePreviewBitmap = proc, activeRawBitmap = raw) }
        }
    }

    fun inspectExistingPdfForAppend(pdfUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val copyRes = SafeFileOps.copyUriToWorkingFile(app, pdfUri, prefix = "appnd_", suffix = ".pdf")
            copyRes.onSuccess { file ->
                val count = PdfEngine.getPageCount(file).getOrNull()
                file.delete()
                if (count != null && count > 0) {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            existingPdfTargetUri = pdfUri,
                            existingPdfPageCount = count
                        )
                    }
                } else {
                    _uiState.update { it.copy(isBusy = false, statusMessage = "Selected file is not a valid PDF") }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
            }
        }
    }

    fun clearAppendTarget() {
        _uiState.update { it.copy(existingPdfTargetUri = null, existingPdfPageCount = 0) }
    }

    fun saveAsNewPdf(targetUri: Uri, onSaved: (Uri, String) -> Unit) {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val tempPdf = File(scanDir, "out_${System.currentTimeMillis()}.pdf")
            try {
                val pairs = pages.map { File(it.processedImagePath) to it.detectedSize }
                PdfEngine.saveImagesToPdf(
                    imageFilesAndSizes = pairs,
                    outFile = tempPdf,
                    jpegQuality = _uiState.value.jpegQuality
                ).getOrThrow()
                SafeFileOps.atomicWriteTempToUri(app, tempPdf, targetUri) { PdfEngine.validatePdf(it) }.getOrThrow()
                SafeFileOps.tryTakePersistablePermission(app, targetUri)
                val info = SafeFileOps.resolveUriInfo(app, targetUri)
                repo.recordOpen(targetUri.toString(), info.displayName, DocFormat.PDF.name, tempPdf.length())
                _uiState.update { it.copy(isBusy = false) }
                onSaved(targetUri, info.displayName)
            } catch (t: Throwable) {
                _uiState.update { it.copy(isBusy = false, statusMessage = t.message ?: "Failed to save PDF") }
            } finally {
                tempPdf.delete()
            }
        }
    }

    fun appendToExistingPdf(insertAfterPage0: Int?, onSaved: (Uri, String) -> Unit) {
        val targetUri = _uiState.value.existingPdfTargetUri ?: return
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val existingLocal = SafeFileOps.copyUriToWorkingFile(app, targetUri, prefix = "ex_", suffix = ".pdf")
                .getOrElse { err ->
                    _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    return@launch
                }
            val tempOut = File(scanDir, "merged_scan_${System.currentTimeMillis()}.pdf")
            try {
                val pairs = pages.map { File(it.processedImagePath) to it.detectedSize }
                PdfEngine.saveImagesToPdf(
                    imageFilesAndSizes = pairs,
                    outFile = tempOut,
                    jpegQuality = _uiState.value.jpegQuality,
                    existingPdfFile = existingLocal,
                    insertAfterPageIndex = insertAfterPage0
                ).getOrThrow()
                SafeFileOps.atomicWriteTempToUri(app, tempOut, targetUri) { PdfEngine.validatePdf(it) }.getOrThrow()
                val info = SafeFileOps.resolveUriInfo(app, targetUri)
                repo.recordOpen(targetUri.toString(), info.displayName, DocFormat.PDF.name, tempOut.length())
                _uiState.update { it.copy(isBusy = false, existingPdfTargetUri = null) }
                onSaved(targetUri, info.displayName)
            } catch (t: Throwable) {
                _uiState.update { it.copy(isBusy = false, statusMessage = t.message ?: "Append failed") }
            } finally {
                existingLocal.delete()
                tempOut.delete()
            }
        }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        scanDir.deleteRecursively()
    }
}
