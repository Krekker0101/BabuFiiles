package com.example.ui.screens.archive

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.DocBoxApp
import com.example.domain.model.ArchiveEntryItem
import com.example.domain.model.DocFormat
import com.example.engine.archive.ArchiveEngine
import com.example.engine.archive.PasswordRequiredException
import com.example.engine.archive.SecurityBlockedException
import com.example.engine.archive.UnsupportedRar5Exception
import com.example.engine.common.SafeFileOps
import com.example.worker.HeavyArchiveExtractWorker
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class ArchiveNode(
    val fullPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val isEncrypted: Boolean
)

data class ArchiveUiState(
    val archiveUri: Uri? = null,
    val displayName: String = "",
    val format: DocFormat = DocFormat.ZIP,
    val isLoading: Boolean = false,
    val allEntries: List<ArchiveEntryItem> = emptyList(),
    val currentFolder: String = "",
    val visibleNodes: List<ArchiveNode> = emptyList(),
    val selectedPaths: Set<String> = emptySet(),
    val passwordPromptVisible: Boolean = false,
    val enteredPassword: String? = null,
    val isBusy: Boolean = false,
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val progressName: String = "",
    val activeWorkId: UUID? = null,
    val errorMessage: String? = null,
    val isSecurityBlocked: Boolean = false,
    val isRar5Unsupported: Boolean = false,
    val statusMessage: String? = null,
    val pendingZipInputUris: List<Uri> = emptyList(),
    val pendingZipPassword: String? = null,
    val showCreateZipPasswordDialog: Boolean = false
)

class ArchiveViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp
    private val repo = app.documentRepository
    private val workManager = WorkManager.getInstance(app)

    private val _uiState = MutableStateFlow(ArchiveUiState())
    val uiState: StateFlow<ArchiveUiState> = _uiState.asStateFlow()

    private var workingFile: File? = null
    private var zipCreateJob: Job? = null

    fun openArchive(uri: Uri, nameOverride: String? = null) {
        SafeFileOps.tryTakePersistablePermission(app, uri)
        val info = SafeFileOps.resolveUriInfo(app, uri)
        val name = nameOverride?.takeIf { it.isNotBlank() } ?: info.displayName
        val fmt = info.format

        viewModelScope.launch {
            repo.recordOpen(uri.toString(), name, fmt.name, info.sizeBytes)
        }

        _uiState.update {
            it.copy(
                archiveUri = uri,
                displayName = name,
                format = fmt,
                isLoading = true,
                errorMessage = null,
                isSecurityBlocked = false,
                isRar5Unsupported = false,
                selectedPaths = emptySet(),
                currentFolder = ""
            )
        }

        viewModelScope.launch {
            val res = SafeFileOps.copyUriToWorkingFile(app, uri, prefix = "arch_", suffix = ".bin")
            res.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = err.message) }
                return@launch
            }
            workingFile?.delete()
            workingFile = res.getOrThrow()
            loadEntries(password = null)
        }
    }

    fun submitArchivePassword(password: String) {
        _uiState.update { it.copy(passwordPromptVisible = false, enteredPassword = password, isLoading = true) }
        viewModelScope.launch { loadEntries(password = password) }
    }

    fun dismissPasswordPrompt() {
        _uiState.update { it.copy(passwordPromptVisible = false) }
    }

    private suspend fun loadEntries(password: String?) {
        val file = workingFile ?: return
        val fmt = _uiState.value.format
        val res = ArchiveEngine.listEntries(file, fmt, password)
        res.onSuccess { entries ->
            val nodes = buildNodesForFolder(entries, _uiState.value.currentFolder)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    allEntries = entries,
                    visibleNodes = nodes,
                    errorMessage = null
                )
            }
        }.onFailure { err ->
            when (err) {
                is SecurityBlockedException -> _uiState.update {
                    it.copy(isLoading = false, isSecurityBlocked = true, errorMessage = err.message)
                }
                is PasswordRequiredException -> _uiState.update {
                    it.copy(isLoading = false, passwordPromptVisible = true)
                }
                is UnsupportedRar5Exception -> _uiState.update {
                    it.copy(isLoading = false, isRar5Unsupported = true, errorMessage = err.message)
                }
                else -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = err.message ?: "Failed to read archive")
                }
            }
        }
    }

    fun navigateToFolder(folderPath: String) {
        val clean = folderPath.trimEnd('/')
        val nodes = buildNodesForFolder(_uiState.value.allEntries, clean)
        _uiState.update { it.copy(currentFolder = clean, visibleNodes = nodes) }
    }

    fun navigateUp(): Boolean {
        val cur = _uiState.value.currentFolder
        if (cur.isEmpty()) return false
        val parent = cur.substringBeforeLast('/', "")
        navigateToFolder(parent)
        return true
    }

    fun toggleSelection(fullPath: String) {
        val cur = _uiState.value.selectedPaths.toMutableSet()
        if (!cur.add(fullPath)) cur.remove(fullPath)
        _uiState.update { it.copy(selectedPaths = cur) }
    }

    fun startExtraction(targetTreeUri: Uri, onlySelected: Boolean) {
        val uri = _uiState.value.archiveUri ?: return
        val selected = if (onlySelected && _uiState.value.selectedPaths.isNotEmpty()) {
            _uiState.value.selectedPaths
        } else {
            null
        }
        val workId = HeavyArchiveExtractWorker.enqueue(
            context = app,
            archiveUri = uri,
            targetTreeUri = targetTreeUri,
            format = _uiState.value.format,
            password = _uiState.value.enteredPassword,
            selectedPaths = selected
        )

        _uiState.update {
            it.copy(
                isBusy = true,
                activeWorkId = workId,
                progressDone = 0,
                progressTotal = 0,
                progressName = ""
            )
        }

        viewModelScope.launch {
            workManager.getWorkInfoByIdFlow(workId).collectLatest { info ->
                if (info == null) return@collectLatest
                when (info.state) {
                    WorkInfo.State.RUNNING -> {
                        val done = info.progress.getInt(HeavyArchiveExtractWorker.KEY_PROGRESS_DONE, 0)
                        val total = info.progress.getInt(HeavyArchiveExtractWorker.KEY_PROGRESS_TOTAL, 0)
                        val name = info.progress.getString(HeavyArchiveExtractWorker.KEY_PROGRESS_NAME).orEmpty()
                        _uiState.update { it.copy(progressDone = done, progressTotal = total, progressName = name) }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val count = info.outputData.getInt(HeavyArchiveExtractWorker.KEY_EXTRACTED_COUNT, 0)
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                activeWorkId = null,
                                selectedPaths = emptySet(),
                                statusMessage = "Extracted $count item(s)"
                            )
                        }
                    }
                    WorkInfo.State.FAILED -> {
                        val err = info.outputData.getString(HeavyArchiveExtractWorker.KEY_ERROR) ?: "Extraction failed"
                        if (err.contains("password", ignoreCase = true)) {
                            _uiState.update { it.copy(isBusy = false, activeWorkId = null, passwordPromptVisible = true) }
                        } else {
                            _uiState.update { it.copy(isBusy = false, activeWorkId = null, statusMessage = err) }
                        }
                    }
                    WorkInfo.State.CANCELLED -> {
                        _uiState.update { it.copy(isBusy = false, activeWorkId = null, statusMessage = "Cancelled") }
                    }
                    else -> {}
                }
            }
        }
    }

    fun onFilesPickedForNewZip(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { it.copy(pendingZipInputUris = uris, showCreateZipPasswordDialog = true) }
    }

    fun confirmCreateZipPassword(password: String?) {
        _uiState.update {
            it.copy(
                pendingZipPassword = password?.takeIf { p -> p.isNotEmpty() },
                showCreateZipPasswordDialog = false
            )
        }
    }

    fun dismissCreateZipDialog() {
        _uiState.update { it.copy(pendingZipInputUris = emptyList(), showCreateZipPasswordDialog = false) }
    }

    fun createZipAtUri(destinationUri: Uri) {
        val inputs = _uiState.value.pendingZipInputUris
        val password = _uiState.value.pendingZipPassword
        if (inputs.isEmpty()) return

        zipCreateJob?.cancel()
        zipCreateJob = viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, progressDone = 0, progressTotal = inputs.size, progressName = "") }
            val res = ArchiveEngine.createZipFromUris(
                context = app,
                sourceUris = inputs,
                destinationZipUri = destinationUri,
                aesPassword = password
            ) { done, total, name ->
                _uiState.update { it.copy(progressDone = done, progressTotal = total, progressName = name) }
            }
            res.onSuccess {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        pendingZipInputUris = emptyList(),
                        pendingZipPassword = null,
                        statusMessage = "ZIP created safely"
                    )
                }
                openArchive(destinationUri)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = err.message ?: "Failed to create ZIP")
                }
            }
        }
    }

    fun cancelActiveTask() {
        _uiState.value.activeWorkId?.let { workManager.cancelWorkById(it) }
        zipCreateJob?.cancel()
        _uiState.update { it.copy(isBusy = false, activeWorkId = null) }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun buildNodesForFolder(entries: List<ArchiveEntryItem>, folder: String): List<ArchiveNode> {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val dirSet = mutableSetOf<String>()
        val result = mutableListOf<ArchiveNode>()

        for (e in entries) {
            if (!e.fullPath.startsWith(prefix)) continue
            val rest = e.fullPath.removePrefix(prefix).trimStart('/')
            if (rest.isEmpty()) continue
            val slashIdx = rest.indexOf('/')
            if (slashIdx >= 0 || e.isDirectory) {
                val dirName = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
                val dirFullPath = if (prefix.isEmpty()) dirName else "$prefix$dirName"
                if (dirSet.add(dirFullPath)) {
                    result += ArchiveNode(
                        fullPath = dirFullPath,
                        name = dirName,
                        isDirectory = true,
                        sizeBytes = 0L,
                        isEncrypted = e.isEncrypted
                    )
                }
            } else {
                result += ArchiveNode(
                    fullPath = e.fullPath,
                    name = rest,
                    isDirectory = false,
                    sizeBytes = e.sizeBytes,
                    isEncrypted = e.isEncrypted
                )
            }
        }
        return result.sortedWith(compareBy<ArchiveNode> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override fun onCleared() {
        super.onCleared()
        workingFile?.delete()
    }
}
