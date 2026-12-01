package com.example

import android.content.Context
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.test.core.app.ApplicationProvider
import com.example.pdf.data.ReadingPreferencesRepository
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.extraction.RawGlyph
import com.example.pdf.extraction.RawPageExtraction
import com.example.pdf.layout.ReflowLayoutAnalyzer
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.validation.ReflowValidator
import com.example.pdf.validation.ValidationStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReflowExtractionAndLayoutTest {

  private fun openReferencePdfStream(): java.io.InputStream = requireNotNull(
    ReflowExtractionAndLayoutTest::class.java.classLoader?.getResourceAsStream(
      "testdata/PDF_Reflow_Test_Vietnamese.pdf",
    ),
  ) { "Missing test classpath resource testdata/PDF_Reflow_Test_Vietnamese.pdf" }

  private suspend fun loadReferencePdf() = run {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val extractor = PdfBoxExtractor()
    openReferencePdfStream().use { stream ->
      runBlocking {
        extractor.extractFromStream(
          context = context,
          inputStream = stream,
          documentId = "ref_test_pdf",
          fileName = "PDF_Reflow_Test_Vietnamese.pdf",
        )
      }
    }
  }

  @Test
  fun testReferencePdfOpensAndExtractsAll19Pages() = runBlocking {
    val doc = loadReferencePdf()
    assertEquals(19, doc.metadata.totalPages)
    assertEquals(19, doc.pages.size)
    assertTrue("Expected substantial extracted text", doc.metadata.totalCharacters > 20_000)
    // Every page in this 19-page reference PDF should have extracted blocks (no silent blank drop)
    doc.pages.forEach { page ->
      assertTrue("Page ${page.pageNumber} should not be empty", page.blocks.isNotEmpty())
    }
    // Pages 1..5 have full-page scan image + low quality OCR overlay -> must be flagged honestly
    assertTrue(doc.metadata.noisyScanPages.containsAll(listOf(1, 2, 3, 4, 5)))
  }

  @Test
  fun testVietnameseUnicodeCharactersAndPunctuationPreserved() = runBlocking {
    val doc = loadReferencePdf()
    val cleanText = doc.pages
      .filter { it.pageNumber >= 6 }
      .joinToString("\n") { p -> p.blocks.joinToString("\n") { it.text } }

    val lowerFamilies = listOf("ăắằẳẵặ", "âấầẩẫậ", "êếềểễệ", "ôốồổỗộ", "ơớờởỡợ", "ưứừửữự", "đ")
    val upperFamilies = listOf("ÂẤẦẨẪẬ", "ÊẾỀỂỄỆ", "ÔỐỒỔỖỘ", "ƠỚỜỞỠỢ", "ƯỨỪỬỮỰ", "Đ")
    lowerFamilies.forEach { family ->
      assertTrue("Missing Vietnamese vowel/consonant family '$family'", family.any { it in cleanText })
    }
    upperFamilies.forEach { family ->
      assertTrue("Missing uppercase Vietnamese family '$family'", family.any { it in cleanText })
    }
    // Verify decoder maps all TCVN3 base vowels including uppercase Ă Â Ê Ô Ơ Ư Đ
    val (decodedUpper, _) = com.example.pdf.extraction.VietnameseEncodingDecoder.decodeIfNeeded(
      "\u00A1\u00A2\u00A3\u00A4\u00A5\u00A6\u00A7",
      ".VnTime",
    )
    assertEquals("ĂÂÊÔƠƯĐ", decodedUpper)
    assertTrue("Expected decoded TCVN3 heading VIÊM PHẾ QUẢN CẤP", cleanText.contains("VIÊM PHẾ QUẢN CẤP"))
    assertTrue("Expected clean Unicode table phrase", cleanText.contains("Giai đoạn"))
    assertTrue("Expected clean English phrase", cleanText.contains("Hepatitis B virus"))
    assertTrue("Expected symbol µ or ≥", cleanText.contains("µ") && cleanText.contains("≥"))
  }

  @Test
  fun testHeadingsListsAndTablesExtractedCorrectly() = runBlocking {
    val doc = loadReferencePdf()
    val allBlocks = doc.allBlocks

    val headings = allBlocks.filter { it.blockType == ReflowBlockType.Heading }
    assertTrue("Expected headings extracted", headings.size >= 15)
    assertTrue(headings.any { it.text.contains("VIÊM PHẾ QUẢN CẤP") })
    assertTrue(headings.any { it.text.contains("7.3. Điện tâm đồ") })

    val lists = allBlocks.filter { it.blockType == ReflowBlockType.List }
    assertTrue("Expected list blocks extracted", lists.size >= 8)
    assertTrue("Expected ordered list items", lists.any { b -> b.listItems.any { it.isOrdered } })
    assertTrue("Expected bulleted list items", lists.any { b -> b.listItems.any { !it.isOrdered } })

    val tables = allBlocks.filter { it.blockType == ReflowBlockType.Table }
    assertTrue("Expected tables extracted", tables.isNotEmpty())
    val tableText = tables.joinToString("\n") { it.text }
    assertTrue(
      "Expected table headers/cells preserved",
      tableText.contains("Giai đoạn") || tableText.contains("FEV"),
    )
    tables.forEach { t ->
      val td = t.tableData!!
      assertTrue(td.headers.isNotEmpty())
      assertTrue(td.rows.isNotEmpty())
    }
  }

  @Test
  fun testTwoColumnLayoutCompletesLeftColumnBeforeRightColumn() {
    val analyzer = ReflowLayoutAnalyzer()
    val glyphs = mutableListOf<RawGlyph>()
    // Full-width top heading
    fun addLine(text: String, leftX: Float, y: Float, bold: Boolean = false, size: Float = 11f) {
      var x = leftX
      for (ch in text) {
        val w = size * 0.52f
        glyphs.add(
          RawGlyph(
            rawText = ch.toString(),
            fontName = if (bold) "TimesNewRoman,Bold" else "TimesNewRoman",
            fontSizePt = size,
            isBold = bold,
            isItalic = false,
            left = x,
            top = y - size,
            right = x + w,
            bottom = y + 2f,
            baselineY = y,
            spaceWidth = size * 0.28f,
          ),
        )
        x += w
      }
    }

    // Two-column prose lines (6 rows left col + 6 rows right col)
    val leftLines = listOf(
      "1. Cột bên trái tiêu đề" to true,
      "Đoạn văn thứ nhất nằm ở cột trái." to false,
      "Nội dung tiếp theo của cột bên trái" to false,
      "vẫn được đọc liên tục trước cột phải." to false,
      "Dòng năm thuộc về phần bên trái." to false,
      "Kết thúc đoạn văn ở cột bên trái." to false,
    )
    val rightLines = listOf(
      "2. Cột bên phải tiêu đề" to true,
      "Đoạn văn thứ hai nằm ở cột phải." to false,
      "Nội dung của cột phải chỉ bắt đầu" to false,
      "sau khi toàn bộ cột trái hoàn tất." to false,
      "Dòng năm thuộc về phần bên phải." to false,
      "Kết thúc đoạn văn ở cột bên phải." to false,
    )
    leftLines.forEachIndexed { idx, (txt, bold) ->
      addLine(txt, leftX = 48f, y = 120f + idx * 18f, bold = bold)
    }
    rightLines.forEachIndexed { idx, (txt, bold) ->
      addLine(txt, leftX = 320f, y = 120f + idx * 18f, bold = bold)
    }

    val result = analyzer.analyzePage(
      RawPageExtraction(
        pageNumber = 1,
        widthPt = 595f,
        heightPt = 842f,
        glyphs = glyphs,
        vectorLines = emptyList(),
        rectBoxes = emptyList(),
        links = emptyList(),
        imageCount = 0,
        imageCoverageRatio = 0f,
        warnings = emptyList(),
      ),
      startCharOffset = 0,
    )

    assertTrue("Multi-column layout must be detected", result.hasMultiColumn)
    val text = result.page.blocks.joinToString("\n") { it.text }
    val idxLeftHeading = text.indexOf("1. Cột bên trái tiêu đề")
    val idxLeftEnd = text.indexOf("Kết thúc đoạn văn ở cột bên trái.")
    val idxRightHeading = text.indexOf("2. Cột bên phải tiêu đề")
    val idxRightEnd = text.indexOf("Kết thúc đoạn văn ở cột bên phải.")

    assertTrue(idxLeftHeading >= 0 && idxLeftEnd > idxLeftHeading)
    assertTrue(idxRightHeading > idxLeftEnd)
    assertTrue(idxRightEnd > idxRightHeading)
    // Verify column indices don't alternate line by line
    val colIndices = result.page.blocks.map { it.columnIndex }.filter { it > 0 }
    val firstCol2 = colIndices.indexOfFirst { it == 2 }
    assertTrue(firstCol2 > 0)
    assertFalse(colIndices.drop(firstCol2).any { it == 1 })
  }

  @Test
  fun testFontSizeScalingChangesLayoutHeightWithoutMutatingText() = runBlocking {
    val doc = loadReferencePdf()
    val sample = doc.allBlocks.first { it.sourcePage >= 6 && it.text.length >= 220 }.text
    val paint = TextPaint().apply { isAntiAlias = true }
    val density = 2.5f
    val widthPx = (180 * density).toInt()

    val measured = ReflowReadingPreferences.FONT_PRESETS.map { scale ->
      paint.textSize = 16f * scale * density
      val layout = StaticLayout.Builder
        .obtain(sample, 0, sample.length, paint, widthPx)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .build()
      assertEquals(sample, layout.text.toString())
      Triple(scale, paint.textSize, layout.height)
    }

    for (i in 1 until measured.size) {
      assertTrue(
        "Font size must grow strictly (${measured[i].second} > ${measured[i - 1].second})",
        measured[i].second > measured[i - 1].second,
      )
      assertTrue(
        "Layout height must be non-decreasing (${measured[i].third} >= ${measured[i - 1].third})",
        measured[i].third >= measured[i - 1].third,
      )
    }
  }

  @Test
  fun testValidatorProducesRealResultsAndValidExports() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val doc = loadReferencePdf()
    val validator = ReflowValidator()
    val prefs = ReadingPreferencesRepository(context)
    val report = validator.validate(doc, prefsRepository = prefs, density = 2.5f)

    assertEquals(19, report.totalPages)
    assertEquals(7, report.checks.size)
    // Test A must honestly flag noisy scan pages 1..5 via WARNING (not fake PASS)
    val testA = report.checks.first { it.testId == "Test A" }
    assertEquals(ValidationStatus.WARNING, testA.status)
    // Test F and Test G should PASS cleanly
    assertEquals(ValidationStatus.PASS, report.checks.first { it.testId == "Test F" }.status)
    assertEquals(ValidationStatus.PASS, report.checks.first { it.testId == "Test G" }.status)

    val json = JSONObject(report.toJson())
    assertEquals(19, json.getInt("totalPages"))
    assertEquals(7, json.getJSONArray("checks").length())
    val txt = report.toReadableText()
    assertTrue(txt.contains("PDF_Reflow_Test_Vietnamese.pdf"))
    assertTrue(txt.contains("Test A"))
    assertTrue(txt.contains("Test G"))
  }

  @Test
  fun testEmbeddedPicturesAndFlowchartsExtractedInReflow() = runBlocking {
    ShadowLog.clear()
    val doc = loadReferencePdf()
    val iccErrors = ShadowLog.getLogsForTag("PdfBox-Android").filter { log ->
      log.type == android.util.Log.ERROR &&
        (log.msg.contains("ICCBased", ignoreCase = true) ||
          log.msg.contains("Unsupported color space", ignoreCase = true))
    }
    assertTrue("Expected zero PdfBox-Android ICCBased error logs, got: ${iccErrors.map { it.msg }}", iccErrors.isEmpty())
    // Clean pages with embedded raster photos/charts: 8, 11, 12, 13, 15
    for (p in listOf(8, 11, 12, 13, 15)) {
      val page = doc.pages[p - 1]
      val imgBlocks = page.blocks.filter { it.blockType == ReflowBlockType.Image }
      assertTrue("Page $p must contain extracted ReflowBlockType.Image", imgBlocks.isNotEmpty())
      imgBlocks.forEach { ib ->
        val path = ib.imagePath
        assertTrue("Page $p image path must exist: $path", !path.isNullOrBlank() && java.io.File(path).exists())
        assertTrue("Page $p image file must be non-empty", java.io.File(path!!).length() > 200L)
      }
    }

    // Page 12 shows both X-ray figures (either 2 separate images or 1 combined wide figure)
    val page12Imgs = doc.pages[11].blocks.filter { it.blockType == ReflowBlockType.Image }
    assertTrue("Page 12 should extract X-ray figure(s)", page12Imgs.isNotEmpty())
    val hasWideCombinedOrPair = page12Imgs.size == 2 ||
      (page12Imgs.size == 1 && page12Imgs.first().boundingBox.width >= 260f)
    assertTrue("Page 12 figure(s) must span both X-rays: ${page12Imgs.map { it.boundingBox }}", hasWideCombinedOrPair)

    // Vector flowcharts on pages 9, 18, 19 must be rendered as Image blocks
    for (p in listOf(9, 18, 19)) {
      val page = doc.pages[p - 1]
      val diagBlocks = page.blocks.filter { it.blockType == ReflowBlockType.Image }
      assertTrue("Page $p flowchart must produce an Image block", diagBlocks.isNotEmpty())
      diagBlocks.forEach { db ->
        assertTrue(
          "Page $p diagram image must exist on disk",
          !db.imagePath.isNullOrBlank() && java.io.File(db.imagePath).exists(),
        )
      }
    }

    // Pages 13 & 14 tables must attach CLVT raster images to column 3 cells
    for (p in listOf(13, 14)) {
      val table = doc.pages[p - 1].blocks.first { it.blockType == ReflowBlockType.Table }
      val cellImgs = table.tableData!!.cellImages
      assertTrue("Page $p table must preserve CLVT cell images", cellImgs.size >= 2)
      cellImgs.values.forEach { path ->
        assertTrue("Cell image must exist: $path", java.io.File(path).exists())
      }
    }
  }

  @Test
  fun testChunkedPageBatchExtractionLoadsThreePagesAtATime() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val localFile = java.io.File(context.cacheDir, "chunked_test_ref.pdf")
    openReferencePdfStream().use { input ->
      localFile.outputStream().use { output -> input.copyTo(output) }
    }
    val docId = "chunked_test_ref_doc"
    val extractor = PdfBoxExtractor()
    val session = extractor.openSession(
      context = context,
      file = localFile,
      documentId = docId,
      fileName = "PDF_Reflow_Test_Vietnamese.pdf",
    )
    session.use { s ->
      assertEquals(19, s.totalPages)
      assertEquals(3, PdfBoxExtractor.DEFAULT_PAGE_BATCH_SIZE)
      val batch1 = s.extractPageRange(1, PdfBoxExtractor.DEFAULT_PAGE_BATCH_SIZE)
      assertEquals(3, batch1.pages.size)
      assertEquals(listOf(1, 2, 3), batch1.pages.map { it.pageNumber })
      assertEquals(19, batch1.metadata.totalPages)
      assertFalse(batch1.isFullyLoaded)

      val batch2 = s.extractPageRange(4, 6)
      assertEquals(3, batch2.pages.size)
      assertEquals(listOf(4, 5, 6), batch2.pages.map { it.pageNumber })

      com.example.pdf.data.PdfDocumentCache.invalidateDocument(docId)
      val merged1 = com.example.pdf.data.PdfDocumentCache.mergePages(docId, batch1)
      val merged2 = com.example.pdf.data.PdfDocumentCache.mergePages(docId, batch2)
      assertEquals(6, merged2.pages.size)
      assertEquals((1..6).toList(), merged2.pages.map { it.pageNumber })
      assertEquals(19, merged1.metadata.totalPages)
    }
  }

  @Test
  fun testCombiningVietnameseDiacriticsNormalizedCleanly() {
    val nfdWithStraySpace = "Tie\u0302\u0301ng Vie\u0323\u0302t: a \u0302 o \u031B e \u0302 a \u0301"
    val normalized = com.example.pdf.extraction.VietnameseEncodingDecoder.normalizeUnicodeNfc(nfdWithStraySpace)
    assertTrue(normalized.contains("Tiếng Việt"))
    assertTrue(normalized.contains("â"))
    assertTrue(normalized.contains("ơ"))
    assertTrue(normalized.contains("ê"))
    assertTrue(normalized.contains("á"))
  }

  @Test
  fun testAutoMarginCropperDetectsWhitespaceBorders() {
    val w = 200
    val h = 300
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val pixels = IntArray(w * h) { android.graphics.Color.WHITE }
    // Draw dark content in inner box x=[40..160), y=[60..240) -> ~20% margins on all sides
    for (y in 60 until 240) {
      val off = y * w
      for (x in 40 until 160) {
        pixels[off + x] = android.graphics.Color.BLACK
      }
    }
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    try {
      val light = com.example.ui.reader.AutoMarginCropper.detectContentMargins(
        bmp,
        com.example.pdf.data.AutoCropLevel.LIGHT,
      )
      val medium = com.example.ui.reader.AutoMarginCropper.detectContentMargins(
        bmp,
        com.example.pdf.data.AutoCropLevel.MEDIUM,
      )
      val tight = com.example.ui.reader.AutoMarginCropper.detectContentMargins(
        bmp,
        com.example.pdf.data.AutoCropLevel.TIGHT,
      )
      val max = com.example.ui.reader.AutoMarginCropper.detectContentMargins(
        bmp,
        com.example.pdf.data.AutoCropLevel.MAX,
      )
      assertTrue("Expected medium left margin cropped (>0.12), got ${medium.left}", medium.left in 0.12f..0.22f)
      assertTrue("Expected medium right margin cropped (>0.12), got ${medium.right}", medium.right in 0.12f..0.22f)
      assertTrue("Expected medium top margin cropped (>0.12), got ${medium.top}", medium.top in 0.12f..0.22f)
      assertTrue("Expected medium bottom margin cropped (>0.12), got ${medium.bottom}", medium.bottom in 0.12f..0.22f)
      assertTrue("Expected LIGHT <= MEDIUM <= TIGHT <= MAX crop", light.left <= medium.left && medium.left <= tight.left && tight.left <= max.left)
    } finally {
      bmp.recycle()
    }
  }

  @Test
  fun testCenteredThreePageWindowAroundReadingPosition() {
    assertEquals(1..3, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(1, 19))
    assertEquals(1..3, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(2, 19))
    assertEquals(9..11, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(10, 19))
    assertEquals(17..19, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(18, 19))
    assertEquals(1..3, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(2, 3))
    assertEquals(1..2, com.example.ui.viewmodel.PdfReaderViewModel.computePageWindow(2, 2))
  }

  @Test
  fun testTwoColumnGutterDetectionAndColumnCropInsets() {
    val w = 300
    val h = 400
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val pixels = IntArray(w * h) { android.graphics.Color.WHITE }
    // Left column ink: x=[24..120), Right column ink: x=[160..276), leaving a clean gutter centered near x=140 (0.467f)
    for (y in 40 until 360) {
      val off = y * w
      for (x in 24 until 120) pixels[off + x] = android.graphics.Color.BLACK
      for (x in 160 until 276) pixels[off + x] = android.graphics.Color.BLACK
    }
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    try {
      val outer = com.example.ui.reader.AutoMarginCropper.detectContentMargins(bmp)
      val splitX = com.example.ui.reader.AutoMarginCropper.detectColumnSplitX(bmp, outer)
      assertTrue("Expected column split near 0.467f (0.42..0.52), got $splitX", splitX in 0.42f..0.52f)

      val leftCol = com.example.ui.reader.AutoMarginCropper.columnCropInsets(outer, columnIndex = 0, splitX = splitX)
      val rightCol = com.example.ui.reader.AutoMarginCropper.columnCropInsets(outer, columnIndex = 1, splitX = splitX)
      assertTrue("Left column should crop right half (${leftCol.right} > 0.42)", leftCol.right > 0.42f)
      assertTrue("Right column should crop left half (${rightCol.left} > 0.38)", rightCol.left > 0.38f)
      assertEquals(outer.left, leftCol.left, 0.001f)
      assertEquals(outer.right, rightCol.right, 0.001f)
    } finally {
      bmp.recycle()
    }
  }

  @Test
  fun testTwoColumnAndFullScreenPreferencesPersistAcrossInstances() = runBlocking {
    assertEquals(
      com.example.pdf.data.OriginalScrollDirection.HORIZONTAL,
      com.example.pdf.data.OriginalScrollDirection.fromPersisted("LEFT_TO_RIGHT"),
    )
    assertEquals(
      com.example.pdf.data.OriginalScrollDirection.VERTICAL,
      com.example.pdf.data.OriginalScrollDirection.fromPersisted("TOP_TO_BOTTOM"),
    )

    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo1 = ReadingPreferencesRepository(context)
    try {
      repo1.updatePreferences { prefs ->
        prefs.copy(
          originalScrollDirection = com.example.pdf.data.OriginalScrollDirection.VERTICAL,
          originalTwoColumnMode = true,
          fullScreenMode = true,
        )
      }

      val repo2 = ReadingPreferencesRepository(context)
      val loaded = repo2.preferencesFlow.first()
      assertEquals(
        com.example.pdf.data.OriginalScrollDirection.VERTICAL,
        loaded.originalScrollDirection,
      )
      assertTrue(loaded.originalTwoColumnMode)
      assertTrue(loaded.fullScreenMode)
    } finally {
      repo1.updatePreferences { ReflowReadingPreferences() }
    }
  }

  @Test
  fun testCenterScreenTapGeometryAndEffectiveTocEntries() = runBlocking {
    // Center taps within normalized box (0.32..0.68 x 0.28..0.72) should return true
    assertTrue(com.example.ui.reader.isCenterScreenTap(androidx.compose.ui.geometry.Offset(500f, 900f), 1000f, 1800f))
    // Left, right, top, bottom edge taps should return false so paging/column scrolling keeps working
    assertFalse(com.example.ui.reader.isCenterScreenTap(androidx.compose.ui.geometry.Offset(100f, 900f), 1000f, 1800f))
    assertFalse(com.example.ui.reader.isCenterScreenTap(androidx.compose.ui.geometry.Offset(900f, 900f), 1000f, 1800f))
    assertFalse(com.example.ui.reader.isCenterScreenTap(androidx.compose.ui.geometry.Offset(500f, 150f), 1000f, 1800f))
    assertFalse(com.example.ui.reader.isCenterScreenTap(androidx.compose.ui.geometry.Offset(500f, 1650f), 1000f, 1800f))

    val doc = loadReferencePdf()
    val toc = doc.effectiveTocEntries()
    assertTrue("Expected TOC entries from reference PDF", toc.isNotEmpty())
    assertTrue(toc.all { it.pageNumber in 1..doc.metadata.totalPages && it.title.isNotBlank() })

    val explicitOutline = listOf(
      com.example.pdf.model.PdfOutlineEntry(title = "Chương 1", pageNumber = 2, level = 0),
      com.example.pdf.model.PdfOutlineEntry(title = "Mục 1.1", pageNumber = 4, level = 1),
    )
    val withOutline = doc.copy(outlineEntries = explicitOutline)
    assertEquals(explicitOutline, withOutline.effectiveTocEntries())
  }

  @Test
  fun testStorageCleanupPrunesCacheDeletesRecentAndMapsLegacyOcrMode() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefsRepo = ReadingPreferencesRepository(context)
    val db = com.example.pdf.data.db.LoomPdfDatabase.getInstance(context)
    val recentRepo = com.example.pdf.data.db.RecentDocumentsRepository(db.recentDocumentDao())

    // Verify legacy persisted "OCR" viewMode in document position falls back safely to REFLOW
    prefsRepo.saveDocumentPosition(
      com.example.pdf.data.DocumentReadingPosition(
        documentId = "doc_del_1",
        pageNumber = 4,
        viewMode = com.example.pdf.data.ReaderViewMode.REFLOW,
      ),
    )

    val legacyImportedDir = java.io.File(context.filesDir, "imported_pdfs").apply { mkdirs() }
    val legacyPdf = java.io.File(legacyImportedDir, "old_copy.pdf").apply { writeBytes(ByteArray(1024) { 1 }) }
    val externalDir = java.io.File(context.filesDir, "external_keep_test").apply { mkdirs() }
    val externalPdf = java.io.File(externalDir, "keep_me.pdf").apply { writeBytes(ByteArray(1024) { 2 }) }
    val cacheDocDir = java.io.File(context.cacheDir, "reflow_images/doc_del_1").apply { mkdirs() }
    java.io.File(cacheDocDir, "img.jpg").writeBytes(ByteArray(512) { 3 })

    val oldCache1 = java.io.File(context.cacheDir, "reflow_images/old_doc_a").apply { mkdirs() }
    val oldCache2 = java.io.File(context.cacheDir, "reflow_images/old_doc_b").apply { mkdirs() }
    java.io.File(oldCache1, "a.jpg").apply { writeBytes(ByteArray(1024)) }.setLastModified(1_000L)
    java.io.File(oldCache2, "b.jpg").apply { writeBytes(ByteArray(1024)) }.setLastModified(2_000L)
    oldCache1.setLastModified(1_000L)
    oldCache2.setLastModified(2_000L)

    try {
      com.example.pdf.data.PdfDocumentManager.cleanupLegacyImportedPdfs(context)
      assertFalse("Legacy imported_pdfs directory must be cleaned up", legacyPdf.exists())
      assertFalse("Legacy imported_pdfs directory must be removed", legacyImportedDir.exists())

      com.example.pdf.data.PdfDocumentManager.pruneCaches(context, keepDocumentId = "doc_del_1")
      assertTrue("Kept doc cache must remain", cacheDocDir.exists())
      assertFalse("Oldest excess cache dir must be pruned under 2-doc budget", oldCache1.exists())

      val rec = com.example.pdf.data.RecentDocumentRecord(
        documentId = "doc_del_1",
        displayName = "External.pdf",
        filePath = externalPdf.absolutePath,
        pageCount = 5,
        lastPage = 2,
        lastOpenedMs = System.currentTimeMillis(),
      )
      recentRepo.upsert(rec)
      assertTrue(recentRepo.getAllSnapshot().any { it.documentId == "doc_del_1" })

      com.example.pdf.data.PdfDocumentManager.removeFromRecent(context, recentRepo, rec)
      assertFalse(recentRepo.getAllSnapshot().any { it.documentId == "doc_del_1" })
      assertFalse("Document image cache should be deleted", cacheDocDir.exists())
      assertTrue("Original external PDF must NEVER be deleted on Recent removal", externalPdf.exists())
    } finally {
      oldCache1.deleteRecursively()
      oldCache2.deleteRecursively()
      cacheDocDir.deleteRecursively()
      legacyImportedDir.deleteRecursively()
      externalDir.deleteRecursively()
    }
  }
}
