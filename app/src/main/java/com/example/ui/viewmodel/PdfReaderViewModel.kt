package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.pdf.data.AutoCropLevel
import com.example.pdf.data.BackgroundColorSwatch
import com.example.pdf.data.DocumentReadingPosition
import com.example.pdf.data.InAppPdfBrowser
import com.example.pdf.data.InAppPdfItem
import com.example.pdf.data.OriginalCropMode
import com.example.pdf.data.OriginalScrollDirection
import com.example.pdf.data.PdfDocumentCache
import com.example.pdf.data.PdfFileImporter
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderPaginationMode
import com.example.pdf.data.ReaderThemeMode
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.ReadingPreferencesRepository
import com.example.pdf.data.RecentDocumentRecord
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.data.ResolvedPdfSource
import com.example.pdf.data.TextColorSwatch
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.ReflowDocument
import com.example.pdf.ocr.OcrProgress
import com.example.pdf.ocr.PdfOcrProcessor
import com.example.pdf.validation.ReflowValidator
import com.example.ui.reader.CropInsets
import java.io.File
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReaderUiState(
  val source: ResolvedPdfSource? = null,
  val document: ReflowDocument? = null,
  val isLoading: Boolean = false,
  val isLoadingMorePages: Boolean = false,
  val loadingBatchRange: IntRange? = null,
  val extractionCurrentPage: Int = 0,
  val extractionTotalPages: Int = 0,
  val viewMode: ReaderViewMode = ReaderViewMode.REFLOW,
  val ocrProgress: OcrProgress? = null,
  val ocrErrorMessage: String? = null,
  val currentPage: Int = 1,
  val activeBlockId: String? = null,
  val restoredScrollBlockId: String? = null,
  val restoredScrollIndex: Int = 0,
  val restoredScrollOffsetPx: Int = 0,
  val scrollSyncNonce: Int = 0,
  val errorMessage: String? = null,
) {
  val isReflowMode: Boolean get() = viewMode == ReaderViewMode.REFLOW
}

class PdfReaderViewModel(application: Application) : AndroidViewModel(application) {

  private val appContext: Context = application.applicationContext
  private val prefsRepo = ReadingPreferencesRepository(appContext)
  private val ocrProcessor by lazy { PdfOcrProcessor() }
  private val extractor by lazy { PdfBoxExtractor(ocrProcessor = ocrProcessor) }

