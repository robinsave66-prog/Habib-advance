package com.example.feature.documentviewer

import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.text.Html
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NavigateBefore
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.example.engine.office.OfficeOpenXmlEditingEngine
import com.example.engine.office.XlsxCellEdit
import com.example.engine.office.XlsxCellFormat
import com.example.engine.office.DocxImageGeometry
import com.example.engine.office.DocxPageLayout
import com.example.engine.office.PptxShapeStyle
import com.example.engine.office.PptxObjectGeometry
import com.example.engine.office.OfficeTextStyle
import com.example.engine.office.BoundedZipBudget
import com.example.engine.office.CountingInputStream
import com.example.engine.office.OfficePackageLimits
import com.example.engine.office.ZipLimits
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.core.sharing.FileSharingManager
import com.example.engine.core.AdvancedPdfOperationsEngine
import com.example.feature.filemanager.formatFileSize
import com.example.feature.pdfviewer.PdfViewerScreen
import com.example.feature.pdfviewer.PdfViewerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

enum class DocumentFormatType {
    PDF,
    DOCX,
    LEGACY_DOC,
    XLSX,
    LEGACY_XLS,
    PPTX,
    LEGACY_PPT,
    TXT,
    RTF,
    HTML,
    IMAGE,
    UNSUPPORTED
}

data class DocxContentBlock(
    val paragraph: String? = null,
    val table: List<List<String>>? = null
)

