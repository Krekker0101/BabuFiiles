package com.example.ui.screens.office

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.DocFormat
import com.example.engine.common.SafeFileOps
import com.example.engine.office.*
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfficeEditorScreen(
    viewModel: OfficeEditorViewModel,
    uriString: String,
    displayName: String,
    formatName: String,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uriString) {
        viewModel.load(uriString, displayName, formatName)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    val savedMsg = stringResource(R.string.saved_successfully)
    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) viewModel.save(targetUri = uri, successMessage = savedMsg)
    }

    val exportPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) viewModel.exportToPdf(uri, savedMsg)
    }

    var showMoreMenu by remember { mutableStateOf(false) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("editor_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.displayName.ifBlank { displayName },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = state.format.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    if (state.format.isEditable && state.errorMessage == null) {
                        IconButton(onClick = { viewModel.undo() }, enabled = state.canUndo) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = stringResource(R.string.undo))
                        }
                        IconButton(onClick = { viewModel.redo() }, enabled = state.canRedo) {
                            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = stringResource(R.string.redo))
                        }
                        IconButton(
                            onClick = { viewModel.save(successMessage = savedMsg) },
                            enabled = !state.isSaving,
                            modifier = Modifier.testTag("editor_save_btn")
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.save))
                        }
                    }
                    IconButton(onClick = { showMoreMenu = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                        if (state.format.isEditable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.save_as_copy)) },
                                leadingIcon = { Icon(Icons.Outlined.SaveAs, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    saveCopyLauncher.launch("copy_${state.displayName}")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.export_pdf)) },
                                leadingIcon = { Icon(Icons.Rounded.PictureAsPdf, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    exportPdfLauncher.launch("${state.displayName.substringBeforeLast('.')}.pdf")
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.open_external)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                            onClick = {
                                showMoreMenu = false
                                SafeFileOps.openInExternalApp(context, Uri.parse(uriString), null, displayName, null)
                            }
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.isSaving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.hasPendingDraftPrompt) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.draft_restored),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        TextButton(onClick = { viewModel.discardDraft() }) {
                            Text(stringResource(R.string.discard_draft))
                        }
                        Button(onClick = { viewModel.restoreDraft() }) {
                            Text(stringResource(R.string.confirm))
                        }
                    }
                }
            }

            when {
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.errorMessage != null -> {
                    ReadOnlyFallbackView(
                        message = state.errorMessage ?: stringResource(R.string.corrupted_or_large_error),
                        previewText = null,
                        onOpenExternal = {
                            SafeFileOps.openInExternalApp(context, Uri.parse(uriString), null, displayName, null)
                        }
                    )
                }
                else -> when (val c = state.content) {
                    is EditorContent.Text -> TextCodeEditorBody(c.state, viewModel::editText)
                    is EditorContent.Docx -> DocxEditorBody(c, viewModel::selectDocxBlock, viewModel::editDocx)
                    is EditorContent.Xlsx -> XlsxEditorBody(c, viewModel::selectXlsxCell, viewModel::editXlsx)
                    is EditorContent.Pptx -> PptxEditorBody(c, viewModel::selectPptxSlide, viewModel::editPptx)
                    is EditorContent.ImageDoc -> ImageEditorBody(
                        state = c.state,
                        onAction = viewModel::editImage,
                        onSendToPdf = {
                            exportPdfLauncher.launch("${state.displayName.substringBeforeLast('.')}.pdf")
                        }
                    )
                    is EditorContent.LegacyReadOnly -> ReadOnlyFallbackView(
                        message = stringResource(R.string.legacy_office_notice),
                        previewText = c.previewText,
                        onOpenExternal = {
                            SafeFileOps.openInExternalApp(context, Uri.parse(uriString), null, displayName, null)
                        }
                    )
                    null -> {}
                }
            }
        }
    }
}

@Composable
private fun TextCodeEditorBody(
    docState: TextDocState,
    onTextChange: (String) -> Unit
) {
    val isDark = isSystemInDarkTheme()
    var previewHighlight by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }

    val highlighted = remember(docState.text, docState.format, isDark) {
        CodeSyntaxHighlighter.highlight(docState.text, docState.format, isDark)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = previewHighlight,
                onClick = { previewHighlight = !previewHighlight },
                label = { Text(if (previewHighlight) "Syntax View" else "Edit Raw") }
            )
            FilterChip(
                selected = showSearch,
                onClick = { showSearch = !showSearch },
                label = { Text(stringResource(R.string.search)) }
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${docState.text.lines().size} lines",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (showSearch) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(stringResource(R.string.search)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(12.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
            if (previewHighlight) {
                Text(
                    text = highlighted,
                    style = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { previewHighlight = false }
                )
            } else {
                BasicTextField(
                    value = docState.text,
                    onValueChange = onTextChange,
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("code_raw_textfield")
                )
            }
        }
    }
}

