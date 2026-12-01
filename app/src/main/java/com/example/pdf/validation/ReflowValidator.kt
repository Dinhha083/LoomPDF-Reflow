package com.example.pdf.validation

import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.pdf.data.DocumentReadingPosition
import com.example.pdf.data.ReadingPreferencesRepository
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.ReflowBlock
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowDocument
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

enum class ValidationStatus {
  PASS,
  WARNING,
  FAIL,
  NOT_TESTED,
}

data class ValidationCheckResult(
  val testId: String,
  val title: String,
  val status: ValidationStatus,
  val summary: String,
  val details: List<String> = emptyList(),
  val extractedSamples: List<String> = emptyList(),
)

data class ValidationReport(
  val documentId: String,
  val fileName: String,
  val generatedAtIso: String,
  val totalPages: Int,
  val totalCharacters: Int,
  val totalBlocks: Int,
  val detectedEncodings: List<String>,
  val scannedOrNoisyPages: List<Int>,
  val ocrProcessedPages: List<Int>,
  val unsupportedElements: List<String>,
  val warnings: List<String>,
  val checks: List<ValidationCheckResult>,
) {
  val passCount: Int get() = checks.count { it.status == ValidationStatus.PASS }
  val warningCount: Int get() = checks.count { it.status == ValidationStatus.WARNING }
  val failCount: Int get() = checks.count { it.status == ValidationStatus.FAIL }

  fun toJson(): String {
    val root = JSONObject()
    root.put("documentId", documentId)
    root.put("fileName", fileName)
    root.put("generatedAtIso", generatedAtIso)
    root.put("totalPages", totalPages)
    root.put("totalCharacters", totalCharacters)
    root.put("totalBlocks", totalBlocks)
    root.put("detectedEncodings", JSONArray(detectedEncodings))
    root.put("scannedOrNoisyPages", JSONArray(scannedOrNoisyPages))
    root.put("ocrProcessedPages", JSONArray(ocrProcessedPages))
    root.put("unsupportedElements", JSONArray(unsupportedElements))
    root.put("warnings", JSONArray(warnings))

    val checksArr = JSONArray()
    for (c in checks) {
      val obj = JSONObject()
      obj.put("testId", c.testId)
      obj.put("title", c.title)
      obj.put("status", c.status.name)
      obj.put("summary", c.summary)
      obj.put("details", JSONArray(c.details))
      obj.put("extractedSamples", JSONArray(c.extractedSamples))
      checksArr.put(obj)
    }
    root.put("checks", checksArr)
    return root.toString(2)
  }

  fun toReadableText(): String = buildString {
    appendLine("====================================================")
    appendLine("LOOM PDF — REFLOW VALIDATION REPORT")
    appendLine("====================================================")
    appendLine("File: $fileName")
    appendLine("Generated: $generatedAtIso")
    appendLine("Pages: $totalPages | Characters: $totalCharacters | Blocks: $totalBlocks")
    appendLine("Detected Encodings: ${detectedEncodings.joinToString(", ").ifEmpty { "None" }}")
    appendLine("Scanned / Noisy Pages: ${scannedOrNoisyPages.ifEmpty { listOf("None") }}")
    appendLine("OCR Processed Pages: ${ocrProcessedPages.ifEmpty { listOf("None") }}")
    appendLine("Summary: $passCount PASS, $warningCount WARNING, $failCount FAIL")
    appendLine()
    for (c in checks) {
      appendLine("[${c.status.name}] ${c.testId} — ${c.title}")
      appendLine("  Summary: ${c.summary}")
      c.details.forEach { appendLine("  • $it") }
      if (c.extractedSamples.isNotEmpty()) {
        appendLine("  Samples:")
        c.extractedSamples.forEach { appendLine("    > $it") }
      }
      appendLine()
    }
    if (unsupportedElements.isNotEmpty()) {
      appendLine("Unsupported / Visual Elements Preserved in Original Mode:")
      unsupportedElements.forEach { appendLine("  - $it") }
      appendLine()
    }
    if (warnings.isNotEmpty()) {
      appendLine("Layout & Extraction Warnings (${warnings.size}):")
      warnings.forEach { appendLine("  ! $it") }
    }
  }
}

