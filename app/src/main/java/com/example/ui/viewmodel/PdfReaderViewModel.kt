package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.pdf.data.AutoCropLevel
import com.example.pdf.data.BackgroundColorSwatch
import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.DocumentReadingPosition
import com.example.pdf.data.OriginalCropMode
import com.example.pdf.data.OriginalScrollDirection
import com.example.pdf.data.PdfDocumentCache
import com.example.pdf.data.PdfDocumentManager
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderPaginationMode
import com.example.pdf.data.ReaderThemeMode
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.ReadingPreferencesRepository
import com.example.pdf.data.RecentDocumentRecord
import com.example.pdf.data.ReflowDiskCache
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.data.ResolvedPdfSource
import com.example.pdf.data.db.LoomPdfDatabase
import com.example.pdf.data.db.RecentDocumentsRepository
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.ReflowDocument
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReflowSearchMatch(
  val pageNumber: Int,
  val blockId: String,
  val matchStart: Int,
  val matchLength: Int,
)

data class ReaderUiState(
  val source: ResolvedPdfSource? = null,
  val document: ReflowDocument? = null,
  val isLoading: Boolean = false,
  val isLoadingMorePages: Boolean = false,
  val loadingBatchRange: IntRange? = null,
  val extractionCurrentPage: Int = 0,
  val extractionTotalPages: Int = 0,
  val viewMode: ReaderViewMode = ReaderViewMode.REFLOW,
  val currentPage: Int = 1,
  val activeBlockId: String? = null,
  val restoredScrollBlockId: String? = null,
  val restoredScrollIndex: Int = 0,
  val restoredScrollOffsetPx: Int = 0,
  val scrollSyncNonce: Int = 0,
  val errorMessage: String? = null,
  val errorAccessStatus: DocumentAccessStatus = DocumentAccessStatus.ACCESSIBLE,
  val isSearchOpen: Boolean = false,
  val searchQuery: String = "",
  val searchMatches: List<ReflowSearchMatch> = emptyList(),
  val activeSearchMatchIndex: Int = -1,
) {
  val isReflowMode: Boolean get() = viewMode == ReaderViewMode.REFLOW
}

class PdfReaderViewModel(application: Application) : AndroidViewModel(application) {

  private val appContext: Context = application.applicationContext
  private val prefsRepo = ReadingPreferencesRepository(appContext)
  private val recentRepo = RecentDocumentsRepository(
    LoomPdfDatabase.getInstance(appContext).recentDocumentDao(),
  )
  private val extractor by lazy { PdfBoxExtractor() }

  private val _activeDocumentPrefs = MutableStateFlow<ReflowReadingPreferences?>(null)

  val preferences: StateFlow<ReflowReadingPreferences> = combine(
    prefsRepo.preferencesFlow,
    _activeDocumentPrefs,
  ) { globalPrefs, docPrefs ->
    docPrefs ?: globalPrefs
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.Eagerly,
    initialValue = ReflowReadingPreferences(),
  )

  val recentDocuments: StateFlow<List<RecentDocumentRecord>> = recentRepo.recentDocumentsFlow.stateIn(
    scope = viewModelScope,
    started = SharingStarted.Eagerly,
    initialValue = emptyList(),
  )

  private val _readerState = MutableStateFlow(ReaderUiState())
  val readerState: StateFlow<ReaderUiState> = _readerState.asStateFlow()

  private val _cacheStats = MutableStateFlow(PdfDocumentManager.CacheStorageStats(0L, 0L))
  val cacheStats: StateFlow<PdfDocumentManager.CacheStorageStats> = _cacheStats.asStateFlow()

  private var loadJob: Job? = null
  private var batchLoadJob: Job? = null
  private var activeSession: PdfBoxExtractor.PdfExtractionSession? = null

  init {
    viewModelScope.launch(Dispatchers.IO) {
      PdfDocumentManager.cleanupLegacyImportedPdfs(appContext)
      val legacyDocs = prefsRepo.drainLegacyRecentDocuments()
      recentRepo.migrateLegacyIfEmpty(legacyDocs)
      PdfDocumentManager.pruneCaches(appContext, keepDocumentId = _readerState.value.source?.documentId)
      _cacheStats.value = PdfDocumentManager.calculateCacheStats(appContext)
      refreshRecentAccessStatuses()
    }
  }

