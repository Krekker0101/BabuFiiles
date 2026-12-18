package com.example.ui.screens.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DocBoxApp
import com.example.data.db.RecentFileEntity
import com.example.data.prefs.SettingsRepository
import com.example.domain.model.AppLanguage
import com.example.domain.model.DocFormat
import com.example.domain.model.ThemeMode
import com.example.engine.common.SafeFileOps
import com.example.engine.pdf.PdfEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class HomeUiState(
    val searchQuery: String = "",
    val recents: List<RecentFileEntity> = emptyList(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.RU
)

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DocBoxApp
    private val repo = app.documentRepository
    private val settings: SettingsRepository = app.settingsRepository

    private val searchQueryFlow = MutableStateFlow("")

    @OptIn(ExperimentalCoroutinesApi::class)
    private val recentsFlow = searchQueryFlow.flatMapLatest { q ->
        if (q.isBlank()) repo.observeRecents() else repo.searchRecents(q.trim())
    }

    val uiState: StateFlow<HomeUiState> = combine(
        searchQueryFlow,
        recentsFlow,
        settings.themeMode,
        settings.appLanguage
    ) { query, recents, theme, lang ->
        HomeUiState(
            searchQuery = query,
            recents = recents,
            themeMode = theme,
            language = lang
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeUiState())

    fun onSearchChange(q: String) {
        searchQueryFlow.value = q
    }

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }

    fun setLanguage(lang: AppLanguage) {
        viewModelScope.launch { settings.setLanguage(lang) }
    }

    fun recordOpenedUri(uri: Uri): Triple<String, DocFormat, Long> {
        SafeFileOps.tryTakePersistablePermission(app, uri)
        val info = SafeFileOps.resolveUriInfo(app, uri)
        viewModelScope.launch {
            repo.recordOpen(
                uriString = uri.toString(),
                displayName = info.displayName,
                formatName = info.format.name,
                sizeBytes = info.sizeBytes
            )
        }
        return Triple(info.displayName, info.format, info.sizeBytes)
    }

    fun togglePin(item: RecentFileEntity) {
        viewModelScope.launch { repo.togglePin(item.uriString, item.isPinned) }
    }

    fun removeRecent(item: RecentFileEntity) {
        viewModelScope.launch { repo.removeRecent(item.uriString) }
    }

    suspend fun createBlankPdfAtUri(targetUri: Uri): Result<String> {
        val tempFile = File.createTempFile("blank_", ".pdf", app.cacheDir)
        return try {
            PdfEngine.createBlankPdf(tempFile).getOrThrow()
            SafeFileOps.atomicWriteTempToUri(
                context = app,
                tempFile = tempFile,
                targetUri = targetUri,
                validator = { PdfEngine.validatePdf(it) }
            ).getOrThrow()
            val (name, _, _) = recordOpenedUri(targetUri)
            Result.success(name)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempFile.delete()
        }
    }
}
