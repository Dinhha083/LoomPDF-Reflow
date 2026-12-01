package com.example.pdf.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.pdf.extraction.RawGlyph
import com.example.pdf.extraction.RawPageExtraction
import com.example.pdf.layout.ReflowLayoutAnalyzer
import com.example.pdf.model.OcrVerificationMetrics
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.PdfPageClassification
import com.example.pdf.model.ReflowBlock
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowBoundingBox
import com.example.pdf.model.ReflowDocument
import com.example.pdf.model.ReflowPage
import com.example.pdf.model.ReflowTextStyle
import com.example.pdf.model.TextLayerSelectionDecision
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.Closeable
import java.io.File
import java.text.Normalizer
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class OcrProgress(
  val currentPage: Int,
  val processedCount: Int,
  val totalToProcess: Int,
)

data class OcrObservedElement(
  val text: String,
  val boundsPx: Rect,
)

data class OcrObservedLine(
  val text: String,
  val boundsPx: Rect,
  val confidence: Float?,
  val elements: List<OcrObservedElement>,
)

data class OcrPageObservation(
  val widthPx: Int,
  val heightPx: Int,
  val lines: List<OcrObservedLine>,
)

interface PdfPageBitmapRenderer : Closeable {
  val pageCount: Int
  fun getPageSizePt(pageNumber: Int): Pair<Float, Float>?
  fun renderPageBitmap(pageNumber: Int, scale: Float = 2.0f): Bitmap?
}

interface OcrPageRecognizer : Closeable {
  suspend fun recognize(bitmap: Bitmap): OcrPageObservation
}

class AndroidPdfPageBitmapRenderer(file: File) : PdfPageBitmapRenderer {
  private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  private val renderer: PdfRenderer = PdfRenderer(pfd)

  override val pageCount: Int
    get() = renderer.pageCount

  override fun getPageSizePt(pageNumber: Int): Pair<Float, Float>? {
    val pageIndex = pageNumber - 1
    if (pageIndex !in 0 until renderer.pageCount) return null
    return renderer.openPage(pageIndex).use { pdfPage ->
      pdfPage.width.toFloat().coerceAtLeast(1f) to pdfPage.height.toFloat().coerceAtLeast(1f)
    }
  }

  override fun renderPageBitmap(pageNumber: Int, scale: Float): Bitmap? {
    val pageIndex = pageNumber - 1
    if (pageIndex !in 0 until renderer.pageCount) return null
    return renderer.openPage(pageIndex).use { pdfPage ->
      val w = (pdfPage.width * scale).roundToInt().coerceIn(900, 2400)
      val h = (pdfPage.height * scale).roundToInt().coerceIn(900, 3200)
      Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        pdfPage.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
      }
    }
  }

  override fun close() {
    runCatching { renderer.close() }
    runCatching { pfd.close() }
  }
}

class MlKitOcrPageRecognizer : OcrPageRecognizer {
  private val recognizer: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

  override suspend fun recognize(bitmap: Bitmap): OcrPageObservation {
    val image = InputImage.fromBitmap(bitmap, 0)
    val visionText = suspendCancellableCoroutine<Text> { cont ->
      recognizer.process(image)
        .addOnSuccessListener { result ->
          if (cont.isActive) cont.resume(result)
        }
        .addOnFailureListener { exc ->
          if (cont.isActive) cont.resumeWithException(exc)
        }
    }
    return toObservation(visionText, bitmap.width, bitmap.height)
  }

  override fun close() {
    runCatching { recognizer.close() }
  }

  companion object {
    fun toObservation(visionText: Text, widthPx: Int, heightPx: Int): OcrPageObservation {
      val lines = mutableListOf<OcrObservedLine>()
      for (tb in visionText.textBlocks) {
        for (line in tb.lines) {
          val rect = line.boundingBox ?: continue
          val text = Normalizer.normalize(line.text.trim(), Normalizer.Form.NFC)
          if (text.isEmpty()) continue
          val elements = line.elements.mapNotNull { elem ->
            val eRect = elem.boundingBox ?: return@mapNotNull null
            val eText = Normalizer.normalize(elem.text.trim(), Normalizer.Form.NFC)
            if (eText.isEmpty()) null else OcrObservedElement(eText, eRect)
          }
          val conf = line.confidence.takeIf { it > 0f }
          lines.add(OcrObservedLine(text = text, boundsPx = rect, confidence = conf, elements = elements))
        }
      }
      return OcrPageObservation(widthPx = widthPx, heightPx = heightPx, lines = lines)
    }
  }
}

