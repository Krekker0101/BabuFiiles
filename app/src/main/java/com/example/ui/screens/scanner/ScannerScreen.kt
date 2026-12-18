package com.example.ui.screens.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.NormPoint
import com.example.domain.model.NormalizedQuad
import com.example.domain.model.ScanFilter
import com.example.domain.model.ScannerPageSize
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerScreen(
    viewModel: ScannerViewModel,
    onBack: () -> Unit,
    onPdfSaved: (Uri, String) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasCameraPermission = granted }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.importFromPhotoUri(uri)
    }

    val saveNewPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) viewModel.saveAsNewPdf(uri, onPdfSaved)
    }

    val pickExistingPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.inspectExistingPdfForAppend(uri)
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("scanner_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = { Text(stringResource(R.string.scanner_title)) },
                actions = {
                    if (state.stage == ScannerStage.CAMERA && state.pages.isNotEmpty()) {
                        FilledTonalButton(onClick = {
                            viewModel.setStage(ScannerStage.REVIEW_AND_CROP)
                            viewModel.loadActiveBitmaps()
                        }) {
                            Text("${state.pages.size} →")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.stage == ScannerStage.CAMERA) {
                if (!hasCameraPermission) {
                    CameraPermissionGate(
                        onGrantClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        onImportPhoto = {
                            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    )
                } else {
                    CameraScannerViewport(
                        state = state,
                        onFrameAnalyzed = viewModel::onFrameAnalyzed,
                        createCaptureFile = viewModel::createTempCaptureFile,
                        onPhotoCaptured = viewModel::onPhotoCaptured,
                        onToggleAuto = viewModel::toggleAutoCapture,
                        onToggleBatch = viewModel::toggleBatchMode,
                        onToggleFlash = viewModel::toggleFlash,
                        onPickPhoto = {
                            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        onDoneBatch = {
                            viewModel.setStage(ScannerStage.REVIEW_AND_CROP)
                            viewModel.loadActiveBitmaps()
                        }
                    )
                }
            } else {
                ScannerReviewStage(
                    state = state,
                    onAddMorePage = { viewModel.setStage(ScannerStage.CAMERA) },
                    onSelectPage = viewModel::selectPage,
                    onToggleCornerEditor = viewModel::toggleCornerEditor,
                    onApplyCorners = viewModel::updateActiveCorners,
                    onSelectFilter = viewModel::setFilter,
                    onRotate90 = viewModel::rotateActive90,
                    onSelectPageSize = viewModel::setPageSize,
                    onMovePage = viewModel::movePage,
                    onDeletePage = viewModel::deleteActivePage,
                    onJpegQualityChange = viewModel::setJpegQuality,
                    onSaveNewPdf = { saveNewPdfLauncher.launch("Scan_${System.currentTimeMillis() / 1000}.pdf") },
                    onAppendExistingPdf = { pickExistingPdfLauncher.launch(arrayOf("application/pdf")) }
                )
            }

            if (state.isBusy) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
        }
    }

    // Append to existing PDF position dialog
    if (state.existingPdfTargetUri != null) {
        var appendAtEnd by remember { mutableStateOf(true) }
        var afterPage by remember { mutableIntStateOf(1) }
        val maxPage = state.existingPdfPageCount.coerceAtLeast(1)

        AlertDialog(
            onDismissRequest = { viewModel.clearAppendTarget() },
            title = { Text(stringResource(R.string.scanner_append_pdf)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { appendAtEnd = true }) {
                        RadioButton(selected = appendAtEnd, onClick = { appendAtEnd = true })
                        Text(stringResource(R.string.scanner_append_end))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { appendAtEnd = false }) {
                        RadioButton(selected = !appendAtEnd, onClick = { appendAtEnd = false })
                        Text("${stringResource(R.string.scanner_insert_after)} $afterPage / $maxPage")
                    }
                    if (!appendAtEnd && maxPage > 1) {
                        Slider(
                            value = afterPage.toFloat(),
                            onValueChange = { afterPage = it.roundToInt().coerceIn(1, maxPage) },
                            valueRange = 1f..maxPage.toFloat()
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val idx0 = if (appendAtEnd) null else (afterPage - 1)
                    viewModel.appendToExistingPdf(idx0, onPdfSaved)
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearAppendTarget() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun CameraPermissionGate(
    onGrantClick: () -> Unit,
    onImportPhoto: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.scanner_camera_rationale),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onGrantClick, modifier = Modifier.testTag("grant_camera_button")) {
            Text(stringResource(R.string.scanner_grant_camera))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onImportPhoto) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Photo Picker")
        }
    }
}

@Composable
private fun CameraScannerViewport(
    state: ScannerUiState,
    onFrameAnalyzed: (ByteArray, Int, Int, Int, Int) -> Boolean,
    createCaptureFile: () -> java.io.File,
    onPhotoCaptured: (java.io.File, NormalizedQuad?, ScannerPageSize?) -> Unit,
    onToggleAuto: () -> Unit,
    onToggleBatch: () -> Unit,
    onToggleFlash: () -> Unit,
    onPickPhoto: () -> Unit,
    onDoneBatch: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }

    fun triggerCapture() {
        val cap = imageCapture ?: return
        val file = createCaptureFile()
        val quadSnapshot = state.liveQuad
        val sizeSnapshot = state.detectedSize
        val opts = ImageCapture.OutputFileOptions.Builder(file).build()
        cap.takePicture(
            opts,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    onPhotoCaptured(file, quadSnapshot, sizeSnapshot)
                }
                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                }
            }
        )
    }

    LaunchedEffect(state.flashEnabled) {
        imageCapture?.flashMode = if (state.flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
    }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            runCatching {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider(previewView.surfaceProvider)
                }
                val cap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(if (state.flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                    .build()
                imageCapture = cap

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy ->
                    try {
                        val plane = proxy.planes[0]
                        val buf = plane.buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        val shouldSnap = onFrameAnalyzed(
                            bytes,
                            proxy.width,
                            proxy.height,
                            plane.rowStride,
                            proxy.imageInfo.rotationDegrees
                        )
                        if (shouldSnap) {
                            ContextCompat.getMainExecutor(context).execute { triggerCapture() }
                        }
                    } finally {
                        proxy.close()
                    }
                }

                provider.unbindAll()
                val cam = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    cap,
                    analysis
                )
                cameraControl = cam.cameraControl

                previewView.setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_UP) {
                        val pt = previewView.meteringPointFactory.createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(pt).build()
                        cam.cameraControl.startFocusAndMetering(action)
                    }
                    true
                }
            }
        }
        providerFuture.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            runCatching { providerFuture.get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // Live document quadrilateral overlay
        Canvas(modifier = Modifier.fillMaxSize()) {
            val q = state.liveQuad
            if (q != null) {
                val tl = Offset(q.topLeft.x * size.width, q.topLeft.y * size.height)
                val tr = Offset(q.topRight.x * size.width, q.topRight.y * size.height)
                val br = Offset(q.bottomRight.x * size.width, q.bottomRight.y * size.height)
                val bl = Offset(q.bottomLeft.x * size.width, q.bottomLeft.y * size.height)

                val path = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                val color = if (state.stabilityProgress > 0.6f) Color(0xFF4CAF50) else Color(0xFF62B6CB)
                drawPath(path, color.copy(alpha = 0.20f))
                drawPath(path, color, style = Stroke(width = 6f))
                listOf(tl, tr, br, bl).forEach { corner ->
                    drawCircle(color, radius = 12f, center = corner)
                }
            }
        }

        // Top status pill
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp),
            color = Color.Black.copy(alpha = 0.62f),
            shape = RoundedCornerShape(50)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.liveQuad != null && state.stabilityProgress > 0.2f)
                        stringResource(R.string.scanner_hold_steady)
                    else
                        stringResource(R.string.scanner_align_doc),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge
                )
                if (state.liveQuad != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = state.detectedSize.label,
                        color = Color(0xFF8CC8F0),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        // Bottom camera controls
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.65f))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                FilterChip(
                    selected = state.autoCaptureEnabled,
                    onClick = onToggleAuto,
                    label = { Text(stringResource(R.string.scanner_auto_capture)) }
                )
                FilterChip(
                    selected = state.batchMode,
                    onClick = onToggleBatch,
                    label = { Text("${stringResource(R.string.scanner_batch_mode)} (${state.pages.size})") }
                )
                FilterChip(
                    selected = state.flashEnabled,
                    onClick = onToggleFlash,
                    label = { Text(stringResource(R.string.scanner_flash)) },
                    leadingIcon = {
                        Icon(
                            if (state.flashEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                IconButton(onClick = onPickPhoto) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Import Photo", tint = Color.White)
                }

                Box(contentAlignment = Alignment.Center) {
                    if (state.stabilityProgress > 0f) {
                        CircularProgressIndicator(
                            progress = { state.stabilityProgress },
                            modifier = Modifier.size(76.dp),
                            color = Color(0xFF4CAF50),
                            strokeWidth = 4.dp
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .clickable(onClick = ::triggerCapture)
                            .testTag("scanner_shutter_button"),
                        color = Color.White,
                        shape = CircleShape
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Camera, contentDescription = stringResource(R.string.scanner_capture), tint = Color.Black, modifier = Modifier.size(30.dp))
                        }
                    }
                }

                if (state.pages.isNotEmpty()) {
                    FilledTonalButton(onClick = onDoneBatch) {
                        Text("${state.pages.size} PDF →")
                    }
                } else {
                    Spacer(Modifier.width(48.dp))
                }
            }
        }
    }
}

