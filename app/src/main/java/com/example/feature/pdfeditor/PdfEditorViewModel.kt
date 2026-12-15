package com.example.feature.pdfeditor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.core.content.FileProvider
import com.example.engine.pdfbox.PdfBoxDocumentEngine
import com.example.engine.pdfbox.PdfBoxOverlayExportEngine
import com.example.engine.pdfbox.PdfSecureRedactionEngine
import com.example.engine.pdfbox.PdfTextEditEngine
import com.example.engine.core.IPdfRenderer
import com.example.engine.core.PdfDocumentInfo
import com.example.engine.core.PdfLoadResult
import com.example.engine.editor.DetectedPdfParagraph
import com.example.engine.editor.DetectedPdfWord
import com.example.engine.editor.estimateWrappedTextHeightPt
import com.example.engine.editor.minimalParagraphEdit
import com.example.engine.editor.EditorElement
import com.example.engine.editor.ImageElement
import com.example.engine.editor.PdfTextExtractionEngine
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.example.engine.pdfbox.PdfTextHighlightAnnotationEngine
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.TextElement
import com.example.engine.renderer.AndroidNativePdfRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.util.Stack
import java.util.UUID

enum class EditorInteractionMode {
    SELECT,
    TEXT_EDIT,
    IMAGE_EDIT,
    SHAPE_ANNOTATION,
    PAGE_NAV
}

enum class ActiveEditorTool {
    SELECT,
    TEXT,
    IMAGE,
    SHAPE,
    PEN,
    HIGHLIGHTER,
    SIGNATURE
}

sealed interface EditorUiStatus {
    data object Idle : EditorUiStatus
    data class Loading(val message: String) : EditorUiStatus
    data class Loaded(val documentInfo: PdfDocumentInfo) : EditorUiStatus
    data class Exporting(val progress: String) : EditorUiStatus
    data class ExportSuccess(val exportedFile: File) : EditorUiStatus
    data class Warning(val message: String) : EditorUiStatus
    data class Error(val message: String) : EditorUiStatus
}