  suspend fun refreshRecentAccessStatuses() {
    withContext(Dispatchers.IO) {
      val records = recentRepo.getAllSnapshot()
      for (record in records) {
        val status = PdfDocumentManager.probeRecordAccess(appContext, record)
        if (status != record.accessStatus) {
          recentRepo.updateAccessStatus(record.documentId, status)
        }
      }
    }
  }

  fun deleteRecentDocument(record: RecentDocumentRecord) {
    viewModelScope.launch {
      if (_readerState.value.source?.documentId == record.documentId) {
        closeCurrentDocument()
      }
      PdfDocumentManager.removeFromRecent(
        context = appContext,
        repository = recentRepo,
        record = record,
      )
      _cacheStats.value = withContext(Dispatchers.IO) {
        PdfDocumentManager.calculateCacheStats(appContext)
      }
    }
  }

  fun clearAllCaches() {
    viewModelScope.launch {
      val activeDocId = _readerState.value.source?.documentId
      withContext(Dispatchers.IO) {
        PdfDocumentManager.clearAllCaches(appContext, keepDocumentId = activeDocId)
        _cacheStats.value = PdfDocumentManager.calculateCacheStats(appContext)
      }
    }
  }

  fun closeCurrentDocument() {
    loadJob?.cancel()
    loadJob = null
    batchLoadJob?.cancel()
    batchLoadJob = null
    activeSession?.close()
    activeSession = null
    _activeDocumentPrefs.value = null
    _readerState.update {
      ReaderUiState(viewMode = preferences.value.readerViewMode)
    }
  }