data class ParsedDocumentContent(
    val format: DocumentFormatType,
    val title: String,
    val fileSize: Long,
    val paragraphs: List<String> = emptyList(),
    val docxTables: List<List<List<String>>> = emptyList(),
    val docxBlocks: List<DocxContentBlock> = emptyList(),
    val spreadsheetSheets: Map<String, List<List<String>>> = emptyMap(),
    val presentationSlides: List<String> = emptyList(),
    val rawText: String = "",
    val textLineCount: Int = 0,
    val textWordCount: Int = 0,
    val textCharCount: Int = 0,
    val legacyWarning: String? = null,
    val errorMessage: String? = null,
    /** Set when viewer safety caps truncated the parsed content. */
    val truncationWarning: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    documentUri: Uri,
    documentName: String? = null,
    pdfViewerViewModel: PdfViewerViewModel,
    onBackClick: () -> Unit,
    onEditPdfClick: (Uri, String) -> Unit,
    onConvertToPdfRequested: ((Uri, String) -> Unit)? = null
) {
    BackHandler(onBack = onBackClick)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val resolvedName = remember(documentUri) {
        documentName ?: queryFileName(context, documentUri) ?: "Document"
    }

    val formatType = remember(resolvedName, documentUri) {
        detectFormat(resolvedName, documentUri, context)
    }

    // If PDF, route to the dedicated high-performance PdfViewerScreen with Zoom & Pan
    if (formatType == DocumentFormatType.PDF) {
        PdfViewerScreen(
            documentUri = documentUri,
            documentName = resolvedName,
            viewModel = pdfViewerViewModel,
            onBackClick = onBackClick,
            onEditClick = onEditPdfClick
        )
        return
    }

    var isLoading by remember { mutableStateOf(true) }
    var parsedContent by remember { mutableStateOf<ParsedDocumentContent?>(null) }
    var isConvertingToPdf by remember { mutableStateOf(false) }
    var showOfficeEditDialog by rememberSaveable(key = "office_showOfficeEditDialog") { mutableStateOf(false) }
    var isOfficeEditing by remember { mutableStateOf(false) }
    var officeFindText by rememberSaveable(key = "office_officeFindText") { mutableStateOf("") }
    var officeReplaceText by rememberSaveable(key = "office_officeReplaceText") { mutableStateOf("") }
    var officeSheetName by rememberSaveable(key = "office_officeSheetName") { mutableStateOf("") }
    var officeCellReference by rememberSaveable(key = "office_officeCellReference") { mutableStateOf("A1") }
    var officeCellValue by rememberSaveable(key = "office_officeCellValue") { mutableStateOf("") }
    var officeFormula by rememberSaveable(key = "office_officeFormula") { mutableStateOf("") }
    var officeBulkEdits by rememberSaveable(key = "office_officeBulkEdits") { mutableStateOf("") }
    var officeApplyTextStyle by rememberSaveable(key = "office_officeApplyTextStyle") { mutableStateOf(false) }
    var officeTextBold by rememberSaveable(key = "office_officeTextBold") { mutableStateOf(false) }
    var officeTextItalic by rememberSaveable(key = "office_officeTextItalic") { mutableStateOf(false) }
    var officeTextUnderline by rememberSaveable(key = "office_officeTextUnderline") { mutableStateOf(false) }
    var officeTextSizePt by rememberSaveable(key = "office_officeTextSizePt") { mutableStateOf("12") }
    var officeTextColorHex by rememberSaveable(key = "office_officeTextColorHex") { mutableStateOf("000000") }
    var officeParagraphAlignment by rememberSaveable(key = "office_officeParagraphAlignment") { mutableStateOf("LEFT") }
    var officeFormatCell by rememberSaveable(key = "office_officeFormatCell") { mutableStateOf(false) }
    var officeEditSheetDimensions by rememberSaveable(key = "office_officeEditSheetDimensions") { mutableStateOf(false) }
    var officeEditSheetVisibility by rememberSaveable(key = "office_officeEditSheetVisibility") { mutableStateOf(false) }
    var officeHideSheet by rememberSaveable(key = "office_officeHideSheet") { mutableStateOf(false) }
    var officeSetRowHeight by rememberSaveable(key = "office_officeSetRowHeight") { mutableStateOf(false) }
    var officeRowNumber by rememberSaveable(key = "office_officeRowNumber") { mutableStateOf("1") }
    var officeRowHeightPt by rememberSaveable(key = "office_officeRowHeightPt") { mutableStateOf("24") }
    var officeSetColumnWidth by rememberSaveable(key = "office_officeSetColumnWidth") { mutableStateOf(false) }
    var officeColumnLetter by rememberSaveable(key = "office_officeColumnLetter") { mutableStateOf("A") }
    var officeColumnWidth by rememberSaveable(key = "office_officeColumnWidth") { mutableStateOf("18") }
    var officeFillColorHex by rememberSaveable(key = "office_officeFillColorHex") { mutableStateOf("FFFFFF") }
    var officeTextApplyWrap by rememberSaveable(key = "office_officeTextApplyWrap") { mutableStateOf(false) }
    var officeEditTableCell by rememberSaveable(key = "office_officeEditTableCell") { mutableStateOf(false) }
    var officeFormatTableCell by rememberSaveable(key = "office_officeFormatTableCell") { mutableStateOf(false) }
    var officeTableFillColorHex by rememberSaveable(key = "office_officeTableFillColorHex") { mutableStateOf("FFFFFF") }
    var officeEditDocxImage by rememberSaveable(key = "office_officeEditDocxImage") { mutableStateOf(false) }
    var officeEditPageLayout by rememberSaveable(key = "office_officeEditPageLayout") { mutableStateOf(false) }
    var officePageWidthTwips by rememberSaveable(key = "office_officePageWidthTwips") { mutableStateOf("11906") }
    var officePageHeightTwips by rememberSaveable(key = "office_officePageHeightTwips") { mutableStateOf("16838") }
    var officePageTopMargin by rememberSaveable(key = "office_officePageTopMargin") { mutableStateOf("1440") }
    var officePageBottomMargin by rememberSaveable(key = "office_officePageBottomMargin") { mutableStateOf("1440") }
    var officePageLeftMargin by rememberSaveable(key = "office_officePageLeftMargin") { mutableStateOf("1440") }
    var officePageRightMargin by rememberSaveable(key = "office_officePageRightMargin") { mutableStateOf("1440") }
    var officeDocxImageName by rememberSaveable(key = "office_officeDocxImageName") { mutableStateOf("") }
    var officeDocxImageX by rememberSaveable(key = "office_officeDocxImageX") { mutableStateOf("0") }
    var officeDocxImageY by rememberSaveable(key = "office_officeDocxImageY") { mutableStateOf("0") }
    var officeDocxImageWidth by rememberSaveable(key = "office_officeDocxImageWidth") { mutableStateOf("914400") }
    var officeDocxImageHeight by rememberSaveable(key = "office_officeDocxImageHeight") { mutableStateOf("685800") }
    var officeTableIndex by rememberSaveable(key = "office_officeTableIndex") { mutableStateOf("0") }
    var officeTableRow by rememberSaveable(key = "office_officeTableRow") { mutableStateOf("0") }
    var officeTableCell by rememberSaveable(key = "office_officeTableCell") { mutableStateOf("0") }
    var officeEditPptxGeometry by rememberSaveable(key = "office_officeEditPptxGeometry") { mutableStateOf(false) }
    var officeEditPptxShapeStyle by rememberSaveable(key = "office_officeEditPptxShapeStyle") { mutableStateOf(false) }
    var officePptxFillColorHex by rememberSaveable(key = "office_officePptxFillColorHex") { mutableStateOf("FFFFFF") }
    var officePptxLineColorHex by rememberSaveable(key = "office_officePptxLineColorHex") { mutableStateOf("000000") }
    var officePptxObjectName by rememberSaveable(key = "office_officePptxObjectName") { mutableStateOf("") }
    var officePptxSlideNumber by rememberSaveable(key = "office_officePptxSlideNumber") { mutableStateOf("1") }
    var officePptxX by rememberSaveable(key = "office_officePptxX") { mutableStateOf("0") }
    var officePptxY by rememberSaveable(key = "office_officePptxY") { mutableStateOf("0") }
    var officePptxWidth by rememberSaveable(key = "office_officePptxWidth") { mutableStateOf("914400") }
    var officePptxHeight by rememberSaveable(key = "office_officePptxHeight") { mutableStateOf("514350") }
    var officePptxRotation by rememberSaveable(key = "office_officePptxRotation") { mutableStateOf("0") }
    var officeResizeSlides by rememberSaveable(key = "office_officeResizeSlides") { mutableStateOf(false) }
    var officeSlideWidth by rememberSaveable(key = "office_officeSlideWidth") { mutableStateOf("9144000") }
    var officeSlideHeight by rememberSaveable(key = "office_officeSlideHeight") { mutableStateOf("5143500") }
    var pendingOfficeOutput by remember { mutableStateOf<File?>(null) }
    val officeEditingEngine = remember(context) { OfficeOpenXmlEditingEngine(context) }

    // Search query state
    var showSearchBar by rememberSaveable(key = "office_showSearchBar") { mutableStateOf(false) }
    var searchQuery by rememberSaveable(key = "office_searchQuery") { mutableStateOf("") }

    // Save to Device via SAF CreateDocument
    val saveToDeviceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(FileSharingManager.getMimeTypeForFile(resolvedName))
    ) { destinationUri: Uri? ->
        if (destinationUri != null) {
            val editedFile = pendingOfficeOutput
            pendingOfficeOutput = null
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(destinationUri)?.use { outStream ->
                        if (editedFile != null) {
                            editedFile.inputStream().use { it.copyTo(outStream) }
                        } else {
                            context.contentResolver.openInputStream(documentUri)?.use { it.copyTo(outStream) }
                        }
                        outStream.flush()
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Saved to device storage successfully!", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            pendingOfficeOutput = null
        }
    }

    LaunchedEffect(documentUri) {
        isLoading = true
        withContext(Dispatchers.IO) {
            try {
                val size = queryFileSize(context, documentUri) ?: 0L
                val content = when (formatType) {
                    DocumentFormatType.DOCX -> parseDocxDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.LEGACY_DOC -> parseLegacyOfficeDocument(context, documentUri, resolvedName, size, DocumentFormatType.LEGACY_DOC)
                    DocumentFormatType.XLSX -> parseXlsxDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.LEGACY_XLS -> parseLegacyOfficeDocument(context, documentUri, resolvedName, size, DocumentFormatType.LEGACY_XLS)
                    DocumentFormatType.PPTX -> parsePptxDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.LEGACY_PPT -> parseLegacyOfficeDocument(context, documentUri, resolvedName, size, DocumentFormatType.LEGACY_PPT)
                    DocumentFormatType.TXT -> parseTxtDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.RTF -> parseRtfDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.HTML -> parseHtmlDocument(context, documentUri, resolvedName, size)
                    DocumentFormatType.IMAGE -> ParsedDocumentContent(DocumentFormatType.IMAGE, resolvedName, size)
                    else -> ParsedDocumentContent(
                        format = DocumentFormatType.UNSUPPORTED,
                        title = resolvedName,
                        fileSize = size
                    )
                }
                parsedContent = content
            } catch (e: Exception) {
                parsedContent = ParsedDocumentContent(
                    format = formatType,
                    title = resolvedName,
                    fileSize = 0L,
                    errorMessage = e.message
                )
            } finally {
                isLoading = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBackClick, modifier = Modifier.testTag("doc_viewer_back_button")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = resolvedName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                text = getFormatLabel(formatType),
                                style = MaterialTheme.typography.bodySmall,
                                color = getFormatColor(formatType)
                            )
                        }
                    },
                    actions = {
                        if (formatType in listOf(DocumentFormatType.DOCX, DocumentFormatType.XLSX, DocumentFormatType.PPTX)) {
                            IconButton(
                                onClick = {
                                    officeFindText = ""
                                    officeReplaceText = ""
                                    officeSheetName = parsedContent?.spreadsheetSheets?.keys?.firstOrNull().orEmpty()
                                    officeCellReference = "A1"
                                    officeCellValue = ""
                                    officeFormula = ""
                                    officeBulkEdits = ""
                                    officeApplyTextStyle = false
                                    officeTextBold = false
                                    officeTextItalic = false
                                    officeTextUnderline = false
                                    officeTextSizePt = "12"
                                    officeTextColorHex = "000000"
                                    officeParagraphAlignment = "LEFT"
                                    officeFormatCell = false
                                    officeEditTableCell = false
                                    officeFormatTableCell = false
                                    officeEditDocxImage = false
                                    officeEditPageLayout = false
                                    officeEditSheetDimensions = false
                                    officeEditSheetVisibility = false
                                    officeHideSheet = false
                                    officeSetRowHeight = false
                                    officeSetColumnWidth = false
                                    officeEditPptxGeometry = false
                                    officeEditPptxShapeStyle = false
                                    officeResizeSlides = false
                                    showOfficeEditDialog = true
                                },
                                enabled = !isOfficeEditing,
                                modifier = Modifier.testTag("office_native_edit_button")
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit Office document")
                            }
                        }
                        // Search Toggle for text-based formats
                        if (formatType in listOf(DocumentFormatType.DOCX, DocumentFormatType.XLSX, DocumentFormatType.PPTX, DocumentFormatType.TXT, DocumentFormatType.RTF, DocumentFormatType.HTML)) {
                            IconButton(
                                onClick = {
                                    showSearchBar = !showSearchBar
                                    if (!showSearchBar) searchQuery = ""
                                },
                                modifier = Modifier.testTag("doc_viewer_search_button")
                            ) {
                                Icon(Icons.Default.Search, contentDescription = "Search text")
                            }
                        }

                        IconButton(
                            onClick = { saveToDeviceLauncher.launch(resolvedName) },
                            modifier = Modifier.testTag("doc_viewer_save_button")
                        ) {
                            Icon(Icons.Default.SaveAlt, contentDescription = "Save to Device")
                        }
                        IconButton(
                            onClick = {
                                FileSharingManager.shareDocument(context, documentUri, resolvedName)
                            },
                            modifier = Modifier.testTag("doc_viewer_share_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share Document")
                        }
                    }
                )

                // Inline Search Bar
                AnimatedVisibility(visible = showSearchBar) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Search in document...") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("doc_viewer_search_input"),
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (isLoading) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("Reading and rendering document...", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val content = parsedContent ?: return@Box

                Column(modifier = Modifier.fillMaxSize()) {
                    // Document Format Overview Header
                    DocumentFormatOverviewHeader(
                        formatType = formatType,
                        fileName = content.title,
                        fileSize = content.fileSize,
                        onOpenWithExternalApp = {
                            FileSharingManager.openDocumentWithExternalApp(
                                context = context,
                                uri = documentUri,
                                fileName = content.title,
                                mimeType = FileSharingManager.getMimeTypeForFile(content.title)
                            )
                        },
                        onConvertToPdf = if (formatType == DocumentFormatType.DOCX || formatType == DocumentFormatType.TXT) {
                            {
                                isConvertingToPdf = true
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        val pdfResult = if (formatType == DocumentFormatType.DOCX) {
                                            AdvancedPdfOperationsEngine.convertDocxToPdf(
                                                context = context,
                                                docxUri = documentUri,
                                                outputFileName = "${content.title.substringBeforeLast(".")}.pdf"
                                            )
                                        } else {
                                            com.example.feature.documentcreator.DocumentCreatorEngine.createNewPdf(
                                                context = context,
                                                title = content.title.substringBeforeLast("."),
                                                contentLines = content.rawText.split("\n")
                                            )
                                        }
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(context, "Converted to PDF successfully!", Toast.LENGTH_SHORT).show()
                                            onConvertToPdfRequested?.invoke(Uri.fromFile(pdfResult), pdfResult.name)
                                        }
                                    } catch (e: Exception) {
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(context, "Conversion failed: ${e.message}", Toast.LENGTH_LONG).show()
                                        }
                                    } finally {
                                        isConvertingToPdf = false
                                    }
                                }
                            }
                        } else null,
                        isConverting = isConvertingToPdf
                    )

                    content.truncationWarning?.let { warning ->
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }

                    // Document Content Rendering based on format
                    when (formatType) {
                        DocumentFormatType.DOCX -> {
                            DocxContentViewer(
                                blocks = content.docxBlocks,
                                searchQuery = searchQuery
                            )
                        }
                        DocumentFormatType.XLSX -> {
                            XlsxContentViewer(
                                sheetsMap = content.spreadsheetSheets,
                                searchQuery = searchQuery
                            )
                        }
                        DocumentFormatType.PPTX -> {
                            PptxContentViewer(
                                slides = content.presentationSlides,
                                searchQuery = searchQuery
                            )
                        }
                        DocumentFormatType.TXT,
                        DocumentFormatType.RTF,
                        DocumentFormatType.HTML -> {
                            TxtContentViewer(
                                text = content.rawText,
                                lineCount = content.textLineCount,
                                wordCount = content.textWordCount,
                                charCount = content.textCharCount,
                                searchQuery = searchQuery
                            )
                        }
                        DocumentFormatType.IMAGE -> {
                            ZoomableImageContentViewer(imageUri = documentUri)
                        }
                        DocumentFormatType.LEGACY_DOC,
                        DocumentFormatType.LEGACY_XLS,
                        DocumentFormatType.LEGACY_PPT -> {
                            LegacyFormatContentViewer(
                                formatType = formatType,
                                fileName = content.title,
                                extractedText = content.rawText,
                                warningMessage = content.legacyWarning,
                                onOpenExternal = {
                                    FileSharingManager.openDocumentWithExternalApp(
                                        context = context,
                                        uri = documentUri,
                                        fileName = content.title,
                                        mimeType = FileSharingManager.getMimeTypeForFile(content.title)
                                    )
                                }
                            )
                        }
                        else -> {
                            UnsupportedContentViewer(
                                fileName = content.title,
                                onOpenExternal = {
                                    FileSharingManager.openDocumentWithExternalApp(
                                        context = context,
                                        uri = documentUri,
                                        fileName = content.title,
                                        mimeType = FileSharingManager.getMimeTypeForFile(content.title)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showOfficeEditDialog) {
        AlertDialog(
            onDismissRequest = { if (!isOfficeEditing) showOfficeEditDialog = false },
            title = { Text(when (formatType) {
                DocumentFormatType.DOCX -> "Edit Word document"
                DocumentFormatType.XLSX -> "Edit Excel cell"
                else -> "Edit PowerPoint slide text"
            }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (formatType == DocumentFormatType.XLSX) {
                        OutlinedTextField(
                            value = officeSheetName,
                            onValueChange = { officeSheetName = it },
                            label = { Text("Worksheet name") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = officeCellReference,
                            onValueChange = { officeCellReference = it.uppercase() },
                            label = { Text("Cell (e.g. A1)") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = officeCellValue,
                            onValueChange = { officeCellValue = it },
                            label = { Text("Cell value") },
                            minLines = 2
                        )
                        OutlinedTextField(
                            value = officeFormula,
                            onValueChange = { officeFormula = it },
                            label = { Text("Formula (optional, e.g. SUM(A1:A5))") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = officeBulkEdits,
                            onValueChange = { officeBulkEdits = it },
                            label = { Text("Bulk cells (one per line: A1=Name, B2=42, C3==SUM(A1:A2))") },
                            minLines = 3,
                            supportingText = { Text("Use one cell per line. Start the value with = to enter a formula.") }
                        )
                        FilterChip(selected = officeFormatCell, onClick = { officeFormatCell = !officeFormatCell }, label = { Text("Format selected cell") })
                        FilterChip(selected = officeEditSheetDimensions, onClick = { officeEditSheetDimensions = !officeEditSheetDimensions }, label = { Text("Edit row / column dimensions") })
                        FilterChip(selected = officeEditSheetVisibility, onClick = { officeEditSheetVisibility = !officeEditSheetVisibility }, label = { Text("Change worksheet visibility") })
                        if (officeEditSheetVisibility) {
                            FilterChip(selected = officeHideSheet, onClick = { officeHideSheet = !officeHideSheet }, label = { Text(if (officeHideSheet) "Show selected worksheet" else "Hide selected worksheet") })
                        }
                        if (officeEditSheetDimensions) {
                            FilterChip(selected = officeSetRowHeight, onClick = { officeSetRowHeight = !officeSetRowHeight }, label = { Text("Set row height") })
                            if (officeSetRowHeight) {
                                OutlinedTextField(value = officeRowNumber, onValueChange = { officeRowNumber = it.filter(Char::isDigit) }, label = { Text("Row number") }, singleLine = true)
                                OutlinedTextField(value = officeRowHeightPt, onValueChange = { officeRowHeightPt = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Row height (pt)") }, singleLine = true)
                            }
                            FilterChip(selected = officeSetColumnWidth, onClick = { officeSetColumnWidth = !officeSetColumnWidth }, label = { Text("Set column width") })
                            if (officeSetColumnWidth) {
                                OutlinedTextField(value = officeColumnLetter, onValueChange = { officeColumnLetter = it.filter(Char::isLetter).take(3).uppercase() }, label = { Text("Column letter") }, singleLine = true)
                                OutlinedTextField(value = officeColumnWidth, onValueChange = { officeColumnWidth = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Column width") }, singleLine = true)
                            }
                        }
                        if (officeFormatCell) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = officeTextBold, onClick = { officeTextBold = !officeTextBold }, label = { Text("Bold") })
                                FilterChip(selected = officeTextItalic, onClick = { officeTextItalic = !officeTextItalic }, label = { Text("Italic") })
                                FilterChip(selected = officeTextUnderline, onClick = { officeTextUnderline = !officeTextUnderline }, label = { Text("Underline") })
                                FilterChip(selected = officeTextApplyWrap, onClick = { officeTextApplyWrap = !officeTextApplyWrap }, label = { Text("Wrap") })
                            }
                            OutlinedTextField(value = officeTextSizePt, onValueChange = { officeTextSizePt = it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) }, label = { Text("Font size (pt)") }, singleLine = true)
                            OutlinedTextField(value = officeTextColorHex, onValueChange = { officeTextColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Font color (RGB hex)") }, singleLine = true)
                            OutlinedTextField(value = officeFillColorHex, onValueChange = { officeFillColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Cell fill color (RGB hex)") }, singleLine = true)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("LEFT", "CENTER", "RIGHT").forEach { alignment ->
                                    FilterChip(selected = officeParagraphAlignment == alignment, onClick = { officeParagraphAlignment = alignment }, label = { Text(alignment) })
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = officeFindText,
                            onValueChange = { officeFindText = it },
                            label = { Text("Existing text to find") },
                            minLines = 1
                        )
                        OutlinedTextField(
                            value = officeReplaceText,
                            onValueChange = { officeReplaceText = it },
                            label = { Text("Replace with") },
                            minLines = 1
                        )
                        if (formatType == DocumentFormatType.DOCX) {
                            FilterChip(selected = officeEditTableCell, onClick = { officeEditTableCell = !officeEditTableCell }, label = { Text("Edit Word table cell") })
                            if (officeEditTableCell) {
                                OutlinedTextField(value = officeTableIndex, onValueChange = { officeTableIndex = it.filter(Char::isDigit) }, label = { Text("Table index (0-based)") }, singleLine = true)
                                OutlinedTextField(value = officeTableRow, onValueChange = { officeTableRow = it.filter(Char::isDigit) }, label = { Text("Row index (0-based)") }, singleLine = true)
                                OutlinedTextField(value = officeTableCell, onValueChange = { officeTableCell = it.filter(Char::isDigit) }, label = { Text("Cell index (0-based)") }, singleLine = true)
                                FilterChip(selected = officeFormatTableCell, onClick = { officeFormatTableCell = !officeFormatTableCell }, label = { Text("Format table cell") })
                                if (officeFormatTableCell) {
                                    OutlinedTextField(value = officeTableFillColorHex, onValueChange = { officeTableFillColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Cell fill color (RGB hex)") }, singleLine = true)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilterChip(selected = officeTextBold, onClick = { officeTextBold = !officeTextBold }, label = { Text("Bold") })
                                        FilterChip(selected = officeTextItalic, onClick = { officeTextItalic = !officeTextItalic }, label = { Text("Italic") })
                                        FilterChip(selected = officeTextUnderline, onClick = { officeTextUnderline = !officeTextUnderline }, label = { Text("Underline") })
                                    }
                                    OutlinedTextField(value = officeTextSizePt, onValueChange = { officeTextSizePt = it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) }, label = { Text("Font size (pt)") }, singleLine = true)
                                    OutlinedTextField(value = officeTextColorHex, onValueChange = { officeTextColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Text color (RGB hex)") }, singleLine = true)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf("LEFT", "CENTER", "RIGHT", "JUSTIFY").forEach { alignment ->
                                            FilterChip(selected = officeParagraphAlignment == alignment, onClick = { officeParagraphAlignment = alignment }, label = { Text(alignment) })
                                        }
                                    }
                                }
                            }
                            FilterChip(selected = officeEditDocxImage, onClick = { officeEditDocxImage = !officeEditDocxImage }, label = { Text("Resize / reposition Word picture") })
                            if (officeEditDocxImage) {
                                OutlinedTextField(value = officeDocxImageName, onValueChange = { officeDocxImageName = it }, label = { Text("Picture name (Selection Pane)") }, singleLine = true)
                                OutlinedTextField(value = officeDocxImageX, onValueChange = { officeDocxImageX = it.filter(Char::isDigit) }, label = { Text("X position (EMU; floating pictures)") }, singleLine = true)
                                OutlinedTextField(value = officeDocxImageY, onValueChange = { officeDocxImageY = it.filter(Char::isDigit) }, label = { Text("Y position (EMU; floating pictures)") }, singleLine = true)
                                OutlinedTextField(value = officeDocxImageWidth, onValueChange = { officeDocxImageWidth = it.filter(Char::isDigit) }, label = { Text("Picture width (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officeDocxImageHeight, onValueChange = { officeDocxImageHeight = it.filter(Char::isDigit) }, label = { Text("Picture height (EMU)") }, singleLine = true)
                            }
                            FilterChip(selected = officeEditPageLayout, onClick = { officeEditPageLayout = !officeEditPageLayout }, label = { Text("Edit page size and margins") })
                            if (officeEditPageLayout) {
                                OutlinedTextField(value = officePageWidthTwips, onValueChange = { officePageWidthTwips = it.filter(Char::isDigit) }, label = { Text("Page width (twips)") }, singleLine = true)
                                OutlinedTextField(value = officePageHeightTwips, onValueChange = { officePageHeightTwips = it.filter(Char::isDigit) }, label = { Text("Page height (twips)") }, singleLine = true)
                                OutlinedTextField(value = officePageTopMargin, onValueChange = { officePageTopMargin = it.filter(Char::isDigit) }, label = { Text("Top margin (twips)") }, singleLine = true)
                                OutlinedTextField(value = officePageBottomMargin, onValueChange = { officePageBottomMargin = it.filter(Char::isDigit) }, label = { Text("Bottom margin (twips)") }, singleLine = true)
                                OutlinedTextField(value = officePageLeftMargin, onValueChange = { officePageLeftMargin = it.filter(Char::isDigit) }, label = { Text("Left margin (twips)") }, singleLine = true)
                                OutlinedTextField(value = officePageRightMargin, onValueChange = { officePageRightMargin = it.filter(Char::isDigit) }, label = { Text("Right margin (twips)") }, singleLine = true)
                            }
                        }
                        if (formatType == DocumentFormatType.PPTX) {
                            FilterChip(selected = officeEditPptxGeometry, onClick = { officeEditPptxGeometry = !officeEditPptxGeometry }, label = { Text("Move / resize named shape or picture") })
                            FilterChip(selected = officeEditPptxShapeStyle, onClick = { officeEditPptxShapeStyle = !officeEditPptxShapeStyle }, label = { Text("Edit shape fill / outline colors") })
                            if (officeEditPptxShapeStyle) {
                                OutlinedTextField(value = officePptxFillColorHex, onValueChange = { officePptxFillColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Shape fill (RGB hex)") }, singleLine = true)
                                OutlinedTextField(value = officePptxLineColorHex, onValueChange = { officePptxLineColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() }, label = { Text("Shape outline (RGB hex)") }, singleLine = true)
                            }
                            FilterChip(selected = officeResizeSlides, onClick = { officeResizeSlides = !officeResizeSlides }, label = { Text("Change slide canvas size") })
                            if (officeEditPptxGeometry || officeEditPptxShapeStyle) {
                                OutlinedTextField(value = officePptxSlideNumber, onValueChange = { officePptxSlideNumber = it.filter(Char::isDigit) }, label = { Text("Slide number") }, singleLine = true)
                                OutlinedTextField(value = officePptxObjectName, onValueChange = { officePptxObjectName = it }, label = { Text("Object name (Selection Pane)") }, singleLine = true)
                                OutlinedTextField(value = officePptxX, onValueChange = { officePptxX = it.filter(Char::isDigit) }, label = { Text("X position (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officePptxY, onValueChange = { officePptxY = it.filter(Char::isDigit) }, label = { Text("Y position (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officePptxWidth, onValueChange = { officePptxWidth = it.filter(Char::isDigit) }, label = { Text("Width (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officePptxHeight, onValueChange = { officePptxHeight = it.filter(Char::isDigit) }, label = { Text("Height (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officePptxRotation, onValueChange = { officePptxRotation = it.filter { ch -> ch.isDigit() || ch == '.' || ch == '-' } }, label = { Text("Rotation (degrees)") }, singleLine = true)
                            }
                            if (officeResizeSlides) {
                                OutlinedTextField(value = officeSlideWidth, onValueChange = { officeSlideWidth = it.filter(Char::isDigit) }, label = { Text("Slide width (EMU)") }, singleLine = true)
                                OutlinedTextField(value = officeSlideHeight, onValueChange = { officeSlideHeight = it.filter(Char::isDigit) }, label = { Text("Slide height (EMU)") }, singleLine = true)
                            }
                        }
                        if (!(formatType == DocumentFormatType.DOCX && officeEditTableCell)) {
                            FilterChip(
                                selected = officeApplyTextStyle,
                                onClick = { officeApplyTextStyle = !officeApplyTextStyle },
                                label = { Text("Apply formatting to replacement") },
                                modifier = Modifier.testTag("office_apply_text_style")
                            )
                        }
                        if (officeApplyTextStyle && !(formatType == DocumentFormatType.DOCX && officeEditTableCell)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = officeTextBold, onClick = { officeTextBold = !officeTextBold }, label = { Text("Bold") })
                                FilterChip(selected = officeTextItalic, onClick = { officeTextItalic = !officeTextItalic }, label = { Text("Italic") })
                                FilterChip(selected = officeTextUnderline, onClick = { officeTextUnderline = !officeTextUnderline }, label = { Text("Underline") })
                            }
                            OutlinedTextField(
                                value = officeTextSizePt,
                                onValueChange = { officeTextSizePt = it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) },
                                label = { Text("Font size (pt)") },
                                singleLine = true,
                                modifier = Modifier.testTag("office_text_size")
                            )
                            OutlinedTextField(
                                value = officeTextColorHex,
                                onValueChange = { officeTextColorHex = it.filter { ch -> ch.isLetterOrDigit() }.take(6).uppercase() },
                                label = { Text("Text color (RGB hex, e.g. 1E88E5)") },
                                singleLine = true,
                                modifier = Modifier.testTag("office_text_color")
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("LEFT", "CENTER", "RIGHT", "JUSTIFY").forEach { alignment ->
                                    FilterChip(
                                        selected = officeParagraphAlignment == alignment,
                                        onClick = { officeParagraphAlignment = alignment },
                                        label = { Text(alignment.lowercase().replaceFirstChar { it.uppercase() }) }
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = "Native Open XML edits preserve unrelated package parts. Word supports table text/style, named picture layout, page size and margins (floating pictures can move; inline pictures resize). Excel supports cell styles, row/column dimensions and worksheet visibility. PowerPoint supports named shape/picture geometry, rotation, shape colors and slide size.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isOfficeEditing && if (formatType == DocumentFormatType.XLSX) {
                        officeSheetName.isNotBlank() && (
                            officeFormatCell ||
                            officeEditSheetVisibility ||
                            (officeEditSheetDimensions &&
                                ((officeSetRowHeight && officeRowNumber.toIntOrNull()?.let { it in 1..1048576 } == true && (officeRowHeightPt.toFloatOrNull() ?: 0f) > 0f) ||
                                 (officeSetColumnWidth && officeColumnLetter.isNotBlank() && (officeColumnWidth.toFloatOrNull() ?: 0f) > 0f))) ||
                            officeBulkEdits.isNotBlank() ||
                            (officeCellReference.isNotBlank() && (officeFormula.isNotBlank() || officeCellValue.isNotBlank()))
                        )
                    } else if (formatType == DocumentFormatType.DOCX && officeEditPageLayout) {
                        val width = officePageWidthTwips.toIntOrNull() ?: 0
                        val height = officePageHeightTwips.toIntOrNull() ?: 0
                        val top = officePageTopMargin.toIntOrNull() ?: -1
                        val bottom = officePageBottomMargin.toIntOrNull() ?: -1
                        val left = officePageLeftMargin.toIntOrNull() ?: -1
                        val right = officePageRightMargin.toIntOrNull() ?: -1
                        width in 1440..31680 && height in 1440..31680 && top >= 0 && bottom >= 0 && left >= 0 && right >= 0 &&
                            left + right < width && top + bottom < height
                    } else if (formatType == DocumentFormatType.DOCX && officeEditDocxImage) {
                        officeDocxImageName.isNotBlank() && (officeDocxImageX.toLongOrNull() ?: -1L) >= 0L && (officeDocxImageY.toLongOrNull() ?: -1L) >= 0L && (officeDocxImageWidth.toLongOrNull() ?: 0L) > 0L && (officeDocxImageHeight.toLongOrNull() ?: 0L) > 0L
                    } else if (formatType == DocumentFormatType.DOCX && officeEditTableCell) {
                        officeTableIndex.toIntOrNull()?.let { it >= 0 } == true &&
                            officeTableRow.toIntOrNull()?.let { it >= 0 } == true &&
                            officeTableCell.toIntOrNull()?.let { it >= 0 } == true &&
                            (officeFormatTableCell || officeReplaceText.isNotBlank())
                    } else if (formatType == DocumentFormatType.PPTX && (officeEditPptxGeometry || officeEditPptxShapeStyle || officeResizeSlides)) {
                        (!(officeEditPptxGeometry || officeEditPptxShapeStyle) || (officePptxObjectName.isNotBlank() && officePptxSlideNumber.toIntOrNull()?.let { it > 0 } == true)) &&
                            (!officeEditPptxGeometry || ((officePptxX.toLongOrNull() ?: -1L) >= 0L && (officePptxY.toLongOrNull() ?: -1L) >= 0L && (officePptxWidth.toLongOrNull() ?: 0L) > 0L && (officePptxHeight.toLongOrNull() ?: 0L) > 0L && (officePptxRotation.toFloatOrNull() ?: 999f) in -360f..360f)) &&
                            (!officeResizeSlides || (officeSlideWidth.toLongOrNull() ?: 0L) > 0L && (officeSlideHeight.toLongOrNull() ?: 0L) > 0L)
                    } else officeFindText.isNotBlank(),
                    onClick = {
                        isOfficeEditing = true
                        scope.launch {
                            try {
                                val output = when (formatType) {
                                    DocumentFormatType.DOCX -> when {
                                        officeEditPageLayout -> officeEditingEngine.setDocxPageLayout(
                                            documentUri,
                                            DocxPageLayout(
                                                officePageWidthTwips.toInt(), officePageHeightTwips.toInt(),
                                                officePageTopMargin.toInt(), officePageBottomMargin.toInt(),
                                                officePageLeftMargin.toInt(), officePageRightMargin.toInt()
                                            ),
                                            resolvedName.substringBeforeLast(".") + "_page_layout.docx"
                                        )
                                        officeEditDocxImage -> officeEditingEngine.setDocxImageGeometry(
                                            documentUri, officeDocxImageName,
                                            DocxImageGeometry(officeDocxImageX.toLong(), officeDocxImageY.toLong(), officeDocxImageWidth.toLong(), officeDocxImageHeight.toLong()),
                                            resolvedName.substringBeforeLast(".") + "_picture_layout.docx"
                                        )
                                        officeEditTableCell && officeFormatTableCell -> officeEditingEngine.formatDocxTableCell(
                                            documentUri, officeTableIndex.toInt(), officeTableRow.toInt(), officeTableCell.toInt(),
                                            OfficeTextStyle(officeTextBold, officeTextItalic, officeTextUnderline, officeTextSizePt.toFloatOrNull(), officeTextColorHex, officeParagraphAlignment),
                                            officeTableFillColorHex,
                                            resolvedName.substringBeforeLast(".") + "_table_formatted.docx"
                                        )
                                        officeEditTableCell -> officeEditingEngine.setDocxTableCellText(
                                            documentUri, officeTableIndex.toInt(), officeTableRow.toInt(), officeTableCell.toInt(),
                                            officeReplaceText, resolvedName.substringBeforeLast(".") + "_table_edited.docx"
                                        )
                                        else -> officeEditingEngine.replaceDocxText(
                                            documentUri, officeFindText, officeReplaceText,
                                            resolvedName.substringBeforeLast(".") + "_edited.docx",
                                            style = if (officeApplyTextStyle) OfficeTextStyle(officeTextBold, officeTextItalic, officeTextUnderline, officeTextSizePt.toFloatOrNull(), officeTextColorHex, officeParagraphAlignment) else null
                                        )
                                    }
                                    DocumentFormatType.PPTX -> {
                                        var baseUri = documentUri
                                        var generated: File? = null
                                        if (officeEditPptxGeometry) {
                                            generated = officeEditingEngine.setPptxObjectGeometry(
                                                baseUri, officePptxSlideNumber.toInt(), officePptxObjectName,
                                                PptxObjectGeometry(officePptxX.toLong(), officePptxY.toLong(), officePptxWidth.toLong(), officePptxHeight.toLong(), officePptxRotation.toFloatOrNull()),
                                                resolvedName.substringBeforeLast(".") + "_object_edited.pptx"
                                            )
                                            baseUri = Uri.fromFile(generated)
                                        }
                                        if (officeEditPptxShapeStyle) {
                                            generated = officeEditingEngine.setPptxShapeStyle(
                                                baseUri, officePptxSlideNumber.toInt(), officePptxObjectName,
                                                PptxShapeStyle(officePptxFillColorHex, officePptxLineColorHex),
                                                resolvedName.substringBeforeLast(".") + "_shape_styled.pptx"
                                            )
                                            baseUri = Uri.fromFile(generated)
                                        }
                                        if (officeResizeSlides) {
                                            generated = officeEditingEngine.setPptxSlideSize(
                                                baseUri, officeSlideWidth.toLong(), officeSlideHeight.toLong(),
                                                resolvedName.substringBeforeLast(".") + "_slides_resized.pptx"
                                            )
                                        }
                                        generated ?: officeEditingEngine.replacePptxText(
                                            documentUri, officeFindText, officeReplaceText,
                                            resolvedName.substringBeforeLast(".") + "_edited.pptx",
                                            style = if (officeApplyTextStyle) OfficeTextStyle(officeTextBold, officeTextItalic, officeTextUnderline, officeTextSizePt.toFloatOrNull(), officeTextColorHex, officeParagraphAlignment) else null
                                        )
                                    }
                                    DocumentFormatType.XLSX -> {
                                        val edits = if (officeBulkEdits.isNotBlank()) {
                                            officeBulkEdits.lineSequence().map { it.trim() }
                                                .filter { it.isNotEmpty() }
                                                .map { line ->
                                                    val separator = line.indexOf('=')
                                                    require(separator > 0) { "Each bulk edit must use CELL=value, for example A1=Name." }
                                                    val cell = line.substring(0, separator).trim()
                                                    val rawValue = line.substring(separator + 1)
                                                    if (rawValue.startsWith("=")) {
                                                        XlsxCellEdit(cell, formula = rawValue)
                                                    } else {
                                                        XlsxCellEdit(cell, value = rawValue)
                                                    }
                                                }.toList()
                                        } else {
                                            listOf(XlsxCellEdit(officeCellReference, officeCellValue, officeFormula.ifBlank { null }))
                                        }
                                        var generated: File? = null
                                        if (officeBulkEdits.isNotBlank() || officeCellValue.isNotBlank() || officeFormula.isNotBlank()) {
                                            generated = officeEditingEngine.setXlsxCellValues(
                                                documentUri, officeSheetName, edits,
                                                resolvedName.substringBeforeLast(".") + "_edited.xlsx"
                                            )
                                        }
                                        var baseUri = generated?.let { Uri.fromFile(it) } ?: documentUri
                                        if (officeFormatCell) {
                                            generated = officeEditingEngine.formatXlsxCell(
                                                baseUri,
                                                officeSheetName, officeCellReference,
                                                XlsxCellFormat(
                                                    bold = officeTextBold, italic = officeTextItalic, underline = officeTextUnderline,
                                                    fontSizePt = officeTextSizePt.toFloatOrNull() ?: 11f,
                                                    fontColorHex = officeTextColorHex,
                                                    fillColorHex = officeFillColorHex,
                                                    horizontalAlignment = officeParagraphAlignment,
                                                    wrapText = officeTextApplyWrap
                                                ),
                                                resolvedName.substringBeforeLast(".") + "_formatted.xlsx"
                                            )
                                            baseUri = Uri.fromFile(generated)
                                        }
                                        if (officeEditSheetDimensions && officeSetRowHeight) {
                                            generated = officeEditingEngine.setXlsxRowHeight(
                                                baseUri, officeSheetName, officeRowNumber.toInt(), officeRowHeightPt.toFloat(),
                                                resolvedName.substringBeforeLast(".") + "_row_height.xlsx"
                                            )
                                            baseUri = Uri.fromFile(generated)
                                        }
                                        if (officeEditSheetDimensions && officeSetColumnWidth) {
                                            generated = officeEditingEngine.setXlsxColumnWidth(
                                                baseUri, officeSheetName, officeColumnLetter, officeColumnWidth.toFloat(),
                                                resolvedName.substringBeforeLast(".") + "_column_width.xlsx"
                                            )
                                            baseUri = Uri.fromFile(generated)
                                        }
                                        if (officeEditSheetVisibility) {
                                            generated = officeEditingEngine.setXlsxSheetVisibility(
                                                baseUri, officeSheetName, visible = !officeHideSheet,
                                                resolvedName.substringBeforeLast(".") + "_sheet_visibility.xlsx"
                                            )
                                        }
                                        generated ?: throw IllegalArgumentException("Enter cell data, enable cell formatting, or choose a worksheet edit.")
                                    }
                                    else -> throw IllegalArgumentException("This Office format is not editable.")
                                }
                                showOfficeEditDialog = false
                                pendingOfficeOutput = output
                                Toast.makeText(context, "Edit applied. Choose where to save the edited file.", Toast.LENGTH_LONG).show()
                                saveToDeviceLauncher.launch(output.name)
                            } catch (error: Exception) {
                                Toast.makeText(context, error.localizedMessage ?: "Office editing failed.", Toast.LENGTH_LONG).show()
                            } finally {
                                isOfficeEditing = false
                            }
                        }
                    }
                ) {
                    if (isOfficeEditing) CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    else Text("Apply and Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showOfficeEditDialog = false }, enabled = !isOfficeEditing) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DocumentFormatOverviewHeader(
    formatType: DocumentFormatType,
    fileName: String,
    fileSize: Long,
    onOpenWithExternalApp: () -> Unit,
    onConvertToPdf: (() -> Unit)?,
    isConverting: Boolean
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = getFormatColor(formatType).copy(alpha = 0.15f),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = getFormatIcon(formatType),
                                contentDescription = null,
                                tint = getFormatColor(formatType),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = getFormatLabel(formatType),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (fileSize > 0) formatFileSize(fileSize) else "Document File",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                ) {
                    Text(
                        text = "Read-Only Document",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Quick Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onConvertToPdf != null) {
                    Button(
                        onClick = onConvertToPdf,
                        enabled = !isConverting,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .testTag("convert_doc_to_pdf_button")
                    ) {
                        if (isConverting) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Converting...", style = MaterialTheme.typography.labelMedium)
                        } else {
                            Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Convert to PDF", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                OutlinedButton(
                    onClick = onOpenWithExternalApp,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .testTag("open_external_app_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open with App", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// --- Format Viewers ---

@Composable
private fun DocxContentViewer(
    blocks: List<DocxContentBlock>,
    searchQuery: String
) {
    if (blocks.isEmpty()) {
        EmptyDocumentPlaceholder("No readable text or tables found in this Word document.")
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    blocks.forEachIndexed { blockIndex, block ->
                        val paragraph = block.paragraph
                        val table = block.table
                        if (paragraph != null) {
                            val isHeading = paragraph.length < 60 &&
                                (paragraph.all { it.isUpperCase() || it.isWhitespace() } || paragraph.endsWith(":"))
                            val annotated = remember(paragraph, searchQuery) {
                                buildAnnotatedText(paragraph, searchQuery)
                            }
                            Text(
                                text = annotated,
                                style = if (isHeading) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                                color = if (isHeading) MaterialTheme.colorScheme.primary else Color(0xFF1E293B),
                                lineHeight = 22.sp
                            )
                        } else if (table != null) {
                            val tableNumber = blocks.take(blockIndex + 1).count { it.table != null }
                            Text(
                                text = "Table $tableNumber",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(6.dp))
                            ) {
                                table.forEachIndexed { rowIndex, cells ->
                                    Row(
                                        modifier = Modifier.background(
                                            if (rowIndex == 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                            else Color.White
                                        )
                                    ) {
                                        cells.forEach { cell ->
                                            val annotatedCell = remember(cell, searchQuery) {
                                                buildAnnotatedText(cell, searchQuery)
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .width(150.dp)
                                                    .border(0.5.dp, Color(0xFFCBD5E1))
                                                    .padding(horizontal = 8.dp, vertical = 7.dp)
                                            ) {
                                                Text(
                                                    text = annotatedCell,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = if (rowIndex == 0) FontWeight.Bold else FontWeight.Normal,
                                                    color = Color(0xFF1E293B)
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
    }
}

@Composable
private fun XlsxContentViewer(
    sheetsMap: Map<String, List<List<String>>>,
    searchQuery: String
) {
    if (sheetsMap.isEmpty() || sheetsMap.values.all { it.isEmpty() }) {
        EmptyDocumentPlaceholder("No spreadsheet data found in workbook.")
        return
    }

    val sheetNames = remember(sheetsMap) { sheetsMap.keys.toList() }
    var selectedSheetIndex by remember { mutableIntStateOf(0) }

    val currentSheetName = sheetNames.getOrElse(selectedSheetIndex) { sheetNames.first() }
    val rows = sheetsMap[currentSheetName].orEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        // Multi-Sheet Tabs
        if (sheetNames.size > 1) {
            ScrollableTabRow(
                selectedTabIndex = selectedSheetIndex,
                modifier = Modifier.fillMaxWidth()
            ) {
                sheetNames.forEachIndexed { index, name ->
                    Tab(
                        selected = selectedSheetIndex == index,
                        onClick = { selectedSheetIndex = index },
                        text = { Text(name, fontWeight = if (selectedSheetIndex == index) FontWeight.Bold else FontWeight.Normal) }
                    )
                }
            }
        }

        // Sheet Header Info
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sheet: $currentSheetName",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${rows.size} rows",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val hScroll = rememberScrollState()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
                .background(Color.White, RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll)
            ) {
                itemsIndexed(rows) { rowIndex, rowCells ->
                    val isHeader = rowIndex == 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isHeader) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                else if (rowIndex % 2 == 0) Color.White else Color(0xFFF8FAFC)
                            )
                            .border(0.5.dp, Color(0xFFCBD5E1))
                    ) {
                        // Row index column
                        Box(
                            modifier = Modifier
                                .width(44.dp)
                                .height(38.dp)
                                .background(Color(0xFFE2E8F0))
                                .border(0.5.dp, Color(0xFFCBD5E1)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${rowIndex + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.Gray
                            )
                        }

                        rowCells.forEach { cellText ->
                            val isMatch = searchQuery.isNotBlank() && cellText.contains(searchQuery, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .width(135.dp)
                                    .heightIn(min = 38.dp)
                                    .background(if (isMatch) Color(0xFFFFF9C4) else Color.Transparent)
                                    .border(0.5.dp, Color(0xFFCBD5E1))
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = cellText,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isHeader || isMatch) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 4,
                                    color = if (isMatch) Color(0xFFB71C1C) else Color(0xFF1E293B)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PptxContentViewer(
    slides: List<String>,
    searchQuery: String
) {
    if (slides.isEmpty()) {
        EmptyDocumentPlaceholder("No slide contents detected in this PowerPoint presentation.")
        return
    }

    var currentSlideIndex by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Slide Navigation Header
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { if (currentSlideIndex > 0) currentSlideIndex-- },
                    enabled = currentSlideIndex > 0
                ) {
                    Icon(Icons.Default.NavigateBefore, contentDescription = "Previous Slide")
                }

                Text(
                    text = "Slide ${currentSlideIndex + 1} of ${slides.size}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                IconButton(
                    onClick = { if (currentSlideIndex < slides.size - 1) currentSlideIndex++ },
                    enabled = currentSlideIndex < slides.size - 1
                ) {
                    Icon(Icons.Default.NavigateNext, contentDescription = "Next Slide")
                }
            }
        }

        // Active Slide Card
        val activeSlideText = slides.getOrElse(currentSlideIndex) { "" }
        val annotatedText = remember(activeSlideText, searchQuery) {
            buildAnnotatedText(activeSlideText, searchQuery)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Slide ${currentSlideIndex + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(Icons.Default.Slideshow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }

                    HorizontalDivider()

                    Text(
                        text = annotatedText,
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = 26.sp,
                        color = Color(0xFF1E293B)
                    )
                }
            }
        }
    }
}

@Composable
private fun TxtContentViewer(
    text: String,
    lineCount: Int,
    wordCount: Int,
    charCount: Int,
    searchQuery: String
) {
    var fontSizeSp by remember { mutableFloatStateOf(14f) }
    val scrollState = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Text stats & font controls toolbar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$lineCount lines • $wordCount words • $charCount chars",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { fontSizeSp = (fontSizeSp - 1f).coerceAtLeast(10f) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.ZoomOut, contentDescription = "Decrease Font", modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = "${fontSizeSp.toInt()} pt",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = { fontSizeSp = (fontSizeSp + 1f).coerceAtMost(26f) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.ZoomIn, contentDescription = "Increase Font", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        val lines = remember(text) { text.split("\n") }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp)
                .background(Color.White, RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp)
            ) {
                itemsIndexed(lines) { idx, lineText ->
                    val annotatedLine = remember(lineText, searchQuery) {
                        buildAnnotatedText(lineText, searchQuery)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Line number
                        Text(
                            text = "${idx + 1}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = (fontSizeSp - 2f).coerceAtLeast(9f).sp,
                            color = Color.Gray,
                            modifier = Modifier
                                .width(36.dp)
                                .padding(end = 8.dp)
                        )
                        // Content
                        Text(
                            text = annotatedLine,
                            fontFamily = FontFamily.Monospace,
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp * 1.4f).sp,
                            color = Color(0xFF1E293B)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImageContentViewer(imageUri: Uri) {
    var scale by remember { mutableFloatStateOf(1.0f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var rotationDegrees by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1.0f, 5.0f)
                        if (scale > 1.0f) {
                            panX += pan.x
                            panY += pan.y
                        } else {
                            panX = 0f
                            panY = 0f
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.2f) {
                                scale = 1.0f
                                panX = 0f
                                panY = 0f
                            } else {
                                scale = 2.5f
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            AsyncImage(
                model = imageUri,
                contentDescription = "Image preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = panX
                        translationY = panY
                        rotationZ = rotationDegrees
                    }
            )
        }

        // Overlay Zoom & Rotate controls
        Surface(
            color = Color.Black.copy(alpha = 0.6f),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { rotationDegrees = (rotationDegrees + 90f) % 360f }) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = "Rotate", tint = Color.White)
                }
                IconButton(onClick = {
                    scale = 1.0f
                    panX = 0f
                    panY = 0f
                    rotationDegrees = 0f
                }) {
                    Icon(Icons.Default.RestartAlt, contentDescription = "Reset Zoom", tint = Color.White)
                }
                Text(
                    text = "${(scale * 100).toInt()}%",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun LegacyFormatContentViewer(
    formatType: DocumentFormatType,
    fileName: String,
    extractedText: String,
    warningMessage: String?,
    onOpenExternal: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Legacy Office Binary Format (97-2003)",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = warningMessage ?: "This file uses the legacy binary OLE format (.doc/.xls/.ppt). Modern applications recommend converting to OpenXML (.docx/.xlsx/.pptx) for full layout fidelity.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onOpenExternal,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open with Microsoft Office / External App")
                    }
                }
            }
        }

        if (extractedText.isNotBlank()) {
            Text(
                text = "Extracted Text Content:",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall
            )
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = extractedText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
    }
}

@Composable
private fun UnsupportedContentViewer(
    fileName: String,
    onOpenExternal: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(64.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "External Viewer Required",
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Habib Advance Editor provides native reading for PDF, DOCX, XLSX, PPTX, TXT, and Images.\n\nFile \"$fileName\" can be opened with compatible external applications installed on your device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(onClick = onOpenExternal) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Open with External App")
        }
    }
}

@Composable
private fun EmptyDocumentPlaceholder(message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(48.dp), tint = Color.Gray)
        Spacer(modifier = Modifier.height(12.dp))
        Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
    }
}

// --- Text Highlighting Utility ---

private fun buildAnnotatedText(text: String, query: String) = buildAnnotatedString {
    if (query.isBlank()) {
        append(text)
        return@buildAnnotatedString
    }
    var startIndex = 0
    val lowerText = text.lowercase()
    val lowerQuery = query.lowercase()

    while (startIndex < text.length) {
        val matchIndex = lowerText.indexOf(lowerQuery, startIndex)
        if (matchIndex == -1) {
            append(text.substring(startIndex))
            break
        }
        if (matchIndex > startIndex) {
            append(text.substring(startIndex, matchIndex))
        }
        withStyle(SpanStyle(background = Color(0xFFFFF176), color = Color(0xFFB71C1C), fontWeight = FontWeight.Bold)) {
            append(text.substring(matchIndex, matchIndex + query.length))
        }
        startIndex = matchIndex + query.length
    }
}

// --- Format Detection & Parsing Helpers ---

private fun detectFormat(fileName: String, uri: Uri, context: Context): DocumentFormatType {
    val lower = fileName.lowercase()
    if (lower.endsWith(".pdf")) return DocumentFormatType.PDF
    if (lower.endsWith(".docx")) return DocumentFormatType.DOCX
    if (lower.endsWith(".doc")) return DocumentFormatType.LEGACY_DOC
    if (lower.endsWith(".xlsx")) return DocumentFormatType.XLSX
    if (lower.endsWith(".xls")) return DocumentFormatType.LEGACY_XLS
    if (lower.endsWith(".pptx")) return DocumentFormatType.PPTX
    if (lower.endsWith(".ppt")) return DocumentFormatType.LEGACY_PPT
    if (lower.endsWith(".rtf")) return DocumentFormatType.RTF
    if (lower.endsWith(".html") || lower.endsWith(".htm")) return DocumentFormatType.HTML
    if (lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".csv") || lower.endsWith(".md") || lower.endsWith(".json") || lower.endsWith(".xml")) return DocumentFormatType.TXT
    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) return DocumentFormatType.IMAGE

    // Check MIME type if extension is missing
    val mime = context.contentResolver.getType(uri)?.lowercase() ?: ""
    if (mime.contains("pdf")) return DocumentFormatType.PDF
    if (mime.contains("officedocument.wordprocessingml")) return DocumentFormatType.DOCX
    if (mime.contains("msword")) return DocumentFormatType.LEGACY_DOC
    if (mime.contains("officedocument.spreadsheetml")) return DocumentFormatType.XLSX
    if (mime.contains("ms-excel")) return DocumentFormatType.LEGACY_XLS
    if (mime.contains("officedocument.presentationml")) return DocumentFormatType.PPTX
    if (mime.contains("ms-powerpoint")) return DocumentFormatType.LEGACY_PPT
    if (mime.contains("rtf")) return DocumentFormatType.RTF
    if (mime.contains("text/html")) return DocumentFormatType.HTML
    if (mime.contains("text/plain")) return DocumentFormatType.TXT
    if (mime.startsWith("image/")) return DocumentFormatType.IMAGE

    return DocumentFormatType.UNSUPPORTED
}

private fun getFormatLabel(type: DocumentFormatType): String = when (type) {
    DocumentFormatType.PDF -> "Adobe PDF Document"
    DocumentFormatType.DOCX -> "Microsoft Word Document (.docx)"
    DocumentFormatType.LEGACY_DOC -> "Legacy Word Document (.doc)"
    DocumentFormatType.XLSX -> "Microsoft Excel Spreadsheet (.xlsx)"
    DocumentFormatType.LEGACY_XLS -> "Legacy Excel Spreadsheet (.xls)"
    DocumentFormatType.PPTX -> "PowerPoint Presentation (.pptx)"
    DocumentFormatType.LEGACY_PPT -> "Legacy PowerPoint (.ppt)"
    DocumentFormatType.TXT -> "Plain Text Document"
    DocumentFormatType.RTF -> "Rich Text Format (.rtf)"
    DocumentFormatType.HTML -> "HTML Document (.html)"
    DocumentFormatType.IMAGE -> "Image Document"
    DocumentFormatType.UNSUPPORTED -> "Document File"
}

private fun getFormatIcon(type: DocumentFormatType): ImageVector = when (type) {
    DocumentFormatType.PDF -> Icons.Default.PictureAsPdf
    DocumentFormatType.DOCX, DocumentFormatType.LEGACY_DOC -> Icons.Default.Description
    DocumentFormatType.XLSX, DocumentFormatType.LEGACY_XLS -> Icons.Default.GridOn
    DocumentFormatType.PPTX, DocumentFormatType.LEGACY_PPT -> Icons.Default.Slideshow
    DocumentFormatType.TXT, DocumentFormatType.RTF, DocumentFormatType.HTML -> Icons.Default.Description
    DocumentFormatType.IMAGE -> Icons.Default.Image
    DocumentFormatType.UNSUPPORTED -> Icons.Default.FileOpen
}

private fun getFormatColor(type: DocumentFormatType): Color = when (type) {
    DocumentFormatType.PDF -> Color(0xFFE53935)
    DocumentFormatType.DOCX -> Color(0xFF1E88E5)
    DocumentFormatType.LEGACY_DOC -> Color(0xFF1565C0)
    DocumentFormatType.XLSX -> Color(0xFF2E7D32)
    DocumentFormatType.LEGACY_XLS -> Color(0xFF1B5E20)
    DocumentFormatType.PPTX -> Color(0xFFD84315)
    DocumentFormatType.LEGACY_PPT -> Color(0xFFBF360C)
    DocumentFormatType.TXT -> Color(0xFF546E7A)
    DocumentFormatType.RTF -> Color(0xFF455A64)
    DocumentFormatType.HTML -> Color(0xFFE65100)
    DocumentFormatType.IMAGE -> Color(0xFF8E24AA)
    DocumentFormatType.UNSUPPORTED -> Color(0xFF607D8B)
}

/**
 * Caps for the in-memory document viewer. A crafted package must not be able
 * to force unbounded decompression, row/column padding (a single cell at
 * XFD1048576 previously implied a 1,048,576 x 16,384 grid), or unbounded
 * retained text. Content past a cap is truncated and reported through
 * [ParsedDocumentContent.truncationWarning] instead of crashing the viewer.
 */
private object ViewerParseLimits {
    const val MAX_DOCX_BLOCKS = 20_000
    const val MAX_TABLE_ROWS_TOTAL = 5_000
    const val MAX_TABLE_CELLS_PER_ROW = 256
    const val MAX_PARAGRAPH_CHARS = 100_000
    const val MAX_DOCX_TEXT_CHARS = 5_000_000

    const val MAX_SHEETS = 100
    const val MAX_ROWS_PER_SHEET = 10_000
    const val MAX_COLS_PER_SHEET = 256
    const val MAX_CELLS_TOTAL = 500_000
    const val MAX_CELL_CHARS = 10_000
    const val MAX_SHARED_STRINGS = 500_000
    const val MAX_SHARED_STRING_CHARS_TOTAL = 10_000_000
    const val MAX_RETAINED_XML_CHARS = 48_000_000

    const val MAX_SLIDES = 1_000
    const val MAX_PARAGRAPHS_PER_SLIDE = 1_000
    const val MAX_SLIDE_CHARS = 100_000
    const val MAX_SLIDES_TEXT_CHARS_TOTAL = 5_000_000

    const val MAX_PLAIN_TEXT_BYTES: Long = 32L * 1024 * 1024
    const val MAX_PLAIN_TEXT_CHARS = 1_000_000
    const val MAX_LEGACY_STRINGS = 10_000

    const val TRUNCATED_MESSAGE =
        "This document is very large, so only the first part is shown in the viewer."
}

/** Opens [uri] as a ZIP package under decompression caps; false if it cannot be opened. */
private fun withBoundedZip(
    context: Context,
    uri: Uri,
    block: (ZipInputStream, BoundedZipBudget) -> Unit
): Boolean {
    val raw = context.contentResolver.openInputStream(uri) ?: return false
    raw.use { input ->
        val counting = CountingInputStream(input)
        val budget = BoundedZipBudget(
            limits = ZipLimits(
                maxTotalUncompressedBytes = OfficePackageLimits.MAX_RETAINED_TOTAL_UNCOMPRESSED_BYTES
            ),
            compressedBytesProvider = { counting.bytesRead }
        )
        ZipInputStream(counting).use { zip -> block(zip, budget) }
    }
    return true
}

private fun BoundedZipBudget.readEntryText(zip: ZipInputStream, name: String): String =
    readEntryBytes(zip, name).toString(Charsets.UTF_8)

internal fun parseDocxDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    val blocks = mutableListOf<DocxContentBlock>()
    var truncated = false
    var totalTextChars = 0
    var totalTableRows = 0
    withBoundedZip(context, uri) { zip, budget ->
        var entry = zip.nextEntry
        while (entry != null) {
            val safeName = budget.beginEntry(entry.name)
            if (!entry.isDirectory && safeName == "word/document.xml") {
                val xml = budget.readEntryText(zip, safeName)
                val body = Regex("<w:body\\b[^>]*>(.*?)</w:body>", RegexOption.DOT_MATCHES_ALL)
                    .find(xml)?.groupValues?.get(1).orEmpty()
                val blockRegex = Regex("<w:(p|tbl)\\b[^>]*>.*?</w:\\1>", RegexOption.DOT_MATCHES_ALL)
                for (match in blockRegex.findAll(body)) {
                    if (blocks.size >= ViewerParseLimits.MAX_DOCX_BLOCKS ||
                        totalTextChars >= ViewerParseLimits.MAX_DOCX_TEXT_CHARS
                    ) {
                        truncated = true
                        break
                    }
                    val blockXml = match.value
                    if (match.groupValues[1] == "p") {
                        val fullParagraph = extractDocxText(blockXml)
                        if (fullParagraph.length > ViewerParseLimits.MAX_PARAGRAPH_CHARS) {
                            truncated = true
                        }
                        val paragraph = fullParagraph
                            .take(ViewerParseLimits.MAX_PARAGRAPH_CHARS)
                        if (paragraph.isNotBlank()) {
                            blocks.add(DocxContentBlock(paragraph = paragraph))
                            totalTextChars += paragraph.length
                        }
                    } else {
                        val rows = mutableListOf<List<String>>()
                        val rowRegex = Regex("<w:tr\\b[^>]*>(.*?)</w:tr>", RegexOption.DOT_MATCHES_ALL)
                        val cellRegex = Regex("<w:tc\\b[^>]*>(.*?)</w:tc>", RegexOption.DOT_MATCHES_ALL)
                        for (rowMatch in rowRegex.findAll(blockXml)) {
                            if (totalTableRows >= ViewerParseLimits.MAX_TABLE_ROWS_TOTAL) {
                                truncated = true
                                break
                            }
                            val cells = cellRegex.findAll(rowMatch.groupValues[1])
                                .take(ViewerParseLimits.MAX_TABLE_CELLS_PER_ROW)
                                .map {
                                    val cellText = extractDocxText(it.value)
                                    if (cellText.length > ViewerParseLimits.MAX_CELL_CHARS) {
                                        truncated = true
                                    }
                                    cellText.take(ViewerParseLimits.MAX_CELL_CHARS)
                                }
                                .toList()
                            if (cells.isNotEmpty()) {
                                rows.add(cells)
                                totalTableRows++
                                totalTextChars += cells.sumOf { it.length }
                            }
                        }
                        if (rows.isNotEmpty()) blocks.add(DocxContentBlock(table = rows))
                    }
                }
                break
            }
            if (!entry.isDirectory) budget.skipEntry(zip, safeName)
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    val paragraphs = blocks.mapNotNull { it.paragraph }
    val tables = blocks.mapNotNull { it.table }
    return ParsedDocumentContent(
        format = DocumentFormatType.DOCX,
        title = title,
        fileSize = size,
        paragraphs = paragraphs,
        docxTables = tables,
        docxBlocks = blocks,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun extractDocxText(xmlFragment: String): String {
    val text = Regex("<w:t(?:\\s+[^>]*)?>(.*?)</w:t>", RegexOption.DOT_MATCHES_ALL)
        .findAll(xmlFragment)
        .joinToString("") { it.groupValues[1] }
    return Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString().trim()
}

/**
 * Resolves an Open Packaging Convention relationship target within the package.
 * A parent segment may remove a directory, but may never walk above package root.
 */
private fun normalizeOfficeRelationshipTarget(baseDirectory: String, target: String): String {
    val resolved = when {
        target.startsWith("/") -> target.removePrefix("/")
        target.startsWith("$baseDirectory/") -> target
        else -> "$baseDirectory/$target"
    }
    val parts = mutableListOf<String>()
    for (segment in resolved.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> {
                require(parts.isNotEmpty()) {
                    "Office relationship target escapes the package root."
                }
                parts.removeAt(parts.lastIndex)
            }
            else -> parts.add(segment)
        }
    }
    return parts.joinToString("/")
}

internal fun parseXlsxDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    val sharedStrings = mutableListOf<String>()
    var workbookXml = ""
    var workbookRelsXml = ""
    val sheetDataMap = mutableMapOf<String, String>()
    var truncated = false
    var retainedXmlChars = 0

    val opened = withBoundedZip(context, uri) { zip, budget ->
        var entry = zip.nextEntry
        while (entry != null) {
            val safeName = budget.beginEntry(entry.name)
            when {
                entry.isDirectory -> Unit
                safeName == "xl/sharedStrings.xml" -> {
                    val xml = budget.readEntryText(zip, safeName)
                    val itemRegex = Regex("<si\\b[^>]*>(.*?)</si>", RegexOption.DOT_MATCHES_ALL)
                    val textRegex = Regex("<t\\b[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                    var sharedChars = 0
                    for (item in itemRegex.findAll(xml)) {
                        if (sharedStrings.size >= ViewerParseLimits.MAX_SHARED_STRINGS ||
                            sharedChars >= ViewerParseLimits.MAX_SHARED_STRING_CHARS_TOTAL
                        ) {
                            truncated = true
                            break
                        }
                        val fullValue = textRegex.findAll(item.groupValues[1])
                            .joinToString("") { decodeOfficeXmlText(it.groupValues[1]) }
                        if (fullValue.length > ViewerParseLimits.MAX_CELL_CHARS) truncated = true
                        val value = fullValue.take(ViewerParseLimits.MAX_CELL_CHARS)
                        sharedStrings.add(value)
                        sharedChars += value.length
                    }
                }
                safeName == "xl/workbook.xml" -> workbookXml = budget.readEntryText(zip, safeName)
                safeName == "xl/_rels/workbook.xml.rels" ->
                    workbookRelsXml = budget.readEntryText(zip, safeName)
                safeName.startsWith("xl/worksheets/") && safeName.endsWith(".xml") -> {
                    if (sheetDataMap.size >= ViewerParseLimits.MAX_SHEETS ||
                        retainedXmlChars >= ViewerParseLimits.MAX_RETAINED_XML_CHARS
                    ) {
                        truncated = true
                        budget.skipEntry(zip, safeName)
                    } else {
                        val xml = budget.readEntryText(zip, safeName)
                        retainedXmlChars += xml.length
                        sheetDataMap[safeName] = xml
                    }
                }
                else -> budget.skipEntry(zip, safeName)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    if (!opened) return ParsedDocumentContent(
        format = DocumentFormatType.XLSX,
        title = title,
        fileSize = size,
        spreadsheetSheets = emptyMap()
    )

    fun attribute(attributes: String, name: String): String? {
        val pattern = """(?:^|\s)${Regex.escape(name)}\s*=\s*"([^"]*)""""
        return Regex(pattern).find(attributes)?.groupValues?.get(1)
    }

    /** Zero-based column, or -1 for a reference outside Excel's XFD limit. */
    fun columnIndex(reference: String): Int {
        val letters = reference.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty() || letters.length > 3) return -1
        var result = 0
        for (char in letters) result = result * 26 + (char - 'A' + 1)
        return if (result in 1..16_384) result - 1 else -1
    }

    val relationshipTargets = mutableMapOf<String, String>()
    Regex("<Relationship\\b([^>]*)/?>").findAll(workbookRelsXml).forEach { match ->
        val attrs = match.groupValues[1]
        val id = attribute(attrs, "Id") ?: return@forEach
        val target = attribute(attrs, "Target") ?: return@forEach
        // Relationship targets are only ever used as map keys, never as file
        // paths, but normalise traversal away so a crafted target cannot
        // alias a different part.
        if (attribute(attrs, "TargetMode").equals("External", ignoreCase = true)) {
            return@forEach
        }
        relationshipTargets[id] = normalizeOfficeRelationshipTarget("xl", target)
    }

    val orderedSheets = mutableListOf<Pair<String, String>>()
    for (match in Regex("<sheet\\b([^>]*)/?>").findAll(workbookXml)) {
        if (orderedSheets.size >= ViewerParseLimits.MAX_SHEETS) {
            truncated = true
            break
        }
        val attrs = match.groupValues[1]
        val name = (attribute(attrs, "name")?.let(::decodeOfficeXmlText)
            ?: "Sheet ${orderedSheets.size + 1}").take(200)
        val relationId = attribute(attrs, "r:id") ?: attribute(attrs, "id")
        val target = relationId?.let { relationshipTargets[it] }
        if (target != null) orderedSheets.add(name to target)
    }

    if (orderedSheets.isEmpty()) {
        sheetDataMap.keys.sortedBy { key ->
            Regex("""sheet(\d+)\.xml""").find(key)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
        }.take(ViewerParseLimits.MAX_SHEETS)
            .forEachIndexed { index, key -> orderedSheets.add("Sheet ${index + 1}" to key) }
    }

    val sheetsMap = LinkedHashMap<String, List<List<String>>>()
    var materializedCells = 0
    for ((sheetName, sheetPath) in orderedSheets) {
        val xml = sheetDataMap[sheetPath] ?: continue
        val rows = mutableListOf<List<String>>()
        val rowRegex = Regex("<row\\b([^>]*)>(.*?)</row>", RegexOption.DOT_MATCHES_ALL)
        val cellRegex = Regex("<c\\b([^>]*)>(.*?)</c>|<c\\b([^>]*)/>", RegexOption.DOT_MATCHES_ALL)
        val valueRegex = Regex("<v\\b[^>]*>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)
        val inlineTextRegex = Regex("<t\\b[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)

        for (rowMatch in rowRegex.findAll(xml)) {
            val rowNumber = attribute(rowMatch.groupValues[1], "r")?.toIntOrNull() ?: (rows.size + 1)
            // Never pad towards a crafted row number such as 1048576: rows
            // past the viewer cap are dropped, not materialised as blanks.
            if (rowNumber < 1 || rowNumber > ViewerParseLimits.MAX_ROWS_PER_SHEET ||
                rows.size >= ViewerParseLimits.MAX_ROWS_PER_SHEET ||
                materializedCells >= ViewerParseLimits.MAX_CELLS_TOTAL
            ) {
                truncated = true
                continue
            }
            while (rows.size < rowNumber - 1) rows.add(emptyList())
            val indexedCells = sortedMapOf<Int, String>()

            for (cellMatch in cellRegex.findAll(rowMatch.groupValues[2])) {
                val attrs = if (cellMatch.groupValues[1].isNotEmpty()) cellMatch.groupValues[1] else cellMatch.groupValues[3]
                val cellXml = cellMatch.groupValues[2]
                val reference = attribute(attrs, "r") ?: continue
                val column = columnIndex(reference)
                if (column < 0) continue
                if (column >= ViewerParseLimits.MAX_COLS_PER_SHEET) {
                    truncated = true
                    continue
                }
                val type = attribute(attrs, "t").orEmpty()
                val raw = if (type == "inlineStr") {
                    inlineTextRegex.findAll(cellXml).joinToString("") { decodeOfficeXmlText(it.groupValues[1]) }
                } else valueRegex.find(cellXml)?.groupValues?.get(1).orEmpty()
                val fullCellValue = when (type) {
                    "s" -> sharedStrings.getOrNull(raw.toIntOrNull() ?: -1) ?: raw
                    "inlineStr" -> raw
                    "b" -> if (raw == "1") "TRUE" else if (raw == "0") "FALSE" else raw
                    else -> decodeOfficeXmlText(raw)
                }
                if (fullCellValue.length > ViewerParseLimits.MAX_CELL_CHARS) truncated = true
                indexedCells[column] = fullCellValue.take(ViewerParseLimits.MAX_CELL_CHARS)
            }

            val width = (indexedCells.keys.maxOrNull()?.plus(1) ?: 0)
                .coerceAtMost(ViewerParseLimits.MAX_COLS_PER_SHEET)
            if (materializedCells + width > ViewerParseLimits.MAX_CELLS_TOTAL) {
                truncated = true
                break
            }
            materializedCells += width
            val row = MutableList(width) { "" }
            indexedCells.forEach { (column, value) -> if (column in row.indices) row[column] = value }
            rows.add(row)
        }
        sheetsMap[sheetName] = rows
    }

    return ParsedDocumentContent(
        format = DocumentFormatType.XLSX,
        title = title,
        fileSize = size,
        spreadsheetSheets = sheetsMap,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun decodeOfficeXmlText(value: String): String =
    Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString()

internal fun parsePptxDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    var presentationXml = ""
    var presentationRelsXml = ""
    val slideXmlByPath = mutableMapOf<String, String>()
    var truncated = false
    var retainedXmlChars = 0

    val opened = withBoundedZip(context, uri) { zip, budget ->
        var entry = zip.nextEntry
        while (entry != null) {
            val safeName = budget.beginEntry(entry.name)
            when {
                entry.isDirectory -> Unit
                safeName == "ppt/presentation.xml" ->
                    presentationXml = budget.readEntryText(zip, safeName)
                safeName == "ppt/_rels/presentation.xml.rels" ->
                    presentationRelsXml = budget.readEntryText(zip, safeName)
                safeName.startsWith("ppt/slides/slide") && safeName.endsWith(".xml") -> {
                    if (slideXmlByPath.size >= ViewerParseLimits.MAX_SLIDES ||
                        retainedXmlChars >= ViewerParseLimits.MAX_RETAINED_XML_CHARS
                    ) {
                        truncated = true
                        budget.skipEntry(zip, safeName)
                    } else {
                        val xml = budget.readEntryText(zip, safeName)
                        retainedXmlChars += xml.length
                        slideXmlByPath[safeName] = xml
                    }
                }
                else -> budget.skipEntry(zip, safeName)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    if (!opened) return ParsedDocumentContent(
        format = DocumentFormatType.PPTX,
        title = title,
        fileSize = size,
        presentationSlides = emptyList()
    )

    fun attribute(attributes: String, name: String): String? {
        val pattern = """(?:^|\s)${Regex.escape(name)}\s*=\s*"([^"]*)""""
        return Regex(pattern).find(attributes)?.groupValues?.get(1)
    }

    val relationshipTargets = mutableMapOf<String, String>()
    Regex("<Relationship\\b([^>]*)/?>").findAll(presentationRelsXml).forEach { match ->
        val attrs = match.groupValues[1]
        val id = attribute(attrs, "Id") ?: return@forEach
        val target = attribute(attrs, "Target") ?: return@forEach
        if (attribute(attrs, "TargetMode").equals("External", ignoreCase = true)) {
            return@forEach
        }
        relationshipTargets[id] = normalizeOfficeRelationshipTarget("ppt", target)
    }

    val orderedSlidePaths = Regex("<(?:p:)?sldId\\b([^>]*)/?>")
        .findAll(presentationXml)
        .mapNotNull { match ->
            val attrs = match.groupValues[1]
            val relationId = attribute(attrs, "r:id") ?: attribute(attrs, "id")
            relationId?.let { relationshipTargets[it] }
        }
        .take(ViewerParseLimits.MAX_SLIDES + 1)
        .toList()
    if (orderedSlidePaths.size > ViewerParseLimits.MAX_SLIDES) truncated = true

    val slidePaths = if (orderedSlidePaths.isNotEmpty()) {
        orderedSlidePaths.take(ViewerParseLimits.MAX_SLIDES)
    } else {
        slideXmlByPath.keys.sortedBy { path ->
            Regex("""slide(\d+)\.xml""").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
        }.take(ViewerParseLimits.MAX_SLIDES)
    }

    val paragraphRegex = Regex("<a:p\\b[^>]*>(.*?)</a:p>", RegexOption.DOT_MATCHES_ALL)
    val textRegex = Regex("<a:t\\b[^>]*>(.*?)</a:t>", RegexOption.DOT_MATCHES_ALL)
    var totalSlideChars = 0
    val slides = slidePaths.map { path ->
        val xml = slideXmlByPath[path].orEmpty()
        val allParagraphs = paragraphRegex.findAll(xml)
            .take(ViewerParseLimits.MAX_PARAGRAPHS_PER_SLIDE + 1).toList()
        if (allParagraphs.size > ViewerParseLimits.MAX_PARAGRAPHS_PER_SLIDE) truncated = true
        val fullText = allParagraphs
            .take(ViewerParseLimits.MAX_PARAGRAPHS_PER_SLIDE)
            .joinToString("\n") { paragraph ->
                textRegex.findAll(paragraph.groupValues[1])
                    .joinToString("") { decodeOfficeXmlText(it.groupValues[1]) }
            }.trim()
        if (fullText.length > ViewerParseLimits.MAX_SLIDE_CHARS) truncated = true
        val text = fullText.take(ViewerParseLimits.MAX_SLIDE_CHARS)
        totalSlideChars += text.length
        if (totalSlideChars > ViewerParseLimits.MAX_SLIDES_TEXT_CHARS_TOTAL) {
            truncated = true
            text.take(
                (ViewerParseLimits.MAX_SLIDES_TEXT_CHARS_TOTAL -
                    (totalSlideChars - text.length)).coerceAtLeast(0)
            )
        } else text
    }

    return ParsedDocumentContent(
        format = DocumentFormatType.PPTX,
        title = title,
        fileSize = size,
        presentationSlides = slides,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

/** Reads at most [maxBytes] from [uri]; second value reports whether more data existed. */
private fun readBoundedBytes(context: Context, uri: Uri, maxBytes: Long): Pair<ByteArray, Boolean> {
    val input = context.contentResolver.openInputStream(uri) ?: return ByteArray(0) to false
    input.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var truncated = false
        while (true) {
            val remaining = maxBytes - output.size()
            if (remaining <= 0) {
                truncated = stream.read() >= 0
                break
            }
            val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) break
            if (count == 0) continue
            output.write(buffer, 0, count)
        }
        return output.toByteArray() to truncated
    }
}

private fun parseTxtDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    val (bytes, truncated) = readBoundedBytes(context, uri, ViewerParseLimits.MAX_PLAIN_TEXT_BYTES)
    val text = decodeTextWithAutoCharset(bytes)
    return createPlainTextContent(
        DocumentFormatType.TXT, title, size, text,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun parseRtfDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    val (bytes, truncated) = readBoundedBytes(context, uri, ViewerParseLimits.MAX_PLAIN_TEXT_BYTES)
    val source = decodeTextWithAutoCharset(bytes)
    val plainText = source
        .replace(Regex("""\\'[0-9a-fA-F]{2}"""), " ")
        .replace(Regex("""\\u(-?\d+)\??""")) { match ->
            val code = match.groupValues[1].toIntOrNull() ?: 32
            String(Character.toChars(if (code < 0) code + 65536 else code))
        }
        .replace(Regex("""\\(par|line)\b ?"""), "\n")
        .replace(Regex("""\\tab\b ?"""), "\t")
        .replace(Regex("""\\[a-zA-Z]+-?\d* ?"""), "")
        .replace(Regex("""\\([\\{}])"""), "$1")
        .replace(Regex("""\\[^a-zA-Z]"""), "")
        .replace(Regex("[{}]"), "")
        .replace(Regex("""[ \t]+\n"""), "\n")
        .trim()
    return createPlainTextContent(
        DocumentFormatType.RTF, title, size, plainText,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun parseHtmlDocument(context: Context, uri: Uri, title: String, size: Long): ParsedDocumentContent {
    val (bytes, truncated) = readBoundedBytes(context, uri, ViewerParseLimits.MAX_PLAIN_TEXT_BYTES)
    val source = decodeTextWithAutoCharset(bytes)
    val withoutHiddenBlocks = source
        .replace(Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1>"""), " ")
    val withLineBreaks = withoutHiddenBlocks
        .replace(Regex("""(?i)<\s*br\s*/?>"""), "\n")
        .replace(Regex("""(?i)</(p|div|h[1-6]|li|tr|section|article|blockquote)\s*>"""), "\n")
    val plainText = Html.fromHtml(withLineBreaks, Html.FROM_HTML_MODE_LEGACY)
        .toString()
        .replace('\u00A0', ' ')
        .replace(Regex("""[ \t]+\n"""), "\n")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
    return createPlainTextContent(
        DocumentFormatType.HTML, title, size, plainText,
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun createPlainTextContent(
    format: DocumentFormatType,
    title: String,
    size: Long,
    text: String,
    truncationWarning: String? = null
): ParsedDocumentContent {
    val capped = text.take(ViewerParseLimits.MAX_PLAIN_TEXT_CHARS)
    val lines = capped.split("\n")
    val words = capped.split("\\s+".toRegex()).filter { it.isNotBlank() }

    return ParsedDocumentContent(
        format = format,
        title = title,
        fileSize = size,
        rawText = capped,
        textLineCount = lines.size,
        textWordCount = words.size,
        textCharCount = capped.length,
        truncationWarning = truncationWarning
            ?: if (capped.length < text.length) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun decodeTextWithAutoCharset(bytes: ByteArray): String {
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    return try {
        String(bytes, Charsets.UTF_8)
    } catch (_: Exception) {
        String(bytes, Charsets.ISO_8859_1)
    }
}

private fun parseLegacyOfficeDocument(
    context: Context,
    uri: Uri,
    title: String,
    size: Long,
    format: DocumentFormatType
): ParsedDocumentContent {
    val extractedStrings = mutableListOf<String>()
    var truncated = false
    try {
        val (bytes, wasTruncated) = readBoundedBytes(
            context, uri, ViewerParseLimits.MAX_PLAIN_TEXT_BYTES
        )
        truncated = wasTruncated
        var currentWord = StringBuilder()
        for (b in bytes) {
            if (extractedStrings.size >= ViewerParseLimits.MAX_LEGACY_STRINGS) {
                truncated = true
                break
            }
            val c = b.toInt().toChar()
            if (c.isLetterOrDigit() || c.isWhitespace() || c in ".,!?-;:'\"()[]{}@#") {
                if (currentWord.length < ViewerParseLimits.MAX_CELL_CHARS) currentWord.append(c)
            } else {
                if (currentWord.length >= 4) {
                    val word = currentWord.toString().trim()
                    if (word.isNotBlank()) extractedStrings.add(word)
                }
                currentWord = StringBuilder()
            }
        }
    } catch (_: Exception) {}

    val formatName = when (format) {
        DocumentFormatType.LEGACY_DOC -> "Microsoft Word 97-2003 (.doc)"
        DocumentFormatType.LEGACY_XLS -> "Microsoft Excel 97-2003 (.xls)"
        DocumentFormatType.LEGACY_PPT -> "Microsoft PowerPoint 97-2003 (.ppt)"
        else -> "Legacy Office Binary Format"
    }

    return ParsedDocumentContent(
        format = format,
        title = title,
        fileSize = size,
        rawText = extractedStrings.joinToString(" ").take(1000),
        legacyWarning = "$formatName uses a legacy binary OLE structure rather than modern OpenXML. Use \"Open with App\" for full layout fidelity.",
        truncationWarning = if (truncated) ViewerParseLimits.TRUNCATED_MESSAGE else null
    )
}

private fun queryFileName(context: Context, uri: Uri): String? {
    var name: String? = null
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx != -1 && cursor.moveToFirst()) {
                name = cursor.getString(idx)
            }
        }
    } catch (_: Exception) {}
    return name
}

private fun queryFileSize(context: Context, uri: Uri): Long? {
    var size: Long? = null
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx != -1 && cursor.moveToFirst()) {
                size = cursor.getLong(idx)
            }
        }
    } catch (_: Exception) {}
    return size
}