class PdfOcrProcessor(
  private val layoutAnalyzer: ReflowLayoutAnalyzer = ReflowLayoutAnalyzer(),
  private val bitmapRendererFactory: (File) -> PdfPageBitmapRenderer = { file -> AndroidPdfPageBitmapRenderer(file) },
  private val recognizerFactory: () -> OcrPageRecognizer = { MlKitOcrPageRecognizer() },
) {

  fun openBitmapRenderer(file: File): PdfPageBitmapRenderer = bitmapRendererFactory(file)

  fun openRecognizer(): OcrPageRecognizer = recognizerFactory()

  /**
   * Image-aware verification & OCR recovery for normal Reflow mode.
   * - TRUE_TEXT and EMPTY pages bypass OCR completely.
   * - SCANNED_IMAGE_ONLY pages run Image OCR automatically.
   * - SCANNED_WITH_OCR_LAYER / FULL_PAGE_IMAGE_WITH_OCR_OVERLAY pages are verified line-by-line
   *   and region-by-region against Image OCR, selecting whichever source has higher quality.
   * - Results are cached per (documentId, pageNumber) to avoid duplicate OCR passes.
   */
  suspend fun verifyOrRecoverPageForReflow(
    file: File,
    documentId: String,
    rawPage: RawPageExtraction,
    embeddedPage: ReflowPage,
    imageOutDir: File,
    sharedRenderer: PdfPageBitmapRenderer? = null,
    sharedRecognizer: OcrPageRecognizer? = null,
    useCache: Boolean = true,
  ): ReflowPage = withContext(Dispatchers.Default) {
    val classification = rawPage.pageClassification
    if (classification == PdfPageClassification.TRUE_TEXT || classification == PdfPageClassification.EMPTY) {
      return@withContext embeddedPage
    }

    if (useCache) {
      val cached = OcrResultCache.get(documentId, rawPage.pageNumber)
      if (cached != null) {
        return@withContext cached.reflowPage.copy(pageClassification = classification)
      }
    }

    coroutineContext.ensureActive()

    var localRenderer: PdfPageBitmapRenderer? = null
    var localRecognizer: OcrPageRecognizer? = null
    val renderer = sharedRenderer ?: bitmapRendererFactory(file).also { localRenderer = it }
    val recognizer = sharedRecognizer ?: recognizerFactory().also { localRecognizer = it }

    var bitmap: Bitmap? = null
    try {
      coroutineContext.ensureActive()
      bitmap = renderer.renderPageBitmap(rawPage.pageNumber, scale = 2.0f) ?: return@withContext embeddedPage
      coroutineContext.ensureActive()
      val observation = recognizer.recognize(bitmap)
      coroutineContext.ensureActive()

      if (classification == PdfPageClassification.SCANNED_IMAGE_ONLY) {
        val ocrPage = buildOcrReflowPageFromObservation(
          original = embeddedPage,
          observation = observation,
          bitmap = bitmap,
          imageOutDir = imageOutDir,
          originalRawPage = rawPage,
        )
        val imageLines = OcrTextVerifier.toNormalizedOcrLines(observation, rawPage.widthPt, rawPage.heightPt)
        val metrics = OcrTextVerifier.verifyAndSelect(
          embeddedLines = emptyList(),
          imageOcrLines = imageLines,
          pageWidthPt = rawPage.widthPt,
          pageHeightPt = rawPage.heightPt,
        )
        val resolved = ocrPage.copy(
          pageClassification = classification,
          selectionDecision = metrics.decision,
          verificationMetrics = metrics,
        )
        if (useCache && resolved.blocks.isNotEmpty()) {
          OcrResultCache.put(
            documentId,
            CachedPageOcrEntry(
              pageNumber = rawPage.pageNumber,
              observation = observation,
              reflowPage = resolved,
              verificationMetrics = metrics,
            ),
          )
        }
        return@withContext resolved
      }

      // Page has BOTH image scan background AND embedded OCR text layer -> verify line-by-line & region-by-region
      val embeddedLines = layoutAnalyzer.extractNormalizedLines(rawPage)
      val imageLines = OcrTextVerifier.toNormalizedOcrLines(observation, rawPage.widthPt, rawPage.heightPt)
      val metrics = OcrTextVerifier.verifyAndSelect(
        embeddedLines = embeddedLines,
        imageOcrLines = imageLines,
        pageWidthPt = rawPage.widthPt,
        pageHeightPt = rawPage.heightPt,
      )

      val resolved = if (metrics.decision == TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED) {
        val ocrPage = buildOcrReflowPageFromObservation(
          original = embeddedPage,
          observation = observation,
          bitmap = bitmap,
          imageOutDir = imageOutDir,
          originalRawPage = rawPage,
        )
        val updatedWarnings = ocrPage.warnings.toMutableList().apply {
          add("Page ${rawPage.pageNumber}: ${metrics.reason}")
        }
        ocrPage.copy(
          pageClassification = classification,
          selectionDecision = TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED,
          verificationMetrics = metrics,
          isScannedWithNoisyText = false,
          warnings = updatedWarnings,
        )
      } else {
        // Keep ABBYY / embedded OCR layer because verification confirmed it is as good or better
        val keptWarnings = embeddedPage.warnings
          .filterNot { it.contains("low-quality embedded OCR") }
          .toMutableList()
          .apply {
            add("Page ${rawPage.pageNumber}: ${metrics.reason}")
          }
        embeddedPage.copy(
          pageClassification = classification,
          selectionDecision = TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT,
          verificationMetrics = metrics,
          isScannedWithNoisyText = metrics.embeddedQualityScore < 0.68f,
          warnings = keptWarnings,
        )
      }

      if (useCache) {
        OcrResultCache.put(
          documentId,
          CachedPageOcrEntry(
            pageNumber = rawPage.pageNumber,
            observation = observation,
            reflowPage = resolved,
            verificationMetrics = metrics,
          ),
        )
      }
      return@withContext resolved
    } finally {
      runCatching { bitmap?.recycle() }
      runCatching { localRecognizer?.close() }
      runCatching { localRenderer?.close() }
    }
  }

  suspend fun runOcrOnPages(
    file: File,
    document: ReflowDocument,
    targetPages: List<Int>,
    context: Context? = null,
    forceRerun: Boolean = false,
    onProgress: (OcrProgress) -> Unit = {},
  ): ReflowDocument = withContext(Dispatchers.Default) {
    if (targetPages.isEmpty()) return@withContext document
    val recognizer = recognizerFactory()
    val renderer = bitmapRendererFactory(file)

    val baseCacheDir = context?.cacheDir ?: file.parentFile ?: File(System.getProperty("java.io.tmpdir") ?: ".")
    val imageOutDir = File(baseCacheDir, "reflow_images/${document.documentId}").apply { mkdirs() }

    val updatedPages = document.pages.toMutableList()
    val sortedTargets = targetPages.distinct().filter { it in 1..renderer.pageCount }.sorted()

    try {
      for ((idx, pageNumber) in sortedTargets.withIndex()) {
        coroutineContext.ensureActive()
        onProgress(OcrProgress(pageNumber, idx + 1, sortedTargets.size))

        val listIdx = updatedPages.indexOfFirst { it.pageNumber == pageNumber }
        if (listIdx < 0) continue
        val origPage = updatedPages[listIdx]

        if (!forceRerun) {
          val cached = OcrResultCache.get(document.documentId, pageNumber)
          if (cached != null && cached.reflowPage.textSource == PageTextSource.OCR_GENERATED) {
            updatedPages[listIdx] = cached.reflowPage
            continue
          }
        }

        val bitmap = renderer.renderPageBitmap(pageNumber, scale = 2.0f) ?: continue
        try {
          coroutineContext.ensureActive()
          val observation = recognizer.recognize(bitmap)
          coroutineContext.ensureActive()
          val ocrPage = buildOcrReflowPageFromObservation(
            original = origPage,
            observation = observation,
            bitmap = bitmap,
            imageOutDir = imageOutDir,
          )
          updatedPages[listIdx] = ocrPage
          if (ocrPage.blocks.isNotEmpty()) {
            OcrResultCache.put(
              document.documentId,
              CachedPageOcrEntry(
                pageNumber = pageNumber,
                observation = observation,
                reflowPage = ocrPage,
                verificationMetrics = ocrPage.verificationMetrics,
              ),
            )
          }
        } finally {
          bitmap.recycle()
        }
      }
    } finally {
      runCatching { renderer.close() }
      runCatching { recognizer.close() }
    }

    val ocrPages = updatedPages.filter { it.textSource == PageTextSource.OCR_GENERATED }.map { it.pageNumber }
    val remainingScanned = updatedPages.filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY }.map { it.pageNumber }
    val remainingNoisy = updatedPages.filter { it.isScannedWithNoisyText }.map { it.pageNumber }

    document.copy(
      pages = updatedPages,
      metadata = document.metadata.copy(
        totalCharacters = updatedPages.sumOf { p -> p.blocks.sumOf { it.text.length } },
        totalBlocks = updatedPages.sumOf { it.blocks.size },
        scannedPages = remainingScanned,
        noisyScanPages = remainingNoisy,
        ocrProcessedPages = ocrPages,
      ),
    )
  }

  fun buildOcrReflowPageFromObservation(
    original: ReflowPage,
    observation: OcrPageObservation,
    bitmap: Bitmap?,
    imageOutDir: File,
    originalRawPage: RawPageExtraction? = null,
  ): ReflowPage {
    val pageW = original.widthPt.coerceAtLeast(1f)
    val pageH = original.heightPt.coerceAtLeast(1f)
    val scaleX = observation.widthPx.toFloat() / pageW
    val scaleY = observation.heightPx.toFloat() / pageH
    val scaleFactor = scaleX.coerceAtLeast(0.5f)

    val pixels: IntArray? = if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
      IntArray(bitmap.width * bitmap.height).also { arr ->
        bitmap.getPixels(arr, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
      }
    } else null

    val geometry = if (pixels != null && bitmap != null) {
      ScannedBitmapAnalyzer.detectGridLinesAndBoxes(
        pixels = pixels,
        widthPx = bitmap.width,
        heightPx = bitmap.height,
        scaleFactor = scaleFactor,
      )
    } else {
      ScannedGeometryResult(emptyList(), emptyList())
    }

    // Estimate median dark ink ratio per line to infer bold headings/headers on scanned pages
    val lineDarkRatios = if (pixels != null && bitmap != null) {
      observation.lines.map { line ->
        val boxPt = ReflowBoundingBox(
          left = line.boundsPx.left / scaleX,
          top = line.boundsPx.top / scaleY,
          right = line.boundsPx.right / scaleX,
          bottom = line.boundsPx.bottom / scaleY,
        )
        ScannedBitmapAnalyzer.computeDarkPixelRatio(pixels, bitmap.width, bitmap.height, boxPt, scaleFactor, insetPx = 0)
      }
    } else {
      emptyList()
    }
    val medianDarkRatio = if (lineDarkRatios.isNotEmpty()) {
      lineDarkRatios.sorted()[lineDarkRatios.size / 2].coerceAtLeast(0.05f)
    } else {
      1f
    }

    val glyphs = mutableListOf<RawGlyph>()
    val lineConfRecords = mutableListOf<Pair<ReflowBoundingBox, Float>>()

    observation.lines.forEachIndexed { lineIdx, line ->
      val lineHeightPt = ((line.boundsPx.height() / scaleY) * 0.82f).coerceIn(7.5f, 28f)
      val normalizedFontPt = (lineHeightPt * 2f).roundToInt() / 2f
      val baselineYPt = (line.boundsPx.bottom / scaleY) - normalizedFontPt * 0.16f
      val isBoldHeuristic = lineDarkRatios.getOrNull(lineIdx)?.let { it >= medianDarkRatio * 1.28f } == true
      val lineBoxPt = ReflowBoundingBox(
        left = line.boundsPx.left / scaleX,
        top = line.boundsPx.top / scaleY,
        right = line.boundsPx.right / scaleX,
        bottom = line.boundsPx.bottom / scaleY,
      )
      line.confidence?.let { lineConfRecords.add(lineBoxPt to it) }

      val items = if (line.elements.isNotEmpty()) {
        line.elements
      } else {
        listOf(OcrObservedElement(line.text, line.boundsPx))
      }

      for (elem in items) {
        val leftPt = elem.boundsPx.left / scaleX
        val rightPt = elem.boundsPx.right / scaleX
        val topPt = elem.boundsPx.top / scaleY
        val bottomPt = elem.boundsPx.bottom / scaleY
        glyphs.add(
          RawGlyph(
            rawText = elem.text,
            fontName = "MLKit-OCR",
            fontSizePt = normalizedFontPt,
            isBold = isBoldHeuristic,
            isItalic = false,
            left = leftPt,
            top = topPt,
            right = rightPt,
            bottom = bottomPt,
            baselineY = baselineYPt,
            spaceWidth = normalizedFontPt * 0.30f,
          ),
        )
      }
    }

    val mergedVectorLines = if (originalRawPage != null && originalRawPage.vectorLines.isNotEmpty()) {
      (originalRawPage.vectorLines + geometry.vectorLines).distinct()
    } else {
      geometry.vectorLines
    }
    val mergedRectBoxes = if (originalRawPage != null && originalRawPage.rectBoxes.isNotEmpty()) {
      (originalRawPage.rectBoxes + geometry.rectBoxes).distinct()
    } else {
      geometry.rectBoxes
    }

    val rawPage = RawPageExtraction(
      pageNumber = original.pageNumber,
      widthPt = pageW,
      heightPt = pageH,
      glyphs = glyphs,
      vectorLines = mergedVectorLines,
      rectBoxes = mergedRectBoxes,
      links = originalRawPage?.links.orEmpty(),
      imageCount = originalRawPage?.imageCount ?: 0,
      imageCoverageRatio = original.imageCoverageRatio,
      warnings = emptyList(),
      images = originalRawPage?.images.orEmpty(),
      isOcrSource = true,
      pageClassification = originalRawPage?.pageClassification ?: original.pageClassification,
    )

    val analysis = layoutAnalyzer.analyzePage(rawPage, startCharOffset = 0)
    val workingBlocks = analysis.page.blocks.toMutableList()

    // Extract cropped images for (a) diagram blocks, (b) visual table cells, and (c) non-text raster figures
    if (bitmap != null && pixels != null) {
      imageOutDir.mkdirs()

      // (a) Crop vector/flowchart diagram blocks detected on scanned page
      for (i in workingBlocks.indices) {
        val b = workingBlocks[i]
        if (b.blockType == ReflowBlockType.Image && b.imagePath == null) {
          val outFile = File(imageOutDir, "ocr_p${original.pageNumber}_diag_${i + 1}.jpg")
          val cropped = ScannedBitmapAnalyzer.cropAndSaveRegion(bitmap, b.boundingBox, scaleFactor, outFile)
          if (cropped != null) {
            workingBlocks[i] = b.copy(
              imagePath = cropped.filePath,
              imageWidthPx = cropped.widthPx,
              imageHeightPx = cropped.heightPx,
            )
          }
        }
      }

      // (b) Crop visual thumbnails inside empty scanned table cells
      for (i in workingBlocks.indices) {
        val b = workingBlocks[i]
        val td = b.tableData ?: continue
        val grid = analysis.detectedTableGrids.firstOrNull { boxesOverlap(it.bounds, b.boundingBox) } ?: continue
        val colBounds = grid.columnDividersX
        val rowBounds = grid.rowDividersY
        if (colBounds.size < 2 || rowBounds.size < 3) continue
        val expectedDataRows = rowBounds.size - 2
        if (td.rows.size != expectedDataRows) continue

        val updatedCellImages = td.cellImages.toMutableMap()
        for (dataRowIdx in td.rows.indices) {
          val row = td.rows[dataRowIdx]
          val rTop = rowBounds[dataRowIdx + 1]
          val rBottom = rowBounds[dataRowIdx + 2]
          if (rBottom - rTop < 26f) continue

          for (colIdx in 0 until (colBounds.size - 1)) {
            val cellText = row.getOrNull(colIdx).orEmpty()
            if (cellText.isNotBlank()) continue
            val cellBox = ReflowBoundingBox(colBounds[colIdx], rTop, colBounds[colIdx + 1], rBottom)
            if (cellBox.width < 28f || cellBox.height < 26f) continue
            val darkRatio = ScannedBitmapAnalyzer.computeDarkPixelRatio(
              pixels = pixels,
              widthPx = bitmap.width,
              heightPx = bitmap.height,
              boxPt = cellBox,
              scaleFactor = scaleFactor,
              insetPx = 5,
            )
            if (darkRatio >= 0.06f) {
              val outFile = File(imageOutDir, "ocr_p${original.pageNumber}_t${i + 1}_r${dataRowIdx}_c${colIdx}.jpg")
              val cropped = ScannedBitmapAnalyzer.cropAndSaveRegion(
                bitmap = bitmap,
                boxPt = cellBox,
                scaleFactor = scaleFactor,
                outFile = outFile,
                insetPx = 4,
              )
              if (cropped != null) {
                updatedCellImages["$dataRowIdx:$colIdx"] = cropped.filePath
              }
            }
          }
        }
        if (updatedCellImages != td.cellImages) {
          workingBlocks[i] = b.copy(tableData = td.copy(cellImages = updatedCellImages))
        }
      }

      // (c) Detect standalone raster figures/illustrations not covered by OCR text or tables
      val occupiedRegions = workingBlocks.map { it.boundingBox }
      val picRegions = ScannedBitmapAnalyzer.detectNonTextPictureRegions(
        pixels = pixels,
        widthPx = bitmap.width,
        heightPx = bitmap.height,
        scaleFactor = scaleFactor,
        pageWidthPt = pageW,
        pageHeightPt = pageH,
        occupiedRegionsPt = occupiedRegions,
      )

      val calloutBlocksToRemove = mutableSetOf<Int>()
      val addedImageBlocks = mutableListOf<ReflowBlock>()
      picRegions.forEachIndexed { pIdx, rawRegion ->
        var expanded = rawRegion
        val absorbedTexts = mutableListOf<String>()

        workingBlocks.forEachIndexed { bIdx, b ->
          if (bIdx in calloutBlocksToRemove) return@forEachIndexed
          val isCalloutCandidate = (b.blockType == ReflowBlockType.Paragraph || b.blockType == ReflowBlockType.Unknown) &&
            b.text.length <= 65 &&
            b.boundingBox.width <= pageW * 0.42f &&
            b.boundingBox.top >= rawRegion.top - 14f &&
            b.boundingBox.bottom <= rawRegion.bottom + 14f &&
            horizontalGap(b.boundingBox, rawRegion) <= 75f
          if (isCalloutCandidate) {
            calloutBlocksToRemove.add(bIdx)
            absorbedTexts.add(b.text)
            expanded = ReflowBoundingBox(
              left = min(expanded.left, b.boundingBox.left - 6f).coerceAtLeast(0f),
              top = min(expanded.top, b.boundingBox.top - 6f).coerceAtLeast(0f),
              right = max(expanded.right, b.boundingBox.right + 6f).coerceAtMost(pageW),
              bottom = max(expanded.bottom, b.boundingBox.bottom + 6f).coerceAtMost(pageH),
            )
          }
        }

        val outFile = File(imageOutDir, "ocr_p${original.pageNumber}_fig_${pIdx + 1}.jpg")
        val cropped = ScannedBitmapAnalyzer.cropAndSaveRegion(bitmap, expanded, scaleFactor, outFile)
        if (cropped != null) {
          val label = absorbedTexts.joinToString(" — ").ifBlank {
            "Figure on page ${original.pageNumber}"
          }
          addedImageBlocks.add(
            ReflowBlock(
              id = "p${original.pageNumber}_ocr_fig_${pIdx + 1}",
              blockType = ReflowBlockType.Image,
              text = label,
              boundingBox = expanded,
              readingOrder = 0,
              style = ReflowTextStyle(fontSizePt = 11f, fontName = "MLKit-OCR"),
              sourcePage = original.pageNumber,
              textSource = PageTextSource.OCR_GENERATED,
              imagePath = cropped.filePath,
              imageWidthPx = cropped.widthPx,
              imageHeightPx = cropped.heightPx,
            ),
          )
        }
      }

      if (calloutBlocksToRemove.isNotEmpty()) {
        val kept = workingBlocks.filterIndexed { idx, _ -> idx !in calloutBlocksToRemove }
        workingBlocks.clear()
        workingBlocks.addAll(kept)
      }
      if (addedImageBlocks.isNotEmpty()) {
        for (imgBlock in addedImageBlocks) {
          val insertAt = workingBlocks.indexOfFirst { it.boundingBox.top > imgBlock.boundingBox.top }
          if (insertAt >= 0) workingBlocks.add(insertAt, imgBlock) else workingBlocks.add(imgBlock)
        }
      }
    }

    val allLineConfs = lineConfRecords.map { it.second }
    val pageConfidence = if (allLineConfs.isNotEmpty()) allLineConfs.average().toFloat() else null
    var charCursor = 0
    val finalizedBlocks = workingBlocks.mapIndexed { idx, block ->
      val overlappingConfs = lineConfRecords
        .filter { (lineBox, _) -> boxesOverlap(lineBox, block.boundingBox) }
        .map { it.second }
      val blockConf = if (overlappingConfs.isNotEmpty()) {
        overlappingConfs.average().toFloat()
      } else {
        pageConfidence
      }
      val startOff = charCursor
      val endOff = startOff + block.text.length
      charCursor = endOff + 1
      block.copy(
        id = "p${original.pageNumber}_ocr_${idx + 1}",
        readingOrder = idx + 1,
        textSource = PageTextSource.OCR_GENERATED,
        ocrConfidence = blockConf,
        startCharOffset = startOff,
        endCharOffset = endOff,
      )
    }

    val warnings = original.warnings
      .filterNot { it.contains("no embedded text layer") || it.contains("low-quality embedded OCR") }
      .toMutableList()
    if (finalizedBlocks.isEmpty()) {
      warnings.add("Page ${original.pageNumber}: On-device OCR completed but recognized no readable text.")
    } else {
      val confStr = pageConfidence?.let { " (avg confidence ${(it * 100).toInt()}%)" } ?: ""
      warnings.add("Page ${original.pageNumber}: Text & layout generated via on-device ML Kit OCR$confStr; verify medical/diacritic terms against Original PDF.")
    }

    return original.copy(
      blocks = finalizedBlocks,
      textSource = if (finalizedBlocks.isNotEmpty()) PageTextSource.OCR_GENERATED else original.textSource,
      ocrConfidence = pageConfidence,
      rawText = finalizedBlocks.joinToString("\n") { it.text },
      hasImages = original.hasImages || finalizedBlocks.any {
        it.blockType == ReflowBlockType.Image || (it.tableData?.cellImages?.isNotEmpty() == true)
      },
      isScannedWithNoisyText = false,
      warnings = warnings,
      selectionDecision = if (finalizedBlocks.isNotEmpty()) {
        TextLayerSelectionDecision.IMAGE_OCR_FROM_SCAN_ONLY
      } else {
        original.selectionDecision
      },
    )
  }

  private fun boxesOverlap(a: ReflowBoundingBox, b: ReflowBoundingBox): Boolean {
    return a.left <= b.right && a.right >= b.left && a.top <= b.bottom && a.bottom >= b.top
  }

  private fun horizontalGap(a: ReflowBoundingBox, b: ReflowBoundingBox): Float {
    return when {
      a.right < b.left -> b.left - a.right
      b.right < a.left -> a.left - b.right
      else -> 0f
    }
  }
}
