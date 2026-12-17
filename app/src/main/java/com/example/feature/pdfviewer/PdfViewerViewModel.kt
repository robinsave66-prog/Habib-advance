package com.example.feature.pdfviewer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.preferences.PdfFitMode
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.DocumentRepository
import com.example.engine.core.IPdfRenderer
import com.example.engine.core.PdfDocumentInfo
import com.example.engine.core.PdfLoadResult
import com.example.engine.editor.PdfTextExtractionEngine
import com.example.engine.renderer.AndroidNativePdfRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SearchMatch(
    val pageNumber: Int,
    val snippet: String
)

sealed interface ViewerUiState {
    data object Loading : ViewerUiState
    data class Loaded(
        val documentInfo: PdfDocumentInfo,
        val currentPage: Int = 1,
        val totalPages: Int,
        val fitMode: PdfFitMode = PdfFitMode.FIT_WIDTH,
        val zoomScale: Float = 1.0f,
        val searchQuery: String = "",
        val searchMatches: List<SearchMatch> = emptyList(),
        val currentMatchIndex: Int = -1,
        val isSearching: Boolean = false,
        val searchError: String? = null
    ) : ViewerUiState
    data class PasswordProtected(val message: String) : ViewerUiState
    data class Error(val message: String) : ViewerUiState
}

