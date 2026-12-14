package com.example.feature.pdfeditor

import android.content.ClipboardManager
import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.FlipToBack
import androidx.compose.material.icons.filled.FlipToFront
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.FormatAlignRight
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.engine.editor.EditorElement
import com.example.engine.editor.ImageElement
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.TextElement
import com.example.engine.editor.estimateWrappedTextHeightPt
import com.example.engine.editor.localStrokesPt
import com.example.engine.editor.normalizeSignatureStrokes
import com.example.ui.components.UniversalResultDialog
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfEditorScreen(
    documentUri: Uri,
    documentName: String? = null,
    viewModel: PdfEditorViewModel,
    onBackClick: () -> Unit,
    onOpenExportedPdf: (Uri, String) -> Unit
) {
    val context = LocalContext.current
    val editorScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.flushDraftOnBackground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val status by viewModel.status.collectAsStateWithLifecycle()
    val currentPage by viewModel.currentPage.collectAsStateWithLifecycle()
    val pageDimensions by viewModel.pageDimensions.collectAsStateWithLifecycle()
    val elementsMap by viewModel.elements.collectAsStateWithLifecycle()
    val selectedElementId by viewModel.selectedElementId.collectAsStateWithLifecycle()
    val activeTool by viewModel.activeTool.collectAsStateWithLifecycle()
    val interactionMode by viewModel.interactionMode.collectAsStateWithLifecycle()
    val selectedWords by viewModel.selectedWords.collectAsStateWithLifecycle()
    val highlightsMap by viewModel.highlights.collectAsStateWithLifecycle()

    var showSaveDialog by remember { mutableStateOf(false) }
    var showPageOperationsDialog by remember { mutableStateOf(false) }
    var showRedactionConfirm by remember { mutableStateOf(false) }
    var showOcrReplaceConfirm by remember { mutableStateOf(false) }
    var showHighlightColorDialog by remember { mutableStateOf(false) }
    var inlineEditingText by remember { mutableStateOf(false) }
    var inlineEditError by remember { mutableStateOf<String?>(null) }
    var pageSelectionInput by rememberSaveable(key = "editor_page_selection") { mutableStateOf("1") }
    var saveFileNameInput by rememberSaveable(key = "editor_save_name") { mutableStateOf("Edited_${documentName ?: "Document.pdf"}") }

    // Text Insertion / Edit Dialog State
    var showTextDialog by remember { mutableStateOf(false) }
    var isEditingExistingElement by remember { mutableStateOf(false) }
    var editingElementId by remember { mutableStateOf<String?>(null) }
    var textInput by rememberSaveable(key = "editor_text_input") { mutableStateOf("") }
    val inlineTextFocusRequester = remember { FocusRequester() }
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(inlineEditingText) {
        if (inlineEditingText) {
            inlineTextFocusRequester.requestFocus()
            softwareKeyboardController?.show()
        } else {
            softwareKeyboardController?.hide()
        }
    }
    var textSizePt by rememberSaveable(key = "editor_text_size") { mutableFloatStateOf(16f) }
    var textColor by rememberSaveable(key = "editor_text_color") { mutableStateOf(0xFF000000) }
    var textBgColor by rememberSaveable(key = "editor_text_bg") { mutableStateOf<Long?>(null) }
    var textBold by rememberSaveable(key = "editor_text_bold") { mutableStateOf(false) }
    var textItalic by rememberSaveable(key = "editor_text_italic") { mutableStateOf(false) }
    var textUnderline by rememberSaveable(key = "editor_text_underline") { mutableStateOf(false) }
    var textAlign by rememberSaveable(key = "editor_text_align") { mutableStateOf("LEFT") }
    val inlineEditingElement = elementsMap[currentPage].orEmpty()
        .firstOrNull { it.id == editingElementId } as? TextElement

    // Shape Dialog State
    var showShapeDialog by remember { mutableStateOf(false) }
    var selectedShapeType by rememberSaveable(key = "editor_shape_type") { mutableStateOf(ShapeType.RECTANGLE) }
    var shapeStrokeColor by rememberSaveable(key = "editor_shape_stroke") { mutableStateOf(0xFF0F3B66) }
    var shapeFillColor by rememberSaveable(key = "editor_shape_fill") { mutableStateOf<Long?>(null) }

    // Signature Dialog State
    var showSignatureDialog by remember { mutableStateOf(false) }
    // Strokes are kept separate (pen lifts) and normalized on insert.
    var signatureStrokes by remember { mutableStateOf<List<List<Pair<Float, Float>>>>(emptyList()) }
    var activeSignatureStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var signatureInkColor by rememberSaveable(key = "editor_signature_ink") { mutableStateOf(0xFF0F3B66) }

    // Freehand Pen Tool State
    var penStrokePoints = remember { mutableStateListOf<Pair<Float, Float>>() }

    // Canvas Zoom & Pan State
    var zoomScale by rememberSaveable(key = "editor_zoom") { mutableFloatStateOf(1.0f) }
    var panOffsetX by rememberSaveable(key = "editor_pan_x") { mutableFloatStateOf(0f) }
    var panOffsetY by rememberSaveable(key = "editor_pan_y") { mutableFloatStateOf(0f) }

    // Disallow background panning while an element is being actively dragged/resized
    var isElementInteractionActive by remember { mutableStateOf(false) }

    var showDiscardConfirmDialog by remember { mutableStateOf(false) }
    fun requestBack() {
        if (viewModel.hasUnsavedChanges()) {
            showDiscardConfirmDialog = true
        } else {
            onBackClick()
        }
    }
    BackHandler(onBack = ::requestBack)

    // Image Picker for inserting photos
    val pickImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            // Keep Photo Picker access across process death so image overlays
            // restored from a Draft remain readable by Coil and PDF export.
            val hasPersistedReadAccess = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                true
            }.getOrDefault(false)

            if (hasPersistedReadAccess) {
                val imgElem = ImageElement(
                    pageIndex = currentPage,
                    x = 80f,
                    y = 120f,
                    width = 200f,
                    height = 200f,
                    imageUri = uri.toString()
                )
                viewModel.addElement(imgElem)
            } else {
                Toast.makeText(
                    context,
                    "Unable to keep access to this image. Please select it again.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val mergePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { selectedUris ->
        if (selectedUris.size >= 2) {
            viewModel.mergePdfDocuments(selectedUris)
        } else if (selectedUris.isNotEmpty()) {
            Toast.makeText(context, "Select at least two PDF files.", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(documentUri) {
        viewModel.loadDocument(documentUri, documentName)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                navigationIcon = {
                    IconButton(
                        onClick = ::requestBack,
                        modifier = Modifier.testTag("editor_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = documentName ?: "PDF Editor",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            text = if (selectedWords.isNotEmpty()) "${selectedWords.size} words selected" else "Page ${currentPage + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    // Undo
                    IconButton(
                        onClick = { viewModel.undo() },
                        enabled = viewModel.canUndo(),
                        modifier = Modifier.testTag("editor_undo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                    }

                    // Redo
                    IconButton(
                        onClick = { viewModel.redo() },
                        enabled = viewModel.canRedo(),
                        modifier = Modifier.testTag("editor_redo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
                    }

                    // Paste anywhere if clipboard has text or element
                    IconButton(
                        onClick = {
                            val clipMgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clipItem = clipMgr.primaryClip?.getItemAt(0)?.text?.toString()
                            viewModel.pasteElementAt(x = 80f, y = 140f)
                            if (clipItem != null && !viewModel.hasClipboard()) {
                                viewModel.pasteTextAtPosition(80f, 140f, clipItem)
                            }
                            Toast.makeText(context, "Pasted at position", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("editor_paste_button")
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                    }

                    TextButton(
                        onClick = { showPageOperationsDialog = true },
                        modifier = Modifier.testTag("editor_page_operations_button")
                    ) {
                        Text("Pages")
                    }

                    // Save / Export
                    IconButton(
                        onClick = { showSaveDialog = true },
                        modifier = Modifier.testTag("editor_save_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = "Save and Export")
                    }
                }
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .navigationBarsPadding()
            ) {
                // 1. Contextual Selected Element Ribbon (when an overlay object is selected)
                val currentElements = elementsMap[currentPage].orEmpty()
                val selectedItem = currentElements.find { it.id == selectedElementId }

                AnimatedVisibility(visible = selectedItem != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Selected: ${selectedItem?.javaClass?.simpleName?.replace("Element", "")}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (selectedItem is TextElement) {
                                    IconButton(
                                        onClick = {
                                            isEditingExistingElement = true
                                            editingElementId = selectedItem.id
                                            textInput = selectedItem.text
                                            textSizePt = selectedItem.fontSizePt
                                            textColor = selectedItem.textColor
                                            textBgColor = selectedItem.backgroundColor
                                            textBold = selectedItem.isBold
                                            textItalic = selectedItem.isItalic
                                            textUnderline = selectedItem.isUnderline
                                            textAlign = selectedItem.textAlign
                                            inlineEditingText = true
                                            showTextDialog = false
                                        },
                                        modifier = Modifier.size(32.dp).testTag("ribbon_edit_text_button")
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Edit Text", modifier = Modifier.size(16.dp))
                                    }
                                }
                                IconButton(
                                    onClick = { selectedElementId?.let { viewModel.copyElement(it) } },
                                    modifier = Modifier.size(32.dp).testTag("ribbon_copy_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = {
                                        selectedElementId?.let {
                                            val curRot = selectedItem?.rotationDegrees ?: 0f
                                            viewModel.updateElementRotation(it, (curRot + 90f) % 360f)
                                        }
                                    },
                                    modifier = Modifier.size(32.dp).testTag("ribbon_rotate_button")
                                ) {
                                    Icon(Icons.Default.RotateRight, contentDescription = "Rotate 90°", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { selectedElementId?.let { viewModel.duplicateElement(it) } },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Duplicate", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { selectedElementId?.let { viewModel.bringForward(it) } },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.FlipToFront, contentDescription = "Bring Forward", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { selectedElementId?.let { viewModel.sendBackward(it) } },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.FlipToBack, contentDescription = "Send Backward", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { viewModel.deleteSelectedElement() },
                                    modifier = Modifier.size(32.dp).testTag("ribbon_delete_button")
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                // 1.5. 5 Distinct Interaction Modes Segmented Bar
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            Triple(EditorInteractionMode.SELECT, "Select", Icons.Default.NearMe),
                            Triple(EditorInteractionMode.TEXT_EDIT, "Text Edit", Icons.Default.TextFields),
                            Triple(EditorInteractionMode.IMAGE_EDIT, "Image", Icons.Default.Image),
                            Triple(EditorInteractionMode.SHAPE_ANNOTATION, "Annotate", Icons.Default.Category),
                            Triple(EditorInteractionMode.PAGE_NAV, "Page Nav", Icons.Default.FitScreen)
                        ).forEach { (mode, label, icon) ->
                            val isSelected = interactionMode == mode
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { viewModel.setInteractionMode(mode) }
                                    .testTag("mode_${mode.name.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = label,
                                        tint = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Main Tool Palette Ribbon
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EditorToolButton(
                            title = "Select",
                            icon = Icons.Default.NearMe,
                            isSelected = activeTool == ActiveEditorTool.SELECT,
                            onClick = { viewModel.setActiveTool(ActiveEditorTool.SELECT) },
                            testTag = "tool_select"
                        )
                        EditorToolButton(
                            title = "Text",
                            icon = Icons.Default.TextFields,
                            isSelected = activeTool == ActiveEditorTool.TEXT,
                            onClick = {
                                if (selectedWords.isNotEmpty()) {
                                    // Selected PDF text is edited directly at its page position.
                                    val first = selectedWords.first()
                                    isEditingExistingElement = false
                                    editingElementId = null
                                    textInput = selectedWords.joinToString(" ") { it.text }
                                    textSizePt = first.fontSizePt
                                    textColor = first.textColor
                                    textBold = first.isBold
                                    textItalic = first.isItalic
                                    inlineEditError = null
                                    inlineEditingText = true
                                    showTextDialog = false
                                } else {
                                    isEditingExistingElement = false
                                    editingElementId = null
                                    textInput = ""
                                    textSizePt = 16f
                                    textColor = 0xFF000000
                                    textBgColor = null
                                    showTextDialog = true
                                }
                            },
                            testTag = "tool_text"
                        )
                        EditorToolButton(
                            title = "Image",
                            icon = Icons.Default.Image,
                            isSelected = activeTool == ActiveEditorTool.IMAGE,
                            onClick = {
                                pickImageLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            testTag = "tool_image"
                        )
                        EditorToolButton(
                            title = "Shapes",
                            icon = Icons.Default.Category,
                            isSelected = activeTool == ActiveEditorTool.SHAPE,
                            onClick = { showShapeDialog = true },
                            testTag = "tool_shape"
                        )
                        EditorToolButton(
                            title = "Draw",
                            icon = Icons.Default.Draw,
                            isSelected = activeTool == ActiveEditorTool.PEN,
                            onClick = { viewModel.setActiveTool(ActiveEditorTool.PEN) },
                            testTag = "tool_pen"
                        )
                        EditorToolButton(
                            title = "Signature",
                            icon = Icons.Default.Draw,
                            isSelected = activeTool == ActiveEditorTool.SIGNATURE,
                            onClick = { showSignatureDialog = true },
                            testTag = "tool_sign"
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFFE2E8F0))
        ) {
            when (val s = status) {
                is EditorUiStatus.Exporting -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(s.progress, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                is EditorUiStatus.Loading -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(text = s.message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                is EditorUiStatus.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "PDF Operation Failed",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(text = s.message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.resetExportStatus() },
                            modifier = Modifier.testTag("pdf_error_return_button")
                        ) { Text("Return to PDF") }
                    }
                }
                is EditorUiStatus.Warning -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Warning",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(text = s.message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.resetExportStatus() },
                            modifier = Modifier.testTag("pdf_warning_return_button")
                        ) { Text("Return to PDF") }
                    }
                }
                is EditorUiStatus.Loaded -> {
                    val docInfo = s.documentInfo
                    val totalPages = docInfo.pageCount

                    Column(modifier = Modifier.fillMaxSize()) {
                        // Quick Zoom & Navigation Control Bar
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Page Navigation
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton(
                                        onClick = { viewModel.setPage(currentPage - 1) },
                                        enabled = currentPage > 0,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("Prev")
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "${currentPage + 1} / $totalPages",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { viewModel.setPage(currentPage + 1) },
                                        enabled = currentPage < totalPages - 1,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("Next")
                                    }
                                }

                                // Zoom Controls
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { zoomScale = (zoomScale - 0.25f).coerceAtLeast(0.75f) },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.ZoomOut, contentDescription = "Zoom Out", modifier = Modifier.size(16.dp))
                                    }
                                    Text(
                                        text = "${(zoomScale * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    IconButton(
                                        onClick = { zoomScale = (zoomScale + 0.25f).coerceAtMost(3.0f) },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.ZoomIn, contentDescription = "Zoom In", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            zoomScale = 1.0f
                                            panOffsetX = 0f
                                            panOffsetY = 0f
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.FitScreen, contentDescription = "Reset Zoom", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }

                        // Interactive Canvas Area with PDF page coordinates
                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            val availableWidthPx = constraints.maxWidth.toFloat()
                            val availableHeightPx = constraints.maxHeight.toFloat()

                            val (pageW, pageH) = pageDimensions
                            val pdfAspect = pageW.toFloat() / pageH.toFloat()

                            val fittedWidthPx = if (availableWidthPx / availableHeightPx < pdfAspect) {
                                availableWidthPx * 0.94f
                            } else {
                                availableHeightPx * 0.94f * pdfAspect
                            }
                            val fittedHeightPx = fittedWidthPx / pdfAspect

                            val density = LocalDensity.current
                            val fittedWidthDp = with(density) { fittedWidthPx.toDp() }
                            val fittedHeightDp = with(density) { fittedHeightPx.toDp() }

                            // Coordinate Scale Factor: Screen Pixels per PDF Page Point
                            val pxPerPt = fittedWidthPx / pageW.toFloat()

                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(isElementInteractionActive, interactionMode) {
                                        if (!isElementInteractionActive || interactionMode == EditorInteractionMode.PAGE_NAV) {
                                            detectTransformGestures { _, pan, zoom, _ ->
                                                zoomScale = (zoomScale * zoom).coerceIn(0.75f, 3.5f)
                                                val maxPanX = (availableWidthPx * (zoomScale - 1f) / 2f).coerceAtLeast(0f)
                                                val maxPanY = (availableHeightPx * (zoomScale - 1f) / 2f).coerceAtLeast(0f)
                                                if (zoomScale > 1f) {
                                                    panOffsetX = (panOffsetX + pan.x).coerceIn(-maxPanX, maxPanX)
                                                    panOffsetY = (panOffsetY + pan.y).coerceIn(-maxPanY, maxPanY)
                                                } else {
                                                    panOffsetX = 0f
                                                    panOffsetY = 0f
                                                }
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                // Page Container (White Card)
                                Card(
                                shape = RoundedCornerShape(2.dp),
                                elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                modifier = Modifier
                                    .size(fittedWidthDp, fittedHeightDp)
                                    .graphicsLayer {
                                        scaleX = zoomScale
                                        scaleY = zoomScale
                                        translationX = panOffsetX
                                        translationY = panOffsetY
                                    }
                                    .pointerInput(interactionMode, inlineEditingText) {
                                        // While the inline field is active, its taps must not be
                                        // interpreted as page hit-tests that clear the selection.
                                        if (!inlineEditingText) {
                                            if (interactionMode != EditorInteractionMode.PAGE_NAV) {
                                                detectTapGestures(
                                                    onTap = { offset ->
                                                        if (interactionMode in setOf(
                                                                EditorInteractionMode.SELECT,
                                                                EditorInteractionMode.TEXT_EDIT
                                                            )
                                                        ) {
                                                            // A single tap opens the whole
                                                            // paragraph/line block for
                                                            // Word-like editing: the full
                                                            // block text with its dominant
                                                            // formatting, reflowing inside
                                                            // the block on save. Long-press
                                                            // + tap still selects a precise
                                                            // word range.
                                                            // A pending long-press range takes
                                                            // precedence: this tap completes the
                                                            // precise word-range selection instead
                                                            // of opening the paragraph block.
                                                            if (viewModel.hasPendingWordRangeSelection()) {
                                                                val tapped = viewModel.onTapAtPoint(
                                                                    offset.x / pxPerPt,
                                                                    offset.y / pxPerPt
                                                                )
                                                                if (tapped != null) {
                                                                    val rangeWords = viewModel.selectedWords.value
                                                                    isEditingExistingElement = false
                                                                    editingElementId = null
                                                                    textInput = rangeWords.joinToString(" ") { it.text }
                                                                    val first = rangeWords.firstOrNull() ?: tapped
                                                                    textSizePt = first.fontSizePt
                                                                    textColor = first.textColor
                                                                    textBgColor = null
                                                                    textBold = first.isBold
                                                                    textItalic = first.isItalic
                                                                    textUnderline = false
                                                                    textAlign = "LEFT"
                                                                    inlineEditError = null
                                                                    inlineEditingText = true
                                                                    showTextDialog = false
                                                                }
                                                            } else {
                                                            val paragraph = viewModel.selectParagraphAtPoint(
                                                                offset.x / pxPerPt,
                                                                offset.y / pxPerPt
                                                            )
                                                            if (paragraph != null) {
                                                                isEditingExistingElement = false
                                                                editingElementId = null
                                                                textInput = paragraph.text
                                                                textSizePt = paragraph.fontSizePt
                                                                textColor = paragraph.textColor
                                                                textBgColor = null
                                                                textBold = paragraph.isBold
                                                                textItalic = paragraph.isItalic
                                                                textUnderline = false
                                                                textAlign = "LEFT"
                                                                inlineEditError = null
                                                                inlineEditingText = true
                                                                showTextDialog = false
                                                            }
                                                            }
                                                        } else {
                                                            viewModel.onTapAtPoint(
                                                                offset.x / pxPerPt,
                                                                offset.y / pxPerPt
                                                            )
                                                        }
                                                    },
                                                    onDoubleTap = {
                                                        zoomScale = if (zoomScale > 1.2f) 1.0f else 2.0f
                                                        if (zoomScale == 1.0f) {
                                                            panOffsetX = 0f
                                                            panOffsetY = 0f
                                                        }
                                                    },
                                                    onLongPress = { offset ->
                                                        viewModel.onLongPressAtPoint(offset.x / pxPerPt, offset.y / pxPerPt)
                                                    }
                                                )
                                            } else {
                                                detectTapGestures(
                                                    onDoubleTap = {
                                                        zoomScale = if (zoomScale > 1.2f) 1.0f else 2.0f
                                                        if (zoomScale == 1.0f) {
                                                            panOffsetX = 0f
                                                            panOffsetY = 0f
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    // 1. Rendered PDF Background Layer
                                    // Key on document identity (docInfo.uri changes
                                    // when the editor reopens an edited/rotated/
                                    // page-deleted copy) plus page count, not just
                                    // page+width: otherwise the previous document's
                                    // or pre-edit page bitmap stayed on screen.
                                    // key() also resets produceState so a stale
                                    // bitmap is replaced by the placeholder while
                                    // the current page renders.
                                    key(docInfo.uri.toString(), totalPages, currentPage) {
                                        val pageBitmap by produceState<Bitmap?>(
                                            initialValue = null,
                                            docInfo.uri.toString(),
                                            totalPages,
                                            currentPage,
                                            fittedWidthPx.toInt()
                                        ) {
                                            value = viewModel.renderPageBitmap(
                                                currentPage,
                                                fittedWidthPx.toInt(),
                                                fittedHeightPx.toInt()
                                            )
                                        }

                                        if (pageBitmap != null) {
                                            Image(
                                                bitmap = pageBitmap!!.asImageBitmap(),
                                                contentDescription = "PDF Page ${currentPage + 1}",
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 2.dp)
                                            }
                                        }
                                    }

                                    // 2. Persistent PDF highlight annotation preview layer
                                    val pageHighlights = highlightsMap[currentPage].orEmpty()
                                    if (pageHighlights.isNotEmpty()) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            pageHighlights.forEach { highlight ->
                                                highlight.bounds.forEach { bounds ->
                                                    drawRect(
                                                        color = Color(highlight.color).copy(alpha = highlight.opacity),
                                                        topLeft = Offset(bounds.left * pxPerPt, bounds.top * pxPerPt),
                                                        size = androidx.compose.ui.geometry.Size(
                                                            (bounds.right - bounds.left) * pxPerPt,
                                                            (bounds.bottom - bounds.top) * pxPerPt
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // 3. Long-Press Selected Words Highlight Overlay Layer
                                    if (selectedWords.isNotEmpty() && !inlineEditingText) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            for (word in selectedWords) {
                                                val leftPx = word.bounds.left * pxPerPt
                                                val topPx = word.bounds.top * pxPerPt
                                                val widthPx = (word.bounds.right - word.bounds.left) * pxPerPt
                                                val heightPx = (word.bounds.bottom - word.bounds.top) * pxPerPt

                                                // Draw semi-transparent blue highlight over word
                                                drawRect(
                                                    color = Color(0x662196F3),
                                                    topLeft = Offset(leftPx, topPx),
                                                    size = androidx.compose.ui.geometry.Size(widthPx, heightPx)
                                                )
                                                // Border
                                                drawRect(
                                                    color = Color(0xFF1976D2),
                                                    topLeft = Offset(leftPx, topPx),
                                                    size = androidx.compose.ui.geometry.Size(widthPx, heightPx),
                                                    style = Stroke(width = 1.5.dp.toPx())
                                                )
                                            }
                                        }
                                    }

                                    // 3. Edit the selected PDF text at its original page coordinates.
                                    // The input replaces the selected glyphs visually while editing;
                                    // Save writes the replacement into the PDF content stream.
                                    if (inlineEditingText && (selectedWords.isNotEmpty() || inlineEditingElement != null)) {
                                        val editBounds = if (selectedWords.isNotEmpty()) android.graphics.RectF(
                                            selectedWords.minOf { it.bounds.left },
                                            selectedWords.minOf { it.bounds.top },
                                            selectedWords.maxOf { it.bounds.right },
                                            selectedWords.maxOf { it.bounds.bottom }
                                        ) else android.graphics.RectF(
                                            inlineEditingElement!!.x,
                                            inlineEditingElement.y,
                                            inlineEditingElement.x + inlineEditingElement.width,
                                            inlineEditingElement.y + inlineEditingElement.height
                                        )
                                        // Keep the inline editor wide enough for both action labels.
                                        // The previous selection-width sizing could squeeze "Save"
                                        // into two lines on narrow selections and high zoom levels.
                                        val measuredEditorWidth = with(density) {
                                            ((editBounds.right - editBounds.left) * pxPerPt).toDp()
                                        }
                                        val editorWidth = minOf(
                                            fittedWidthDp,
                                            maxOf(220.dp, measuredEditorWidth)
                                        ).coerceAtLeast(120.dp)
                                        val editorX = with(density) { (editBounds.left * pxPerPt).toDp() }
                                            .coerceIn(0.dp, (fittedWidthDp - editorWidth).coerceAtLeast(0.dp))
                                        val editorY = with(density) { (editBounds.top * pxPerPt).toDp() }
                                            .coerceIn(0.dp, (fittedHeightDp - 56.dp).coerceAtLeast(0.dp))
                                        Column(
                                            modifier = Modifier
                                                .offset(x = editorX, y = editorY)
                                                .width(editorWidth)
                                                .background(Color.White)
                                                .border(1.dp, Color(0xFF1976D2))
                                                .padding(horizontal = 2.dp, vertical = 1.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            BasicTextField(
                                                value = textInput,
                                                onValueChange = { textInput = it },
                                                // Paragraph editing: multiline so added text
                                                // wraps/reflows in the block; clearing deletes it.
                                                singleLine = false,
                                                minLines = 1,
                                                maxLines = 8,
                                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                    color = Color(textColor),
                                                    fontSize = (textSizePt * pxPerPt / density.density).sp,
                                                    fontWeight = if (textBold) FontWeight.Bold else FontWeight.Normal,
                                                    fontStyle = if (textItalic) FontStyle.Italic else FontStyle.Normal
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .focusRequester(inlineTextFocusRequester)
                                                    .testTag("pdf_inline_text_input")
                                            )
                                            inlineEditError?.let { message ->
                                                Text(
                                                    message,
                                                    color = MaterialTheme.colorScheme.error,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 2
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                TextButton(
                                                    onClick = {
                                                        inlineEditingText = false
                                                        editingElementId = null
                                                        inlineEditError = null
                                                    },
                                                    modifier = Modifier.width(72.dp),
                                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                                                ) { Text("Cancel", maxLines = 1, softWrap = false) }
                                                TextButton(
                                                    onClick = {
                                                        inlineEditError = null
                                                        if (inlineEditingElement != null && editingElementId != null) {
                                                            viewModel.updateTextElement(
                                                                elementId = editingElementId!!,
                                                                newText = textInput,
                                                                fontSizePt = textSizePt,
                                                                textColor = textColor,
                                                                isBold = textBold,
                                                                isItalic = textItalic,
                                                                isUnderline = textUnderline,
                                                                backgroundColor = textBgColor,
                                                                textAlign = textAlign
                                                            )
                                                            inlineEditingText = false
                                                        } else if (selectedWords.any { it.isOcr }) {
                                                            showOcrReplaceConfirm = true
                                                        } else {
                                                            viewModel.replaceSelectedWords(
                                                                newText = textInput,
                                                                fontSizePt = textSizePt,
                                                                textColor = textColor,
                                                                isBold = textBold,
                                                                isItalic = textItalic,
                                                                isUnderline = textUnderline,
                                                                textAlign = textAlign,
                                                                onComplete = { success, message ->
                                                                    if (success) {
                                                                        inlineEditingText = false
                                                                        editingElementId = null
                                                                        inlineEditError = null
                                                                    } else {
                                                                        inlineEditError = message
                                                                    }
                                                                }
                                                            )
                                                        }
                                                    },
                                                    // Empty text deletes the selected block.
                                                    enabled = status !is EditorUiStatus.Exporting,
                                                    modifier = Modifier.width(72.dp).testTag("pdf_inline_text_save"),
                                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                                                ) { Text(
                                                    if (status is EditorUiStatus.Exporting) "Saving…"
                                                    else if (textInput.isEmpty() && selectedWords.isNotEmpty()) "Delete"
                                                    else "Save",
                                                    maxLines = 1, softWrap = false
                                                ) }
                                            }
                                        }
                                    }

                                    // 4. Vector Object Elements Layer (Movable, Resizable, Editable)
                                    val currentElements = elementsMap[currentPage].orEmpty()
                                    for (elem in currentElements) {
                                        EditorElementView(
                                            element = elem,
                                            isSelected = elem.id == selectedElementId,
                                            pxPerPt = pxPerPt,
                                            onSelect = {
                                                viewModel.selectElement(elem.id)
                                                viewModel.clearWordSelection()
                                            },
                                            // Accumulate each drag delta against the
                                            // element's current ViewModel state, looked
                                            // up by id (mirroring CreateMultiPagePdfScreen).
                                            // The `elem` captured here goes stale as soon
                                            // as the element moves, because the child's
                                            // pointerInput keys do not change mid-drag.
                                            onMove = { deltaXPt, deltaYPt ->
                                                val current = viewModel.elements.value[elem.pageIndex]
                                                    ?.find { it.id == elem.id } ?: elem
                                                viewModel.updateElementPosition(
                                                    elem.id,
                                                    current.x + deltaXPt,
                                                    current.y + deltaYPt
                                                )
                                            },
                                            onResize = { deltaWPt, deltaHPt ->
                                                val current = viewModel.elements.value[elem.pageIndex]
                                                    ?.find { it.id == elem.id } ?: elem
                                                viewModel.updateElementSize(
                                                    elem.id,
                                                    current.width + deltaWPt,
                                                    current.height + deltaHPt
                                                )
                                            },
                                            onRotate = { degrees ->
                                                viewModel.updateElementRotation(elem.id, degrees)
                                            },
                                            onInteractionActiveChange = { active ->
                                                isElementInteractionActive = active
                                                if (active) {
                                                    viewModel.beginElementTransform()
                                                }
                                            },
                                            isInteractionDisabled = interactionMode == EditorInteractionMode.PAGE_NAV
                                        )
                                    }

                                    // 4. Freehand Pen In-Progress Drawing Layer
                                    if (activeTool == ActiveEditorTool.PEN) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .pointerInput(Unit) {
                                                    detectDragGestures(
                                                        onDragStart = { offset ->
                                                            penStrokePoints.clear()
                                                            penStrokePoints.add(Pair(offset.x / pxPerPt, offset.y / pxPerPt))
                                                        },
                                                        onDrag = { change, _ ->
                                                            change.consume()
                                                            penStrokePoints.add(Pair(change.position.x / pxPerPt, change.position.y / pxPerPt))
                                                        },
                                                        onDragEnd = {
                                                            if (penStrokePoints.size > 1) {
                                                                val minX = penStrokePoints.minOf { it.first }
                                                                val minY = penStrokePoints.minOf { it.second }
                                                                val maxX = penStrokePoints.maxOf { it.first }
                                                                val maxY = penStrokePoints.maxOf { it.second }
                                                                val w = (maxX - minX).coerceAtLeast(10f)
                                                                val h = (maxY - minY).coerceAtLeast(10f)

                                                                val (normalized, strokeStarts, _) = normalizeSignatureStrokes(listOf(penStrokePoints.toList()))
                                                                val signatureElem = SignatureElement(
                                                                    pageIndex = currentPage,
                                                                    x = minX,
                                                                    y = minY,
                                                                    width = w,
                                                                    height = h,
                                                                    pathPoints = normalized,
                                                                    pathPointsNormalized = true,
                                                                    strokeStartIndices = strokeStarts,
                                                                    inkColor = 0xFF0F3B66,
                                                                    inkWidthPt = 3f
                                                                )
                                                                viewModel.addElement(signatureElem)
                                                                penStrokePoints.clear()
                                                            }
                                                        }
                                                    )
                                                }
                                        ) {
                                            Canvas(modifier = Modifier.fillMaxSize()) {
                                                if (penStrokePoints.size > 1) {
                                                    val path = Path().apply {
                                                        moveTo(penStrokePoints[0].first * pxPerPt, penStrokePoints[0].second * pxPerPt)
                                                        for (i in 1 until penStrokePoints.size) {
                                                            lineTo(penStrokePoints[i].first * pxPerPt, penStrokePoints[i].second * pxPerPt)
                                                        }
                                                    }
                                                    drawPath(path, Color(0xFF0F3B66), style = Stroke(width = 3f * pxPerPt))
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 5. Contextual Text Selection Floating Toolbar (Anchored on Screen above selection)
                            if (selectedWords.isNotEmpty()) {
                                PdfEditorTextSelectionBar(
                                    selectedWordCount = selectedWords.size,
                                    onCopy = {
                                        val text = viewModel.copySelectedWords(context)
                                        Toast.makeText(context, "Copied: \"$text\"", Toast.LENGTH_SHORT).show()
                                    },
                                    onCut = {
                                        val text = viewModel.copySelectedWords(context)
                                        if (text.isNotBlank()) {
                                            showRedactionConfirm = true
                                        }
                                    },
                                    onPaste = {
                                        val first = selectedWords.first()
                                        viewModel.pasteTextAtPosition(first.bounds.left, first.bounds.bottom + 6f)
                                        viewModel.clearWordSelection()
                                    },
                                    onEdit = {
                                        val first = selectedWords.first()
                                        isEditingExistingElement = false
                                        editingElementId = null
                                        textInput = selectedWords.joinToString(" ") { it.text }
                                        textSizePt = first.fontSizePt
                                        textColor = first.textColor
                                        textBold = first.isBold
                                        textItalic = first.isItalic
                                        inlineEditingText = true
                                        showTextDialog = false
                                    },
                                    onDelete = {
                                        showRedactionConfirm = true
                                    },
                                    onSelectAll = { viewModel.selectAllWordsOnCurrentPage() },
                                    onChangeColor = { showHighlightColorDialog = true },
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 16.dp)
                                )
                            }
                            }
                        }
                    }
                }
                else -> {}
            }
        }
    }

    if (showHighlightColorDialog) {
        val highlightColors = listOf(
            0xFFFFEB3BL to "Yellow",
            0xFF8BC34AL to "Green",
            0xFF64B5F6L to "Blue",
            0xFFF48FB1L to "Pink",
            0xFFFFB74DL to "Orange"
        )
        AlertDialog(
            onDismissRequest = { showHighlightColorDialog = false },
            title = { Text("Highlight selected text") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Choose a background color. The highlight stays in the PDF after saving.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        highlightColors.forEach { (argb, label) ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                        .clickable {
                                            viewModel.applyHighlightToSelection(argb)
                                            showHighlightColorDialog = false
                                        }
                                )
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeHighlightFromSelection()
                    showHighlightColorDialog = false
                }) { Text("Remove Highlight") }
            },
            dismissButton = {
                TextButton(onClick = { showHighlightColorDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showOcrReplaceConfirm) {
        AlertDialog(
            onDismissRequest = { showOcrReplaceConfirm = false },
            title = { Text("Replace scanned-page text?") },
            text = {
                Text(
                    "This operation estimates the background around the OCR-selected text from nearby pixels, then places the replacement text there. It works best on plain paper and smooth color gradients; textured, patterned or detailed backgrounds may still show artifacts. Every page will be flattened to a 300-DPI image, so searchable/selectable text, vector content, forms, annotations, metadata and embedded files will not be retained. This cannot be undone. Keep the original PDF backup."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOcrReplaceConfirm = false
                        viewModel.replaceSelectedWords(
                            newText = textInput,
                            fontSizePt = textSizePt,
                            textColor = textColor,
                            backgroundColor = 0xFFFFFFFF,
                            isBold = textBold,
                            isItalic = textItalic,
                            isUnderline = textUnderline,
                            textAlign = textAlign,
                            onComplete = { success, message ->
                                if (success) {
                                    inlineEditingText = false
                                    editingElementId = null
                                    inlineEditError = null
                                } else {
                                    inlineEditError = message
                                }
                            }
                        )
                    }
                ) { Text("Flatten & Replace") }
            },
            dismissButton = {
                TextButton(onClick = { showOcrReplaceConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showRedactionConfirm) {
        AlertDialog(
            onDismissRequest = {
                showRedactionConfirm = false
            },
            title = { Text("Permanently redact selected text?") },
            text = {
                Text(
                    "This rebuilds every page as a 300-DPI image and applies an opaque black redaction. The entire document will lose searchable/selectable text and vector content will be flattened. This cannot be undone. Keep a backup of the original PDF."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRedactionConfirm = false
                        viewModel.deleteSelectedWords()
                        Toast.makeText(context, "Applying permanent redaction. Please wait…", Toast.LENGTH_LONG).show()
                    }
                ) { Text("Redact Permanently") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showRedactionConfirm = false
                    }
                ) { Text("Cancel") }
            }
        )
    }

    // Insert or Edit Text Dialog (With Independent Text & Background Colors)
    if (showTextDialog) {
        AlertDialog(
            onDismissRequest = { showTextDialog = false },
            title = {
                Text(
                    text = if (isEditingExistingElement) "Edit Text Object" else if (selectedWords.isNotEmpty()) "Replace PDF Text" else "Add New Text",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (selectedWords.isNotEmpty() && !isEditingExistingElement) {
                        Text(
                            "The selected paragraph text is replaced in the PDF and reflows inside its block, keeping the original formatting. Clearing the text deletes the block. Scanned (OCR) text is reconstructed over its local background and the document is flattened.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        label = { Text("Text Content") },
                        placeholder = { Text("Enter words or paragraphs...") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth().testTag("editor_text_input")
                    )

                    // Font Size
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Font Size: ${textSizePt.toInt()} pt", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(12f, 16f, 20f, 24f, 32f).forEach { pt ->
                                FilterChip(
                                    selected = textSizePt == pt,
                                    onClick = { textSizePt = pt },
                                    label = { Text("${pt.toInt()}", style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }
                    Slider(
                        value = textSizePt,
                        onValueChange = { textSizePt = it },
                        valueRange = 8f..64f
                    )

                    // Font Styling (Bold, Italic, Underline)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = textBold,
                            onClick = { textBold = !textBold },
                            label = { Text("Bold") },
                            leadingIcon = { Icon(Icons.Default.FormatBold, contentDescription = null) }
                        )
                        FilterChip(
                            selected = textItalic,
                            onClick = { textItalic = !textItalic },
                            label = { Text("Italic") },
                            leadingIcon = { Icon(Icons.Default.FormatItalic, contentDescription = null) }
                        )
                        FilterChip(
                            selected = textUnderline,
                            onClick = { textUnderline = !textUnderline },
                            label = { Text("Underline") },
                            leadingIcon = { Icon(Icons.Default.FormatUnderlined, contentDescription = null) }
                        )
                    }

                    // Alignment
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("LEFT" to Icons.Default.FormatAlignLeft, "CENTER" to Icons.Default.FormatAlignCenter, "RIGHT" to Icons.Default.FormatAlignRight).forEach { (align, icon) ->
                            FilterChip(
                                selected = textAlign == align,
                                onClick = { textAlign = align },
                                label = { Text(align.lowercase().capitalize()) },
                                leadingIcon = { Icon(icon, contentDescription = null) }
                            )
                        }
                    }

                    // 1. Text Color Picker (Independent)
                    Text("1. Text Color:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            0xFF000000 to "Black",
                            0xFF0F3B66 to "Navy",
                            0xFFDC2626 to "Red",
                            0xFF16A34A to "Green",
                            0xFF2563EB to "Blue",
                            0xFFD97706 to "Amber",
                            0xFFFFFFFF to "White"
                        ).forEach { (colorHex, _) ->
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(colorHex))
                                    .border(
                                        width = if (textColor == colorHex) 3.dp else 1.dp,
                                        color = if (textColor == colorHex) MaterialTheme.colorScheme.primary else Color.Gray,
                                        shape = CircleShape
                                    )
                                    .clickable { textColor = colorHex }
                            )
                        }
                    }

                    // 2. Text Background Color Picker (Independent)
                    Text("2. Text Background Banner (Independent):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = textBgColor == null,
                            onClick = { textBgColor = null },
                            label = { Text("None") }
                        )
                        listOf(
                            0xFFFFFFFF to "White",
                            0xFFFEF08A to "Yellow",
                            0xFFBFDBFE to "Blue",
                            0xFFBBF7D0 to "Green",
                            0xFF1E293B to "Dark"
                        ).forEach { (bgColorHex, label) ->
                            FilterChip(
                                selected = textBgColor == bgColorHex,
                                onClick = { textBgColor = bgColorHex },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isEditingExistingElement && editingElementId != null) {
                            viewModel.updateTextElement(
                                elementId = editingElementId!!,
                                newText = textInput,
                                fontSizePt = textSizePt,
                                textColor = textColor,
                                isBold = textBold,
                                isItalic = textItalic,
                                isUnderline = textUnderline,
                                backgroundColor = textBgColor,
                                textAlign = textAlign
                            )
                        } else if (selectedWords.isNotEmpty()) {
                            viewModel.replaceSelectedWords(
                                newText = textInput,
                                fontSizePt = textSizePt,
                                textColor = textColor,
                                backgroundColor = textBgColor,
                                isBold = textBold,
                                isItalic = textItalic,
                                isUnderline = textUnderline,
                                textAlign = textAlign
                            )
                        } else {
                            val newTextElem = TextElement(
                                pageIndex = currentPage,
                                x = 70f,
                                y = 140f,
                                width = maxOf(140f, textInput.length * textSizePt * 0.65f)
                                    .coerceAtMost((pageDimensions.first - 140f).coerceAtLeast(140f)),
                                height = estimateWrappedTextHeightPt(
                                    textInput,
                                    maxOf(140f, textInput.length * textSizePt * 0.65f)
                                        .coerceAtMost((pageDimensions.first - 140f).coerceAtLeast(140f)),
                                    textSizePt
                                ) + 4f,
                                text = textInput,
                                fontSizePt = textSizePt,
                                textColor = textColor,
                                backgroundColor = textBgColor,
                                isBold = textBold,
                                isItalic = textItalic,
                                isUnderline = textUnderline,
                                textAlign = textAlign
                            )
                            viewModel.addElement(newTextElem)
                        }
                        showTextDialog = false
                    },
                    // Empty text deletes the selected block / clears the element.
                    enabled = textInput.isNotBlank() || selectedWords.isNotEmpty() || isEditingExistingElement,
                    modifier = Modifier.testTag("apply_text_button")
                ) {
                    Text(if (isEditingExistingElement) "Save Changes" else if (selectedWords.isNotEmpty()) "Replace Text" else "Insert Text")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTextDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Insert Shapes Dialog
    if (showShapeDialog) {
        AlertDialog(
            onDismissRequest = { showShapeDialog = false },
            title = { Text("Insert Shape", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Select Shape Type:", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ShapeType.values().forEach { type ->
                            FilterChip(
                                selected = selectedShapeType == type,
                                onClick = { selectedShapeType = type },
                                label = { Text(type.name.replace("_", " ").lowercase().capitalize(), style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Border Color:", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0xFF0F3B66, 0xFFE53935, 0xFF16A34A, 0xFF000000, 0xFFD97706).forEach { colorLong ->
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color(colorLong))
                                    .border(
                                        width = if (shapeStrokeColor == colorLong) 3.dp else 1.dp,
                                        color = if (shapeStrokeColor == colorLong) MaterialTheme.colorScheme.primary else Color.Gray,
                                        shape = CircleShape
                                    )
                                    .clickable { shapeStrokeColor = colorLong }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val shape = ShapeElement(
                            pageIndex = currentPage,
                            x = 80f,
                            y = 160f,
                            width = 160f,
                            height = 90f,
                            shapeType = selectedShapeType,
                            strokeColor = shapeStrokeColor,
                            fillColor = shapeFillColor,
                            strokeWidthPt = 2.5f
                        )
                        viewModel.addElement(shape)
                        showShapeDialog = false
                    }
                ) {
                    Text("Insert Shape")
                }
            },
            dismissButton = {
                TextButton(onClick = { showShapeDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Insert Signature Dialog
    if (showSignatureDialog) {
        AlertDialog(
            onDismissRequest = { showSignatureDialog = false },
            title = { Text("Draw Signature", fontWeight = FontWeight.Bold) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Draw your signature with your finger:", style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White)
                            .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        activeSignatureStroke = listOf(Pair(offset.x, offset.y))
                                    },
                                    onDrag = { change, _ ->
                                        activeSignatureStroke =
                                            activeSignatureStroke + Pair(change.position.x, change.position.y)
                                    },
                                    onDragEnd = {
                                        if (activeSignatureStroke.isNotEmpty()) {
                                            signatureStrokes = signatureStrokes + listOf(activeSignatureStroke)
                                            activeSignatureStroke = emptyList()
                                        }
                                    }
                                )
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            for (stroke in signatureStrokes + listOf(activeSignatureStroke)) {
                                if (stroke.size > 1) {
                                    val path = Path().apply {
                                        moveTo(stroke[0].first, stroke[0].second)
                                        for (i in 1 until stroke.size) {
                                            lineTo(stroke[i].first, stroke[i].second)
                                        }
                                    }
                                    drawPath(path, Color(signatureInkColor), style = Stroke(width = 4f))
                                } else if (stroke.size == 1) {
                                    drawCircle(
                                        Color(signatureInkColor), radius = 2f,
                                        center = Offset(stroke[0].first, stroke[0].second)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = { signatureStrokes = emptyList(); activeSignatureStroke = emptyList() }) { Text("Clear Canvas") }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val allStrokes = signatureStrokes +
                            listOfNotNull(activeSignatureStroke.takeIf { it.isNotEmpty() })
                        if (allStrokes.isNotEmpty()) {
                            val (normalizedPts, strokeStarts, rawSize) =
                                normalizeSignatureStrokes(allStrokes)
                            val targetW = 140f
                            val targetH = if (rawSize.first > 0f) {
                                (targetW * rawSize.second / rawSize.first).coerceIn(40f, 100f)
                            } else 60f

                            val signatureElem = SignatureElement(
                                pageIndex = currentPage,
                                x = 80f,
                                y = 200f,
                                width = targetW,
                                height = targetH,
                                pathPoints = normalizedPts,
                                pathPointsNormalized = true,
                                strokeStartIndices = strokeStarts,
                                inkColor = signatureInkColor
                            )
                            viewModel.addElement(signatureElem)
                        }
                        showSignatureDialog = false
                    },
                    enabled = signatureStrokes.isNotEmpty() || activeSignatureStroke.isNotEmpty()
                ) {
                    Text("Insert Signature")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignatureDialog = false }) { Text("Cancel") }
            }
        )
    }

    // PDFBox-backed page operations. Each action creates a new PDF copy.
    if (showPageOperationsDialog) {
        AlertDialog(
            onDismissRequest = { showPageOperationsDialog = false },
            title = { Text("PDF Page Operations", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Page changes create a new PDF copy. Existing text, image and signature overlays are kept and remapped when pages are inserted, deleted, duplicated or reordered.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pageSelectionInput,
                        onValueChange = { pageSelectionInput = it },
                        label = { Text("Select pages") },
                        placeholder = { Text("Example: 1, 3-5") },
                        supportingText = { Text("Enter page numbers separated by commas; ranges are supported.") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("pdf_page_selection_input")
                    )
                    val selectedPages = parsePdfPageSelection(
                        pageSelectionInput,
                        (status as? EditorUiStatus.Loaded)?.documentInfo?.pageCount ?: 0
                    )
                    Text(
                        selectedPages?.let { it.size.toString() + " page(s) selected" }
                            ?: "Enter valid page numbers within the document.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            showPageOperationsDialog = false
                            selectedPages?.let(viewModel::deleteSelectedPages)
                        },
                        enabled = !selectedPages.isNullOrEmpty() &&
                            selectedPages.size < ((status as? EditorUiStatus.Loaded)?.documentInfo?.pageCount ?: 0),
                        modifier = Modifier.fillMaxWidth().testTag("pdf_delete_selected_pages")
                    ) { Text("Delete Selected Pages") }
                    OutlinedButton(
                        onClick = {
                            showPageOperationsDialog = false
                            selectedPages?.let(viewModel::extractSelectedPages)
                        },
                        enabled = !selectedPages.isNullOrEmpty(),
                        modifier = Modifier.fillMaxWidth().testTag("pdf_extract_selected_pages")
                    ) { Text("Extract Selected Pages") }
                    OutlinedButton(
                        onClick = { showPageOperationsDialog = false; viewModel.duplicateCurrentPage() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Duplicate Current Page") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showPageOperationsDialog = false; viewModel.moveCurrentPageBy(-1) },
                            enabled = currentPage > 0,
                            modifier = Modifier.weight(1f)
                        ) { Text("Move Earlier") }
                        OutlinedButton(
                            onClick = { showPageOperationsDialog = false; viewModel.moveCurrentPageBy(1) },
                            enabled = currentPage < ((status as? EditorUiStatus.Loaded)?.documentInfo?.pageCount ?: 1) - 1,
                            modifier = Modifier.weight(1f)
                        ) { Text("Move Later") }
                    }
                    OutlinedButton(
                        onClick = { showPageOperationsDialog = false; viewModel.rotateCurrentPage() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Rotate Current Page 90°") }
                    OutlinedButton(
                        onClick = { showPageOperationsDialog = false; viewModel.insertBlankPageAfterCurrent() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Insert Blank Page After Current") }
                    OutlinedButton(
                        onClick = { showPageOperationsDialog = false; viewModel.deleteCurrentPage() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Delete Current Page") }
                    OutlinedButton(
                        onClick = { showPageOperationsDialog = false; viewModel.extractCurrentPage() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Extract Current Page") }
                    OutlinedButton(
                        onClick = {
                            showPageOperationsDialog = false
                            mergePdfLauncher.launch(arrayOf("application/pdf"))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Merge With Other PDFs") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPageOperationsDialog = false }) { Text("Close") }
            }
        )
    }

    // Confirm leaving without exporting. Yes durably flushes the current
    // overlay draft before leaving; No closes the dialog and keeps editing.
    if (showDiscardConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirmDialog = false },
            title = { Text("Save changes as draft?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Your current editing work will be saved as a draft. " +
                        "You can reopen this PDF and continue later. " +
                        "Choose No to stay here and continue editing."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        editorScope.launch {
                            val saved = viewModel.saveDraftNow()
                            if (saved) {
                                showDiscardConfirmDialog = false
                                onBackClick()
                            } else {
                                Toast.makeText(
                                    context,
                                    "Draft could not be saved. Please stay in the editor and try again.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier.testTag("editor_save_draft_exit_yes")
                ) {
                    Text("Yes")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardConfirmDialog = false },
                    modifier = Modifier.testTag("editor_save_draft_exit_no")
                ) {
                    Text("No")
                }
            }
        )
    }

    // Save & Export Dialog
    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save & Export PDF", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = "A new PDF copy will be created and the original file will remain untouched. Existing PDF page content is preserved. Added objects are appended as overlays; this does not directly replace existing PDF text objects. Bengali overlay text is rendered with Android text shaping and embedded as an image, so its appearance is preserved but that added Bengali text is not selectable or searchable. Direct editing of original Bengali PDF text is not supported yet.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = saveFileNameInput,
                        onValueChange = { saveFileNameInput = it },
                        label = { Text("Output PDF Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("editor_output_filename_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSaveDialog = false
                        viewModel.exportEditedPdf(saveFileNameInput) { /* state observer updates */ }
                    },
                    modifier = Modifier.testTag("confirm_export_pdf_button")
                ) {
                    Text("Export PDF")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Universal Export Result Dialog
    if (status is EditorUiStatus.ExportSuccess) {
        val success = status as EditorUiStatus.ExportSuccess
        UniversalResultDialog(
            title = "PDF Exported Successfully!",
            file = success.exportedFile,
            additionalDetails = listOf(
                "Pages" to "${viewModel.elements.value.values.count { it.isNotEmpty() }} modified pages",
                "Export" to "Original PDF content preserved; Bengali overlays are rendered as images"
            ),
            onDismiss = { viewModel.resetExportStatus() },
            onOpenFile = {
                val uri = Uri.fromFile(success.exportedFile)
                val name = success.exportedFile.name
                viewModel.resetExportStatus()
                onOpenExportedPdf(uri, name)
            },
            anotherActionLabel = "Keep Editing"
        )
    }
}

@Composable
private fun EditorElementView(
    element: EditorElement,
    isSelected: Boolean,
    pxPerPt: Float,
    onSelect: () -> Unit,
    // Both callbacks report per-event deltas in points, never absolute
    // positions/sizes derived from the (possibly stale) captured element.
    onMove: (Float, Float) -> Unit,
    onResize: (Float, Float) -> Unit,
    onRotate: (Float) -> Unit,
    onInteractionActiveChange: (Boolean) -> Unit,
    isInteractionDisabled: Boolean = false
) {
    val density = LocalDensity.current

    val leftDp = with(density) { (element.x * pxPerPt).toDp() }
    val topDp = with(density) { (element.y * pxPerPt).toDp() }
    val widthDp = with(density) { (element.width * pxPerPt).toDp() }
    val heightDp = with(density) { (element.height * pxPerPt).toDp() }

    Box(
        modifier = Modifier
            .offset(x = leftDp, y = topDp)
            .size(widthDp, heightDp)
            .rotate(element.rotationDegrees)
            .border(
                width = if (isSelected) 2.dp else 0.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                shape = RoundedCornerShape(2.dp)
            )
            .pointerInput(element.id, isInteractionDisabled) {
                if (!isInteractionDisabled) {
                    detectTapGestures(
                        onTap = { onSelect() }
                    )
                }
            }
            .pointerInput(element.id, isInteractionDisabled, pxPerPt) {
                if (!isInteractionDisabled) {
                    detectDragGestures(
                        onDragStart = {
                            onSelect()
                            onInteractionActiveChange(true)
                        },
                        onDragEnd = { onInteractionActiveChange(false) },
                        onDragCancel = { onInteractionActiveChange(false) },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val deltaXPt = dragAmount.x / pxPerPt
                            val deltaYPt = dragAmount.y / pxPerPt
                            onMove(deltaXPt, deltaYPt)
                        }
                    )
                }
            }
    ) {
        when (element) {
            is TextElement -> {
                // sp are density-scaled: glyph px = fontSizePt * pxPerPt, so
                // sp = pt * pxPerPt / density. The old fixed 0.75 factor made
                // preview text wrap earlier than the exported PDF.
                val scaledFontSizeSp = (element.fontSizePt * pxPerPt / density.density).sp
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .let {
                            if (element.backgroundColor != null) it.background(Color(element.backgroundColor!!)) else it
                        }
                        .padding(with(density) { (2f * pxPerPt).toDp() })
                ) {
                    Text(
                        text = element.text,
                        fontSize = scaledFontSizeSp,
                        color = Color(element.textColor),
                        fontWeight = if (element.isBold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (element.isItalic) FontStyle.Italic else FontStyle.Normal,
                        textDecoration = if (element.isUnderline) TextDecoration.Underline else TextDecoration.None,
                        textAlign = when (element.textAlign) {
                            "CENTER" -> TextAlign.Center
                            "RIGHT" -> TextAlign.End
                            else -> TextAlign.Start
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            is ImageElement -> {
                AsyncImage(
                    model = element.imageUri,
                    contentDescription = "Image Object",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is ShapeElement -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = element.strokeWidthPt * pxPerPt
                    val shapeColor = Color(element.strokeColor)
                    when (element.shapeType) {
                        ShapeType.RECTANGLE -> {
                            if (element.fillColor != null) {
                                drawRect(Color(element.fillColor!!))
                            }
                            drawRect(shapeColor, style = Stroke(width = strokeW))
                        }
                        ShapeType.CIRCLE -> {
                            // Circle/Oval inscribed in the box, as exported.
                            if (element.fillColor != null) {
                                drawOval(Color(element.fillColor!!))
                            }
                            drawOval(shapeColor, style = Stroke(width = strokeW))
                        }
                        ShapeType.LINE -> {
                            drawLine(shapeColor, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = strokeW)
                        }
                        ShapeType.ARROW -> {
                            val centerY = size.height / 2f
                            val headLength = 10f * pxPerPt
                            val headHalfHeight = 6f * pxPerPt
                            drawLine(
                                shapeColor,
                                Offset(0f, centerY),
                                Offset(size.width, centerY),
                                strokeWidth = strokeW
                            )
                            drawLine(
                                shapeColor,
                                Offset(size.width - headLength, centerY - headHalfHeight),
                                Offset(size.width, centerY),
                                strokeWidth = strokeW
                            )
                            drawLine(
                                shapeColor,
                                Offset(size.width - headLength, centerY + headHalfHeight),
                                Offset(size.width, centerY),
                                strokeWidth = strokeW
                            )
                        }
                        ShapeType.HIGHLIGHT_BOX -> {
                            drawRect(shapeColor.copy(alpha = 0.35f * element.opacity.coerceIn(0f, 1f)))
                        }
                    }
                }
            }
            is SignatureElement -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Normalized strokes scale with the element box on resize.
                    for (stroke in element.localStrokesPt()) {
                        if (stroke.size == 1) {
                            drawCircle(
                                Color(element.inkColor),
                                radius = element.inkWidthPt * pxPerPt / 2f,
                                center = Offset(stroke.first().first * pxPerPt, stroke.first().second * pxPerPt)
                            )
                            continue
                        }
                        val path = Path().apply {
                            moveTo(stroke[0].first * pxPerPt, stroke[0].second * pxPerPt)
                            for (i in 1 until stroke.size) {
                                lineTo(stroke[i].first * pxPerPt, stroke[i].second * pxPerPt)
                            }
                        }
                        drawPath(path, Color(element.inkColor), style = Stroke(width = element.inkWidthPt * pxPerPt))
                    }
                }
            }
        }

        // 4 Corner Resize Handles when selected
        if (isSelected) {
            // Bottom-Right Corner Resize Handle
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .border(2.dp, Color.White, CircleShape)
                    .pointerInput(element.id, pxPerPt) {
                        detectDragGestures(
                            onDragStart = { onInteractionActiveChange(true) },
                            onDragEnd = { onInteractionActiveChange(false) },
                            onDragCancel = { onInteractionActiveChange(false) },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                // Report deltas only: `element` captured by this
                                // pointerInput is stale once resizing starts, so
                                // the parent adds the delta to current state.
                                onResize(dragAmount.x / pxPerPt, dragAmount.y / pxPerPt)
                            }
                        )
                    }
            )

            // Top-Left Corner Drag Handle
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .border(2.dp, Color.White, CircleShape)
            )

            // Top Center Rotation Handle
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (-14).dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFB8C00))
                    .border(2.dp, Color.White, CircleShape)
                    .clickable { onRotate((element.rotationDegrees + 45f) % 360f) }
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(Icons.Default.RotateRight, contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun EditorToolButton(
    title: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(testTag)
    ) {
        Surface(
            shape = CircleShape,
            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun parsePdfPageSelection(input: String, pageCount: Int): List<Int>? =
    parsePdfPageSelectionInput(input, pageCount)

private fun String.capitalize(): String =
    replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