  override fun onCleared() {
    super.onCleared()
    loadJob?.cancel()
    batchLoadJob?.cancel()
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
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = preferences.value.readerViewMode)
      }
      try {
        val source = ResolvedPdfSource(
          documentId = documentId,
          displayName = displayName,
          file = file,
          sizeBytes = file.length(),
          lastModifiedMs = file.lastModified(),
          mimeType = "application/pdf",
          accessStatus = DocumentAccessStatus.ACCESSIBLE,
        )
        PdfDocumentCache.putSource(source)
        loadResolvedSource(source)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update {
          it.copy(
            isLoading = false,
            errorMessage = e.message ?: "Failed to open PDF",
          )
        }
      }
    }
  }

  fun openPdfFromUri(uri: Uri) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = preferences.value.readerViewMode)
      }
      try {
        val source = PdfDocumentManager.openFromSafUri(appContext, uri)
        loadResolvedSource(source)
      } catch (c: CancellationException) {
        throw c
      } catch (e: SecurityException) {
        _readerState.update {
          it.copy(
            isLoading = false,
            errorAccessStatus = DocumentAccessStatus.PERMISSION_REVOKED,
            errorMessage = e.message ?: "Access permission was denied for this PDF.",
          )
        }
      } catch (e: Exception) {
        _readerState.update {
          it.copy(
            isLoading = false,
            errorMessage = e.message ?: "Failed to open PDF",
          )
        }
      }
    }
  }

  fun openRecentDocument(record: RecentDocumentRecord) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    loadJob = viewModelScope.launch {
      _readerState.update {
        ReaderUiState(isLoading = true, viewMode = record.lastViewMode)
      }
      try {
        val resolved = PdfDocumentManager.resolveRecentSource(appContext, record)
        if (resolved.accessStatus != DocumentAccessStatus.ACCESSIBLE) {
          recentRepo.updateAccessStatus(record.documentId, resolved.accessStatus)
          val msg = if (resolved.accessStatus == DocumentAccessStatus.PERMISSION_REVOKED) {
            "Access permission for \"${record.displayName}\" was revoked or expired. Please re-select the PDF to continue reading from page ${record.lastPage}."
          } else {
            "\"${record.displayName}\" is no longer available at its previous location. Please re-select the PDF to continue reading from page ${record.lastPage}."
          }
          _readerState.update {
            ReaderUiState(
              source = resolved,
              isLoading = false,
              viewMode = record.lastViewMode,
              currentPage = record.lastPage,
              errorMessage = msg,
              errorAccessStatus = resolved.accessStatus,
            )
          }
          return@launch
        }
        loadResolvedSource(resolved, existingRecord = record)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update {
          it.copy(isLoading = false, errorMessage = e.message ?: "Unable to reopen document")
        }
      }
    }
  }

  fun relinkRecentDocument(documentId: String, newUri: Uri) {
    loadJob?.cancel()
    batchLoadJob?.cancel()
    loadJob = viewModelScope.launch {
      val previousRecord = recentRepo.getById(documentId)
      _readerState.update {
        ReaderUiState(
          isLoading = true,
          viewMode = previousRecord?.lastViewMode ?: preferences.value.readerViewMode,
        )
      }
      try {
        val relinkedSource = PdfDocumentManager.openFromSafUri(
          context = appContext,
          uri = newUri,
          overrideDocumentId = documentId,
        )
        if (previousRecord != null &&
          previousRecord.cacheFingerprint.isNotBlank() &&
          previousRecord.cacheFingerprint != relinkedSource.cacheFingerprint
        ) {
          PdfDocumentCache.invalidateDocument(documentId)
          ReflowDiskCache.invalidateDocument(appContext, documentId)
        }
        val updatedRecord = recentRepo.relinkSafUri(
          oldDocumentId = documentId,
          newContentUri = newUri.toString(),
          newDisplayName = relinkedSource.displayName,
          newSizeBytes = relinkedSource.sizeBytes,
          newLastModifiedMs = relinkedSource.lastModifiedMs,
          newMimeType = relinkedSource.mimeType,
          newCacheFingerprint = relinkedSource.cacheFingerprint,
        ) ?: previousRecord
        loadResolvedSource(relinkedSource, existingRecord = updatedRecord)
      } catch (c: CancellationException) {
        throw c
      } catch (e: Exception) {
        _readerState.update {
          it.copy(
            isLoading = false,
            errorAccessStatus = DocumentAccessStatus.PERMISSION_REVOKED,
            errorMessage = e.message ?: "Unable to relink PDF",
          )
        }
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
        source = source,
      )
    }
    activeSession = created
    return created
  }

  private suspend fun loadResolvedSource(
    source: ResolvedPdfSource,
    existingRecord: RecentDocumentRecord? = null,
  ) {
    val savedRecord = existingRecord ?: recentRepo.getById(source.documentId)
    val legacyPos = if (savedRecord == null) prefsRepo.loadDocumentPosition(source.documentId) else null
    val requestedStartPage = (savedRecord?.lastPage ?: legacyPos?.pageNumber ?: 1).coerceAtLeast(1)
    val startMode = savedRecord?.lastViewMode ?: legacyPos?.viewMode ?: prefsRepo.preferencesFlow.first().readerViewMode
    val restoredBlockId = savedRecord?.lastBlockId ?: legacyPos?.blockId
    val restoredCharOffset = savedRecord?.lastCharOffset ?: legacyPos?.charOffset ?: 0
    val restoredScrollIdx = savedRecord?.scrollItemIndex ?: legacyPos?.scrollItemIndex ?: 0
    val restoredScrollPx = savedRecord?.scrollItemOffsetPx ?: legacyPos?.scrollItemOffsetPx ?: 0

    val baseDocPrefs = savedRecord?.perDocPreferences ?: prefsRepo.preferencesFlow.first()
    _activeDocumentPrefs.value = baseDocPrefs.copy(
      readerViewMode = startMode,
      reflowEnabled = startMode != ReaderViewMode.ORIGINAL,
    )

    val expectedWindow = savedRecord?.pageCount?.takeIf { it > 0 }?.let {
      computePageWindow(requestedStartPage, it)
    } ?: (requestedStartPage..requestedStartPage)

    val cachedDoc = PdfDocumentCache.getDocument(source.documentId)
    val doc = when {
      cachedDoc != null && cachedDoc.pageByNumber(requestedStartPage) != null -> cachedDoc
      else -> {
        val diskDoc = withContext(Dispatchers.IO) {
          ReflowDiskCache.loadDocumentForRange(
            context = appContext,
            documentId = source.documentId,
            expectedFingerprint = source.cacheFingerprint,
            requiredPageRange = expectedWindow,
          )
        }
        if (diskDoc != null && diskDoc.pageByNumber(requestedStartPage) != null) {
          PdfDocumentCache.mergePages(source.documentId, diskDoc)
        } else {
          val session = getOrOpenSession(source)
          val totalPages = session.totalPages.coerceAtLeast(1)
          val window = computePageWindow(requestedStartPage, totalPages)
          val batchDoc = withContext(Dispatchers.Default) {
            session.extractPageRange(window.first, window.last) { cur, total ->
              _readerState.update { it.copy(extractionCurrentPage = cur, extractionTotalPages = total) }
            }
          }
          withContext(Dispatchers.IO) {
            ReflowDiskCache.savePages(appContext, batchDoc, source.cacheFingerprint)
          }
          PdfDocumentCache.mergePages(source.documentId, batchDoc)
        }
      }
    }

    val totalPages = doc.metadata.totalPages.coerceAtLeast(1)
    val startPage = requestedStartPage.coerceIn(1, totalPages)

    recentRepo.upsert(
      RecentDocumentRecord(
        documentId = source.documentId,
        displayName = source.displayName,
        contentUri = source.uri?.toString() ?: savedRecord?.contentUri,
        filePath = if (source.uri != null) "" else (source.file?.absolutePath ?: savedRecord?.filePath.orEmpty()),
        sizeBytes = source.sizeBytes ?: savedRecord?.sizeBytes,
        lastModifiedMs = source.lastModifiedMs ?: savedRecord?.lastModifiedMs,
        mimeType = source.mimeType ?: savedRecord?.mimeType,
        addedAtMs = savedRecord?.addedAtMs ?: System.currentTimeMillis(),
        pageCount = totalPages,
        lastPage = startPage,
        lastBlockId = restoredBlockId,
        lastCharOffset = restoredCharOffset,
        scrollItemIndex = restoredScrollIdx,
        scrollItemOffsetPx = restoredScrollPx,
        lastViewMode = startMode,
        lastOpenedMs = System.currentTimeMillis(),
        accessStatus = DocumentAccessStatus.ACCESSIBLE,
        cacheFingerprint = source.cacheFingerprint,
        perDocPreferences = _activeDocumentPrefs.value,
      ),
    )

    viewModelScope.launch(Dispatchers.IO) {
      PdfDocumentManager.pruneCaches(appContext, keepDocumentId = source.documentId)
      _cacheStats.value = PdfDocumentManager.calculateCacheStats(appContext)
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
        activeBlockId = restoredBlockId,
        restoredScrollBlockId = restoredBlockId,
        restoredScrollIndex = restoredScrollIdx,
        restoredScrollOffsetPx = restoredScrollPx,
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
        val diskDoc = withContext(Dispatchers.IO) {
          ReflowDiskCache.loadDocumentForRange(
            context = appContext,
            documentId = source.documentId,
            expectedFingerprint = source.cacheFingerprint,
            requiredPageRange = range,
          )
        }
        val batchDoc = if (diskDoc != null) {
          diskDoc
        } else {
          val session = getOrOpenSession(source)
          val extracted = withContext(Dispatchers.Default) {
            session.extractPageRange(range.first, range.last)
          }
          withContext(Dispatchers.IO) {
            ReflowDiskCache.savePages(appContext, extracted, source.cacheFingerprint)
          }
          extracted
        }
        val mergedDoc = PdfDocumentCache.mergePages(source.documentId, batchDoc)
        val targetBlock = targetScrollPage?.let { ReflowValidator.findFirstBlockForPage(mergedDoc, it) }
        _readerState.update { current ->
          val updatedMatches = if (current.isSearchOpen && current.searchQuery.isNotBlank()) {
            findMatchesInDocument(mergedDoc, current.searchQuery)
          } else {
            current.searchMatches
          }
          val nextIdx = if (updatedMatches.isEmpty()) {
            -1
          } else {
            current.activeSearchMatchIndex.coerceIn(0, updatedMatches.lastIndex)
          }
          current.copy(
            document = mergedDoc,
            isLoadingMorePages = false,
            loadingBatchRange = null,
            extractionCurrentPage = mergedDoc.pages.size,
            extractionTotalPages = mergedDoc.metadata.totalPages,
            activeBlockId = targetBlock?.id ?: current.activeBlockId,
            restoredScrollBlockId = targetBlock?.id ?: current.restoredScrollBlockId,
            scrollSyncNonce = if (targetScrollPage != null) current.scrollSyncNonce + 1 else current.scrollSyncNonce,
            searchMatches = updatedMatches,
            activeSearchMatchIndex = nextIdx,
          )
        }
        withContext(Dispatchers.IO) {
          _cacheStats.value = PdfDocumentManager.calculateCacheStats(appContext)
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

  fun toggleSearch(open: Boolean) {
    _readerState.update { current ->
      if (!open) {
        current.copy(
          isSearchOpen = false,
          searchQuery = "",
          searchMatches = emptyList(),
          activeSearchMatchIndex = -1,
        )
      } else {
        val matches = if (current.searchQuery.isNotBlank() && current.document != null) {
          findMatchesInDocument(current.document, current.searchQuery)
        } else {
          emptyList()
        }
        current.copy(
          isSearchOpen = true,
          searchMatches = matches,
          activeSearchMatchIndex = if (matches.isNotEmpty()) 0 else -1,
        )
      }
    }
  }

  fun updateSearchQuery(query: String) {
    val doc = _readerState.value.document
    val matches = if (doc != null && query.isNotBlank()) {
      findMatchesInDocument(doc, query)
    } else {
      emptyList()
    }
    _readerState.update {
      it.copy(
        isSearchOpen = true,
        searchQuery = query,
        searchMatches = matches,
        activeSearchMatchIndex = if (matches.isNotEmpty()) 0 else -1,
      )
    }
    matches.firstOrNull()?.let { first ->
      jumpToPage(first.pageNumber, first.blockId)
    }
  }

  fun nextSearchMatch() {
    val matches = _readerState.value.searchMatches
    if (matches.isEmpty()) return
    val nextIdx = (_readerState.value.activeSearchMatchIndex + 1).mod(matches.size)
    val match = matches[nextIdx]
    _readerState.update { it.copy(activeSearchMatchIndex = nextIdx) }
    jumpToPage(match.pageNumber, match.blockId)
  }

  fun previousSearchMatch() {
    val matches = _readerState.value.searchMatches
    if (matches.isEmpty()) return
    val prevIdx = (_readerState.value.activeSearchMatchIndex - 1).mod(matches.size)
    val match = matches[prevIdx]
    _readerState.update { it.copy(activeSearchMatchIndex = prevIdx) }
    jumpToPage(match.pageNumber, match.blockId)
  }

  private fun findMatchesInDocument(doc: ReflowDocument, rawQuery: String): List<ReflowSearchMatch> {
    val q = rawQuery.trim()
    if (q.isEmpty()) return emptyList()
    val results = mutableListOf<ReflowSearchMatch>()
    for (block in doc.allBlocks) {
      val text = block.text
      if (text.isBlank()) continue
      var startIdx = 0
      while (startIdx < text.length) {
        val found = text.indexOf(q, startIndex = startIdx, ignoreCase = true)
        if (found < 0) break
        results.add(
          ReflowSearchMatch(
            pageNumber = block.sourcePage,
            blockId = block.id,
            matchStart = found,
            matchLength = q.length,
          ),
        )
        startIdx = found + q.length.coerceAtLeast(1)
      }
    }
    return results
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
            isSearchOpen = false,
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

    updateReadingPreferences {
      it.copy(readerViewMode = mode, reflowEnabled = mode != ReaderViewMode.ORIGINAL)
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
        isSearchOpen = false,
        currentPage = clamped,
      )
    }
    updateReadingPreferences {
      it.copy(readerViewMode = ReaderViewMode.ORIGINAL, reflowEnabled = false)
    }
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

  private fun updateReadingPreferences(
    transform: (ReflowReadingPreferences) -> ReflowReadingPreferences,
  ) {
    val base = _activeDocumentPrefs.value ?: preferences.value
    val next = transform(base)
    if (_readerState.value.source != null) {
      _activeDocumentPrefs.value = next
    }
    viewModelScope.launch {
      prefsRepo.writePreferences(next)
      persistCurrentPosition()
    }
  }

  fun increaseFontScale() {
    updateReadingPreferences { it.copy(fontScale = (it.fontScale + 0.1f).coerceAtMost(2.0f)) }
  }

  fun decreaseFontScale() {
    updateReadingPreferences { it.copy(fontScale = (it.fontScale - 0.1f).coerceAtLeast(0.75f)) }
  }

  fun setFontScale(scale: Float) {
    updateReadingPreferences { it.copy(fontScale = scale.coerceIn(0.75f, 2.0f)) }
  }

  fun setLineSpacing(multiplier: Float) {
    updateReadingPreferences { it.copy(lineSpacingMultiplier = multiplier) }
  }

  fun setParagraphSpacing(dp: Float) {
    updateReadingPreferences { it.copy(paragraphSpacingDp = dp) }
  }

  fun setHorizontalMargin(dp: Float) {
    updateReadingPreferences { it.copy(horizontalMarginDp = dp) }
  }

  fun setFontFamily(family: ReaderFontFamily) {
    updateReadingPreferences { it.copy(fontFamily = family) }
  }

  fun setThemeMode(mode: ReaderThemeMode) {
    updateReadingPreferences { current ->
      val bg = if (mode == ReaderThemeMode.DARK) {
        com.example.ui.theme.ReaderBgSlateDark.value.let { currentBg(mode) }
      } else {
        currentBg(mode)
      }
      val text = currentText(mode)
      current.copy(themeMode = mode, backgroundColorArgb = bg, textColorArgb = text)
    }
  }

  private fun currentBg(mode: ReaderThemeMode): Int {
    return if (mode == ReaderThemeMode.DARK) {
      android.graphics.Color.rgb(30, 31, 34)
    } else {
      android.graphics.Color.rgb(250, 248, 244)
    }
  }

  private fun currentText(mode: ReaderThemeMode): Int {
    return if (mode == ReaderThemeMode.DARK) {
      android.graphics.Color.rgb(232, 230, 223)
    } else {
      android.graphics.Color.rgb(28, 27, 25)
    }
  }

  fun setBackgroundSwatch(swatch: BackgroundColorSwatch) {
    updateReadingPreferences { current ->
      val nextMode = if (swatch.isDark) ReaderThemeMode.DARK else ReaderThemeMode.LIGHT
      current.copy(
        themeMode = nextMode,
        backgroundColorArgb = android.graphics.Color.argb(
          (swatch.color.alpha * 255).toInt(),
          (swatch.color.red * 255).toInt(),
          (swatch.color.green * 255).toInt(),
          (swatch.color.blue * 255).toInt(),
        ),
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

  fun setBackgroundColorArgb(argb: Int, isDark: Boolean) {
    updateReadingPreferences { current ->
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

  fun setTextColorArgb(argb: Int) {
    updateReadingPreferences { it.copy(textColorArgb = argb) }
  }

  fun setStackedTablesOnNarrow(stacked: Boolean) {
    updateReadingPreferences { it.copy(stackedTablesOnNarrow = stacked) }
  }

  fun setPaginationMode(mode: ReaderPaginationMode) {
    updateReadingPreferences { it.copy(paginationMode = mode) }
  }

  fun setOriginalScrollDirection(direction: OriginalScrollDirection) {
    updateReadingPreferences { it.copy(originalScrollDirection = direction) }
  }

  fun setOriginalTwoColumnMode(enabled: Boolean) {
    updateReadingPreferences { it.copy(originalTwoColumnMode = enabled) }
  }

  fun setFullScreenMode(enabled: Boolean) {
    updateReadingPreferences { it.copy(fullScreenMode = enabled) }
  }

  fun setOriginalCropMode(mode: OriginalCropMode) {
    updateReadingPreferences { it.copy(originalCropMode = mode) }
  }

  fun setAutoCropLevel(level: AutoCropLevel) {
    updateReadingPreferences {
      it.copy(
        originalCropMode = OriginalCropMode.AUTO,
        autoCropLevel = level,
      )
    }
  }

  fun setManualCropInsets(insets: CropInsets) {
    val c = insets.clamped()
    updateReadingPreferences {
      it.copy(
        originalCropMode = OriginalCropMode.MANUAL,
        manualCropLeft = c.left,
        manualCropTop = c.top,
        manualCropRight = c.right,
        manualCropBottom = c.bottom,
      )
    }
  }

  fun clearError() {
    _readerState.update {
      it.copy(errorMessage = null, errorAccessStatus = DocumentAccessStatus.ACCESSIBLE)
    }
  }

  private suspend fun persistCurrentPosition() {
    val state = _readerState.value
    val source = state.source ?: return
    val doc = state.document ?: return
    val block = doc.allBlocks.firstOrNull { it.id == state.activeBlockId }
      ?: ReflowValidator.findFirstBlockForPage(doc, state.currentPage)
    val pos = DocumentReadingPosition(
      documentId = source.documentId,
      pageNumber = state.currentPage,
      blockId = block?.id,
      charOffset = block?.startCharOffset ?: 0,
      scrollItemIndex = state.restoredScrollIndex,
      scrollItemOffsetPx = state.restoredScrollOffsetPx,
      isReflowMode = state.viewMode == ReaderViewMode.REFLOW,
      updatedAtEpochMs = System.currentTimeMillis(),
      viewMode = state.viewMode,
    )
    val docPrefs = _activeDocumentPrefs.value
    recentRepo.saveReadingState(
      documentId = source.documentId,
      position = pos,
      perDocPreferences = docPrefs,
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
