package com.example.ui.screens.licenses

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R

private data class LibraryLicense(
    val name: String,
    val license: String,
    val note: String
)

private val bundledLicenses = listOf(
    LibraryLicense("PdfBox-Android", "Apache License 2.0", "Offline PDF manipulation, text extraction, annotations, and page operations (no iText/AGPL)."),
    LibraryLicense("Zip4j", "Apache License 2.0", "ZIP creation and extraction with UTF-8 filenames and AES-256 encryption."),
    LibraryLicense("Apache Commons Compress & XZ", "Apache License 2.0 / Public Domain", "7z archive reading and extraction."),
    LibraryLicense("Junrar", "Unrar Open Source License", "RAR4 archive extraction (no RAR creation)."),
    LibraryLicense("AndroidX Jetpack (Compose, Room, CameraX, WorkManager, DataStore)", "Apache License 2.0", "Core UI, camera capture, local Room database, and background tasks."),
    LibraryLicense("Kotlin & Kotlinx Coroutines / Serialization", "Apache License 2.0", "Language runtime, structured concurrency, and type-safe navigation."),
    LibraryLicense("Inter & JetBrains Mono Fonts", "SIL Open Font License 1.1", "Bundled offline typography with full Cyrillic and Tajik glyph support.")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = { Text(stringResource(R.string.licenses)) }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.offline_badge),
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            items(bundledLicenses) { item ->
                ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(item.license, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(4.dp))
                        Text(item.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