@Composable
private fun ScannerReviewStage(
    state: ScannerUiState,
    onAddMorePage: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onToggleCornerEditor: () -> Unit,
    onApplyCorners: (NormalizedQuad) -> Unit,
    onSelectFilter: (ScanFilter) -> Unit,
    onRotate90: () -> Unit,
    onSelectPageSize: (ScannerPageSize) -> Unit,
    onMovePage: (Int) -> Unit,
    onDeletePage: () -> Unit,
    onJpegQualityChange: (Int) -> Unit,
    onSaveNewPdf: () -> Unit,
    onAppendExistingPdf: () -> Unit
) {
    val activePage = state.pages.getOrNull(state.activePageIndex) ?: return
    var showSizeMenu by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Preview or Manual Corner Adjuster
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center
        ) {
            if (state.showCornerEditor && state.activeRawBitmap != null) {
                ManualCornerAdjuster(
                    bitmap = state.activeRawBitmap,
                    initialQuad = activePage.quad,
                    onApply = onApplyCorners
                )
            } else if (state.activePreviewBitmap != null) {
                Image(
                    bitmap = state.activePreviewBitmap.asImageBitmap(),
                    contentDescription = "Scanned page preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                )
            }
        }

        // Batch pages strip
        if (state.pages.size > 1) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(state.pages) { idx, _ ->
                    FilterChip(
                        selected = idx == state.activePageIndex,
                        onClick = { onSelectPage(idx) },
                        label = { Text("${idx + 1}") }
                    )
                }
            }
        }

        // Filter & edit tools
        Surface(tonalElevation = 3.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = activePage.filter == ScanFilter.COLOR,
                            onClick = { onSelectFilter(ScanFilter.COLOR) },
                            label = { Text(stringResource(R.string.scanner_filter_color)) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activePage.filter == ScanFilter.GRAYSCALE,
                            onClick = { onSelectFilter(ScanFilter.GRAYSCALE) },
                            label = { Text(stringResource(R.string.scanner_filter_gray)) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activePage.filter == ScanFilter.BW_COPY,
                            onClick = { onSelectFilter(ScanFilter.BW_COPY) },
                            label = { Text(stringResource(R.string.scanner_filter_bw)) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activePage.filter == ScanFilter.ENHANCE_TEXT,
                            onClick = { onSelectFilter(ScanFilter.ENHANCE_TEXT) },
                            label = { Text(stringResource(R.string.scanner_filter_enhance)) }
                        )
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(
                            onClick = onToggleCornerEditor,
                            label = { Text(stringResource(R.string.scanner_adjust_corners)) },
                            leadingIcon = { Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = onRotate90,
                            label = { Text(stringResource(R.string.rotate)) },
                            leadingIcon = { Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        Box {
                            AssistChip(
                                onClick = { showSizeMenu = true },
                                label = { Text(activePage.detectedSize.label) }
                            )
                            DropdownMenu(expanded = showSizeMenu, onDismissRequest = { showSizeMenu = false }) {
                                ScannerPageSize.entries.forEach { sz ->
                                    DropdownMenuItem(
                                        text = { Text(sz.label) },
                                        onClick = {
                                            onSelectPageSize(sz)
                                            showSizeMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    item {
                        AssistChip(
                            onClick = onAddMorePage,
                            label = { Text(stringResource(R.string.scanner_add_page)) },
                            leadingIcon = { Icon(Icons.Rounded.AddAPhoto, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    if (state.pages.size > 1) {
                        item {
                            AssistChip(
                                onClick = { onMovePage(-1) },
                                label = { Text("←") },
                                enabled = state.activePageIndex > 0
                            )
                        }
                        item {
                            AssistChip(
                                onClick = { onMovePage(1) },
                                label = { Text("→") },
                                enabled = state.activePageIndex < state.pages.lastIndex
                            )
                        }
                    }
                    item {
                        AssistChip(
                            onClick = onDeletePage,
                            label = { Text(stringResource(R.string.delete)) },
                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                }

                // JPEG Compression 70-85%
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.scanner_jpeg_quality, state.jpegQuality),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.widthIn(min = 140.dp)
                    )
                    Slider(
                        value = state.jpegQuality.toFloat(),
                        onValueChange = { onJpegQualityChange(it.roundToInt()) },
                        valueRange = 70f..85f,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onAppendExistingPdf,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.scanner_append_pdf), maxLines = 1)
                    }
                    Button(
                        onClick = onSaveNewPdf,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("scanner_save_pdf_button")
                    ) {
                        Text(stringResource(R.string.scanner_save_new_pdf), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ManualCornerAdjuster(
    bitmap: android.graphics.Bitmap,
    initialQuad: NormalizedQuad,
    onApply: (NormalizedQuad) -> Unit
) {
    var tl by remember(initialQuad) { mutableStateOf(initialQuad.topLeft) }
    var tr by remember(initialQuad) { mutableStateOf(initialQuad.topRight) }
    var br by remember(initialQuad) { mutableStateOf(initialQuad.bottomRight) }
    var bl by remember(initialQuad) { mutableStateOf(initialQuad.bottomLeft) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    var draggingCornerIdx by remember { mutableIntStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .aspectRatio(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())
                .onSizeChanged { boxSize = it }
                .pointerInput(boxSize) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val nx = start.x / boxSize.width.coerceAtLeast(1)
                            val ny = start.y / boxSize.height.coerceAtLeast(1)
                            val corners = listOf(tl, tr, br, bl)
                            draggingCornerIdx = corners.indices.minByOrNull { idx ->
                                hypot((corners[idx].x - nx).toDouble(), (corners[idx].y - ny).toDouble())
                            } ?: -1
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val nx = (change.position.x / boxSize.width.coerceAtLeast(1)).coerceIn(0.01f, 0.99f)
                            val ny = (change.position.y / boxSize.height.coerceAtLeast(1)).coerceIn(0.01f, 0.99f)
                            when (draggingCornerIdx) {
                                0 -> tl = NormPoint(nx, ny)
                                1 -> tr = NormPoint(nx, ny)
                                2 -> br = NormPoint(nx, ny)
                                3 -> bl = NormPoint(nx, ny)
                            }
                        },
                        onDragEnd = { draggingCornerIdx = -1 }
                    )
                }
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Adjust corners",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val p0 = Offset(tl.x * size.width, tl.y * size.height)
                val p1 = Offset(tr.x * size.width, tr.y * size.height)
                val p2 = Offset(br.x * size.width, br.y * size.height)
                val p3 = Offset(bl.x * size.width, bl.y * size.height)
                val path = Path().apply {
                    moveTo(p0.x, p0.y)
                    lineTo(p1.x, p1.y)
                    lineTo(p2.x, p2.y)
                    lineTo(p3.x, p3.y)
                    close()
                }
                drawPath(path, Color(0xFF62B6CB), style = Stroke(5f))
                listOf(p0, p1, p2, p3).forEach { c ->
                    drawCircle(Color.White, radius = 18f, center = c)
                    drawCircle(Color(0xFF1B4965), radius = 14f, center = c)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { onApply(NormalizedQuad(tl, tr, br, bl)) }) {
            Text(stringResource(R.string.confirm))
        }
    }
}