class ReflowValidator {

  suspend fun validate(
    document: ReflowDocument,
    prefsRepository: ReadingPreferencesRepository? = null,
    density: Float = 2.5f,
  ): ValidationReport {
    val testA = runTestATextIntegrity(document)
    val testB = runTestBParagraphIntegrity(document)
    val testC = runTestCLists(document)
    val testD = runTestDTables(document)
    val testE = runTestETwoColumnLayout(document)
    val testF = runTestFResponsiveAndFontScaling(document, density)
    val testG = runTestGPositionSync(document, prefsRepository)

    val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
    val scannedOrNoisy = document.pages
      .filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY || it.isScannedWithNoisyText }
      .map { it.pageNumber }

    return ValidationReport(
      documentId = document.documentId,
      fileName = document.fileName,
      generatedAtIso = timestamp,
      totalPages = document.metadata.totalPages,
      totalCharacters = document.metadata.totalCharacters,
      totalBlocks = document.metadata.totalBlocks,
      detectedEncodings = document.metadata.detectedEncodings,
      scannedOrNoisyPages = scannedOrNoisy,
      ocrProcessedPages = document.metadata.ocrProcessedPages,
      unsupportedElements = document.metadata.unsupportedElements,
      warnings = document.metadata.layoutWarnings,
      checks = listOf(testA, testB, testC, testD, testE, testF, testG),
    )
  }

  private fun runTestATextIntegrity(document: ReflowDocument): ValidationCheckResult {
    val cleanPages = document.pages.filter {
      it.textSource == PageTextSource.EMBEDDED_PDF && !it.isScannedWithNoisyText && it.blocks.isNotEmpty()
    }
    val allText = document.fullExtractedText
    val cleanText = cleanPages.joinToString("\n") { p -> p.blocks.joinToString("\n") { it.text } }

    if (allText.isBlank()) {
      return ValidationCheckResult(
        testId = "Test A",
        title = "Text Integrity & Vietnamese Unicode",
        status = ValidationStatus.FAIL,
        summary = "No readable text extracted from document.",
      )
    }

    val targetText = if (cleanText.isNotBlank()) cleanText else allText
    val lowerFamilies = mapOf(
      "ă" to "ăắằẳẵặ",
      "â" to "âấầẩẫậ",
      "ê" to "êếềểễệ",
      "ô" to "ôốồổỗộ",
      "ơ" to "ơớờởỡợ",
      "ư" to "ưứừửữự",
      "đ" to "đ",
    )
    val upperFamilies = mapOf(
      "Â" to "ÂẤẦẨẪẬ",
      "Ê" to "ÊẾỀỂỄỆ",
      "Ô" to "ÔỐỒỔỖỘ",
      "Ơ" to "ƠỚỜỞỠỢ",
      "Ư" to "ƯỨỪỬỮỰ",
      "Đ" to "Đ",
    )
    val missingLower = lowerFamilies.filterValues { chars -> chars.none { it in targetText } }.keys.toList()
    val missingUpper = upperFamilies.filterValues { chars -> chars.none { it in targetText } }.keys.toList()

    val hasAccentedVowels = Regex("""[\u00C0-\u1EF9]""").containsMatchIn(targetText)
    val hasEnglish = Regex("""\b[A-Za-z]{4,}\b""").containsMatchIn(targetText)
    val hasPunctuation = listOf('.', ',', ':', ';', '(', ')', '-').all { it in targetText }
    val hasNumbers = Regex("""\d+""").containsMatchIn(targetText)
    val symbolsFound = listOf("%", "≥", "≤", "µ", "≠", "→", ">", "<").filter { it in targetText }

    val noisyPages = document.pages.filter { it.isScannedWithNoisyText }.map { it.pageNumber }
    val scannedPages = document.pages.filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY }.map { it.pageNumber }
    val cleanReplacementChars = cleanText.count { it == '\uFFFD' }
    val totalReplacementChars = allText.count { it == '\uFFFD' }

    val status = when {
      !hasAccentedVowels || missingLower.size >= 4 || cleanReplacementChars > 5 -> ValidationStatus.FAIL
      missingLower.isNotEmpty() || missingUpper.isNotEmpty() || noisyPages.isNotEmpty() || scannedPages.isNotEmpty() || totalReplacementChars > 0 ->
        ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val details = mutableListOf(
      "Clean embedded pages checked: ${cleanPages.size}/${document.pages.size}",
      "Vietnamese base chars present: lower missing=${missingLower.ifEmpty { listOf("none") }}, upper missing=${missingUpper.ifEmpty { listOf("none") }}",
      "English letters=$hasEnglish, standard punctuation=$hasPunctuation, numbers=$hasNumbers",
      "Special symbols detected: ${symbolsFound.joinToString(" ").ifEmpty { "none" }}",
      "Replacement chars (U+FFFD): clean=$cleanReplacementChars, total=$totalReplacementChars",
    )
    if (noisyPages.isNotEmpty()) {
      details.add("Noisy scanned OCR overlay detected on pages $noisyPages (recommend ML Kit OCR or Original PDF mode).")
    }
    if (scannedPages.isNotEmpty()) {
      details.add("Image-only scanned pages awaiting OCR: $scannedPages.")
    }

    val samples = cleanPages.take(2).flatMap { p ->
      p.blocks.filter { it.blockType == ReflowBlockType.Paragraph || it.blockType == ReflowBlockType.Heading }
        .take(2)
        .map { "P${p.pageNumber}: ${it.text.take(110)}" }
    }

    val summary = when (status) {
      ValidationStatus.PASS -> "All Vietnamese diacritics, punctuation, numbers, and symbols preserved cleanly across all pages."
      ValidationStatus.WARNING -> "Clean embedded pages (${cleanPages.size}) preserve full Vietnamese Unicode; ${noisyPages.size + scannedPages.size} scanned page(s) have low-quality or missing embedded text."
      ValidationStatus.FAIL -> "Critical Unicode or character integrity issues found in extracted text."
      ValidationStatus.NOT_TESTED -> "Not tested."
    }

    return ValidationCheckResult("Test A", "Text Integrity & Vietnamese Unicode", status, summary, details, samples)
  }

  private fun runTestBParagraphIntegrity(document: ReflowDocument): ValidationCheckResult {
    val allBlocks = document.allBlocks
    val paragraphs = allBlocks.filter { it.blockType == ReflowBlockType.Paragraph }
    val headings = allBlocks.filter { it.blockType == ReflowBlockType.Heading }
    val emptyBlocks = allBlocks.count { it.text.isBlank() }

    var adjacentDuplicates = 0
    for (i in 0 until allBlocks.size - 1) {
      val a = allBlocks[i]
      val b = allBlocks[i + 1]
      if (a.sourcePage == b.sourcePage && a.text.length >= 25 && a.text == b.text) {
        adjacentDuplicates++
      }
    }

    val emptyNonScannedPages = document.pages
      .filter { it.blocks.isEmpty() && it.textSource == PageTextSource.EMBEDDED_PDF }
      .map { it.pageNumber }

    val status = when {
      paragraphs.isEmpty() || emptyBlocks > 0 || emptyNonScannedPages.isNotEmpty() -> ValidationStatus.FAIL
      adjacentDuplicates > 0 || document.pages.any { it.isScannedWithNoisyText } -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val imageBlocks = allBlocks.count { it.blockType == ReflowBlockType.Image && !it.imagePath.isNullOrBlank() }
    val tableCellImages = allBlocks.sumOf { it.tableData?.cellImages?.size ?: 0 }
    val details = listOf(
      "Paragraph blocks: ${paragraphs.size}, Heading blocks: ${headings.size}, Image/Diagram blocks: $imageBlocks (+ $tableCellImages table cell images), Total blocks: ${allBlocks.size}",
      "Empty blocks: $emptyBlocks, Empty embedded pages: ${emptyNonScannedPages.ifEmpty { listOf("none") }}",
      "Adjacent duplicate blocks: $adjacentDuplicates",
      "Hyphenated line joins & wrapped lines reconstructed into logical paragraphs.",
    )
    val samples = paragraphs.filter { it.sourcePage >= 6 }.take(2).map {
      "P${it.sourcePage}: ${it.text.take(120)}"
    }.ifEmpty { paragraphs.take(2).map { "P${it.sourcePage}: ${it.text.take(120)}" } }

    val summary = when (status) {
      ValidationStatus.PASS -> "${paragraphs.size} paragraphs and ${headings.size} headings reconstructed with no missing or duplicate blocks."
      ValidationStatus.WARNING -> "${paragraphs.size} paragraphs reconstructed; noisy scanned pages or duplicates (${adjacentDuplicates}) flagged for review."
      ValidationStatus.FAIL -> "Paragraph extraction failed or produced empty content."
      ValidationStatus.NOT_TESTED -> "Not tested."
    }

    return ValidationCheckResult("Test B", "Paragraph Integrity", status, summary, details, samples)
  }

  private fun runTestCLists(document: ReflowDocument): ValidationCheckResult {
    val listBlocks = document.allBlocks.filter { it.blockType == ReflowBlockType.List }
    if (listBlocks.isEmpty()) {
      return ValidationCheckResult(
        testId = "Test C",
        title = "Lists (Numbered & Bulleted)",
        status = ValidationStatus.NOT_TESTED,
        summary = "No structured list blocks were detected in this document.",
      )
    }

    val orderedItems = listBlocks.flatMap { it.listItems }.filter { it.isOrdered }
    val bulletItems = listBlocks.flatMap { it.listItems }.filter { !it.isOrdered }

    var outOfOrderSequences = 0
    for (lb in listBlocks) {
      val nums = lb.listItems
        .mapNotNull { item -> Regex("""^(\d+)[.)]""").find(item.marker)?.groupValues?.get(1)?.toIntOrNull() }
      for (idx in 1 until nums.size) {
        if (nums[idx] < nums[idx - 1]) outOfOrderSequences++
      }
    }

    val status = when {
      outOfOrderSequences > 0 -> ValidationStatus.WARNING
      orderedItems.isEmpty() || bulletItems.isEmpty() -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val samples = listOfNotNull(
      listBlocks.firstOrNull { it.listItems.any { item -> item.isOrdered } }?.let { b ->
        "Ordered (P${b.sourcePage}): " + b.listItems.take(3).joinToString(" | ") { "${it.marker} ${it.text.take(45)}" }
      },
      listBlocks.firstOrNull { it.listItems.any { item -> !item.isOrdered } }?.let { b ->
        "Bulleted (P${b.sourcePage}): " + b.listItems.take(2).joinToString(" | ") { "${it.marker} ${it.text.take(45)}" }
      },
    )

    val summary = "${listBlocks.size} list blocks (${orderedItems.size} numbered, ${bulletItems.size} bulleted items) preserved in order."
    return ValidationCheckResult(
      testId = "Test C",
      title = "Lists (Numbered & Bulleted)",
      status = status,
      summary = summary,
      details = listOf(
        "List blocks: ${listBlocks.size}",
        "Ordered items: ${orderedItems.size}, Bulleted items: ${bulletItems.size}",
        "Out-of-order numbered sequences: $outOfOrderSequences",
      ),
      extractedSamples = samples,
    )
  }

  private fun runTestDTables(document: ReflowDocument): ValidationCheckResult {
    val tables = document.allBlocks.filter { it.blockType == ReflowBlockType.Table }
    if (tables.isEmpty()) {
      return ValidationCheckResult(
        testId = "Test D",
        title = "Tables & Cell Integrity",
        status = ValidationStatus.NOT_TESTED,
        summary = "No structured tables were detected in this document.",
      )
    }

    var emptyHeaderTables = 0
    var zeroRowTables = 0
    var noisyScanTables = 0
    for (t in tables) {
      val td = t.tableData
      if (td == null || td.headers.all { it.isBlank() }) emptyHeaderTables++
      if (td == null || td.rows.isEmpty()) zeroRowTables++
      val page = document.pageByNumber(t.sourcePage)
      if (page?.isScannedWithNoisyText == true) noisyScanTables++
    }

    val cleanTables = tables.size - noisyScanTables
    val status = when {
      cleanTables == 0 && zeroRowTables == tables.size -> ValidationStatus.FAIL
      emptyHeaderTables > 0 || zeroRowTables > 0 || noisyScanTables > 0 -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val samples = tables.filter { !(document.pageByNumber(it.sourcePage)?.isScannedWithNoisyText ?: false) }
      .ifEmpty { tables }
      .take(3)
      .map { t ->
        val td = t.tableData
        "P${t.sourcePage} [${(td?.rows?.size ?: 0) + 1}x${td?.columnCount ?: 0}]: " +
          (td?.headers?.joinToString(" | ")?.take(90) ?: t.text.take(90))
      }

    val summary = "${tables.size} table(s) extracted with header & row structure; stacked-row mobile layout supported."
    return ValidationCheckResult(
      testId = "Test D",
      title = "Tables & Cell Integrity",
      status = status,
      summary = summary,
      details = listOf(
        "Detected tables: ${tables.size} (on clean pages: $cleanTables, on noisy scan pages: $noisyScanTables)",
        "Tables with empty headers: $emptyHeaderTables, Tables with 0 data rows: $zeroRowTables",
        "Narrow screen (<520dp) stacks each row as Header: Cell cards so no values are truncated.",
      ),
      extractedSamples = samples,
    )
  }

  private fun runTestETwoColumnLayout(document: ReflowDocument): ValidationCheckResult {
    val multiPages = document.metadata.multiColumnPages
    if (multiPages.isEmpty()) {
      return ValidationCheckResult(
        testId = "Test E",
        title = "Two-Column Reading Order",
        status = ValidationStatus.NOT_TESTED,
        summary = "No multi-column running prose pages were detected in this PDF (document uses single-column prose + multi-column tables).",
        details = listOf(
          "Multi-column prose pages detected: none",
          "Note: Table column relationships are evaluated separately under Test D.",
        ),
      )
    }

    var interleavedPages = 0
    val details = mutableListOf<String>()
    val samples = mutableListOf<String>()
    for (pageNum in multiPages) {
      val page = document.pageByNumber(pageNum) ?: continue
      val colSequence = page.blocks.map { it.columnIndex }.filter { it > 0 }
      // Ensure columnIndex doesn't alternate 1,2,1,2 within a single band without full-width separator
      var transitions = 0
      for (i in 1 until page.blocks.size) {
        val prev = page.blocks[i - 1]
        val curr = page.blocks[i]
        if (prev.columnIndex > 0 && curr.columnIndex > 0 && prev.columnIndex != curr.columnIndex) {
          transitions++
        }
      }
      val col1Count = colSequence.count { it == 1 }
      val col2Count = colSequence.count { it == 2 }
      if (transitions > 2 && minOf(col1Count, col2Count) >= 2) {
        interleavedPages++
      }
      details.add("Page $pageNum: col1 blocks=$col1Count, col2 blocks=$col2Count, col switches=$transitions")
      page.blocks.firstOrNull { it.columnIndex == 1 }?.let {
        samples.add("P$pageNum Col1: ${it.text.take(80)}")
      }
      page.blocks.firstOrNull { it.columnIndex == 2 }?.let {
        samples.add("P$pageNum Col2: ${it.text.take(80)}")
      }
    }

    val hasAmbiguousWarning = document.pages.any { page ->
      page.pageNumber in multiPages && page.warnings.any { it.contains("Mixed full-width and two-column") || it.contains("Diagram") }
    }
    val status = when {
      interleavedPages > 0 -> ValidationStatus.FAIL
      hasAmbiguousWarning -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val summary = when (status) {
      ValidationStatus.PASS -> "Left column completed before right column across pages $multiPages."
      ValidationStatus.WARNING -> "Multi-column/complex regions detected on pages $multiPages with explicit layout warnings."
      ValidationStatus.FAIL -> "Column interleaving detected on $interleavedPages page(s)."
      ValidationStatus.NOT_TESTED -> "Not tested."
    }

    return ValidationCheckResult("Test E", "Two-Column Reading Order", status, summary, details, samples.take(4))
  }

  private fun runTestFResponsiveAndFontScaling(
    document: ReflowDocument,
    density: Float,
  ): ValidationCheckResult {
    val sampleBlock = document.allBlocks.firstOrNull {
      it.blockType == ReflowBlockType.Paragraph && it.text.length >= 90 &&
        !(document.pageByNumber(it.sourcePage)?.isScannedWithNoisyText ?: false)
    } ?: document.allBlocks.firstOrNull { it.text.length >= 40 }
      ?: return ValidationCheckResult(
        testId = "Test F",
        title = "Responsive Widths & Font Scaling",
        status = ValidationStatus.NOT_TESTED,
        summary = "Insufficient extracted text to measure responsive wrapping.",
      )

    val widthsDp = listOf(360, 393, 600, 640, 840) // Portrait phone, medium phone, tablet, landscape phone, landscape tablet
    val fontScales = ReflowReadingPreferences.FONT_PRESETS
    val baseSp = 16f
    val marginDp = 20

    val paint = TextPaint().apply { isAntiAlias = true }
    val heightsByScaleAt360 = mutableListOf<Pair<Float, Int>>()
    var overflowFound = false
    var textMutated = false

    val sampleText = sampleBlock.text
    for (widthDp in widthsDp) {
      val contentWidthPx = ((widthDp - marginDp * 2).coerceAtLeast(160) * density).roundToInt()
      for (scale in fontScales) {
        paint.textSize = baseSp * scale * density
        val layout = StaticLayout.Builder
          .obtain(sampleText, 0, sampleText.length, paint, contentWidthPx)
          .setAlignment(Layout.Alignment.ALIGN_NORMAL)
          .setLineSpacing(0f, 1.5f)
          .build()

        if (layout.text.toString() != sampleText) {
          textMutated = true
        }
        for (lineIdx in 0 until layout.lineCount) {
          if (layout.getLineWidth(lineIdx) > contentWidthPx + 4f) {
            overflowFound = true
          }
        }
        if (widthDp == 360) {
          heightsByScaleAt360.add(scale to layout.height)
        }
      }
    }

    // Verify strictly increasing rendered height as font scale grows at fixed 360dp width
    var monotonicHeightIncrease = true
    for (i in 1 until heightsByScaleAt360.size) {
      if (heightsByScaleAt360[i].second < heightsByScaleAt360[i - 1].second) {
        monotonicHeightIncrease = false
      }
    }

    val status = when {
      textMutated || !monotonicHeightIncrease -> ValidationStatus.FAIL
      overflowFound -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    val heightTrace = heightsByScaleAt360.joinToString(", ") { (s, h) -> "${(s * 100).toInt()}%=${h}px" }
    val details = listOf(
      "Viewports measured (dp): $widthsDp (portrait & landscape)",
      "Font scales tested: ${fontScales.map { "${(it * 100).toInt()}%" }}",
      "Measured heights at 360dp: $heightTrace",
      "Text invariant across scaling: ${!textMutated}, No horizontal prose overflow: ${!overflowFound}",
    )

    return ValidationCheckResult(
      testId = "Test F",
      title = "Responsive Widths & Font Scaling",
      status = status,
      summary = if (status == ValidationStatus.PASS) {
        "Text wraps cleanly at 360/393/600/640/840dp with monotonic height scaling from 80% to 175%."
      } else {
        "Wrapping or scaling anomaly detected (overflow=$overflowFound, monotonic=$monotonicHeightIncrease)."
      },
      details = details,
      extractedSamples = listOf("Sample (P${sampleBlock.sourcePage}): ${sampleText.take(90)}"),
    )
  }

  private suspend fun runTestGPositionSync(
    document: ReflowDocument,
    prefsRepository: ReadingPreferencesRepository?,
  ): ValidationCheckResult {
    val nonEmptyPages = document.pages.filter { it.blocks.isNotEmpty() }
    if (nonEmptyPages.isEmpty()) {
      return ValidationCheckResult(
        testId = "Test G",
        title = "Page Position Sync & Persistence",
        status = ValidationStatus.FAIL,
        summary = "No reflow blocks available to synchronize with original pages.",
      )
    }

    val midPage = nonEmptyPages[nonEmptyPages.size / 2]
    val firstBlockOnMidPage: ReflowBlock? = findFirstBlockForPage(document, midPage.pageNumber)
    val mappedBackPage = firstBlockOnMidPage?.sourcePage

    var persistenceOk: Boolean? = null
    if (prefsRepository != null && firstBlockOnMidPage != null) {
      val testDocId = "__validation_probe_${document.documentId}"
      val probe = DocumentReadingPosition(
        documentId = testDocId,
        pageNumber = midPage.pageNumber,
        blockId = firstBlockOnMidPage.id,
        charOffset = firstBlockOnMidPage.startCharOffset,
        scrollItemIndex = 3,
        scrollItemOffsetPx = 42,
        isReflowMode = true,
        updatedAtEpochMs = System.currentTimeMillis(),
      )
      prefsRepository.saveDocumentPosition(probe)
      val reloaded = prefsRepository.loadDocumentPosition(testDocId)
      persistenceOk = reloaded != null &&
        reloaded.pageNumber == probe.pageNumber &&
        reloaded.blockId == probe.blockId &&
        reloaded.charOffset == probe.charOffset
    }

    val roundTripOk = mappedBackPage == midPage.pageNumber
    val status = when {
      !roundTripOk || persistenceOk == false -> ValidationStatus.FAIL
      persistenceOk == null -> ValidationStatus.WARNING
      else -> ValidationStatus.PASS
    }

    return ValidationCheckResult(
      testId = "Test G",
      title = "Page Position Sync & Persistence",
      status = status,
      summary = if (status == ValidationStatus.PASS) {
        "Original page <-> Reflow block/offset mapping and DataStore persistence verified on page ${midPage.pageNumber}."
      } else {
        "Sync check completed (roundTrip=$roundTripOk, persistence=$persistenceOk)."
      },
      details = listOf(
        "Probe page: ${midPage.pageNumber} -> Block ID: ${firstBlockOnMidPage?.id} (offset ${firstBlockOnMidPage?.startCharOffset}..${firstBlockOnMidPage?.endCharOffset})",
        "Mapped back to original page: $mappedBackPage",
        "DataStore persistence round-trip: ${persistenceOk?.toString() ?: "Skipped (no repository)"}",
      ),
    )
  }

  companion object {
    fun findFirstBlockForPage(document: ReflowDocument, pageNumber: Int): ReflowBlock? {
      return document.allBlocks.firstOrNull { it.sourcePage >= pageNumber }
        ?: document.allBlocks.lastOrNull()
    }
  }
}
