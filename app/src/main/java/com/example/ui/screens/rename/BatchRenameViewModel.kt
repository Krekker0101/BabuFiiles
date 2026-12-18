package com.example.ui.screens.rename

import android.app.Application
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DocBoxApp
import com.example.domain.model.DocFormat
import com.example.engine.common.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BatchRenameUiState(
    val candidates: List<BatchRenameCandidate> = emptyList(),
    val previews: List<BatchRenamePreview> = emptyList(),
    val rule: BatchRenameRule = BatchRenameRule(),
    val folderName: String? = null,
    val existingSiblingNames: Set<String> = emptySet(),
    val filterOnlyDocsAndArchives: Boolean = true,
    val isLoading: Boolean = false,
    val isProcessing: Boolean = false,
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val progressName: String = "",
    val pendingFallbackPreviews: List<BatchRenamePreview> = emptyList(),
    val statusMessage: String? = null
)

class BatchRenameViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp

    private val _uiState = MutableStateFlow(BatchRenameUiState())
    val uiState: StateFlow<BatchRenameUiState> = _uiState.asStateFlow()

    fun loadFromMultipleUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, folderName = null, existingSiblingNames = emptySet()) }
            val loaded = withContext(Dispatchers.IO) {
                uris.mapIndexed { idx, uri ->
                    SafeFileOps.tryTakePersistablePermission(app, uri)
                    val info = SafeFileOps.resolveUriInfo(app, uri)
                    BatchRenameCandidate(
                        id = "${uri}_$idx",
                        uri = uri,
                        originalName = info.displayName,
                        sizeBytes = info.sizeBytes,
                        format = info.format,
                        isSelected = true,
                        isFromTree = false
                    )
                }
            }
            updateCandidatesAndPreviews(loaded, emptySet(), null)
        }
    }

    fun loadFromFolderTree(treeUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val result = withContext(Dispatchers.IO) {
                val root = DocumentFile.fromTreeUri(app, treeUri)
                val folderTitle = root?.name ?: "Folder"
                val files = root?.listFiles()?.filter { it.isFile && !it.name.isNullOrBlank() }.orEmpty()
                val allNames = files.mapNotNull { it.name }.toSet()
                val candidates = files.mapNotNull { df ->
                    val name = df.name ?: return@mapNotNull null
                    val fmt = DocFormat.fromFileNameAndMime(name, df.type)
                    if (_uiState.value.filterOnlyDocsAndArchives && fmt == DocFormat.UNKNOWN) {
                        return@mapNotNull null
                    }
                    BatchRenameCandidate(
                        id = df.uri.toString(),
                        uri = df.uri,
                        originalName = name,
                        sizeBytes = df.length(),
                        format = fmt,
                        isSelected = true,
                        isFromTree = true
                    )
                }.sortedBy { it.originalName.lowercase() }
                Triple(candidates, allNames, folderTitle)
            }
            updateCandidatesAndPreviews(result.first, result.second, result.third)
        }
    }

    private fun updateCandidatesAndPreviews(
        candidates: List<BatchRenameCandidate>,
        siblings: Set<String>,
        folderName: String?
    ) {
        val rule = _uiState.value.rule
        val previews = BatchRenameEngine.buildPreviews(candidates, rule, siblings)
        _uiState.update {
            it.copy(
                isLoading = false,
                candidates = candidates,
                existingSiblingNames = siblings,
                folderName = folderName,
                previews = previews
            )
        }
    }

    fun updateRule(transform: (BatchRenameRule) -> BatchRenameRule) {
        _uiState.update { st ->
            val newRule = transform(st.rule)
            val previews = BatchRenameEngine.buildPreviews(st.candidates, newRule, st.existingSiblingNames)
            st.copy(rule = newRule, previews = previews)
        }
    }

    fun toggleCandidate(id: String) {
        _uiState.update { st ->
            val updated = st.candidates.map { if (it.id == id) it.copy(isSelected = !it.isSelected) else it }
            val previews = BatchRenameEngine.buildPreviews(updated, st.rule, st.existingSiblingNames)
            st.copy(candidates = updated, previews = previews)
        }
    }

    fun selectAll(selected: Boolean) {
        _uiState.update { st ->
            val updated = st.candidates.map { it.copy(isSelected = selected) }
            val previews = BatchRenameEngine.buildPreviews(updated, st.rule, st.existingSiblingNames)
            st.copy(candidates = updated, previews = previews)
        }
    }

    fun applyBatchRename(successMsg: (Int) -> String) {
        val previews = _uiState.value.previews
        val changed = previews.filter { it.candidate.isSelected && it.hasChanged }
        if (changed.isEmpty()) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(isProcessing = true, progressDone = 0, progressTotal = changed.size, progressName = "")
            }
            val summary = BatchRenameEngine.renameInPlace(app, previews) { done, total, name ->
                _uiState.update { it.copy(progressDone = done, progressTotal = total, progressName = name) }
            }

            if (summary.fallbackRequiredUris.isEmpty()) {
                // Refresh candidate names in-place so UI shows updated filenames
                val updatedCandidates = _uiState.value.candidates.map { c ->
                    val matched = changed.firstOrNull { it.candidate.id == c.id }
                    if (matched != null) c.copy(originalName = matched.targetName) else c
                }
                val newPreviews = BatchRenameEngine.buildPreviews(
                    updatedCandidates,
                    _uiState.value.rule,
                    _uiState.value.existingSiblingNames
                )
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        candidates = updatedCandidates,
                        previews = newPreviews,
                        statusMessage = successMsg(summary.renamedCount)
                    )
                }
            } else {
                val fallbackIds = summary.fallbackRequiredUris.map { it.id }.toSet()
                val fallbackPreviews = previews.filter { it.candidate.id in fallbackIds }
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        pendingFallbackPreviews = fallbackPreviews
                    )
                }
            }
        }
    }

    fun saveFallbackCopiesToTree(targetTreeUri: Uri, successMsg: (Int) -> String) {
        val list = _uiState.value.pendingFallbackPreviews.ifEmpty { _uiState.value.previews }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    pendingFallbackPreviews = emptyList(),
                    progressDone = 0,
                    progressTotal = list.size
                )
            }
            val res = BatchRenameEngine.exportRenamedCopiesToTree(app, list, targetTreeUri) { done, total, name ->
                _uiState.update { it.copy(progressDone = done, progressTotal = total, progressName = name) }
            }
            res.onSuccess { count ->
                _uiState.update { it.copy(isProcessing = false, statusMessage = successMsg(count)) }
            }.onFailure { err ->
                _uiState.update { it.copy(isProcessing = false, statusMessage = err.message ?: "Rename failed") }
            }
        }
    }

    fun dismissFallbackPrompt() {
        _uiState.update { it.copy(pendingFallbackPreviews = emptyList()) }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}