class PdfViewerViewModel(
    private val context: Context,
    private val documentRepository: DocumentRepository,
    private val preferencesRepository: PreferencesRepository
) : ViewModel() {

    private val renderer: IPdfRenderer = AndroidNativePdfRenderer(context)

    private val _uiState = MutableStateFlow<ViewerUiState>(ViewerUiState.Loading)
    val uiState: StateFlow<ViewerUiState> = _uiState.asStateFlow()

    private var currentDocumentUri: Uri? = null

    /** Incremented on every [loadDocument]; stale loads/searches check it. */
    private var documentGeneration = 0

    /** Incremented on every search/clear; only the latest may publish. */
    private var searchGeneration = 0
    private var searchJob: Job? = null

    /**
     * Extracted page text for the current document only (single-entry, so
     * memory stays bounded). Extraction copies and parses the whole PDF per
     * page inside [PdfTextExtractionEngine], so repeat searches must not redo
     * it. Keyed by URI + page count and cleared on every document switch.
     */
    @Volatile
    private var cachedPageTexts: Pair<String, List<String>>? = null

    fun loadDocument(uri: Uri, documentName: String? = null) {
        val generation = ++documentGeneration
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        cachedPageTexts = null
        currentDocumentUri = uri
        _uiState.value = ViewerUiState.Loading

        viewModelScope.launch {
            val result = renderer.openDocument(uri)
            // A newer loadDocument superseded this one while it was opening;
            // publishing now would show the previous document's state.
            if (generation != documentGeneration) return@launch
            when (result) {
                is PdfLoadResult.Success -> {
                    val info = result.documentInfo
                    _uiState.value = ViewerUiState.Loaded(
                        documentInfo = info.copy(title = documentName ?: info.title),
                        currentPage = 1,
                        totalPages = info.pageCount
                    )
                    // Register into Room database recents
                    documentRepository.registerOpenedDocument(
                        uri = uri,
                        customName = documentName ?: info.title,
                        pageCount = info.pageCount
                    )
                }
                is PdfLoadResult.PasswordRequired -> {
                    _uiState.value = ViewerUiState.PasswordProtected(result.message)
                }
                is PdfLoadResult.Corrupted -> {
                    _uiState.value = ViewerUiState.Error(result.message)
                }
                is PdfLoadResult.Error -> {
                    _uiState.value = ViewerUiState.Error(
                        result.throwable.localizedMessage ?: "Unknown error opening PDF"
                    )
                }
            }
        }
    }

    suspend fun renderPageBitmap(pageIndex: Int, targetWidth: Int, targetHeight: Int): Bitmap? {
        return renderer.renderPage(pageIndex, targetWidth, targetHeight)
    }

    fun getPageDimensions(pageIndex: Int): Pair<Int, Int>? {
        return renderer.getPageDimensions(pageIndex)
    }

    fun onPageChanged(pageNumber: Int) {
        val current = _uiState.value
        if (current is ViewerUiState.Loaded) {
            val validPage = pageNumber.coerceIn(1, current.totalPages)
            _uiState.value = current.copy(currentPage = validPage)
        }
    }

    fun setFitMode(fitMode: PdfFitMode) {
        val current = _uiState.value
        if (current is ViewerUiState.Loaded) {
            val scale = when (fitMode) {
                PdfFitMode.FIT_WIDTH -> 1.0f
                PdfFitMode.FIT_PAGE -> 0.85f
                PdfFitMode.ACTUAL_SIZE -> 1.25f
            }
            _uiState.value = current.copy(fitMode = fitMode, zoomScale = scale)
        }
    }

    fun setZoomScale(scale: Float) {
        val current = _uiState.value
        if (current is ViewerUiState.Loaded) {
            _uiState.value = current.copy(zoomScale = scale.coerceIn(0.8f, 3.5f))
        }
    }

    fun searchInPdf(query: String) {
        val current = _uiState.value
        val uri = currentDocumentUri
        if (current !is ViewerUiState.Loaded || uri == null) return

        // Every keystroke supersedes the previous search: cancel its job and
        // bump the generation so even a result already computed cannot be
        // published over a newer query.
        val generation = ++searchGeneration
        val docGeneration = documentGeneration
        searchJob?.cancel()
        searchJob = null

        if (query.isBlank()) {
            _uiState.value = current.copy(
                searchQuery = "",
                searchMatches = emptyList(),
                currentMatchIndex = -1,
                isSearching = false,
                searchError = null
            )
            return
        }

        val totalPages = current.totalPages
        _uiState.value = current.copy(
            searchQuery = query,
            isSearching = true,
            searchError = null
        )

        searchJob = viewModelScope.launch {
            // Debounce typing; cancellation during the delay (next keystroke,
            // clear, document switch) abandons this search entirely.
            delay(SEARCH_DEBOUNCE_MS)
            try {
                val pageTexts = extractedPageTexts(uri, totalPages, docGeneration)
                val matches = pageTexts.mapIndexedNotNull { index, pageText ->
                    val matchIndex = pageText.indexOf(query, ignoreCase = true)
                    if (matchIndex < 0) {
                        null
                    } else {
                        val start = (matchIndex - SNIPPET_CONTEXT_CHARS).coerceAtLeast(0)
                        val end = (matchIndex + query.length + SNIPPET_CONTEXT_CHARS)
                            .coerceAtMost(pageText.length)
                        SearchMatch(pageNumber = index + 1, snippet = pageText.substring(start, end))
                    }
                }

                if (!isCurrentSearch(generation, docGeneration, query)) return@launch
                val updatedState = _uiState.value as? ViewerUiState.Loaded ?: return@launch
                _uiState.value = updatedState.copy(
                    searchMatches = matches,
                    currentMatchIndex = if (matches.isNotEmpty()) 0 else -1,
                    currentPage = matches.firstOrNull()?.pageNumber ?: updatedState.currentPage,
                    isSearching = false,
                    searchError = null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrentSearch(generation, docGeneration, query)) return@launch
                val updatedState = _uiState.value as? ViewerUiState.Loaded ?: return@launch
                _uiState.value = updatedState.copy(
                    searchMatches = emptyList(),
                    currentMatchIndex = -1,
                    isSearching = false,
                    searchError = e.localizedMessage ?: "Search failed"
                )
            }
        }
    }

    private fun isCurrentSearch(generation: Int, docGeneration: Int, query: String): Boolean {
        if (generation != searchGeneration || docGeneration != documentGeneration) return false
        val state = _uiState.value as? ViewerUiState.Loaded ?: return false
        return state.searchQuery == query
    }

    /**
     * Page texts for [uri], from cache when available. No temp copy of the
     * PDF is made here (the old code copied the whole file just to recount
     * pages the renderer already reported, and leaked it on failure);
     * extraction reads through the content resolver itself.
     */
    private suspend fun extractedPageTexts(
        uri: Uri,
        totalPages: Int,
        docGeneration: Int
    ): List<String> {
        val cacheKey = "$uri#$totalPages"
        cachedPageTexts?.let { (key, texts) ->
            if (key == cacheKey) return texts
        }
        val texts = withContext(Dispatchers.IO) {
            (0 until totalPages).map { pageIndex ->
                // Cooperative cancellation between pages: extraction of one
                // page is not interruptible, but a superseded search stops
                // before starting the next page instead of scanning the
                // whole document.
                currentCoroutineContext().ensureActive()
                val words = PdfTextExtractionEngine.extractWordsFromPage(
                    context = context,
                    pageBitmap = null,
                    pageIndex = pageIndex,
                    pageWidthPt = 595,
                    pageHeightPt = 842,
                    sourceUri = uri
                )
                words.joinToString(" ") { it.text }
            }
        }
        // Cache only a complete extraction for the still-current document;
        // a cancelled or superseded run must not poison the cache.
        if (docGeneration == documentGeneration) {
            cachedPageTexts = cacheKey to texts
        }
        return texts
    }

    fun nextSearchMatch() {
        val current = _uiState.value
        if (current is ViewerUiState.Loaded && current.searchMatches.isNotEmpty()) {
            val nextIndex = (current.currentMatchIndex + 1) % current.searchMatches.size
            val targetPage = current.searchMatches[nextIndex].pageNumber
            _uiState.value = current.copy(currentMatchIndex = nextIndex, currentPage = targetPage)
        }
    }

    fun previousSearchMatch() {
        val current = _uiState.value
        if (current is ViewerUiState.Loaded && current.searchMatches.isNotEmpty()) {
            val prevIndex = if (current.currentMatchIndex - 1 < 0) current.searchMatches.size - 1 else current.currentMatchIndex - 1
            val targetPage = current.searchMatches[prevIndex].pageNumber
            _uiState.value = current.copy(currentMatchIndex = prevIndex, currentPage = targetPage)
        }
    }

    fun clearSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        val current = _uiState.value
        if (current is ViewerUiState.Loaded) {
            _uiState.value = current.copy(
                searchQuery = "",
                searchMatches = emptyList(),
                currentMatchIndex = -1,
                isSearching = false,
                searchError = null
            )
        }
    }

    override fun onCleared() {
        searchJob?.cancel()
        renderer.close()
        super.onCleared()
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L
        const val SNIPPET_CONTEXT_CHARS = 60
    }
}

class PdfViewerViewModelFactory(
    private val context: Context,
    private val documentRepository: DocumentRepository,
    private val preferencesRepository: PreferencesRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return PdfViewerViewModel(context, documentRepository, preferencesRepository) as T
    }
}
