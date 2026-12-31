package com.hafeziquran.app.presentation.screens.reader

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hafeziquran.app.core.util.Resource
import com.hafeziquran.app.core.util.toBanglaDigits
import com.hafeziquran.app.data.asr.AsrDiagnostics
import com.hafeziquran.app.data.pdf.PdfPageRenderer
import com.hafeziquran.app.data.preferences.ReadingMode
import com.hafeziquran.app.data.preferences.UserPreferences
import com.hafeziquran.app.data.repository.BookmarkRepository
import com.hafeziquran.app.data.repository.ReadingPositionRepository
import com.hafeziquran.app.presentation.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Immutable snapshot of the reader.
 *
 * [isReady] gates the pager: we never build it before we know the true page
 * count, otherwise the `PagerState` would be created with a wrong page count and
 * silently clamp the resume position to page 1.
 */
data class ReaderUiState(
    val isLoading: Boolean = true,
    val pageCount: Int = 0,
    val currentPage: Int = 1,
    val isBookmarked: Boolean = false,
    val nightMode: Boolean = false,
    val keepScreenOn: Boolean = true,
    val readingMode: ReadingMode = ReadingMode.HORIZONTAL,
    val pageAspectRatio: Float = 1.45f,
    val errorMessage: String? = null,
    /**
     * One-shot request to move the pager to a page. Set by the scrubber or the
     * "go to page" dialog and cleared by the reader once it has scrolled, so a
     * recomposition never re-triggers the jump.
     */
    val jumpRequest: Int? = null,
) {
    val isReady: Boolean get() = !isLoading && errorMessage == null && pageCount > 0
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val pdfRenderer: PdfPageRenderer,
    private val bookmarkRepository: BookmarkRepository,
    private val readingPositionRepository: ReadingPositionRepository,
    private val preferences: UserPreferences,
) : ViewModel() {

    /** Set when navigated from a surah/para/bookmark; `null` means "resume". */
    private val requestedPage: Int? =
        savedStateHandle.get<Int>(Screen.Reader.ARG_PAGE)?.takeIf { it > 0 }

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    /** Transient snackbar text (bookmark added/removed). */
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val currentPage = MutableStateFlow(1)

    /** Last page persisted to Room, so a settle that changes nothing is a no-op. */
    private var savedPage: Int = -1

    init {
        AsrDiagnostics.event("READER_OPEN requested=$requestedPage")
        observePreferences()
        observeBookmarkState()
        loadDocument()
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferences.readerNightMode.collect { enabled ->
                _uiState.update { it.copy(nightMode = enabled) }
            }
        }
        viewModelScope.launch {
            preferences.keepScreenOn.collect { enabled ->
                _uiState.update { it.copy(keepScreenOn = enabled) }
            }
        }
        viewModelScope.launch {
            preferences.readingMode.collect { mode ->
                _uiState.update { it.copy(readingMode = mode) }
            }
        }
    }

    /** Keeps [ReaderUiState.isBookmarked] in sync with the visible page. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeBookmarkState() {
        viewModelScope.launch {
            currentPage
                .flatMapLatest { page -> bookmarkRepository.observeIsBookmarked(page) }
                .collect { bookmarked ->
                    _uiState.update { it.copy(isBookmarked = bookmarked) }
                }
        }
    }

    private fun loadDocument() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }

            val result = runCatching { pdfRenderer.open() }

            result.fold(
                onSuccess = { count ->
                    if (count <= 0) {
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = "কুরআন ফাইল খালি মনে হচ্ছে")
                        }
                        return@fold
                    }

                    // Priority: explicit request → last read → first page.
                    val requested = requestedPage
                    val startPage = (
                        requested
                            ?: readingPositionRepository.observeLastPage().first()
                            ?: FIRST_PAGE
                        ).coerceIn(FIRST_PAGE, count)

                    if (requested != null && requested != startPage) {
                        // A stale bookmark or a bad index entry asked for a page
                        // the document does not have. Tell the user where we
                        // landed rather than silently opening something else.
                        _messages.trySend(
                            "পৃষ্ঠা ${requested.toBanglaDigits()} সীমার বাইরে — " +
                                "পৃষ্ঠা ${startPage.toBanglaDigits()} খোলা হলো",
                        )
                    }

                    currentPage.value = startPage
                    // Opening the reader *is* reading: persist immediately so a
                    // jump from a surah/para survives even if the user leaves
                    // before turning a page (the pager's first settle re-emits
                    // this same page, which the old equality guard swallowed).
                    savedPage = startPage
                    readingPositionRepository.saveLastPage(startPage)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            pageCount = count,
                            currentPage = startPage,
                            pageAspectRatio = pdfRenderer.pageAspectRatio,
                        )
                    }
                },
                onFailure = { throwable ->
                    android.util.Log.e("ReaderViewModel", "Quran open failed", throwable)
                    // Never surface a raw exception string to the reader; the exact
                    // cause is already in logcat via the Log.e above.
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "কুরআন ফাইল খোলা যায়নি",
                        )
                    }
                },
            )
        }
    }

    /** Renders one page at [widthPx] for display, off the main thread.
     *
     *  Never throws: a bad index, a corrupt page or a dead Pdfium handle becomes a
     *  [Resource.Error] the reader shows in Bangla. Cancellation is rethrown so a
     *  disposed page stops its work instead of being reported as a failure. */
    suspend fun renderPage(pageIndex: Int, widthPx: Int): Resource<Bitmap> =
        try {
            Resource.Success(
                withContext(Dispatchers.IO) { pdfRenderer.renderPage(pageIndex, widthPx) },
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            Log.e(TAG, "renderPage(index=$pageIndex) failed", throwable)
            Resource.Error(throwable, "পৃষ্ঠা লোড করা যায়নি")
        }

    /** Warms the pages either side of [page] (1-based) so the next turn is instant. */
    fun prefetchNeighbours(page: Int, widthPx: Int) {
        // The UI works in 1-based pages; Pdfium indices are 0-based.
        val index = page - 1
        viewModelScope.launch {
            pdfRenderer.prefetch(index - 1, widthPx) // the page before
            pdfRenderer.prefetch(index + 1, widthPx) // the page after
        }
    }

    /** Called once a page settles, whether from a swipe or a programmatic jump. */
    fun onPageSettled(page: Int) {
        currentPage.value = page
        _uiState.update { it.copy(currentPage = page) }
        if (page == savedPage) return
        savedPage = page
        viewModelScope.launch {
            readingPositionRepository.saveLastPage(page)
        }
    }

    fun toggleBookmark() {
        val page = currentPage.value
        viewModelScope.launch {
            val added = bookmarkRepository.toggleBookmark(page, "পৃষ্ঠা $page")
            _messages.send(
                if (added) "বুকমার্ক সংরক্ষিত হয়েছে" else "বুকমার্ক মুছে ফেলা হয়েছে",
            )
        }
    }

    fun setNightMode(enabled: Boolean) {
        viewModelScope.launch { preferences.setReaderNightMode(enabled) }
    }

    /** Asks the reader to scroll to [page] (1-based). Clamped to the document. */
    fun requestJump(page: Int) {
        _uiState.update { state ->
            if (state.pageCount <= 0) {
                state
            } else {
                state.copy(jumpRequest = page.coerceIn(FIRST_PAGE, state.pageCount))
            }
        }
    }

    /** Called by the reader once it has honoured [ReaderUiState.jumpRequest]. */
    fun consumeJumpRequest() {
        _uiState.update { it.copy(jumpRequest = null) }
    }

    fun retry() = loadDocument()

    private companion object {
        const val FIRST_PAGE = 1
        const val TAG = "ReaderViewModel"
    }
}
