package com.example.ui.screens.archive

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.DocFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveScreen(
    viewModel: ArchiveViewModel,
    initialUriString: String,
    initialDisplayName: String,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUriString) {
        if (initialUriString.isNotBlank() && state.archiveUri?.toString() != initialUriString) {
            viewModel.openArchive(Uri.parse(initialUriString), initialDisplayName)
        }
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    BackHandler(enabled = state.currentFolder.isNotEmpty()) {
        viewModel.navigateUp()
    }

    val openArchiveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.openArchive(uri)
    }

    var extractSelectedOnly by remember { mutableStateOf(false) }
    val extractFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.startExtraction(treeUri, onlySelected = extractSelectedOnly)
        }
    }

    val pickFilesForZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.onFilesPickedForNewZip(uris)
        }
    }

    val createZipSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) viewModel.createZipAtUri(uri)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = {
                        if (!viewModel.navigateUp()) onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.displayName.ifBlank { stringResource(R.string.action_archive) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (state.currentFolder.isNotEmpty()) {
                            Text(
                                text = "/${state.currentFolder}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { openArchiveLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag("archive_open_btn")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.archive_open))
                    }
                    IconButton(
                        onClick = { pickFilesForZipLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag("archive_create_zip_btn")
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = stringResource(R.string.archive_create_zip))
                    }
                }
            )
        },
        bottomBar = {
            if (state.archiveUri != null && state.allEntries.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (state.selectedPaths.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    extractSelectedOnly = true
                                    extractFolderLauncher.launch(null)
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.archive_extract_selected, state.selectedPaths.size), maxLines = 1)
                            }
                        }
                        Button(
                            onClick = {
                                extractSelectedOnly = false
                                extractFolderLauncher.launch(null)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("archive_extract_all_btn")
                        ) {
                            Text(stringResource(R.string.archive_extract_all), maxLines = 1)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            if (state.isBusy) {
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${stringResource(R.string.processing)} ${state.progressDone}/${state.progressTotal}",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.cancelActiveTask() }) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                        if (state.progressTotal > 0) {
                            LinearProgressIndicator(
                                progress = { state.progressDone.toFloat() / state.progressTotal.coerceAtLeast(1) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (state.progressName.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = state.progressName,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (state.format == DocFormat.RAR && state.archiveUri != null) {
                AssistChip(
                    onClick = {},
                    label = { Text(stringResource(R.string.archive_rar5_notice)) },
                    leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            when {
                state.archiveUri == null -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.action_archive_sub), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { openArchiveLauncher.launch(arrayOf("*/*")) }) {
                                Text(stringResource(R.string.archive_open))
                            }
                            FilledTonalButton(onClick = { pickFilesForZipLauncher.launch(arrayOf("*/*")) }) {
                                Text(stringResource(R.string.archive_create_zip))
                            }
                        }
                    }
                }
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.errorMessage != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = if (state.isSecurityBlocked) Icons.Rounded.Security else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(54.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (state.isSecurityBlocked) stringResource(R.string.archive_security_blocked)
                            else state.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (state.isSecurityBlocked) {
                            Spacer(Modifier.height(6.dp))
                            Text(state.errorMessage.orEmpty(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(state.visibleNodes, key = { it.fullPath }) { node ->
                            val isSelected = node.fullPath in state.selectedPaths
                            ElevatedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (node.isDirectory) viewModel.navigateToFolder(node.fullPath)
                                        else viewModel.toggleSelection(node.fullPath)
                                    },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { viewModel.toggleSelection(node.fullPath) }
                                    )
                                    Icon(
                                        imageVector = if (node.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
                                        contentDescription = null,
                                        tint = if (node.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = node.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (node.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!node.isDirectory) {
                                            Text(
                                                text = Formatter.formatShortFileSize(context, node.sizeBytes),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (node.isEncrypted) {
                                        Icon(Icons.Rounded.Lock, contentDescription = "Encrypted", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.passwordPromptVisible) {
        var pwd by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { viewModel.dismissPasswordPrompt() },
            title = { Text(stringResource(R.string.archive_password_required)) },
            text = {
                OutlinedTextField(
                    value = pwd,
                    onValueChange = { pwd = it },
                    label = { Text(stringResource(R.string.archive_enter_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = { viewModel.submitArchivePassword(pwd) }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissPasswordPrompt() }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (state.showCreateZipPasswordDialog) {
        var aesPwd by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { viewModel.dismissCreateZipDialog() },
            title = { Text(stringResource(R.string.archive_create_zip)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.archive_rar_create_unsupported), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = aesPwd,
                        onValueChange = { aesPwd = it },
                        label = { Text(stringResource(R.string.archive_optional_aes)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.confirmCreateZipPassword(aesPwd)
                    createZipSaveLauncher.launch("Archive_${System.currentTimeMillis() / 1000}.zip")
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissCreateZipDialog() }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}