@Composable
private fun DocxEditorBody(
    docx: EditorContent.Docx,
    onSelectBlock: (String) -> Unit,
    onEdit: (DocxEditAction) -> Unit
) {
    val activeBlock = docx.state.blocks.firstOrNull { it.id == docx.selectedBlockId }

    Column(modifier = Modifier.fillMaxSize()) {
        // Honest preservation notice + formatting bar
        Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(
                    text = stringResource(R.string.office_untouched_preserved),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = activeBlock?.isBold == true,
                            onClick = { activeBlock?.let { onEdit(DocxEditAction.ToggleBold(it.id)) } },
                            label = { Text(stringResource(R.string.office_bold), fontWeight = FontWeight.Bold) },
                            enabled = activeBlock != null && !activeBlock.isTableRowSummary
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeBlock?.isItalic == true,
                            onClick = { activeBlock?.let { onEdit(DocxEditAction.ToggleItalic(it.id)) } },
                            label = { Text(stringResource(R.string.office_italic), fontStyle = FontStyle.Italic) },
                            enabled = activeBlock != null && !activeBlock.isTableRowSummary
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeBlock?.isUnderline == true,
                            onClick = { activeBlock?.let { onEdit(DocxEditAction.ToggleUnderline(it.id)) } },
                            label = { Text(stringResource(R.string.office_underline), textDecoration = TextDecoration.Underline) },
                            enabled = activeBlock != null && !activeBlock.isTableRowSummary
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeBlock?.isHeading == true,
                            onClick = { activeBlock?.let { onEdit(DocxEditAction.ToggleHeading(it.id)) } },
                            label = { Text(stringResource(R.string.office_heading)) },
                            enabled = activeBlock != null && !activeBlock.isTableRowSummary
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeBlock?.isListItem == true,
                            onClick = { activeBlock?.let { onEdit(DocxEditAction.ToggleList(it.id)) } },
                            label = { Text(stringResource(R.string.office_list)) },
                            enabled = activeBlock != null && !activeBlock.isTableRowSummary
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { onEdit(DocxEditAction.AddParagraph) },
                            label = { Text(stringResource(R.string.office_add_paragraph)) },
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                }
            }
        }

        // Embedded media preview strip if DOCX contains pictures
        if (docx.state.mediaFiles.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(docx.state.mediaFiles) { (name, bytes) ->
                    val bmp = remember(name) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                        )
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(docx.state.blocks, key = { it.id }) { block ->
                val isSelected = block.id == docx.selectedBlockId
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = if (isSelected) 2.dp else 0.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable { onSelectBlock(block.id) },
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (block.isTableRowSummary) {
                            Text(
                                text = "Table Row ${block.tableRowIndex + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                block.tableCellTexts.forEachIndexed { cIdx, cellVal ->
                                    OutlinedTextField(
                                        value = cellVal,
                                        onValueChange = {
                                            onSelectBlock(block.id)
                                            onEdit(DocxEditAction.UpdateTableCell(block.id, cIdx, it))
                                        },
                                        modifier = Modifier.widthIn(min = 120.dp, max = 200.dp),
                                        singleLine = true
                                    )
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (block.isListItem) {
                                    Text("• ", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                                }
                                OutlinedTextField(
                                    value = block.text,
                                    onValueChange = {
                                        onSelectBlock(block.id)
                                        onEdit(DocxEditAction.UpdateText(block.id, it))
                                    },
                                    modifier = Modifier.weight(1f),
                                    textStyle = TextStyle(
                                        fontSize = if (block.isHeading) 19.sp else 15.sp,
                                        fontWeight = if (block.isBold || block.isHeading) FontWeight.Bold else FontWeight.Normal,
                                        fontStyle = if (block.isItalic) FontStyle.Italic else FontStyle.Normal,
                                        textDecoration = if (block.isUnderline) TextDecoration.Underline else TextDecoration.None
                                    )
                                )
                                IconButton(onClick = { onEdit(DocxEditAction.DeleteBlock(block.id)) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun XlsxEditorBody(
    xlsx: EditorContent.Xlsx,
    onSelectCell: (Int, Int) -> Unit,
    onEdit: (XlsxEditAction) -> Unit
) {
    val sheet = xlsx.state.sheets.getOrNull(xlsx.state.activeSheetIndex) ?: return
    val activeCell = sheet.cells[xlsx.selectedRow to xlsx.selectedCol]
    val cellRef = "${XlsxFormatHandler.colIndexToLetters(xlsx.selectedCol)}${xlsx.selectedRow + 1}"
    var formulaInput by remember(xlsx.selectedRow, xlsx.selectedCol, sheet.name, activeCell?.rawInput) {
        mutableStateOf(activeCell?.rawInput.orEmpty())
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Sheet Tabs
        LazyRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(xlsx.state.sheets) { idx, s ->
                FilterChip(
                    selected = idx == xlsx.state.activeSheetIndex,
                    onClick = { onEdit(XlsxEditAction.SelectSheet(idx)) },
                    label = { Text(s.name) }
                )
            }
            item {
                AssistChip(
                    onClick = { onEdit(XlsxEditAction.AddRow) },
                    label = { Text(stringResource(R.string.office_add_row)) }
                )
            }
            item {
                AssistChip(
                    onClick = { onEdit(XlsxEditAction.AddColumn) },
                    label = { Text(stringResource(R.string.office_add_col)) }
                )
            }
        }

        // Formula & Value Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Text(
                    text = cellRef,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedTextField(
                value = formulaInput,
                onValueChange = { formulaInput = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Value or =SUM(A1:A5)") },
                singleLine = true
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                onEdit(XlsxEditAction.UpdateCell(xlsx.selectedRow, xlsx.selectedCol, formulaInput))
            }) {
                Text(stringResource(R.string.confirm))
            }
        }

        // Scrollable Spreadsheet Grid
        val hScroll = rememberScrollState()
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(12.dp)
                .horizontalScroll(hScroll)
        ) {
            // Column Headers
            item {
                Row {
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 36.dp)
                            .border(0.5.dp, MaterialTheme.colorScheme.outline)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("#", style = MaterialTheme.typography.labelSmall)
                    }
                    for (c in 0 until sheet.colCount) {
                        Box(
                            modifier = Modifier
                                .size(width = 110.dp, height = 36.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outline)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(XlsxFormatHandler.colIndexToLetters(c), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            items(sheet.rowCount) { r ->
                Row {
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 44.dp)
                            .border(0.5.dp, MaterialTheme.colorScheme.outline)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${r + 1}", style = MaterialTheme.typography.labelSmall)
                    }
                    for (c in 0 until sheet.colCount) {
                        val cell = sheet.cells[r to c]
                        val selected = r == xlsx.selectedRow && c == xlsx.selectedCol
                        Box(
                            modifier = Modifier
                                .size(width = 110.dp, height = 44.dp)
                                .border(
                                    width = if (selected) 2.dp else 0.5.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface)
                                .clickable { onSelectCell(r, c) }
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = cell?.displayValue.orEmpty(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PptxEditorBody(
    pptx: EditorContent.Pptx,
    onSelectSlide: (Int) -> Unit,
    onEdit: (PptxEditAction) -> Unit
) {
    val activeSlide = pptx.state.slides.getOrNull(pptx.activeSlideIdx) ?: return

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(pptx.state.slides) { idx, slide ->
                FilterChip(
                    selected = idx == pptx.activeSlideIdx,
                    onClick = { onSelectSlide(idx) },
                    label = { Text("${idx + 1}. ${slide.title.take(14)}") }
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { onEdit(PptxEditAction.MoveSlide(pptx.activeSlideIdx, pptx.activeSlideIdx - 1)) },
                enabled = pptx.activeSlideIdx > 0,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.office_slide_up))
            }
            OutlinedButton(
                onClick = { onEdit(PptxEditAction.MoveSlide(pptx.activeSlideIdx, pptx.activeSlideIdx + 1)) },
                enabled = pptx.activeSlideIdx < pptx.state.slides.lastIndex,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.office_slide_down))
            }
            OutlinedButton(
                onClick = { onEdit(PptxEditAction.DeleteSlide(pptx.activeSlideIdx)) },
                enabled = pptx.state.slides.size > 1,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.office_delete_slide))
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(activeSlide.textItems, key = { "${activeSlide.sldId}_${it.shapeIndex}" }) { item ->
                OutlinedTextField(
                    value = item.text,
                    onValueChange = { onEdit(PptxEditAction.UpdateSlideText(pptx.activeSlideIdx, item.shapeIndex, it)) },
                    label = { Text("Text Box #${item.shapeIndex + 1}") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun ImageEditorBody(
    state: ImageDocState,
    onAction: (ImageEditAction) -> Unit,
    onSendToPdf: () -> Unit
) {
    val bmp = remember(state.workingBitmapPath) {
        BitmapFactory.decodeFile(state.workingBitmapPath)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = state.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .graphicsLayer { rotationZ = state.rotationDegrees.toFloat() }
                )
            }
        }

        Text(
            text = "Crop margin: L ${(state.cropLeftNorm * 100).toInt()}% • R ${((1f - state.cropRightNorm) * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium
        )
        Slider(
            value = state.cropLeftNorm,
            onValueChange = {
                onAction(ImageEditAction.SetCrop(it, it, 1f - it, 1f - it))
            },
            valueRange = 0f..0.25f
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { onAction(ImageEditAction.Rotate90) }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.RotateRight, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("${stringResource(R.string.rotate)} 90°")
            }
            Button(onClick = onSendToPdf, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.export_pdf))
            }
        }
    }
}

@Composable
private fun ReadOnlyFallbackView(
    message: String,
    previewText: String?,
    onOpenExternal: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = stringResource(R.string.readonly_notice),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = onOpenExternal) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.open_external))
                }
            }
        }
        if (!previewText.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                shape = RoundedCornerShape(14.dp),
                tonalElevation = 1.dp
            ) {
                Text(
                    text = previewText,
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