  val preferences: StateFlow<ReflowReadingPreferences> = prefsRepo.preferencesFlow.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = ReflowReadingPreferences(),
  )

  val recentDocuments: StateFlow<List<RecentDocumentRecord>> = prefsRepo.recentDocumentsFlow.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList(),
  )

  private val _readerState = MutableStateFlow(ReaderUiState())
  val readerState: StateFlow<ReaderUiState> = _readerState.asStateFlow()

  private val _inAppPdfItems = MutableStateFlow<List<InAppPdfItem>>(emptyList())
  val inAppPdfItems: StateFlow<List<InAppPdfItem>> = _inAppPdfItems.asStateFlow()

  private val _isScanningPdfs = MutableStateFlow(false)
  val isScanningPdfs: StateFlow<Boolean> = _isScanningPdfs.asStateFlow()

  private val _storageStats = MutableStateFlow(PdfFileImporter.AppStorageStats(0L, 0L, 0))
  val storageStats: StateFlow<PdfFileImporter.AppStorageStats> = _storageStats.asStateFlow()

  private var loadJob: Job? = null
  private var batchLoadJob: Job? = null
  private var ocrJob: Job? = null
  private var scanJob: Job? = null
  private var activeSession: PdfBoxExtractor.PdfExtractionSession? = null

  fun refreshInAppPdfList(additionalSearchDirs: List<File> = emptyList()) {
    scanJob?.cancel()
    scanJob = viewModelScope.launch {
      _isScanningPdfs.value = true
      try {
        val items = InAppPdfBrowser.scanAvailablePdfs(
          context = appContext,
          recentDocuments = recentDocuments.value,
          additionalSearchDirs = additionalSearchDirs,
        )
        _inAppPdfItems.value = items
        _storageStats.value = withContext(Dispatchers.IO) {
          PdfFileImporter.calculateStorageStats(appContext)
        }
      } finally {
        _isScanningPdfs.value = false
      }
    }
  }

  fun openInAppPdfItem(item: InAppPdfItem) {
    val file = item.file
    if (file != null && file.exists() && file.canRead()) {
      val docId = item.existingDocumentId
        ?: "local_${file.absolutePath.hashCode().toUInt().toString(16)}"
      openLocalPdfFile(
        file = file,
        displayName = item.displayName,
        documentId = docId,
      )
    } else if (item.contentUri != null) {
      openPdfFromUri(item.contentUri)
    }
  }

  fun deleteRecentDocument(record: RecentDocumentRecord, deleteLocalFile: Boolean = false) {
    viewModelScope.launch {
      if (_readerState.value.source?.documentId == record.documentId) {
        closeCurrentDocument()
      }
      prefsRepo.removeRecentDocument(record.documentId)
      val remainingPaths = recentDocuments.value
        .filterNot { it.documentId == record.documentId }
        .map { it.filePath }
        .toSet()
      withContext(Dispatchers.IO) {
        PdfFileImporter.deleteDocumentStorage(
          context = appContext,
          documentId = record.documentId,
          filePath = record.filePath,
          deleteLocalFile = deleteLocalFile,
          stillReferencedPaths = remainingPaths,
        )
        _storageStats.value = PdfFileImporter.calculateStorageStats(appContext)
      }
      refreshInAppPdfList()
    }
  }

  fun clearImageCaches() {
    viewModelScope.launch {
      val activeDocId = _readerState.value.source?.documentId
      withContext(Dispatchers.IO) {
        PdfFileImporter.clearAllImageCaches(appContext, keepDocumentId = activeDocId)
        _storageStats.value = PdfFileImporter.calculateStorageStats(appContext)
      }
    }
  }

  fun closeCurrentDocument() {
    loadJob?.cancel()
    loadJob = null
    batchLoadJob?.cancel()
    batchLoadJob = null
    ocrJob?.cancel()
    ocrJob = null
    activeSession?.close()
    activeSession = null
    _readerState.update {
      ReaderUiState(viewMode = preferences.value.readerViewMode)
    }
  }

  override fun onCleared() {
    super.onCleared()
    loadJob?.cancel()
    batchLoadJob?.cancel()
    ocrJob?.cancel()
    activeSession?.close()
    activeSession = null
  }

  fun openLocalPdfFile(
    file: File,
    displayName: String = file.name,
    documentId: String = "local_${file.name.hashCode().toUInt().toString(16)}",
  ) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    ocrJob?.cancel()
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = preferences.value.readerViewMode)
      }
      try {
        val source = ResolvedPdfSource(
          documentId = documentId,
          displayName = displayName,
          file = file,
          isDebugTestAsset = false,
        )
        PdfDocumentCache.putSource(source)
        loadResolvedSource(source)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update { it.copy(isLoading = false, errorMessage = e.message ?: "Failed to open PDF") }
      }
    }
  }

  fun openPdfFromUri(uri: Uri) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    ocrJob?.cancel()
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = preferences.value.readerViewMode)
      }
      try {
        val source = PdfFileImporter.importFromUri(appContext, uri)
        loadResolvedSource(source)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update { it.copy(isLoading = false, errorMessage = e.message ?: "Failed to import PDF") }
      }
    }
  }

  fun openRecentDocument(record: RecentDocumentRecord) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    ocrJob?.cancel()
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = preferences.value.readerViewMode)
      }
      try {
        val resolved = PdfFileImporter.resolveExistingFile(
          filePath = record.filePath,
          documentId = record.documentId,
          displayName = record.displayName,
          isDebugAsset = record.isDebugAsset,
        ) ?: error("Stored PDF file is no longer available on device.")
        loadResolvedSource(resolved)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update { it.copy(isLoading = false, errorMessage = e.message ?: "Unable to reopen document") }
      }
    }
  }

  private suspend fun getOrOpenSession(source: ResolvedPdfSource): PdfBoxExtractor.PdfExtractionSession {
    val existing = activeSession
    if (existing != null && existing.documentId == source.documentId) {
      return existing
    }
    existing?.close()
    val created = withContext(Dispatchers.IO) {
      extractor.openSession(
        context = appContext,
        file = source.file,
        documentId = source.documentId,
        fileName = source.displayName,
      )
    }
    activeSession = created
    return created
  }

  private suspend fun loadResolvedSource(source: ResolvedPdfSource) {
    val savedPos = prefsRepo.loadDocumentPosition(source.documentId)
    val requestedStartPage = (savedPos?.pageNumber ?: 1).coerceAtLeast(1)
    val startMode = savedPos?.viewMode ?: preferences.value.readerViewMode

    val cachedDoc = PdfDocumentCache.getDocument(source.documentId)
    val doc = if (cachedDoc != null && cachedDoc.pageByNumber(requestedStartPage) != null) {
      cachedDoc
    } else {
      val session = getOrOpenSession(source)
      val totalPages = session.totalPages.coerceAtLeast(1)
      val window = computePageWindow(requestedStartPage, totalPages)
      val batchDoc = withContext(Dispatchers.Default) {
        session.extractPageRange(window.first, window.last) { cur, total ->
          _readerState.update { it.copy(extractionCurrentPage = cur, extractionTotalPages = total) }
        }
      }
      PdfDocumentCache.mergePages(source.documentId, batchDoc)
    }

    val totalPages = doc.metadata.totalPages.coerceAtLeast(1)
    val startPage = requestedStartPage.coerceIn(1, totalPages)

    prefsRepo.recordRecentDocument(
      RecentDocumentRecord(
        documentId = source.documentId,
        displayName = source.displayName,
        filePath = source.file.absolutePath,
        pageCount = totalPages,
        lastPage = startPage,
        lastOpenedMs = System.currentTimeMillis(),
        isDebugAsset = source.isDebugTestAsset,
      ),
    )

    viewModelScope.launch(Dispatchers.IO) {
      PdfFileImporter.pruneImageCaches(appContext, keepDocumentId = source.documentId)
      val activeIds = (recentDocuments.value.map { it.documentId } + source.documentId).toSet()
      PdfFileImporter.pruneOrphanedImportedPdfs(appContext, activeRecentDocumentIds = activeIds)
      _storageStats.value = PdfFileImporter.calculateStorageStats(appContext)
    }

    _readerState.update {
      ReaderUiState(
        source = source,
        document = doc,
        isLoading = false,
        isLoadingMorePages = false,
        loadingBatchRange = null,
        extractionCurrentPage = doc.pages.size,
        extractionTotalPages = totalPages,
        viewMode = startMode,
        currentPage = startPage,
        activeBlockId = savedPos?.blockId,
        restoredScrollBlockId = savedPos?.blockId,
        restoredScrollIndex = savedPos?.scrollItemIndex ?: 0,
        restoredScrollOffsetPx = savedPos?.scrollItemOffsetPx ?: 0,
        scrollSyncNonce = it.scrollSyncNonce + 1,
      )
    }
  }

  fun loadNextPageBatch() {
    val state = _readerState.value
    val source = state.source ?: return
    val doc = state.document ?: return
    if (state.isLoading || state.isLoadingMorePages) return

    val total = doc.metadata.totalPages
    val lastLoaded = doc.pages.lastOrNull()?.pageNumber ?: 0
    if (lastLoaded >= total) return

    val nextStart = lastLoaded + 1
    val nextEnd = min(total, nextStart + PAGE_BATCH_SIZE - 1)
    loadBatchInternal(source, nextStart..nextEnd, targetScrollPage = null)
  }

  fun loadPreviousPageBatch() {
    val state = _readerState.value
    val source = state.source ?: return
    val doc = state.document ?: return
    if (state.isLoading || state.isLoadingMorePages) return

    val firstLoaded = doc.pages.firstOrNull()?.pageNumber ?: 1
    if (firstLoaded <= 1) return

    val prevEnd = firstLoaded - 1
    val prevStart = (prevEnd - PAGE_BATCH_SIZE + 1).coerceAtLeast(1)
    loadBatchInternal(source, prevStart..prevEnd, targetScrollPage = null)
  }

  private fun loadBatchInternal(
    source: ResolvedPdfSource,
    range: IntRange,
    targetScrollPage: Int?,
  ) {
    batchLoadJob?.cancel()
    batchLoadJob = viewModelScope.launch {
      _readerState.update {
        it.copy(isLoadingMorePages = true, loadingBatchRange = range)
      }
      try {
        val session = getOrOpenSession(source)
        val batchDoc = withContext(Dispatchers.Default) {
          session.extractPageRange(range.first, range.last)
        }
        val mergedDoc = PdfDocumentCache.mergePages(source.documentId, batchDoc)
        val targetBlock = targetScrollPage?.let { ReflowValidator.findFirstBlockForPage(mergedDoc, it) }
        _readerState.update { current ->
          current.copy(
            document = mergedDoc,
            isLoadingMorePages = false,
            loadingBatchRange = null,
            extractionCurrentPage = mergedDoc.pages.size,
            extractionTotalPages = mergedDoc.metadata.totalPages,
            activeBlockId = targetBlock?.id ?: current.activeBlockId,
            restoredScrollBlockId = targetBlock?.id ?: current.restoredScrollBlockId,
            scrollSyncNonce = if (targetScrollPage != null) current.scrollSyncNonce + 1 else current.scrollSyncNonce,
          )
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        _readerState.update {
          it.copy(
            isLoadingMorePages = false,
            loadingBatchRange = null,
            errorMessage = "Failed to load pages ${range.first}–${range.last}: ${t.message}",
          )
        }
      }
    }
  }

  fun setReaderViewMode(mode: ReaderViewMode) {
    val state = _readerState.value
    val doc = state.document ?: return
    val source = state.source ?: return
    val totalPages = doc.metadata.totalPages.coerceAtLeast(1)
    val targetPage = state.currentPage.coerceIn(1, totalPages)

    when (mode) {
      ReaderViewMode.ORIGINAL -> {
        _readerState.update {
          it.copy(
            viewMode = ReaderViewMode.ORIGINAL,
            currentPage = targetPage,
            scrollSyncNonce = it.scrollSyncNonce + 1,
          )
        }
      }

      ReaderViewMode.REFLOW -> {
        if (doc.pageByNumber(targetPage) == null) {
          val window = computePageWindow(targetPage, totalPages)
          _readerState.update {
            it.copy(
              viewMode = ReaderViewMode.REFLOW,
              currentPage = targetPage,
            )
          }
          loadBatchInternal(source, window, targetScrollPage = targetPage)
        } else {
          val targetBlock = ReflowValidator.findFirstBlockForPage(doc, targetPage)
          _readerState.update {
            it.copy(
              viewMode = ReaderViewMode.REFLOW,
              currentPage = targetPage,
              activeBlockId = targetBlock?.id ?: it.activeBlockId,
              restoredScrollBlockId = targetBlock?.id ?: it.restoredScrollBlockId,
              scrollSyncNonce = it.scrollSyncNonce + 1,
            )
          }
        }
      }
    }

    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(readerViewMode = mode, reflowEnabled = mode != ReaderViewMode.ORIGINAL) }
      persistCurrentPosition()
    }
  }

  fun setReflowMode(enabled: Boolean) {
    setReaderViewMode(if (enabled) ReaderViewMode.REFLOW else ReaderViewMode.ORIGINAL)
  }

  fun jumpToOriginalPage(pageNumber: Int) {
    val total = _readerState.value.document?.metadata?.totalPages ?: 1
    val clamped = pageNumber.coerceIn(1, total)
    _readerState.update {
      it.copy(
        viewMode = ReaderViewMode.ORIGINAL,
        currentPage = clamped,
      )
    }
    viewModelScope.launch { persistCurrentPosition() }
  }

  fun jumpToPage(pageNumber: Int, blockId: String? = null) {
    val state = _readerState.value
    val doc = state.document ?: return
    val source = state.source ?: return
    val total = doc.metadata.totalPages.coerceAtLeast(1)
    val targetPage = pageNumber.coerceIn(1, total)

    when (state.viewMode) {
      ReaderViewMode.ORIGINAL -> {
        _readerState.update {
          it.copy(
            currentPage = targetPage,
            scrollSyncNonce = it.scrollSyncNonce + 1,
          )
        }
        viewModelScope.launch { persistCurrentPosition() }
      }

      ReaderViewMode.REFLOW -> {
        if (doc.pageByNumber(targetPage) != null) {
          val resolvedBlockId = blockId ?: ReflowValidator.findFirstBlockForPage(doc, targetPage)?.id
          _readerState.update {
            it.copy(
              currentPage = targetPage,
              activeBlockId = resolvedBlockId ?: it.activeBlockId,
              restoredScrollBlockId = resolvedBlockId ?: it.restoredScrollBlockId,
              scrollSyncNonce = it.scrollSyncNonce + 1,
            )
          }
          viewModelScope.launch { persistCurrentPosition() }
        } else {
          val window = computePageWindow(targetPage, total)
          _readerState.update {
            it.copy(currentPage = targetPage)
          }
          loadBatchInternal(source, window, targetScrollPage = targetPage)
        }
      }
    }
  }

  fun onOriginalPageChanged(pageNumber: Int) {
    val total = _readerState.value.document?.metadata?.totalPages ?: 1
    val clamped = pageNumber.coerceIn(1, total)
    if (_readerState.value.currentPage == clamped) return
    val doc = _readerState.value.document
    val matchingBlock = doc?.let { ReflowValidator.findFirstBlockForPage(it, clamped) }
    _readerState.update {
      it.copy(
        currentPage = clamped,
        activeBlockId = matchingBlock?.id,
      )
    }
    viewModelScope.launch { persistCurrentPosition() }
  }

  fun onReflowScrollChanged(
    pageNumber: Int,
    blockId: String?,
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
  ) {
    val total = _readerState.value.document?.metadata?.totalPages ?: 1
    val clampedPage = pageNumber.coerceIn(1, total)
    _readerState.update {
      it.copy(
        currentPage = clampedPage,
        activeBlockId = blockId ?: it.activeBlockId,
        restoredScrollIndex = firstVisibleIndex,
        restoredScrollOffsetPx = firstVisibleOffsetPx,
      )
    }
    viewModelScope.launch { persistCurrentPosition() }
  }

  fun runOcrForPages(targetPages: List<Int>, forceRerun: Boolean = true) {
    val state = _readerState.value
    val source = state.source ?: return
    val doc = state.document ?: return
    if (targetPages.isEmpty()) return

    ocrJob?.cancel()
    ocrJob = viewModelScope.launch {
      _readerState.update { it.copy(ocrProgress = OcrProgress(targetPages.first(), 0, targetPages.size), ocrErrorMessage = null) }
      try {
        val updated = ocrProcessor.runOcrOnPages(
          file = source.file,
          document = doc,
          targetPages = targetPages,
          context = appContext,
          forceRerun = forceRerun,
        ) { progress ->
          _readerState.update { it.copy(ocrProgress = progress) }
        }
        PdfDocumentCache.putDocument(updated)
        _readerState.update {
          it.copy(
            document = updated,
            ocrProgress = null,
          )
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        _readerState.update {
          it.copy(
            ocrProgress = null,
            ocrErrorMessage = "OCR failed: ${t.message ?: "ML Kit unavailable"}",
          )
        }
      }
    }
  }

  fun increaseFontScale() {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(fontScale = (it.fontScale + 0.1f).coerceAtMost(2.0f)) }
    }
  }

  fun decreaseFontScale() {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(fontScale = (it.fontScale - 0.1f).coerceAtLeast(0.75f)) }
    }
  }

  fun setFontScale(scale: Float) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(fontScale = scale.coerceIn(0.75f, 2.0f)) }
    }
  }

  fun setLineSpacing(multiplier: Float) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(lineSpacingMultiplier = multiplier) }
    }
  }

  fun setParagraphSpacing(dp: Float) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(paragraphSpacingDp = dp) }
    }
  }

  fun setHorizontalMargin(dp: Float) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(horizontalMarginDp = dp) }
    }
  }

  fun setFontFamily(family: ReaderFontFamily) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(fontFamily = family) }
    }
  }

  fun setThemeMode(mode: ReaderThemeMode) {
    viewModelScope.launch { prefsRepo.setThemeMode(mode) }
  }

  fun setBackgroundSwatch(swatch: BackgroundColorSwatch) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { current ->
        val nextMode = if (swatch.isDark) ReaderThemeMode.DARK else ReaderThemeMode.LIGHT
        current.copy(
          themeMode = nextMode,
          backgroundColorArgb = swatch.color.value.let {
            android.graphics.Color.argb(
              (swatch.color.alpha * 255).toInt(),
              (swatch.color.red * 255).toInt(),
              (swatch.color.green * 255).toInt(),
              (swatch.color.blue * 255).toInt(),
            )
          },
          textColorArgb = if (swatch.isDark && current.themeMode == ReaderThemeMode.LIGHT) {
            android.graphics.Color.rgb(232, 230, 223)
          } else if (!swatch.isDark && current.themeMode == ReaderThemeMode.DARK) {
            android.graphics.Color.rgb(28, 27, 25)
          } else {
            current.textColorArgb
          },
        )
      }
    }
  }

  fun setBackgroundColorArgb(argb: Int, isDark: Boolean) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { current ->
        current.copy(
          themeMode = if (isDark) ReaderThemeMode.DARK else ReaderThemeMode.LIGHT,
          backgroundColorArgb = argb,
          textColorArgb = if (isDark && current.themeMode != ReaderThemeMode.DARK) {
            android.graphics.Color.rgb(232, 230, 223)
          } else if (!isDark && current.themeMode == ReaderThemeMode.DARK) {
            android.graphics.Color.rgb(28, 27, 25)
          } else {
            current.textColorArgb
          },
        )
      }
    }
  }

  fun setTextColorArgb(argb: Int) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(textColorArgb = argb) }
    }
  }

  fun setStackedTablesOnNarrow(stacked: Boolean) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(stackedTablesOnNarrow = stacked) }
    }
  }

  fun setPaginationMode(mode: ReaderPaginationMode) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(paginationMode = mode) }
    }
  }

  fun setOriginalScrollDirection(direction: OriginalScrollDirection) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(originalScrollDirection = direction) }
    }
  }

  fun setOriginalTwoColumnMode(enabled: Boolean) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(originalTwoColumnMode = enabled) }
    }
  }

  fun setFullScreenMode(enabled: Boolean) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(fullScreenMode = enabled) }
    }
  }

  fun setOriginalCropMode(mode: OriginalCropMode) {
    viewModelScope.launch {
      prefsRepo.updatePreferences { it.copy(originalCropMode = mode) }
    }
  }

  fun setAutoCropLevel(level: AutoCropLevel) {
    viewModelScope.launch {
      prefsRepo.updatePreferences {
        it.copy(
          originalCropMode = OriginalCropMode.AUTO,
          autoCropLevel = level,
        )
      }
    }
  }

  fun setManualCropInsets(insets: CropInsets) {
    val c = insets.clamped()
    viewModelScope.launch {
      prefsRepo.updatePreferences {
        it.copy(
          originalCropMode = OriginalCropMode.MANUAL,
          manualCropLeft = c.left,
          manualCropTop = c.top,
          manualCropRight = c.right,
          manualCropBottom = c.bottom,
        )
      }
    }
  }

  fun clearError() {
    _readerState.update { it.copy(errorMessage = null, ocrErrorMessage = null) }
  }

  private suspend fun persistCurrentPosition() {
    val state = _readerState.value
    val source = state.source ?: return
    val doc = state.document ?: return
    val block = doc.allBlocks.firstOrNull { it.id == state.activeBlockId }
      ?: ReflowValidator.findFirstBlockForPage(doc, state.currentPage)
    prefsRepo.saveDocumentPosition(
      DocumentReadingPosition(
        documentId = source.documentId,
        pageNumber = state.currentPage,
        blockId = block?.id,
        charOffset = block?.startCharOffset ?: 0,
        scrollItemIndex = state.restoredScrollIndex,
        scrollItemOffsetPx = state.restoredScrollOffsetPx,
        isReflowMode = state.viewMode == ReaderViewMode.REFLOW,
        updatedAtEpochMs = System.currentTimeMillis(),
        viewMode = state.viewMode,
      ),
    )
    prefsRepo.recordRecentDocument(
      RecentDocumentRecord(
        documentId = source.documentId,
        displayName = source.displayName,
        filePath = source.file.absolutePath,
        pageCount = doc.metadata.totalPages,
        lastPage = state.currentPage,
        lastOpenedMs = System.currentTimeMillis(),
        isDebugAsset = source.isDebugTestAsset,
      ),
    )
  }

  companion object {
    const val PAGE_BATCH_SIZE = PdfBoxExtractor.DEFAULT_PAGE_BATCH_SIZE

    fun computePageWindow(
      centerPage: Int,
      totalPages: Int,
      batchSize: Int = PAGE_BATCH_SIZE,
    ): IntRange {
      val safeTotal = totalPages.coerceAtLeast(1)
      val safeCenter = centerPage.coerceIn(1, safeTotal)
      if (safeTotal <= batchSize) return 1..safeTotal
      val start = (safeCenter - (batchSize - 1) / 2).coerceIn(1, safeTotal - batchSize + 1)
      val end = (start + batchSize - 1).coerceAtMost(safeTotal)
      return start..end
    }
  }
}
