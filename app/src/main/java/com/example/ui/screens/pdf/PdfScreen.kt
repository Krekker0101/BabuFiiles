package com.example.ui.screens.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.common.SafeFileOps
import com.example.engine.pdf.PdfAnnotationDraft
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfScreen(
    viewModel: PdfViewModel,
    uriString: String,
    displayName: String,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uriString) {
        viewModel.load(uriString, displayName)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    var showSearchBar by remember { mutableStateOf(false) }
    var showPageManager by remember { mutableStateOf(false) }
    var showSignaturePad by remember { mutableStateOf(false) }
    var pendingSignatureBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingTextTapNorm by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var showStampPicker by remember { mutableStateOf(false) }
    var showSplitDialog by remember { mutableStateOf(false) }

    val savedMsg = stringResource(R.string.saved_successfully)

    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.saveAnnotations(targetUri = uri, successMessage = savedMsg)
        }
    }

    val mergeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.mergeWithUri(uri)
        }
    }

    val splitSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.splitRangeToUri(1, maxOf(1, state.currentPage + 1), uri, savedMsg)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("pdf_back")) {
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
                        if (state.pageCount > 0) {
                            Text(
                                text = stringResource(R.string.pdf_page_label, state.currentPage + 1, state.pageCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showSearchBar = !showSearchBar }) {
                        Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.search))
                    }
                    val isBookmarked = state.bookmarks.any { it.pageIndex == state.currentPage }
                    IconButton(onClick = { viewModel.toggleBookmarkCurrentPage() }) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(R.string.pdf_bookmark),
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    }
                    IconButton(
                        onClick = { viewModel.undoAnnotation() },
                        enabled = state.pendingAnnotations.isNotEmpty()
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = stringResource(R.string.undo))
                    }
                    IconButton(
                        onClick = { viewModel.saveAnnotations(successMessage = savedMsg) },
                        enabled = !state.isSaving && state.errorMessage == null,
                        modifier = Modifier.testTag("pdf_save_button")
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.save))
                    }
                }
            )
        },
        bottomBar = {
            if (state.errorMessage == null && state.pageCount > 0) {
                Surface(tonalElevation = 3.dp) {
                    Column(modifier = Modifier.navigationBarsPadding()) {
                        // Thumbnail strip
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items((0 until state.pageCount).toList()) { idx ->
                                val thumb = state.thumbnails[idx]
                                val selected = idx == state.currentPage
                                Box(
                                    modifier = Modifier
                                        .size(width = 44.dp, height = 58.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            shape = RoundedCornerShape(6.dp)
                                        )
                                        .clickable { viewModel.selectPage(idx) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb.asImageBitmap(),
                                            contentDescription = "Page ${idx + 1}",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Text("${idx + 1}", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        // Annotation & page tools row
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.VIEW,
                                    onClick = { viewModel.setToolMode(PdfToolMode.VIEW) },
                                    label = { Text("Pan") },
                                    leadingIcon = { Icon(Icons.Rounded.PanTool, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.HIGHLIGHT,
                                    onClick = { viewModel.setToolMode(PdfToolMode.HIGHLIGHT) },
                                    label = { Text(stringResource(R.string.pdf_annotate_highlight)) },
                                    leadingIcon = { Icon(Icons.Rounded.BorderColor, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.DRAW,
                                    onClick = { viewModel.setToolMode(PdfToolMode.DRAW) },
                                    label = { Text(stringResource(R.string.pdf_annotate_draw)) },
                                    leadingIcon = { Icon(Icons.Rounded.Draw, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.TEXT,
                                    onClick = { viewModel.setToolMode(PdfToolMode.TEXT) },
                                    label = { Text(stringResource(R.string.pdf_annotate_text)) },
                                    leadingIcon = { Icon(Icons.Rounded.TextFields, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.SIGNATURE,
                                    onClick = { showSignaturePad = true },
                                    label = { Text(stringResource(R.string.pdf_annotate_signature)) },
                                    leadingIcon = { Icon(Icons.Rounded.Gesture, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = state.toolMode == PdfToolMode.STAMP,
                                    onClick = { showStampPicker = true },
                                    label = { Text(stringResource(R.string.pdf_annotate_stamp)) },
                                    leadingIcon = { Icon(Icons.Rounded.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                AssistChip(
                                    onClick = { showPageManager = true },
                                    label = { Text(stringResource(R.string.pdf_manage_pages)) },
                                    leadingIcon = { Icon(Icons.Rounded.AutoAwesomeMotion, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                            item {
                                AssistChip(
                                    onClick = { saveCopyLauncher.launch("copy_${state.displayName}") },
                                    label = { Text(stringResource(R.string.save_as_copy)) },
                                    leadingIcon = { Icon(Icons.Outlined.SaveAs, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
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
        ) {
            if (showSearchBar) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::updateSearchQuery,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.pdf_search_hint)) },
                        singleLine = true
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { viewModel.runSearch() }) {
                        Text(stringResource(R.string.search))
                    }
                }
                if (state.searchHits.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.searchHits) { hit ->
                            SuggestionChip(
                                onClick = { viewModel.selectPage(hit.pageIndex) },
                                label = {
                                    Text(
                                        "P.${hit.pageIndex + 1}: ${hit.snippet.take(26)}",
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (state.isSaving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when {
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.errorMessage != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.corrupted_or_large_error), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(state.errorMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = {
                            SafeFileOps.openInExternalApp(context, Uri.parse(uriString), null, displayName, "application/pdf")
                        }) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.open_external))
                        }
                    }
                }
                else -> {
                    PdfInteractiveCanvas(
                        bitmap = state.currentBitmap,
                        toolMode = state.toolMode,
                        pageAnnotations = state.pendingAnnotations.filter { it.pageIndex == state.currentPage },
                        onAddHighlight = { l, t, r, b ->
                            viewModel.addAnnotation(PdfAnnotationDraft.Highlight(state.currentPage, l, t, r, b))
                        },
                        onAddInk = { pts ->
                            viewModel.addAnnotation(PdfAnnotationDraft.InkStroke(state.currentPage, pts))
                        },
                        onTapPage = { nx, ny ->
                            when (state.toolMode) {
                                PdfToolMode.TEXT -> pendingTextTapNorm = nx to ny
                                PdfToolMode.STAMP -> viewModel.addAnnotation(
                                    PdfAnnotationDraft.Stamp(state.currentPage, nx, ny, state.activeStampLabel)
                                )
                                PdfToolMode.SIGNATURE -> {
                                    val sig = pendingSignatureBytes
                                    if (sig != null) {
                                        val w = 0.28f
                                        val h = 0.10f
                                        viewModel.addAnnotation(
                                            PdfAnnotationDraft.SignatureImage(
                                                state.currentPage,
                                                sig,
                                                (nx - w / 2).coerceIn(0f, 1f - w),
                                                (ny - h / 2).coerceIn(0f, 1f - h),
                                                (nx + w / 2).coerceIn(w, 1f),
                                                (ny + h / 2).coerceIn(h, 1f)
                                            )
                                        )
                                        viewModel.setToolMode(PdfToolMode.VIEW)
                                    }
                                }
                                else -> {}
                            }
                        }
                    )
                }
            }
        }
    }

    // Text note input dialog
    pendingTextTapNorm?.let { (nx, ny) ->
        var noteText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingTextTapNorm = null },
            title = { Text(stringResource(R.string.pdf_annotate_text)) },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    placeholder = { Text(stringResource(R.string.pdf_enter_text)) },
                    singleLine = false
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (noteText.isNotBlank()) {
                        viewModel.addAnnotation(PdfAnnotationDraft.TextNote(state.currentPage, nx, ny, noteText.trim()))
                    }
                    pendingTextTapNorm = null
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTextTapNorm = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Signature pad dialog
    if (showSignaturePad) {
        SignaturePadDialog(
            onDismiss = { showSignaturePad = false },
            onConfirm = { pngBytes ->
                pendingSignatureBytes = pngBytes
                showSignaturePad = false
                viewModel.setToolMode(PdfToolMode.SIGNATURE)
            }
        )
    }

    // Stamp picker dialog
    if (showStampPicker) {
        val stamps = listOf("УТВЕРЖДЕНО", "КОПИЯ", "ОПЛАЧЕНО", "APPROVED", "COPY")
        AlertDialog(
            onDismissRequest = { showStampPicker = false },
            title = { Text(stringResource(R.string.pdf_annotate_stamp)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    stamps.forEach { label ->
                        FilledTonalButton(
                            onClick = {
                                viewModel.setActiveStamp(label)
                                viewModel.setToolMode(PdfToolMode.STAMP)
                                showStampPicker = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showStampPicker = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    // Page Manager Bottom Sheet (Rotate, Reorder, Delete, Merge, Split)
    if (showPageManager) {
        ModalBottomSheet(onDismissRequest = { showPageManager = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(stringResource(R.string.pdf_manage_pages), style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { viewModel.rotateCurrentPage(90) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.RotateRight, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("${stringResource(R.string.rotate)} 90°")
                    }
                    OutlinedButton(
                        onClick = { mergeLauncher.launch(arrayOf("application/pdf")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Merge, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.pdf_merge))
                    }
                    OutlinedButton(
                        onClick = { showSplitDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.ContentCut, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.pdf_split))
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items((0 until state.pageCount).toList()) { idx ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.pdf_page_label, idx + 1, state.pageCount),
                                modifier = Modifier.weight(1f),
                                fontWeight = if (idx == state.currentPage) FontWeight.Bold else FontWeight.Normal
                            )
                            IconButton(onClick = { viewModel.movePage(idx, idx - 1) }, enabled = idx > 0) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Up")
                            }
                            IconButton(onClick = { viewModel.movePage(idx, idx + 1) }, enabled = idx < state.pageCount - 1) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Down")
                            }
                            IconButton(onClick = { viewModel.deletePage(idx) }, enabled = state.pageCount > 1) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.delete))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showSplitDialog) {
        AlertDialog(
            onDismissRequest = { showSplitDialog = false },
            title = { Text(stringResource(R.string.pdf_split)) },
            text = {
                Text("Extract pages 1..${state.currentPage + 1} into a new PDF file.")
            },
            confirmButton = {
                Button(onClick = {
                    showSplitDialog = false
                    splitSaveLauncher.launch("split_${state.displayName}")
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSplitDialog = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun PdfInteractiveCanvas(
    bitmap: Bitmap?,
    toolMode: PdfToolMode,
    pageAnnotations: List<PdfAnnotationDraft>,
    onAddHighlight: (Float, Float, Float, Float) -> Unit,
    onAddInk: (List<Pair<Float, Float>>) -> Unit,
    onTapPage: (Float, Float) -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    var activeStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var highlightStart by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var highlightEnd by remember { mutableStateOf<Pair<Float, Float>?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
                    .aspectRatio(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .onSizeChanged { boxSize = it }
                    .then(
                        if (toolMode == PdfToolMode.VIEW) {
                            Modifier.pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val newScale = (scale * zoom).coerceIn(1f, 4f)
                                    scale = newScale
                                    offset = if (newScale <= 1.05f) Offset.Zero else offset + pan
                                }
                            }
                        } else if (toolMode == PdfToolMode.DRAW || toolMode == PdfToolMode.HIGHLIGHT) {
                            Modifier.pointerInput(toolMode, boxSize) {
                                detectDragGestures(
                                    onDragStart = { pos ->
                                        val nx = (pos.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val ny = (pos.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        if (toolMode == PdfToolMode.DRAW) {
                                            activeStroke = listOf(nx to ny)
                                        } else {
                                            highlightStart = nx to ny
                                            highlightEnd = nx to ny
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val nx = (change.position.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val ny = (change.position.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        if (toolMode == PdfToolMode.DRAW) {
                                            activeStroke = activeStroke + (nx to ny)
                                        } else {
                                            highlightEnd = nx to ny
                                        }
                                    },
                                    onDragEnd = {
                                        if (toolMode == PdfToolMode.DRAW && activeStroke.size >= 2) {
                                            onAddInk(activeStroke)
                                        } else if (toolMode == PdfToolMode.HIGHLIGHT) {
                                            val s = highlightStart
                                            val e = highlightEnd
                                            if (s != null && e != null) {
                                                onAddHighlight(
                                                    minOf(s.first, e.first),
                                                    minOf(s.second, e.second),
                                                    maxOf(s.first, e.first),
                                                    maxOf(s.second, e.second)
                                                )
                                            }
                                        }
                                        activeStroke = emptyList()
                                        highlightStart = null
                                        highlightEnd = null
                                    }
                                )
                            }
                        } else {
                            Modifier.pointerInput(toolMode, boxSize) {
                                detectTapGestures { pos ->
                                    val nx = (pos.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val ny = (pos.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    onTapPage(nx, ny)
                                }
                            }
                        }
                    )
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "PDF Page",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Render draft annotations live on top of page
                    for (annot in pageAnnotations) {
                        when (annot) {
                            is PdfAnnotationDraft.Highlight -> {
                                drawRect(
                                    color = Color(0x66FFEB3B),
                                    topLeft = Offset(annot.leftNorm * size.width, annot.topNorm * size.height),
                                    size = Size(
                                        (annot.rightNorm - annot.leftNorm) * size.width,
                                        (annot.bottomNorm - annot.topNorm) * size.height
                                    )
                                )
                            }
                            is PdfAnnotationDraft.InkStroke -> {
                                if (annot.pointsNorm.size >= 2) {
                                    val path = Path().apply {
                                        moveTo(annot.pointsNorm.first().first * size.width, annot.pointsNorm.first().second * size.height)
                                        annot.pointsNorm.drop(1).forEach {
                                            lineTo(it.first * size.width, it.second * size.height)
                                        }
                                    }
                                    drawPath(path, Color(annot.argb), style = Stroke(width = 6f, cap = StrokeCap.Round))
                                }
                            }
                            is PdfAnnotationDraft.TextNote -> {
                                drawCircle(Color(0xFF1B4965), radius = 10f, center = Offset(annot.xNorm * size.width, annot.yNorm * size.height))
                            }
                            is PdfAnnotationDraft.SignatureImage -> {
                                drawRect(
                                    color = Color(0x44207A7E),
                                    topLeft = Offset(annot.leftNorm * size.width, annot.topNorm * size.height),
                                    size = Size((annot.rightNorm - annot.leftNorm) * size.width, (annot.bottomNorm - annot.topNorm) * size.height),
                                    style = Stroke(width = 3f)
                                )
                            }
                            is PdfAnnotationDraft.Stamp -> {
                                drawCircle(Color(0xFFC62828), radius = 14f, center = Offset(annot.xNorm * size.width, annot.yNorm * size.height), style = Stroke(4f))
                            }
                        }
                    }

                    // Active drawing stroke
                    if (activeStroke.size >= 2) {
                        val path = Path().apply {
                            moveTo(activeStroke.first().first * size.width, activeStroke.first().second * size.height)
                            activeStroke.drop(1).forEach { lineTo(it.first * size.width, it.second * size.height) }
                        }
                        drawPath(path, Color(0xFFD32F2F), style = Stroke(width = 6f, cap = StrokeCap.Round))
                    }
                    val hs = highlightStart
                    val he = highlightEnd
                    if (hs != null && he != null) {
                        drawRect(
                            color = Color(0x66FFEB3B),
                            topLeft = Offset(minOf(hs.first, he.first) * size.width, minOf(hs.second, he.second) * size.height),
                            size = Size(kotlin.math.abs(he.first - hs.first) * size.width, kotlin.math.abs(he.second - hs.second) * size.height)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignaturePadDialog(
    onDismiss: () -> Unit,
    onConfirm: (ByteArray) -> Unit
) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var padSize by remember { mutableStateOf(IntSize(400, 200)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_draw_signature)) },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                    .onSizeChanged { padSize = it }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { currentStroke = listOf(it) },
                            onDrag = { change, _ ->
                                change.consume()
                                currentStroke = currentStroke + change.position
                            },
                            onDragEnd = {
                                if (currentStroke.size >= 2) strokes += currentStroke
                                currentStroke = emptyList()
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val all = strokes + listOf(currentStroke)
                    for (s in all) {
                        if (s.size < 2) continue
                        val p = Path().apply {
                            moveTo(s.first().x, s.first().y)
                            s.drop(1).forEach { lineTo(it.x, it.y) }
                        }
                        drawPath(p, Color(0xFF0A2540), style = Stroke(width = 6f, cap = StrokeCap.Round))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val bmp = Bitmap.createBitmap(padSize.width.coerceAtLeast(200), padSize.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(AndroidColor.TRANSPARENT)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = AndroidColor.rgb(10, 37, 64)
                    style = Paint.Style.STROKE
                    strokeWidth = 6f
                    strokeCap = Paint.Cap.ROUND
                }
                for (s in strokes) {
                    if (s.size < 2) continue
                    val ap = AndroidPath().apply {
                        moveTo(s.first().x, s.first().y)
                        s.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    canvas.drawPath(ap, paint)
                }
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                bmp.recycle()
                onConfirm(baos.toByteArray())
            }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { strokes.clear() }) { Text(stringResource(R.string.pdf_clear)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}
