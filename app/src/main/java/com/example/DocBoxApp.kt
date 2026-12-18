package com.example

import android.app.Application
import com.example.data.db.DocBoxDatabase
import com.example.data.db.DocumentRepository
import com.example.data.prefs.SettingsRepository
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DocBoxApp : Application() {

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: DocBoxDatabase by lazy { DocBoxDatabase.getInstance(this) }

    val documentRepository: DocumentRepository by lazy {
        DocumentRepository(
            recentFileDao = database.recentFileDao(),
            pdfBookmarkDao = database.pdfBookmarkDao(),
            draftCacheDao = database.draftCacheDao()
        )
    }

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(this)
    }

    override fun onCreate() {
        super.onCreate()
        // Initialize PdfBox resources asynchronously so app startup stays under 2 seconds
        applicationScope.launch {
            runCatching { PDFBoxResourceLoader.init(applicationContext) }
        }
    }
}
