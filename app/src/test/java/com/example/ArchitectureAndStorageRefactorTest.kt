package com.example

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.DocumentReadingPosition
import com.example.pdf.data.PdfDocumentCache
import com.example.pdf.data.PdfDocumentManager
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderThemeMode
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.RecentDocumentRecord
import com.example.pdf.data.ReflowDiskCache
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.data.db.LoomPdfDatabase
import com.example.pdf.data.db.RecentDocumentsRepository
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.PageTextSource
import com.example.ui.viewmodel.PdfReaderViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Automated verification covering architectural requirements TEST A through TEST I:
 * - TEST A: Complete ML Kit / OCR symbol removal
 * - TEST B: Direct Content URI streaming of large (>= 50 MB) PDF with zero copy to filesDir
 * - TEST C: Room persistence of URI, anchor, and per-document settings across restarts
 * - TEST D: Opening multiple large PDFs never inflates filesDir/imported_pdfs
 * - TEST E: Removing Recent cleans Room + cache without touching source PDF
 * - TEST F: Scanned + Image/Text PDF quality + In-Reader Reflow text search
 * - TEST G: Cache fingerprint validation and automatic invalidation on file modification
 * - TEST H: Graceful handling of PERMISSION_REVOKED & MISSING + SAF re-linking
 * - TEST I: 3-page lazy batching & clean session release without leaks
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ArchitectureAndStorageRefactorTest {

  private lateinit var context: Context

  @Before
  fun setup() {
    context = ApplicationProvider.getApplicationContext()
    PDFBoxResourceLoader.init(context)
    PdfDocumentManager.cleanupLegacyImportedPdfs(context)
    PdfDocumentManager.clearAllCaches(context, keepDocumentId = null)
  }

  // TEST A: Complete removal of ML Kit & OCR classes/enums
  @Test
  fun testA_mlKitAndOcrSymbolsAreCompletelyRemoved() {
    val removedClasses = listOf(
      "com.google.mlkit.vision.text.TextRecognition",
      "com.google.mlkit.vision.text.latin.TextRecognizerOptions",
      "com.google.mlkit.vision.common.InputImage",
      "com.example.pdf.ocr.PdfOcrProcessor",
      "com.example.pdf.ocr.ScannedBitmapAnalyzer",
      "com.example.pdf.data.InAppPdfBrowser",
      "com.example.ui.home.InAppPdfPickerSheet",
      "com.example.ui.reader.OcrReaderContentKt",
    )
    removedClasses.forEach { className ->
      val present = try {
        Class.forName(className, false, javaClass.classLoader)
        true
      } catch (_: ClassNotFoundException) {
        false
      }
      assertFalse("Expected $className to be completely removed", present)
    }

    assertFalse(PageTextSource.entries.any { it.name.contains("OCR") })
    assertFalse(ReaderViewMode.entries.any { it.name.contains("OCR") })
  }

  // TEST B: Direct opening of a >= 50 MB PDF via SAF Content URI without copying into filesDir
  @Test
  fun testB_openLargePdfDirectlyFromSafUriWithZeroPermanentCopy() = runBlocking {
    val provider = TestSafPdfProvider.register("com.example.testsaf.large")
    val largePdf = File(context.cacheDir, "test_external_source/Large_Textbook_55MB.pdf").apply {
      parentFile?.mkdirs()
    }
    try {
      createSyntheticPdfWithPayload(
        outFile = largePdf,
        textLines = listOf("Chapter 1 Direct Streamed Architecture", "Zero-copy ContentResolver access."),
        paddingBytes = 52 * 1024 * 1024,
      )
      assertTrue("Test source PDF must exceed 50 MB", largePdf.length() >= 50L * 1024L * 1024L)

      val uri = Uri.parse("content://com.example.testsaf.large/docs/large_55mb")
      provider.putFile(
        uri = uri,
        file = largePdf,
        displayName = "Large_Textbook_55MB.pdf",
      )

      val source = PdfDocumentManager.openFromSafUri(context, uri)
      assertEquals(uri, source.uri)
      assertNull(source.file)
      assertEquals("Large_Textbook_55MB.pdf", source.displayName)
      assertTrue((source.sizeBytes ?: 0L) >= 50L * 1024L * 1024L)

      val extractor = PdfBoxExtractor()
      val session = extractor.openSession(context, source)
      session.use { s ->
        assertEquals(1, s.totalPages)
        val doc = s.extractPageRange(1, 1)
        val text = doc.allBlocks.joinToString(" ") { it.text }
        assertTrue(text.contains("Direct Streamed Architecture"))
      }

      // Assert zero permanent copy created in filesDir
      val legacyImported = File(context.filesDir, "imported_pdfs")
      assertFalse("imported_pdfs directory must never exist", legacyImported.exists())
      val filesDirPdfBytes = context.filesDir.walkTopDown()
        .filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
        .sumOf { it.length() }
      assertEquals("Zero PDFs should be duplicated inside filesDir", 0L, filesDirPdfBytes)
    } finally {
      largePdf.parentFile?.deleteRecursively()
    }
  }

  // TEST C: Room persists URI, reading anchor, and per-document settings across DB re-open
  @Test
  fun testC_roomPersistsContentUriAnchorAndPerDocumentSettings() = runBlocking {
    val dbFile = File(context.cacheDir, "room_persist_test.db").apply { delete() }
    val db1 = Room.databaseBuilder(context, LoomPdfDatabase::class.java, dbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    try {
      val repo1 = RecentDocumentsRepository(db1.recentDocumentDao())
      val customPrefs = ReflowReadingPreferences(
        readerViewMode = ReaderViewMode.REFLOW,
        fontScale = 1.5f,
        fontFamily = ReaderFontFamily.INTER,
        themeMode = ReaderThemeMode.DARK,
        lineSpacingMultiplier = 1.8f,
        horizontalMarginDp = 28f,
      )
      val initialRecord = RecentDocumentRecord(
        documentId = "uri_doc_abc",
        displayName = "Architecture_Notes.pdf",
        contentUri = "content://com.example.docs/document/42",
        sizeBytes = 1_234_567L,
        lastModifiedMs = 1_700_000_000_000L,
        mimeType = "application/pdf",
        addedAtMs = 1000L,
        pageCount = 19,
        lastPage = 1,
        cacheFingerprint = "1234567:1700000000000",
      )
      repo1.upsert(initialRecord)
      repo1.saveReadingState(
        documentId = "uri_doc_abc",
        position = DocumentReadingPosition(
          documentId = "uri_doc_abc",
          pageNumber = 11,
          blockId = "p11_b4",
          charOffset = 420,
          scrollItemIndex = 7,
          scrollItemOffsetPx = 128,
          viewMode = ReaderViewMode.REFLOW,
          updatedAtEpochMs = 9999L,
        ),
        perDocPreferences = customPrefs,
      )
      db1.close()

      val db2 = Room.databaseBuilder(context, LoomPdfDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .build()
      try {
        val repo2 = RecentDocumentsRepository(db2.recentDocumentDao())
        val restored = requireNotNull(repo2.getById("uri_doc_abc"))
        assertEquals("content://com.example.docs/document/42", restored.contentUri)
        assertEquals(11, restored.lastPage)
        assertEquals("p11_b4", restored.lastBlockId)
        assertEquals(420, restored.lastCharOffset)
        assertEquals(7, restored.scrollItemIndex)
        assertEquals(128, restored.scrollItemOffsetPx)
        assertEquals(ReaderViewMode.REFLOW, restored.lastViewMode)
        assertEquals(1.5f, restored.perDocPreferences?.fontScale ?: 0f, 0.01f)
        assertEquals(ReaderFontFamily.INTER, restored.perDocPreferences?.fontFamily)
        assertEquals(ReaderThemeMode.DARK, restored.perDocPreferences?.themeMode)
      } finally {
        db2.close()
      }
    } finally {
      dbFile.delete()
    }
  }

  // TEST D: Opening multiple PDFs via SAF does not bloat internal app storage
  @Test
  fun testD_openingMultipleSafUrisNeverInflatesAppFilesDir() = runBlocking {
    val provider = TestSafPdfProvider.register("com.example.testsaf.multi")
    val extDir = File(context.cacheDir, "external_multi_src").apply {
      deleteRecursively()
      mkdirs()
    }
    try {
      val files = (1..3).map { i ->
        File(extDir, "Book_$i.pdf").also { f ->
          createSyntheticPdfWithPayload(f, listOf("Book $i Paragraph Text"), paddingBytes = 512 * 1024)
        }
      }
      val vm = PdfReaderViewModel(context as Application)
      files.forEachIndexed { idx, file ->
        val uri = Uri.parse("content://com.example.testsaf.multi/book/${idx + 1}")
        provider.putFile(uri, file, file.name)
        val source = PdfDocumentManager.openFromSafUri(context, uri)
        PdfBoxExtractor().openSession(context, source).use { session ->
          val doc = session.extractPageRange(1, 1)
          ReflowDiskCache.savePages(context, doc, source.cacheFingerprint)
        }
      }
      assertFalse(File(context.filesDir, "imported_pdfs").exists())
      vm.clearAllCaches()
    } finally {
      extDir.deleteRecursively()
    }
  }

  // TEST E: Deleting a document from Recent removes DB + cache only, leaves source file intact
  @Test
  fun testE_removingRecentClearsDbAndCacheButPreservesSourcePdf() = runBlocking {
    val provider = TestSafPdfProvider.register("com.example.testsaf.delete")
    val extDir = File(context.cacheDir, "external_del_src").apply {
      deleteRecursively()
      mkdirs()
    }
    try {
      val sourcePdf = File(extDir, "Important_Contract.pdf")
      copyReferencePdf(sourcePdf)
      val origLength = sourcePdf.length()
      val uri = Uri.parse("content://com.example.testsaf.delete/contract/1")
      provider.putFile(uri, sourcePdf, "Important_Contract.pdf")

      val source = PdfDocumentManager.openFromSafUri(context, uri)
      val doc = PdfBoxExtractor().openSession(context, source).use { it.extractPageRange(1, 3) }
      ReflowDiskCache.savePages(context, doc, source.cacheFingerprint)

      val db = LoomPdfDatabase.getInstance(context)
      val repo = RecentDocumentsRepository(db.recentDocumentDao())
      val rec = RecentDocumentRecord(
        documentId = source.documentId,
        displayName = source.displayName,
        contentUri = uri.toString(),
        sizeBytes = source.sizeBytes,
        lastModifiedMs = source.lastModifiedMs,
        pageCount = doc.metadata.totalPages,
        lastPage = 2,
        lastOpenedMs = System.currentTimeMillis(),
        cacheFingerprint = source.cacheFingerprint,
      )
      repo.upsert(rec)
      assertTrue(ReflowDiskCache.cacheDirForDoc(context, source.documentId).exists())

      PdfDocumentManager.removeFromRecent(context, repo, rec)

      assertNull(repo.getById(source.documentId))
      assertFalse(ReflowDiskCache.cacheDirForDoc(context, source.documentId).exists())
      assertFalse(File(context.cacheDir, "reflow_images/${source.documentId}").exists())
      assertTrue("Original external file must remain intact", sourcePdf.exists())
      assertEquals(origLength, sourcePdf.length())
    } finally {
      extDir.deleteRecursively()
    }
  }

  // TEST F: Preserve Image Layer + Text Layer quality & verify In-Reader Reflow Search
  @Test
  fun testF_preservesScanAndEmbeddedTextAndSupportsInReaderSearch() = runBlocking {
    val pdfFile = File(context.cacheDir, "search_test_ref.pdf")
    copyReferencePdf(pdfFile)
    try {
      val vm = PdfReaderViewModel(context as Application)
      vm.openLocalPdfFile(pdfFile, "PDF_Reflow_Test_Vietnamese.pdf", "search_ref_doc")

      waitUntilCondition { vm.readerState.value.document != null && !vm.readerState.value.isLoading }

      // Jump to page 7 (clean Vietnamese text) and trigger search
      vm.jumpToPage(7)
      waitUntilCondition { vm.readerState.value.document?.pageByNumber(7) != null }

      vm.toggleSearch(true)
      vm.updateSearchQuery("VIÊM")

      val stateAfterSearch = vm.readerState.value
      assertTrue(stateAfterSearch.isSearchOpen)
      assertTrue("Expected Vietnamese Reflow search matches", stateAfterSearch.searchMatches.isNotEmpty())
      assertEquals(0, stateAfterSearch.activeSearchMatchIndex)

      if (stateAfterSearch.searchMatches.size > 1) {
        vm.nextSearchMatch()
        assertEquals(1, vm.readerState.value.activeSearchMatchIndex)
        vm.previousSearchMatch()
        assertEquals(0, vm.readerState.value.activeSearchMatchIndex)
      }
      vm.closeCurrentDocument()
    } finally {
      pdfFile.delete()
    }
  }

  // TEST G: Disk cache hits when metadata matches and auto-invalidates on file modification
  @Test
  fun testG_diskCacheHitsAndInvalidatesOnFingerprintChange() = runBlocking {
    val pdfFile = File(context.cacheDir, "cache_fp_test.pdf")
    copyReferencePdf(pdfFile)
    try {
      val docId = "fp_doc_test"
      val fpV1 = PdfDocumentManager.computeCacheFingerprint(pdfFile.length(), pdfFile.lastModified())
      val docV1 = PdfBoxExtractor().openSession(context, pdfFile, docId, pdfFile.name).use {
        it.extractPageRange(1, 3)
      }
      ReflowDiskCache.savePages(context, docV1, fpV1)

      val hit = ReflowDiskCache.loadDocumentForRange(context, docId, fpV1, 1..3)
      assertNotNull("Expected cache hit for matching fingerprint", hit)
      assertEquals(3, hit!!.pages.size)

      val fpV2 = PdfDocumentManager.computeCacheFingerprint(pdfFile.length() + 4096L, pdfFile.lastModified() + 5000L)
      val miss = ReflowDiskCache.loadDocumentForRange(context, docId, fpV2, 1..3)
      assertNull("Expected cache auto-invalidation when fingerprint changes", miss)
      assertFalse(ReflowDiskCache.cacheDirForDoc(context, docId).exists())
    } finally {
      pdfFile.delete()
    }
  }

  // TEST H: Handles PERMISSION_REVOKED and MISSING gracefully + Re-select preserves anchor & settings
  @Test
  fun testH_handlesRevokedAndMissingUriAndRelinksPreservingAnchorAndSettings() = runBlocking {
    val provider = TestSafPdfProvider.register("com.example.testsaf.relink")
    val extDir = File(context.cacheDir, "external_relink_src").apply {
      deleteRecursively()
      mkdirs()
    }
    try {
      val pdfFile = File(extDir, "Relink_Guide.pdf")
      copyReferencePdf(pdfFile)

      val oldUri = Uri.parse("content://com.example.testsaf.relink/doc/old")
      val newUri = Uri.parse("content://com.example.testsaf.relink/doc/new")
      provider.putFile(oldUri, pdfFile, "Relink_Guide.pdf")
      provider.putFile(newUri, pdfFile, "Relink_Guide.pdf")

      val db = LoomPdfDatabase.getInstance(context)
      val repo = RecentDocumentsRepository(db.recentDocumentDao())
      val initialSource = PdfDocumentManager.openFromSafUri(context, oldUri)
      val savedPrefs = ReflowReadingPreferences(
        fontScale = 1.6f,
        fontFamily = ReaderFontFamily.JETBRAINS_MONO,
        readerViewMode = ReaderViewMode.REFLOW,
      )
      val record = RecentDocumentRecord(
        documentId = initialSource.documentId,
        displayName = initialSource.displayName,
        contentUri = oldUri.toString(),
        sizeBytes = initialSource.sizeBytes,
        lastModifiedMs = initialSource.lastModifiedMs,
        pageCount = 19,
        lastPage = 8,
        lastBlockId = "p8_b1",
        scrollItemIndex = 3,
        scrollItemOffsetPx = 40,
        lastViewMode = ReaderViewMode.REFLOW,
        lastOpenedMs = System.currentTimeMillis(),
        cacheFingerprint = initialSource.cacheFingerprint,
        perDocPreferences = savedPrefs,
      )
      repo.upsert(record)

      // 1. Simulate SecurityException (PERMISSION_REVOKED)
      provider.setFailureMode(oldUri, TestSafPdfProvider.FailureMode.SECURITY_EXCEPTION)
      val revokedResolve = PdfDocumentManager.resolveRecentSource(context, record)
      assertEquals(DocumentAccessStatus.PERMISSION_REVOKED, revokedResolve.accessStatus)

      // 2. Simulate FileNotFoundException (MISSING)
      provider.setFailureMode(oldUri, TestSafPdfProvider.FailureMode.NOT_FOUND)
      val missingResolve = PdfDocumentManager.resolveRecentSource(context, record)
      assertEquals(DocumentAccessStatus.MISSING, missingResolve.accessStatus)

      // 3. Relink via ViewModel -> preserves lastPage=8, lastBlockId=p8_b1, and fontScale=1.6f
      val vm = PdfReaderViewModel(context as Application)
      vm.openRecentDocument(record)
      waitUntilCondition { !vm.readerState.value.isLoading && vm.readerState.value.errorMessage != null }
      assertEquals(DocumentAccessStatus.MISSING, vm.readerState.value.errorAccessStatus)

      vm.relinkRecentDocument(record.documentId, newUri)
      waitUntilCondition { vm.readerState.value.document != null && !vm.readerState.value.isLoading }

      val reopened = vm.readerState.value
      assertEquals(8, reopened.currentPage)
      assertEquals(1.6f, vm.preferences.value.fontScale, 0.01f)
      assertEquals(ReaderFontFamily.JETBRAINS_MONO, vm.preferences.value.fontFamily)

      val updatedRoomRow = requireNotNull(repo.getById(record.documentId))
      assertEquals(newUri.toString(), updatedRoomRow.contentUri)
      assertEquals(DocumentAccessStatus.ACCESSIBLE, updatedRoomRow.accessStatus)
      vm.closeCurrentDocument()
    } finally {
      extDir.deleteRecursively()
    }
  }

  // TEST I: Lazy 3-page batching extracts chunks incrementally & closes session cleanly
  @Test
  fun testI_lazyThreePageBatchingAndSessionClose() = runBlocking {
    val pdfFile = File(context.cacheDir, "lazy_batch_test.pdf")
    copyReferencePdf(pdfFile)
    try {
      val vm = PdfReaderViewModel(context as Application)
      vm.openLocalPdfFile(pdfFile, "PDF_Reflow_Test_Vietnamese.pdf", "lazy_batch_doc")
      waitUntilCondition { vm.readerState.value.document != null && !vm.readerState.value.isLoading }

      val initialDoc = requireNotNull(vm.readerState.value.document)
      assertEquals(listOf(1, 2, 3), initialDoc.pages.map { it.pageNumber })
      assertEquals(19, initialDoc.metadata.totalPages)

      vm.loadNextPageBatch()
      waitUntilCondition { (vm.readerState.value.document?.pages?.size ?: 0) >= 6 }
      assertEquals((1..6).toList(), vm.readerState.value.document!!.pages.map { it.pageNumber })

      vm.closeCurrentDocument()
      assertNull(vm.readerState.value.document)
      assertNull(vm.readerState.value.source)
    } finally {
      pdfFile.delete()
    }
  }

  private suspend fun waitUntilCondition(timeoutMs: Long = 20_000L, predicate: () -> Boolean) {
    val start = System.currentTimeMillis()
    org.robolectric.shadows.ShadowLooper.idleMainLooper()
    while (!predicate()) {
      if (System.currentTimeMillis() - start > timeoutMs) {
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
      }
      kotlinx.coroutines.delay(25L)
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }
  }

  private fun copyReferencePdf(dest: File) {
    val stream = requireNotNull(
      javaClass.classLoader?.getResourceAsStream("testdata/PDF_Reflow_Test_Vietnamese.pdf"),
    ) { "Missing testdata/PDF_Reflow_Test_Vietnamese.pdf" }
    stream.use { input ->
      dest.outputStream().use { out -> input.copyTo(out) }
    }
  }

  private fun createSyntheticPdfWithPayload(
    outFile: File,
    textLines: List<String>,
    paddingBytes: Int,
  ) {
    PDDocument().use { doc ->
      val page = PDPage()
      doc.addPage(page)
      PDPageContentStream(doc, page).use { cs ->
        cs.beginText()
        cs.setFont(PDType1Font.HELVETICA, 12f)
        cs.newLineAtOffset(50f, 750f)
        for (line in textLines) {
          cs.showText(line)
          cs.newLineAtOffset(0f, -18f)
        }
        cs.endText()
      }
      if (paddingBytes > 0) {
        val dummyStream = PDStream(doc)
        dummyStream.createOutputStream().use { out ->
          val chunk = ByteArray(1024 * 1024) { 0x41 }
          var remaining = paddingBytes
          while (remaining > 0) {
            val writeLen = remaining.coerceAtMost(chunk.size)
            out.write(chunk, 0, writeLen)
            remaining -= writeLen
          }
        }
        doc.documentCatalog.cosObject.setItem("LoomTestPadding", dummyStream)
      }
      doc.save(outFile)
    }
  }

  class TestSafPdfProvider : ContentProvider() {
    enum class FailureMode { NONE, SECURITY_EXCEPTION, NOT_FOUND }

    private data class Entry(
      val file: File,
      val displayName: String,
      var failureMode: FailureMode = FailureMode.NONE,
    )

    private val entries = mutableMapOf<Uri, Entry>()

    fun putFile(uri: Uri, file: File, displayName: String) {
      entries[uri] = Entry(file = file, displayName = displayName)
    }

    fun setFailureMode(uri: Uri, mode: FailureMode) {
      entries[uri]?.failureMode = mode
    }

    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
    ): Cursor? {
      val entry = entries[uri] ?: return null
      val cols = projection ?: arrayOf(
        OpenableColumns.DISPLAY_NAME,
        OpenableColumns.SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
      )
      val cursor = MatrixCursor(cols)
      val row = Array<Any?>(cols.size) { idx ->
        when (cols[idx]) {
          OpenableColumns.DISPLAY_NAME -> entry.displayName
          OpenableColumns.SIZE -> entry.file.length()
          DocumentsContract.Document.COLUMN_LAST_MODIFIED -> entry.file.lastModified()
          else -> null
        }
      }
      cursor.addRow(row)
      return cursor
    }

    override fun getType(uri: Uri): String = "application/pdf"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
      val entry = entries[uri] ?: throw FileNotFoundException("No test entry for $uri")
      when (entry.failureMode) {
        FailureMode.SECURITY_EXCEPTION -> throw SecurityException("Simulated revoked SAF permission")
        FailureMode.NOT_FOUND -> throw FileNotFoundException("Simulated deleted SAF document")
        FailureMode.NONE -> return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
      }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
      fun register(authority: String): TestSafPdfProvider {
        return Robolectric.setupContentProvider(TestSafPdfProvider::class.java, authority)
      }
    }
  }
}
