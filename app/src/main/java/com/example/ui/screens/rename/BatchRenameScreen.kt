package com.example.ui.screens.rename

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchRenameScreen(
    viewModel: BatchRenameViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    val pickFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.loadFromMultipleUris(uris)
    }

    val pickFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) viewModel.loadFromFolderTree(treeUri)
    }

    val fallbackTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.saveFallbackCopiesToTree(treeUri) { count ->
                context.getString(R.string.rename_done, count)
            }
        }
    }

    val changedSelectedCount = remember(state.previews) {
        state.previews.count { it.candidate.isSelected && it.hasChanged }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("rename_back_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.action_batch_rename),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        state.folderName?.let { folder ->
                            Text(
                                text = folder,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { pickFolderLauncher.launch(null) },
                        modifier = Modifier.testTag("rename_pick_folder_btn")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.rename_pick_folder))
                    }
                    IconButton(
                        onClick = { pickFilesLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.testTag("rename_pick_files_btn")
                    ) {
                        Icon(Icons.Rounded.FileCopy, contentDescription = stringResource(R.string.rename_pick_files))
                    }
                }
            )
        },
        bottomBar = {
            if (state.candidates.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val allSelected = state.candidates.all { it.isSelected }
                        OutlinedButton(onClick = { viewModel.selectAll(!allSelected) }) {
                            Text(stringResource(R.string.rename_select_all))
                        }
                        Button(
                            onClick = {
                                viewModel.applyBatchRename { count ->
                                    context.getString(R.string.rename_done, count)
                                }
                            },
                            enabled = changedSelectedCount > 0 && !state.isProcessing,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("rename_apply_btn")
                        ) {
                            Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.rename_apply, changedSelectedCount), maxLines = 1)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Rule Configuration Card
                item {
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.rule.prefix,
                                    onValueChange = { v -> viewModel.updateRule { it.copy(prefix = v) } },
                                    label = { Text(stringResource(R.string.rename_prefix)) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("rename_prefix_input")
                                )
                                OutlinedTextField(
                                    value = state.rule.suffix,
                                    onValueChange = { v -> viewModel.updateRule { it.copy(suffix = v) } },
                                    label = { Text(stringResource(R.string.rename_suffix)) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("rename_suffix_input")
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.rule.findText,
                                    onValueChange = { v -> viewModel.updateRule { it.copy(findText = v) } },
                                    label = { Text(stringResource(R.string.rename_find)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = state.rule.replaceText,
                                    onValueChange = { v -> viewModel.updateRule { it.copy(replaceText = v) } },
                                    label = { Text(stringResource(R.string.rename_replace)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = state.rule.addNumbering,
                                    onClick = { viewModel.updateRule { it.copy(addNumbering = !it.addNumbering) } },
                                    label = { Text(stringResource(R.string.rename_numbering)) }
                                )
                                FilterChip(
                                    selected = state.rule.preserveExtension,
                                    onClick = { viewModel.updateRule { it.copy(preserveExtension = !it.preserveExtension) } },
                                    label = { Text(stringResource(R.string.rename_preserve_ext)) }
                                )
                            }
                        }
                    }
                }

                if (state.isProcessing) {
                    item {
                        LinearProgressIndicator(
                            progress = {
                                if (state.progressTotal > 0) state.progressDone.toFloat() / state.progressTotal
                                else 0f
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                when {
                    state.isLoading -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    state.candidates.isEmpty() -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        Icons.Rounded.DriveFileRenameOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(48.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = stringResource(R.string.rename_empty_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = { pickFolderLauncher.launch(null) }) {
                                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.rename_pick_folder))
                                        }
                                        FilledTonalButton(onClick = { pickFilesLauncher.launch(arrayOf("*/*")) }) {
                                            Icon(Icons.Rounded.FileCopy, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.rename_pick_files))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        items(state.previews, key = { it.candidate.id }) { preview ->
                            val cand = preview.candidate
                            ElevatedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.toggleCandidate(cand.id) },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = cand.isSelected,
                                        onCheckedChange = { viewModel.toggleCandidate(cand.id) }
                                    )
                                    Surface(
                                        color = cand.format.badgeColor,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = cand.format.shortLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = cand.originalName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = if (preview.hasChanged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = preview.targetName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (preview.hasChanged) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (preview.hasChanged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.pendingFallbackPreviews.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissFallbackPrompt() },
            title = { Text(stringResource(R.string.rename_fallback_title)) },
            text = { Text(stringResource(R.string.rename_fallback_desc)) },
            confirmButton = {
                Button(onClick = { fallbackTreeLauncher.launch(null) }) {
                    Text(stringResource(R.string.rename_pick_folder))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissFallbackPrompt() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