class PdfEditorViewModel(
    private val context: Context
) : ViewModel() {

    private val renderer: IPdfRenderer = AndroidNativePdfRenderer(context)
    private val pageEngine = PdfBoxDocumentEngine(context)
    private val overlayExportEngine = PdfBoxOverlayExportEngine(context)
    private val highlightAnnotationEngine = PdfTextHighlightAnnotationEngine(context)
    private val secureRedactionEngine = PdfSecureRedactionEngine(context)
    private val nativeTextEditEngine = PdfTextEditEngine(context)

    private val _status = MutableStateFlow<EditorUiStatus>(EditorUiStatus.Idle)
    val status: StateFlow<EditorUiStatus> = _status.asStateFlow()

    private val _currentPage = MutableStateFlow(0)
    val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

    private val _pageDimensions = MutableStateFlow<Pair<Int, Int>>(Pair(595, 842))
    val pageDimensions: StateFlow<Pair<Int, Int>> = _pageDimensions.asStateFlow()

    private val _elements = MutableStateFlow<Map<Int, List<EditorElement>>>(emptyMap())
    val elements: StateFlow<Map<Int, List<EditorElement>>> = _elements.asStateFlow()

    private val _selectedElementId = MutableStateFlow<String?>(null)
    val selectedElementId: StateFlow<String?> = _selectedElementId.asStateFlow()

    private val _interactionMode = MutableStateFlow(EditorInteractionMode.SELECT)
    val interactionMode: StateFlow<EditorInteractionMode> = _interactionMode.asStateFlow()

    private val _activeTool = MutableStateFlow(ActiveEditorTool.SELECT)
    val activeTool: StateFlow<ActiveEditorTool> = _activeTool.asStateFlow()

    // Detected words on underlying PDF page for long-press selection & direct text editing
    private val _detectedWords = MutableStateFlow<Map<Int, List<DetectedPdfWord>>>(emptyMap())
    val detectedWords: StateFlow<Map<Int, List<DetectedPdfWord>>> = _detectedWords.asStateFlow()

    private val _selectedWords = MutableStateFlow<List<DetectedPdfWord>>(emptyList())
    val selectedWords: StateFlow<List<DetectedPdfWord>> = _selectedWords.asStateFlow()

    private val _highlights = MutableStateFlow<Map<Int, List<PdfTextHighlight>>>(emptyMap())
    val highlights: StateFlow<Map<Int, List<PdfTextHighlight>>> = _highlights.asStateFlow()
    // Highlights as loaded from the current source file. Export merges editor
    // highlights into the PDF and deletes only baseline highlights the user
    // removed/recolored, so highlights unknown to the editor are preserved.
    private var baselineHighlights: Map<Int, List<PdfTextHighlight>> = emptyMap()
    // True when existing highlights could not be read: editor state is then
    // incomplete, so export must fail rather than risk destroying them.
    private var highlightsLoadFailed = false

    private fun removedHighlights(): Map<Int, List<PdfTextHighlight>> {
        val currentIds = _highlights.value.values.flatten().map { it.id }.toSet()
        return baselineHighlights.values.flatten()
            .filter { it.id !in currentIds }
            .groupBy { it.pageIndex }
    }

    private fun requireHighlightsLoaded() {
        check(!highlightsLoadFailed) {
            "Existing highlights in this PDF could not be read, so export was cancelled " +
                "to avoid destroying them. Reopen the document and try again."
        }
    }

    /** Loads highlights from [uri] into editor state and the export baseline. */
    private suspend fun loadHighlights(uri: Uri, expectedGeneration: Int? = null): Boolean {
        val loaded = runCatching { highlightAnnotationEngine.readHighlights(uri) }.getOrNull()
        // Reading annotations can suspend while another document is opened.
        // Never let an older load publish its highlights into the new document.
        if (expectedGeneration != null && expectedGeneration != documentGeneration) return false
        return if (loaded != null) {
            _highlights.value = loaded
            baselineHighlights = loaded
            highlightsLoadFailed = false
            true
        } else {
            _highlights.value = emptyMap()
            baselineHighlights = emptyMap()
            highlightsLoadFailed = true
            false
        }
    }

    private fun hiddenTextWarningMessage(pages: List<Int>): String? =
        if (pages.isEmpty()) null else
            "Warning: page(s) ${pages.joinToString(", ")} were not redacted and may " +
                "contain hidden extractable text (for example invisible or white text) " +
                "that is still present in the saved PDF. Redact those pages too if that " +
                "text is sensitive."

    // A long-press establishes the start of a word range; the next tap completes it.
    private var wordRangeSelectionAnchor: DetectedPdfWord? = null

    // Undo / Redo snapshots include both inserted objects and PDF text highlights.
    private data class EditorSnapshot(
        val elements: Map<Int, List<EditorElement>>,
        val highlights: Map<Int, List<PdfTextHighlight>>
    )
    private val undoStack = Stack<EditorSnapshot>()
    private val redoStack = Stack<EditorSnapshot>()

    private var sourceDocUri: Uri? = null

    // URI of the document as opened by the user (nav target). Draft metadata
    // remains keyed to it; sourceDocUri may point to a persistent working PDF
    // restored through EditorSourceRecoveryStore after process death.
    private var openedDocumentUri: Uri? = null
    private var sourceReplacedByEdit = false
    private var draftSuppressed = false
    private var documentLoading = false
    // Element/highlight state as of the last successful export; leaving
    // with exactly this state loses nothing.
    private var lastExportedElements: Map<Int, List<EditorElement>>? = null
    private var lastExportedHighlightIds: Set<String>? = null
    private val draftFile: File
        get() = EditorDraftStore.draftFile(context.filesDir, requireNotNull(openedDocumentUri).toString())

    init {
        // Autosave overlay elements (debounced) so process death does not
        // destroy unsaved edits. Empty state clears the draft.
        viewModelScope.launch {
            combine(_elements, _highlights) { elements, highlights ->
                elements to highlights
            }.collectLatest { (elements, highlights) ->
                // Capture every document-specific input before the debounce. A
                // later document switch must not change the baseline/dirty
                // decision for this pending snapshot.
                val uri = openedDocumentUri
                val suppressedAtEmission = draftSuppressed
                val loadingAtEmission = documentLoading
                val replacedAtEmission = sourceReplacedByEdit
                val exportedAtEmission = lastExportedElements
                val baselineAtEmission = baselineHighlights
                if (uri == null || suppressedAtEmission || loadingAtEmission) {
                    return@collectLatest
                }
                delay(350)
                val elementsChanged = if (exportedAtEmission != null) {
                    elements != exportedAtEmission
                } else {
                    elements.values.any { it.isNotEmpty() }
                }
                val draftIsDirty = replacedAtEmission ||
                    elementsChanged || highlights != baselineAtEmission
                withContext(Dispatchers.IO) {
                    val file = EditorDraftStore.draftFile(context.filesDir, uri.toString())
                    if (!draftIsDirty) {
                        EditorDraftStore.clear(file)
                    } else {
                        EditorDraftStore.save(file, uri.toString(), elements, highlights)
                    }
                }
            }
        }
    }

    /**
     * True when leaving now would lose work: unsaved overlay elements,
     * highlight changes vs the loaded baseline, or a source-replacing
     * edit (page op / native text edit / redaction) not yet exported.
     */
    fun hasUnsavedChanges(): Boolean {
        if (sourceReplacedByEdit) return true
        val exportedElements = lastExportedElements
        if (exportedElements != null) {
            return _elements.value != exportedElements ||
                _highlights.value != baselineHighlights
        }
        return _elements.value.values.any { it.isNotEmpty() } ||
            _highlights.value != baselineHighlights
    }

    /**
     * Flush the latest editor overlay state to durable storage before leaving.
     * Returns false when the source document cannot be identified or the
     * recovery record for a source-replaced PDF is missing.
     */
    suspend fun saveDraftNow(): Boolean {
        if (documentLoading) return false
        val uri = openedDocumentUri ?: return false
        if (sourceReplacedByEdit &&
            EditorSourceRecoveryStore.load(context.filesDir, uri.toString()) == null
        ) {
            return false
        }
        val snapshot = _elements.value
        val highlights = _highlights.value
        return withContext(Dispatchers.IO) {
            val file = EditorDraftStore.draftFile(context.filesDir, uri.toString())
            if (snapshot.values.all { it.isEmpty() } && highlights == baselineHighlights && !sourceReplacedByEdit) {
                EditorDraftStore.clear(file)
                true
            } else {
                EditorDraftStore.save(file, uri.toString(), snapshot, highlights)
            }
        }
    }

    /** Flush a pending debounced draft when the editor leaves the foreground. */
    fun flushDraftOnBackground() {
        if (!documentLoading && hasUnsavedChanges()) {
            viewModelScope.launch { saveDraftNow() }
        }
    }

    /** Discard unsaved work and its autosaved draft (exit-confirm path). */
    fun discardUnsavedChanges() {
        draftSuppressed = true
        EditorDraftStore.clear(draftFile)
        openedDocumentUri?.let { EditorSourceRecoveryStore.clear(context.filesDir, it.toString()) }
        _elements.value = emptyMap()
        _highlights.value = baselineHighlights
        undoStack.clear()
        redoStack.clear()
        sourceReplacedByEdit = false
        lastExportedElements = null
        lastExportedHighlightIds = null
    }

    private fun onSourceReplacedByEdit(workingPdf: File) {
        val originalUri = openedDocumentUri
            ?: throw IllegalStateException("The original PDF reference is missing; recovery cannot be saved.")
        check(EditorSourceRecoveryStore.save(context.filesDir, originalUri.toString(), workingPdf)) {
            "The edited PDF is open, but its recovery record could not be saved. Export the PDF before leaving."
        }
        sourceReplacedByEdit = true
    }

    // Incremented on every loadDocument() so async work started for a
    // previous document (word extraction, a slow open) can tell that its
    // results no longer belong to the document now being edited.
    private var documentGeneration = 0

    // System clipboard & formatted text clipboard cache
    private var clipboardElement: EditorElement? = null
    var cachedClipboardText: String? = null
        private set
    var cachedClipboardFontSizePt: Float = 16f
        private set
    var cachedClipboardTextColor: Long = 0xFF000000
        private set
    var cachedClipboardIsBold: Boolean = false
        private set
    var cachedClipboardIsItalic: Boolean = false
        private set

    /**
     * Drops every piece of state that belongs to the previously open
     * document. In particular the detected-word cache is keyed only by page
     * index, so leaving it populated would let the next document reuse the
     * previous document's words (extraction is skipped for cached pages).
     */
    private fun clearPerDocumentState() {
        _detectedWords.value = emptyMap()
        _selectedWords.value = emptyList()
        wordRangeSelectionAnchor = null
        _selectedElementId.value = null
        _elements.value = emptyMap()
        _highlights.value = emptyMap()
        baselineHighlights = emptyMap()
        highlightsLoadFailed = false
        undoStack.clear()
        redoStack.clear()
        clipboardElement = null
        cachedClipboardText = null
        cachedClipboardFontSizePt = 16f
        cachedClipboardTextColor = 0xFF000000
        cachedClipboardIsBold = false
        cachedClipboardIsItalic = false
        sourceReplacedByEdit = false
        draftSuppressed = false
        lastExportedElements = null
        lastExportedHighlightIds = null
    }

    fun loadDocument(uri: Uri, documentName: String? = null) {
        // Clear synchronously, before the async open: stale state from the
        // previous document must never be shown against, or applied to, the
        // new one, including when the open goes on to fail.
        documentGeneration++
        val generation = documentGeneration
        sourceDocUri = uri
        openedDocumentUri = uri
        documentLoading = true
        clearPerDocumentState()
        _currentPage.value = 0
        _status.value = EditorUiStatus.Loading("Loading PDF for editing...")

        viewModelScope.launch {
            val recoveredFile = withContext(Dispatchers.IO) {
                EditorSourceRecoveryStore.load(context.filesDir, uri.toString())
            }
            // Recovery lookup may finish after a later document switch. Check
            // before publishing any state belonging to this older request.
            if (generation != documentGeneration) return@launch
            val activeUri = recoveredFile?.let {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
            } ?: uri
            sourceDocUri = activeUri
            sourceReplacedByEdit = recoveredFile != null
            val result = renderer.openDocument(activeUri)
            // A newer loadDocument() superseded this one while opening.
            if (generation != documentGeneration) return@launch
            when (result) {
                is PdfLoadResult.Success -> {
                    val info = result.documentInfo
                    _status.value = EditorUiStatus.Loaded(info.copy(title = documentName ?: info.title))
                    _currentPage.value = 0
                    val dims = renderer.getPageDimensions(0) ?: Pair(595, 842)
                    _pageDimensions.value = dims
                    // Restore the complete per-document draft while autosave is
                    // suppressed. Load source highlights first as the baseline;
                    // a version-2 draft then overlays its saved highlight state.
                    val restoredDraft = withContext(Dispatchers.IO) {
                        EditorDraftStore.loadSnapshot(
                            EditorDraftStore.draftFile(context.filesDir, uri.toString()),
                            uri.toString()
                        )
                    }
                    if (generation != documentGeneration) return@launch
                    _elements.value = restoredDraft?.elementsByPage ?: emptyMap()
                    // Clear again: a render/extraction that ran while the
                    // document was still opening must not seed the word cache.
                    _detectedWords.value = emptyMap()
                    val highlightsLoaded = loadHighlights(activeUri, generation)
                    if (generation != documentGeneration) return@launch
                    if (restoredDraft?.hasHighlightState == true) {
                        _highlights.value = EditorDraftStore.reconcileHighlightsWithBaseline(
                            restoredDraft.highlightsByPage,
                            baselineHighlights
                        )
                    }
                    documentLoading = false
                    undoStack.clear()
                    redoStack.clear()
                    if (!highlightsLoaded) {
                        _status.value = EditorUiStatus.Warning(
                            "Existing highlights in this PDF could not be read. " +
                                "Export is disabled for this document so they are not destroyed; " +
                                "reopen the document to try again."
                        )
                    }
                }
                is PdfLoadResult.PasswordRequired -> {
                    documentLoading = false
                    _status.value = EditorUiStatus.Error(result.message)
                }
                is PdfLoadResult.Corrupted -> {
                    documentLoading = false
                    _status.value = EditorUiStatus.Error(result.message)
                }
                is PdfLoadResult.Error -> {
                    documentLoading = false
                    _status.value = EditorUiStatus.Error(result.throwable.localizedMessage ?: "Failed to open PDF")
                }
            }
        }
    }

    suspend fun renderPageBitmap(pageIndex: Int, targetWidth: Int, targetHeight: Int): Bitmap? {
        val generation = documentGeneration
        val bmp = renderer.renderPage(pageIndex, targetWidth, targetHeight)
        if (bmp != null && !_detectedWords.value.containsKey(pageIndex)) {
            val (wPt, hPt) = _pageDimensions.value
            val extraction = PdfTextExtractionEngine.extractWordsFromPageDetailed(
                context = context,
                pageBitmap = bmp,
                pageIndex = pageIndex,
                pageWidthPt = wPt,
                pageHeightPt = hPt,
                sourceUri = sourceDocUri
            )
            // Discard words extracted for a document that has since been
            // replaced; caching them would leak them into the new document.
            if (generation == documentGeneration) {
                _detectedWords.update { it + (pageIndex to extraction.words) }
                // A parse/OCR failure must not look like a blank page.
                val failure = extraction.nativeParseError ?: extraction.ocrError
                if (extraction.words.isEmpty() && failure != null) {
                    _status.value = EditorUiStatus.Error(
                        "Text on this page could not be read: $failure"
                    )
                }
            }
        }
        return bmp
    }

    fun setPage(index: Int) {
        val total = renderer.getPageCount()
        if (index in 0 until total) {
            _currentPage.value = index
            val dims = renderer.getPageDimensions(index) ?: Pair(595, 842)
            _pageDimensions.value = dims
            _selectedElementId.value = null
            _selectedWords.value = emptyList()
            wordRangeSelectionAnchor = null
        }
    }

    fun setInteractionMode(mode: EditorInteractionMode) {
        _interactionMode.value = mode
        when (mode) {
            EditorInteractionMode.PAGE_NAV -> {
                _selectedElementId.value = null
                _selectedWords.value = emptyList()
                wordRangeSelectionAnchor = null
            }
            EditorInteractionMode.TEXT_EDIT -> {
                _activeTool.value = ActiveEditorTool.TEXT
            }
            EditorInteractionMode.IMAGE_EDIT -> {
                _activeTool.value = ActiveEditorTool.IMAGE
            }
            EditorInteractionMode.SHAPE_ANNOTATION -> {
                _activeTool.value = ActiveEditorTool.SHAPE
            }
            EditorInteractionMode.SELECT -> {
                _activeTool.value = ActiveEditorTool.SELECT
            }
        }
    }

    fun selectElement(elementId: String?) {
        _selectedElementId.value = elementId
        if (elementId != null) {
            _selectedWords.value = emptyList()
        }
    }

    fun setActiveTool(tool: ActiveEditorTool) {
        _activeTool.value = tool
        when (tool) {
            ActiveEditorTool.SELECT -> _interactionMode.value = EditorInteractionMode.SELECT
            ActiveEditorTool.TEXT -> _interactionMode.value = EditorInteractionMode.TEXT_EDIT
            ActiveEditorTool.IMAGE -> _interactionMode.value = EditorInteractionMode.IMAGE_EDIT
            ActiveEditorTool.SHAPE, ActiveEditorTool.PEN, ActiveEditorTool.HIGHLIGHTER, ActiveEditorTool.SIGNATURE ->
                _interactionMode.value = EditorInteractionMode.SHAPE_ANNOTATION
        }
        if (tool != ActiveEditorTool.SELECT) {
            _selectedElementId.value = null
            _selectedWords.value = emptyList()
            wordRangeSelectionAnchor = null
        }
    }

    // --- PDF Text Hit-Testing, Selection & Contextual Operations ---

    fun onTapAtPoint(touchPtX: Float, touchPtY: Float): DetectedPdfWord? {
        val page = _currentPage.value
        val words = _detectedWords.value[page].orEmpty()
        val hitWord = PdfTextExtractionEngine.findWordAt(touchPtX, touchPtY, words)
        if (hitWord != null) {
            val anchor = wordRangeSelectionAnchor
            if (anchor != null && anchor.pageIndex == page) {
                // Complete a long-press + tap range selection in document reading order.
                _selectedWords.value = PdfTextExtractionEngine.getWordsInRange(anchor, hitWord, words)
                wordRangeSelectionAnchor = null
            } else {
                _selectedWords.value = listOf(hitWord)
            }
            _selectedElementId.value = null // Deselect overlay elements
        } else {
            wordRangeSelectionAnchor = null
            _selectedWords.value = emptyList()
            _selectedElementId.value = null
        }
        return hitWord
    }

    /**
     * Tap-to-edit entry point: selects the whole paragraph/line block around
     * the tapped word (see PdfTextExtractionEngine.groupWordsIntoParagraphs)
     * so the inline editor opens with the full block text and the edit can
     * reflow inside the block. Returns null (and clears the selection) when
     * no detected word is hit. Long-press + tap still selects a word range
     * for precise edits, highlights and redaction.
     */
    fun selectParagraphAtPoint(touchPtX: Float, touchPtY: Float): DetectedPdfParagraph? {
        val page = _currentPage.value
        val words = _detectedWords.value[page].orEmpty()
        val paragraph = PdfTextExtractionEngine.findParagraphAt(touchPtX, touchPtY, words)
        wordRangeSelectionAnchor = null
        _selectedWords.value = paragraph?.words.orEmpty()
        _selectedElementId.value = null
        return paragraph
    }

    /** True after a long-press anchored a word-range selection awaiting its end tap. */
    fun hasPendingWordRangeSelection(): Boolean = wordRangeSelectionAnchor != null

    fun onLongPressAtPoint(touchPtX: Float, touchPtY: Float) {
        val page = _currentPage.value
        val hitWord = PdfTextExtractionEngine.findWordAt(
            touchPtX, touchPtY, _detectedWords.value[page].orEmpty()
        )
        wordRangeSelectionAnchor = hitWord
        _selectedWords.value = hitWord?.let(::listOf).orEmpty()
        _selectedElementId.value = null
    }

    fun expandSelectionToWord(targetWord: DetectedPdfWord) {
        val current = _selectedWords.value
        if (current.isEmpty()) {
            _selectedWords.value = listOf(targetWord)
            return
        }
        val startWord = current.first()
        val page = _currentPage.value
        val words = _detectedWords.value[page].orEmpty()
        _selectedWords.value = PdfTextExtractionEngine.getWordsInRange(startWord, targetWord, words)
    }

    fun selectAllWordsOnCurrentPage() {
        wordRangeSelectionAnchor = null
        val page = _currentPage.value
        val words = _detectedWords.value[page].orEmpty()
        _selectedWords.value = words
        _selectedElementId.value = null
    }

    fun clearWordSelection() {
        wordRangeSelectionAnchor = null
        _selectedWords.value = emptyList()
    }

    fun copySelectedWords(context: Context): String {
        val words = _selectedWords.value
        val text = words.joinToString(" ") { it.text }
        if (text.isNotBlank()) {
            cachedClipboardText = text
            if (words.isNotEmpty()) {
                cachedClipboardFontSizePt = words.first().fontSizePt
                cachedClipboardTextColor = words.first().textColor
                cachedClipboardIsBold = words.first().isBold
            }
            // Put on system clipboard
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Copied PDF Text", text)
            clipboard.setPrimaryClip(clip)
        }
        return text
    }

    fun cutSelectedWords(context: Context): String {
        val copied = copySelectedWords(context)
        deleteSelectedWords()
        return copied
    }

    /**
     * Removes selected native text from its content stream, or reconstructs the affected
     * page region for scanned OCR text while preserving all unselected PDF pages.
     */
    fun deleteSelectedWords() {
        val words = _selectedWords.value
        if (words.isEmpty()) return
        val source = sourceDocUri ?: run {
            _status.value = EditorUiStatus.Error("Open a PDF before deleting selected content.")
            return
        }
        val hasOcr = words.any { it.isOcr }
        val hasNative = words.any { !it.isOcr }
        if (hasOcr && hasNative) {
            _status.value = EditorUiStatus.Error("Select native PDF text or scanned OCR text separately.")
            return
        }
        val page = _currentPage.value
        val bounds = RectF(
            words.minOf { it.bounds.left },
            words.minOf { it.bounds.top },
            words.maxOf { it.bounds.right },
            words.maxOf { it.bounds.bottom }
        )
        if (bounds.width() <= 0f || bounds.height() <= 0f) {
            _status.value = EditorUiStatus.Error("The selected text has invalid page coordinates.")
            return
        }
        val oldText = words.joinToString(" ") { it.text }.trim()
        if (oldText.isBlank()) {
            _status.value = EditorUiStatus.Error("No readable PDF text was selected.")
            return
        }
        _status.value = EditorUiStatus.Exporting(
            if (hasOcr) "Removing scanned text and reconstructing its local background…"
            else "Removing selected native PDF text without covering the page…"
        )
        viewModelScope.launch {
            var stagedOverlayPdf: File? = null
            var hiddenTextWarning: String? = null
            try {
                requireHighlightsLoaded()
                val removed = removedHighlights()
                val deletionSource = if (_elements.value.isNotEmpty() ||
                    _highlights.value.isNotEmpty() || removed.isNotEmpty()
                ) {
                    stagedOverlayPdf = overlayExportEngine.export(
                        sourceUri = source,
                        elementsByPage = _elements.value,
                        outputFileName = "Pre_Delete_${System.currentTimeMillis()}.pdf",
                        highlightsByPage = _highlights.value,
                        removedHighlightsByPage = removed
                    )
                    Uri.fromFile(stagedOverlayPdf)
                } else source

                val deletedFile = if (hasOcr) {
                    // OCR text is part of the page image. Reconstruct the local background
                    // instead of painting the default opaque black redaction rectangle.
                    // One box per selected line segment: a single union rectangle
                    // would erase unselected text between the first/last lines.
                    val redactionBoxes = PdfTextExtractionEngine.selectionRedactionBoxes(words)
                    require(redactionBoxes.isNotEmpty()) {
                        "The selected text has invalid page coordinates."
                    }
                    val result = secureRedactionEngine.redactWithReport(
                        sourceUri = deletionSource,
                        redactionsByPage = mapOf(page to redactionBoxes),
                        outputFileName = "Delete_Scanned_Text_${System.currentTimeMillis()}.pdf",
                        fillColor = null
                    )
                    hiddenTextWarning = hiddenTextWarningMessage(result.hiddenTextWarningPages)
                    result.file
                } else {
                    // Native text is removed from the PDF content stream. This preserves
                    // the original page artwork/background and avoids any cover rectangle.
                    nativeTextEditEngine.replaceText(
                        sourceUri = deletionSource,
                        pageIndex = page,
                        oldText = oldText,
                        newText = "",
                        outputFileName = "Delete_Native_Text_${System.currentTimeMillis()}.pdf",
                        selectionBounds = bounds
                    )
                }

                val deletedUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    deletedFile
                )
                when (val loaded = renderer.openDocument(deletedUri)) {
                    is PdfLoadResult.Success -> {
                        sourceDocUri = deletedUri
                        onSourceReplacedByEdit(deletedFile)
                        _elements.value = emptyMap()
                        val highlightsLoaded = loadHighlights(deletedUri)
                        _detectedWords.value = emptyMap()
                        _selectedWords.value = emptyList()
                        _selectedElementId.value = null
                        undoStack.clear()
                        redoStack.clear()
                        _currentPage.value = page.coerceIn(0, loaded.documentInfo.pageCount - 1)
                        _pageDimensions.value = renderer.getPageDimensions(_currentPage.value) ?: Pair(595, 842)
                        _status.value = EditorUiStatus.Loaded(loaded.documentInfo)
                        val warning = listOfNotNull(
                            hiddenTextWarning,
                            if (!highlightsLoaded) {
                                "Existing highlights in the edited PDF could not be read; " +
                                    "export is disabled so they are not destroyed."
                            } else null
                        ).joinToString("\n\n")
                        if (warning.isNotEmpty()) {
                            _status.value = EditorUiStatus.Warning(warning)
                        }
                    }
                    is PdfLoadResult.PasswordRequired -> _status.value = EditorUiStatus.Error(loaded.message)
                    is PdfLoadResult.Corrupted -> _status.value = EditorUiStatus.Error(loaded.message)
                    is PdfLoadResult.Error -> _status.value = EditorUiStatus.Error(
                        loaded.throwable.localizedMessage ?: "Could not reopen the deleted PDF."
                    )
                }
            } catch (error: Exception) {
                _status.value = EditorUiStatus.Error(error.localizedMessage ?: "PDF text deletion failed.")
            } finally {
                stagedOverlayPdf?.delete()
            }
        }
    }

    /**
     * Replaces the selected text inside the source PDF content stream.
     *
     * Unlike an overlay-only edit, the original text operand is rewritten using the
     * active PDF font's encoding/ToUnicode map. The engine preserves the original
     * font, size, color, text matrix and position, and rejects ambiguous or unsupported
     * content rather than silently drawing a white patch over the old searchable text.
     */
    fun replaceSelectedWords(
        newText: String,
        fontSizePt: Float,
        textColor: Long,
        backgroundColor: Long? = null,
        isBold: Boolean = false,
        isItalic: Boolean = false,
        isUnderline: Boolean = false,
        textAlign: String = "LEFT",
        onComplete: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        val words = _selectedWords.value
        val containsOcrText = words.any { it.isOcr }
        val containsNativeText = words.any { !it.isOcr }
        if (containsOcrText && containsNativeText) {
            val message = "Select native PDF text or scanned OCR text separately."
            _status.value = EditorUiStatus.Error(message)
            onComplete(false, message)
            return
        }
        val isOcrSelection = containsOcrText
        if (words.isEmpty()) {
            val message = "Select existing PDF text before editing it."
            _status.value = EditorUiStatus.Error(message)
            onComplete(false, message)
            return
        }
        // Empty text is an intentional delete operation: native text is removed
        // from the content stream, scanned/OCR text is removed by the same
        // per-line background reconstruction used for replacement, just with
        // no replacement overlay drawn afterwards.
        val source = sourceDocUri
        if (source == null) {
            val message = "The source PDF is not available for text editing."
            _status.value = EditorUiStatus.Error(message)
            onComplete(false, message)
            return
        }
        val page = _currentPage.value
        val selectionBounds = RectF(
            words.minOf { it.bounds.left },
            words.minOf { it.bounds.top },
            words.maxOf { it.bounds.right },
            words.maxOf { it.bounds.bottom }
        )
        val oldText = words.joinToString(" ") { it.text }.trim()
        if (oldText.isBlank()) {
            val message = "No readable PDF text was selected."
            _status.value = EditorUiStatus.Error(message)
            onComplete(false, message)
            return
        }
        // Native edits send only the changed span (see minimalParagraphEdit);
        // an unchanged paragraph is a successful no-op, not an export.
        val nativeEdit = if (isOcrSelection) null else minimalParagraphEdit(oldText, newText)
        if (!isOcrSelection && (nativeEdit == null || nativeEdit.oldSpan.isBlank())) {
            onComplete(true, null)
            return
        }

        _status.value = EditorUiStatus.Exporting(
            if (isOcrSelection) "Replacing scanned-page text and flattening PDF pages…" else "Replacing the original PDF text…"
        )
        viewModelScope.launch {
            var flattenedSource: File? = null
            var hiddenTextWarning: String? = null
            try {
                val editedFile = if (isOcrSelection) run {
                    val selectedBounds = RectF(
                        words.minOf { it.bounds.left },
                        words.minOf { it.bounds.top },
                        words.maxOf { it.bounds.right },
                        words.maxOf { it.bounds.bottom }
                    )
                    require(selectedBounds.width() > 0f && selectedBounds.height() > 0f) {
                        "The OCR selection has invalid page coordinates."
                    }
                    // Redact per selected line segment, not the union box, so
                    // unselected text between lines is preserved. The union
                    // bounds are still used below to place the replacement.
                    val redactionBoxes = PdfTextExtractionEngine.selectionRedactionBoxes(words)
                    require(redactionBoxes.isNotEmpty()) {
                        "The OCR selection has invalid page coordinates."
                    }
                    val redaction = secureRedactionEngine.redactWithReport(
                        sourceUri = source,
                        redactionsByPage = mapOf(page to redactionBoxes),
                        outputFileName = "Scanned_Text_Base_${System.currentTimeMillis()}.pdf",
                        fillColor = null
                    )
                    hiddenTextWarning = hiddenTextWarningMessage(redaction.hiddenTextWarningPages)
                    val flattened = redaction.file
                    flattenedSource = flattened
                    if (newText.isEmpty()) {
                        // Delete-only: the redacted/flattened page is the result.
                        flattenedSource = null
                        return@run flattened
                    }
                    // Reflow inside the original block: keep the block width so
                    // added text wraps onto new lines (shaped by StaticLayout
                    // for Bengali/Arabic, font metrics for Latin) instead of
                    // stretching one line across the page, and size the box
                    // for the wrapped height so lines are not clipped.
                    val replacementWidth = selectedBounds.width()
                        .coerceAtLeast(fontSizePt * 4f)
                        .coerceAtMost(
                            (_pageDimensions.value.first - selectedBounds.left)
                                .coerceAtLeast(selectedBounds.width())
                        )
                    val replacementHeight = maxOf(
                        selectedBounds.height(),
                        estimateWrappedTextHeightPt(newText, replacementWidth, fontSizePt)
                    ).coerceAtMost(
                        (_pageDimensions.value.second - selectedBounds.top)
                            .coerceAtLeast(selectedBounds.height())
                    )
                    overlayExportEngine.export(
                        sourceUri = Uri.fromFile(flattened),
                        elementsByPage = mapOf(
                            page to listOf(
                                TextElement(
                                    pageIndex = page,
                                    x = selectedBounds.left,
                                    y = selectedBounds.top,
                                    width = replacementWidth,
                                    height = replacementHeight,
                                    text = newText,
                                    fontSizePt = fontSizePt.coerceAtLeast(1f),
                                    textColor = textColor,
                                    isBold = isBold,
                                    isItalic = isItalic,
                                    isUnderline = isUnderline,
                                    backgroundColor = null,
                                    textAlign = textAlign
                                )
                            )
                        ),
                        outputFileName = "Scanned_Text_Replacement_${System.currentTimeMillis()}.pdf"
                    )
                } else {
                    // Send only the changed span: the engine splices it into
                    // the original paragraph (preserving unchanged runs'
                    // formatting) and reflows the block. Matching the whole
                    // edited paragraph against the PDF's internal text is
                    // fragile (spacing/hyphenation/ligatures differ).
                    val edit = nativeEdit!!
                    // Precise bounds for the changed span when the selection
                    // words line up with the paragraph text, so repeated
                    // words elsewhere in the block are not edited by mistake.
                    val spanWords = words.drop(edit.oldSpanWordStart)
                        .take(edit.oldSpanWordCount)
                    val spanBounds = if (spanWords.size == edit.oldSpanWordCount &&
                        spanWords.isNotEmpty()
                    ) {
                        RectF(
                            spanWords.minOf { it.bounds.left },
                            spanWords.minOf { it.bounds.top },
                            spanWords.maxOf { it.bounds.right },
                            spanWords.maxOf { it.bounds.bottom }
                        )
                    } else selectionBounds
                    nativeTextEditEngine.replaceText(
                        sourceUri = source,
                        pageIndex = page,
                        oldText = edit.oldSpan,
                        newText = edit.newSpan,
                        outputFileName = "Native_Text_Edit_${System.currentTimeMillis()}.pdf",
                        selectionBounds = spanBounds
                    )
                }
                val editedUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    editedFile
                )
                when (val loaded = renderer.openDocument(editedUri)) {
                    is PdfLoadResult.Success -> {
                        sourceDocUri = editedUri
                        onSourceReplacedByEdit(editedFile)
                        // The source file changed; editor highlights are now the
                        // baseline so a later export does not delete highlights
                        // from the new source based on the old file's baseline.
                        baselineHighlights = _highlights.value
                        _detectedWords.value = emptyMap()
                        _selectedWords.value = emptyList()
                        _selectedElementId.value = null
                        _currentPage.value = page.coerceIn(0, loaded.documentInfo.pageCount - 1)
                        _pageDimensions.value =
                            renderer.getPageDimensions(_currentPage.value) ?: Pair(595, 842)
                        _status.value = EditorUiStatus.Loaded(loaded.documentInfo)
                        hiddenTextWarning?.let { _status.value = EditorUiStatus.Warning(it) }
                        onComplete(true, null)
                    }
                    is PdfLoadResult.PasswordRequired -> {
                        _status.value = EditorUiStatus.Error(loaded.message)
                        onComplete(false, loaded.message)
                    }
                    is PdfLoadResult.Corrupted -> {
                        _status.value = EditorUiStatus.Error(loaded.message)
                        onComplete(false, loaded.message)
                    }
                    is PdfLoadResult.Error -> {
                        val message = loaded.throwable.localizedMessage ?: "Could not reopen the edited PDF."
                        _status.value = EditorUiStatus.Error(message)
                        onComplete(false, message)
                    }
                }
            } catch (error: Exception) {
                val message = error.localizedMessage ?: "PDF text replacement failed."
                _status.value = EditorUiStatus.Error(message)
                onComplete(false, message)
            } finally {
                flattenedSource?.delete()
            }
        }
    }

    fun pasteTextAtPosition(
        x: Float,
        y: Float,
        systemText: String? = null
    ) {
        val textToPaste = systemText ?: cachedClipboardText ?: "Pasted Text"
        val page = _currentPage.value
        val approxW = (textToPaste.length * cachedClipboardFontSizePt * 0.65f).coerceIn(80f, 350f)

        val newTextElem = TextElement(
            pageIndex = page,
            x = x,
            y = y,
            width = approxW,
            height = cachedClipboardFontSizePt + 12f,
            text = textToPaste,
            fontSizePt = cachedClipboardFontSizePt,
            textColor = cachedClipboardTextColor,
            isBold = cachedClipboardIsBold,
            isItalic = cachedClipboardIsItalic,
            backgroundColor = null
        )
        addElement(newTextElem)
    }

    // --- Object Movement, Resizing & Mutation ---

    private fun pushUndo() {
        undoStack.push(EditorSnapshot(_elements.value, _highlights.value))
        redoStack.clear()
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun undo() {
        if (canUndo()) {
            redoStack.push(EditorSnapshot(_elements.value, _highlights.value))
            val previous = undoStack.pop()
            _elements.value = previous.elements
            _highlights.value = previous.highlights
            _selectedElementId.value = null
        }
    }

    fun redo() {
        if (canRedo()) {
            undoStack.push(EditorSnapshot(_elements.value, _highlights.value))
            val next = redoStack.pop()
            _elements.value = next.elements
            _highlights.value = next.highlights
        }
    }

    fun applyHighlightToSelection(color: Long) {
        val words = _selectedWords.value
        if (words.isEmpty()) return
        val page = _currentPage.value
        val rects = words.filter { it.pageIndex == page }.mapNotNull { word ->
            val b = word.bounds
            if (b.width() <= 0f || b.height() <= 0f) null
            else PdfHighlightRect(b.left, b.top, b.right, b.bottom)
        }
        if (rects.isEmpty()) return
        pushUndo()
        val retained = _highlights.value[page].orEmpty().filterNot { existing ->
            existing.bounds.any { old -> rects.any { selected ->
                old.left < selected.right && old.right > selected.left &&
                    old.top < selected.bottom && old.bottom > selected.top
            } }
        }
        _highlights.update { it + (page to (retained + PdfTextHighlight(pageIndex = page, bounds = rects, color = color))) }
        wordRangeSelectionAnchor = null
        _selectedWords.value = emptyList()
    }

    fun removeHighlightFromSelection() {
        val words = _selectedWords.value
        if (words.isEmpty()) return
        val page = _currentPage.value
        val selected = words.map { it.bounds }
        val current = _highlights.value[page].orEmpty()
        val retained = current.filterNot { highlight ->
            highlight.bounds.any { old -> selected.any { b ->
                old.left < b.right && old.right > b.left && old.top < b.bottom && old.bottom > b.top
            } }
        }
        if (retained.size == current.size) return
        pushUndo()
        _highlights.update { if (retained.isEmpty()) it - page else it + (page to retained) }
        wordRangeSelectionAnchor = null
        _selectedWords.value = emptyList()
    }

    fun addElement(element: EditorElement) {
        pushUndo()
        val page = element.pageIndex
        _elements.update { map ->
            val pageList = map[page].orEmpty() + element
            map + (page to pageList)
        }
        _selectedElementId.value = element.id
        _activeTool.value = ActiveEditorTool.SELECT
    }

    fun beginElementTransform() {
        pushUndo()
    }

    fun updateElementPosition(elementId: String, newX: Float, newY: Float) {
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId) elem.copyWithPosition(newX, newY) else elem
            }
            map + (page to pageList)
        }
    }

    fun updateElementSize(elementId: String, newWidth: Float, newHeight: Float) {
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId) elem.copyWithSize(newWidth.coerceAtLeast(20f), newHeight.coerceAtLeast(20f)) else elem
            }
            map + (page to pageList)
        }
    }

    fun updateElementRotation(elementId: String, degrees: Float) {
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId) elem.copyWithRotation(degrees) else elem
            }
            map + (page to pageList)
        }
    }

    fun updateTextElement(
        elementId: String,
        newText: String,
        fontSizePt: Float,
        textColor: Long,
        isBold: Boolean,
        isItalic: Boolean,
        isUnderline: Boolean = false,
        backgroundColor: Long? = null,
        textAlign: String = "LEFT"
    ) {
        pushUndo()
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId && elem is TextElement) {
                    elem.copy(
                        text = newText,
                        fontSizePt = fontSizePt,
                        textColor = textColor,
                        backgroundColor = backgroundColor,
                        isBold = isBold,
                        isItalic = isItalic,
                        isUnderline = isUnderline,
                        textAlign = textAlign
                    )
                } else elem
            }
            map + (page to pageList)
        }
    }

    fun copyElement(elementId: String) {
        val page = _currentPage.value
        clipboardElement = _elements.value[page]?.find { it.id == elementId }
        if (clipboardElement is TextElement) {
            val t = clipboardElement as TextElement
            cachedClipboardText = t.text
            cachedClipboardFontSizePt = t.fontSizePt
            cachedClipboardTextColor = t.textColor
            cachedClipboardIsBold = t.isBold
            cachedClipboardIsItalic = t.isItalic
            // System clipboard
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Copied Element", t.text))
        }
    }

    fun hasClipboard(): Boolean = clipboardElement != null || cachedClipboardText != null

    fun pasteElementAt(x: Float = 60f, y: Float = 100f) {
        val target = clipboardElement
        if (target != null) {
            val page = _currentPage.value
            val pasted = when (target) {
                is TextElement -> target.copy(id = UUID.randomUUID().toString(), pageIndex = page, x = x, y = y)
                is ShapeElement -> target.copy(id = UUID.randomUUID().toString(), pageIndex = page, x = x, y = y)
                is SignatureElement -> target.copy(id = UUID.randomUUID().toString(), pageIndex = page, x = x, y = y)
                is ImageElement -> target.copy(id = UUID.randomUUID().toString(), pageIndex = page, x = x, y = y)
            }
            addElement(pasted)
        } else if (cachedClipboardText != null) {
            pasteTextAtPosition(x, y)
        }
    }

    fun duplicateElement(elementId: String) {
        val page = _currentPage.value
        val target = _elements.value[page]?.find { it.id == elementId } ?: return
        pushUndo()
        val duplicated = when (target) {
            is TextElement -> target.copy(id = UUID.randomUUID().toString(), x = target.x + 20f, y = target.y + 20f)
            is ShapeElement -> target.copy(id = UUID.randomUUID().toString(), x = target.x + 20f, y = target.y + 20f)
            is SignatureElement -> target.copy(id = UUID.randomUUID().toString(), x = target.x + 20f, y = target.y + 20f)
            is ImageElement -> target.copy(id = UUID.randomUUID().toString(), x = target.x + 20f, y = target.y + 20f)
        }
        addElement(duplicated)
    }

    fun deleteSelectedElement() {
        val id = _selectedElementId.value ?: return
        val page = _currentPage.value
        pushUndo()
        _elements.update { map ->
            val pageList = map[page].orEmpty().filterNot { it.id == id }
            map + (page to pageList)
        }
        _selectedElementId.value = null
    }

    fun bringForward(elementId: String) {
        pushUndo()
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId) elem.copyWithPosition(elem.x, elem.y).let {
                    when (it) {
                        is TextElement -> it.copy(zIndex = it.zIndex + 1)
                        is ShapeElement -> it.copy(zIndex = it.zIndex + 1)
                        is ImageElement -> it.copy(zIndex = it.zIndex + 1)
                        is SignatureElement -> it.copy(zIndex = it.zIndex + 1)
                    }
                } else elem
            }
            map + (page to pageList)
        }
    }

    fun sendBackward(elementId: String) {
        pushUndo()
        val page = _currentPage.value
        _elements.update { map ->
            val pageList = map[page].orEmpty().map { elem ->
                if (elem.id == elementId) elem.copyWithPosition(elem.x, elem.y).let {
                    when (it) {
                        is TextElement -> it.copy(zIndex = (it.zIndex - 1).coerceAtLeast(0))
                        is ShapeElement -> it.copy(zIndex = (it.zIndex - 1).coerceAtLeast(0))
                        is ImageElement -> it.copy(zIndex = (it.zIndex - 1).coerceAtLeast(0))
                        is SignatureElement -> it.copy(zIndex = (it.zIndex - 1).coerceAtLeast(0))
                    }
                } else elem
            }
            map + (page to pageList)
        }
    }

    // --- Native PDF page operations (PDFBox; preserves PDF page objects) ---

    private fun applyPageOperation(
        progress: String,
        outputName: String,
        operation: suspend (Uri, String) -> File,
        pageAfter: Int = _currentPage.value,
        remapElements: (Map<Int, List<EditorElement>>) -> Map<Int, List<EditorElement>> = { it }
    ) {
        val source = sourceDocUri ?: return
        _status.value = EditorUiStatus.Exporting(progress)
        viewModelScope.launch {
            try {
                val output = operation(source, outputName)
                val outputUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    output
                )
                when (val loaded = renderer.openDocument(outputUri)) {
                    is PdfLoadResult.Success -> {
                        sourceDocUri = outputUri
                        onSourceReplacedByEdit(output)
                        // Keep editor overlays and remap their page indexes when page structure changes.
                        _elements.value = remapElements(_elements.value)
                            .filterKeys { it in 0 until loaded.documentInfo.pageCount }
                        // Source file changed (page structure remapped). Treat current
                        // editor highlights as the baseline; export merges them and
                        // preserves highlights already in the new source instead of
                        // deleting based on the old file's page indexes.
                        baselineHighlights = _highlights.value
                        _detectedWords.value = emptyMap()
                        _selectedWords.value = emptyList()
                        _selectedElementId.value = null
                        _currentPage.value = pageAfter.coerceIn(0, loaded.documentInfo.pageCount - 1)
                        _pageDimensions.value = renderer.getPageDimensions(_currentPage.value) ?: Pair(595, 842)
                        _status.value = EditorUiStatus.Loaded(loaded.documentInfo)
                    }
                    is PdfLoadResult.PasswordRequired -> _status.value = EditorUiStatus.Error(loaded.message)
                    is PdfLoadResult.Corrupted -> _status.value = EditorUiStatus.Error(loaded.message)
                    is PdfLoadResult.Error -> _status.value = EditorUiStatus.Error(
                        loaded.throwable.localizedMessage ?: "Could not reopen edited PDF"
                    )
                }
            } catch (error: Exception) {
                _status.value = EditorUiStatus.Error(error.localizedMessage ?: "PDF page operation failed")
            }
        }
    }

    fun deleteSelectedPages(pageIndices: List<Int>) {
        val selected = pageIndices.toSortedSet()
        if (selected.isEmpty()) {
            _status.value = EditorUiStatus.Error("Select at least one page.")
            return
        }
        val count = renderer.getPageCount()
        if (selected.any { it !in 0 until count } || selected.size >= count) {
            _status.value = EditorUiStatus.Error("Select valid pages. A PDF must keep at least one page.")
            return
        }
        val firstRemaining = (0 until count).firstOrNull { it !in selected } ?: 0
        applyPageOperation(
            "Deleting " + selected.size + " pages…", "Pages_Delete_" + System.currentTimeMillis() + ".pdf",
            { uri, name -> pageEngine.deletePages(uri, selected, name) },
            (firstRemaining - selected.count { it < firstRemaining }).coerceAtLeast(0),
            { elements -> elements.mapNotNull { (oldIndex, items) ->
                if (oldIndex in selected) null
                else (oldIndex - selected.count { it < oldIndex }) to items
            }.toMap() }
        )
    }

    fun extractSelectedPages(pageIndices: List<Int>) {
        val selected = pageIndices.distinct().sorted()
        if (selected.isEmpty()) {
            _status.value = EditorUiStatus.Error("Select at least one page.")
            return
        }
        val count = renderer.getPageCount()
        if (selected.any { it !in 0 until count }) {
            _status.value = EditorUiStatus.Error("One or more selected pages are outside the document.")
            return
        }
        val newIndexByOld = selected.withIndex().associate { (newIndex, oldIndex) -> oldIndex to newIndex }
        applyPageOperation(
            "Extracting " + selected.size + " pages…", "Pages_Extract_" + System.currentTimeMillis() + ".pdf",
            { uri, name -> pageEngine.extractPages(uri, selected, name) },
            0,
            { elements -> elements.mapNotNull { (oldIndex, items) ->
                newIndexByOld[oldIndex]?.let { it to items }
            }.toMap() }
        )
    }

    fun deleteCurrentPage() {
        val page = _currentPage.value
        applyPageOperation(
            "Deleting page…", "Page_Delete_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.deletePages(uri, setOf(page), name) },
            (page - 1).coerceAtLeast(0),
            { elements -> elements.mapNotNull { (index, items) ->
                when {
                    index == page -> null
                    index > page -> (index - 1) to items
                    else -> index to items
                }
            }.toMap() }
        )
    }

    fun insertBlankPageAfterCurrent() {
        val page = _currentPage.value
        applyPageOperation(
            "Inserting blank page…", "Page_Insert_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.insertBlankPage(uri, page + 1, name) },
            page + 1,
            { elements -> elements.map { (index, items) ->
                (if (index >= page + 1) index + 1 else index) to items
            }.toMap() }
        )
    }

    fun duplicateCurrentPage() {
        val page = _currentPage.value
        applyPageOperation(
            "Duplicating page…", "Page_Duplicate_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.duplicatePage(uri, page, name) },
            page + 1,
            { elements ->
                val remapped = mutableMapOf<Int, List<EditorElement>>()
                elements.forEach { (index, items) ->
                    remapped[if (index > page) index + 1 else index] = items
                }
                elements[page]?.let { remapped[page + 1] = it }
                remapped
            }
        )
    }

    fun moveCurrentPageBy(delta: Int) {
        if (delta == 0) return
        val page = _currentPage.value
        val count = renderer.getPageCount()
        val target = (page + delta).coerceIn(0, count - 1)
        if (target == page) return
        val order = (0 until count).toMutableList().apply {
            val moved = removeAt(page)
            add(target, moved)
        }
        val newIndexByOld = order.withIndex().associate { (newIndex, oldIndex) -> oldIndex to newIndex }
        applyPageOperation(
            "Reordering pages…", "Page_Reorder_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.reorderPages(uri, order, name) },
            target,
            { elements -> elements.mapNotNull { (oldIndex, items) ->
                newIndexByOld[oldIndex]?.let { it to items }
            }.toMap() }
        )
    }

    fun rotateCurrentPage() {
        val page = _currentPage.value
        val (_, oldPageHeight) = _pageDimensions.value
        applyPageOperation(
            "Rotating page…", "Page_Rotate_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.rotatePages(uri, setOf(page), 90, name) },
            page,
            { elements ->
                elements.mapValues { (index, items) ->
                    if (index != page) items else items.map { element ->
                        element
                            .copyWithPosition(
                                oldPageHeight - element.y - element.height,
                                element.x
                            )
                            .copyWithSize(element.height, element.width)
                            .copyWithRotation(element.rotationDegrees + 90f)
                    }
                }
            }
        )
    }

    fun extractCurrentPage() {
        val page = _currentPage.value
        applyPageOperation(
            "Extracting current page…", "Page_Extract_${System.currentTimeMillis()}.pdf",
            { uri, name -> pageEngine.extractPages(uri, listOf(page), name) },
            0,
            { elements -> elements[page]?.let { mapOf(0 to it) }.orEmpty() }
        )
    }

    fun mergePdfDocuments(uris: List<Uri>) {
        if (uris.size < 2) {
            _status.value = EditorUiStatus.Error("Select at least two PDF files to merge.")
            return
        }
        applyPageOperation(
            "Merging PDF files…", "Merged_Document_${System.currentTimeMillis()}.pdf",
            { _, name -> pageEngine.mergePdfs(uris, name) },
            0
        )
    }

    // --- Export & Save ---

    fun exportEditedPdf(outputName: String, onSuccess: (File) -> Unit) {
        val uri = sourceDocUri ?: return
        val total = renderer.getPageCount()
        _status.value = EditorUiStatus.Exporting("Compiling document edits into new PDF...")

        viewModelScope.launch {
            try {
                requireHighlightsLoaded()
                val exportedFile = overlayExportEngine.export(
                    sourceUri = uri,
                    elementsByPage = _elements.value,
                    outputFileName = outputName,
                    highlightsByPage = _highlights.value,
                    removedHighlightsByPage = removedHighlights()
                )
                EditorDraftStore.clear(draftFile)
                openedDocumentUri?.let { EditorSourceRecoveryStore.clear(context.filesDir, it.toString()) }
                sourceReplacedByEdit = false
                lastExportedElements = _elements.value
                baselineHighlights = _highlights.value
                lastExportedHighlightIds =
                    _highlights.value.values.flatten().map { it.id }.toSet()
                _status.value = EditorUiStatus.ExportSuccess(exportedFile)
                onSuccess(exportedFile)
            } catch (e: Exception) {
                _status.value = EditorUiStatus.Error(e.localizedMessage ?: "Failed to export PDF")
            }
        }
    }

    fun resetExportStatus() {
        val current = _status.value
        if (current is EditorUiStatus.ExportSuccess || current is EditorUiStatus.Error ||
            current is EditorUiStatus.Warning) {
            val total = renderer.getPageCount()
            _status.value = EditorUiStatus.Loaded(
                PdfDocumentInfo(
                    uri = sourceDocUri ?: Uri.EMPTY,
                    title = sourceDocUri?.lastPathSegment ?: "Document",
                    pageCount = total,
                    fileSize = 0L
                )
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        renderer.close()
    }
}

class PdfEditorViewModelFactory(
    private val context: Context
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return PdfEditorViewModel(context) as T
    }
}
