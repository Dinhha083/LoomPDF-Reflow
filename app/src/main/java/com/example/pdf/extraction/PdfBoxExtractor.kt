package com.example.pdf.extraction

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import com.example.pdf.layout.ReflowLayoutAnalyzer
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.PdfDocumentComposition
import com.example.pdf.model.PdfOutlineEntry
import com.example.pdf.model.PdfPageClassification
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowBoundingBox
import com.example.pdf.model.ReflowDocument
import com.example.pdf.model.ReflowMetadata
import com.example.pdf.model.ReflowPage
import com.example.pdf.model.TextLayerSelectionDecision
import com.example.pdf.ocr.OcrPageRecognizer
import com.example.pdf.ocr.PdfOcrProcessor
import com.example.pdf.ocr.PdfPageBitmapRenderer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RawGlyph(
  val rawText: String,
  val fontName: String,
  val fontSizePt: Float,
  val isBold: Boolean,
  val isItalic: Boolean,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val baselineY: Float,
  val spaceWidth: Float,
  val isInvisible: Boolean = false,
)

data class VectorLine(
  val x1: Float,
  val y1: Float,
  val x2: Float,
  val y2: Float,
) {
  val isHorizontal: Boolean get() = abs(y1 - y2) <= 2.5f && abs(x2 - x1) >= 12f
  val isVertical: Boolean get() = abs(x1 - x2) <= 2.5f && abs(y2 - y1) >= 10f
}

data class LinkAnnotationInfo(
  val bounds: ReflowBoundingBox,
  val url: String,
)

data class ExtractedRawImage(
  val bounds: ReflowBoundingBox,
  val filePath: String,
  val pixelWidth: Int,
  val pixelHeight: Int,
  val isFullPageBackground: Boolean,
)

data class RawPageExtraction(
  val pageNumber: Int,
  val widthPt: Float,
  val heightPt: Float,
  val glyphs: List<RawGlyph>,
  val vectorLines: List<VectorLine>,
  val rectBoxes: List<ReflowBoundingBox>,
  val links: List<LinkAnnotationInfo>,
  val imageCount: Int,
  val imageCoverageRatio: Float,
  val warnings: List<String>,
  val images: List<ExtractedRawImage> = emptyList(),
  val isOcrSource: Boolean = false,
  val fullPageImageCount: Int = 0,
  val invisibleGlyphRatio: Float = 0f,
  val textInsideLargeImageRatio: Float = 0f,
  val pageClassification: PdfPageClassification = PdfPageClassification.TRUE_TEXT,
)

interface PdfDocumentExtractor {
  suspend fun extractDocument(
    context: Context,
    file: File,
    documentId: String,
    fileName: String,
    onProgress: (currentPage: Int, totalPages: Int) -> Unit = { _, _ -> },
  ): ReflowDocument
}

class PdfBoxExtractor(
  private val layoutAnalyzer: ReflowLayoutAnalyzer = ReflowLayoutAnalyzer(),
  private val ocrProcessor: PdfOcrProcessor? = null,
) : PdfDocumentExtractor {

  companion object {
    const val DEFAULT_PAGE_BATCH_SIZE = 3

    fun classifyRawPage(
      nonWhitespaceGlyphCount: Int,
      imageCount: Int,
      imageCoverageRatio: Float,
      fullPageImageCount: Int,
      invisibleGlyphRatio: Float,
      textInsideLargeImageRatio: Float,
    ): PdfPageClassification {
      if (nonWhitespaceGlyphCount == 0) {
        return if (imageCount > 0 && (fullPageImageCount > 0 || imageCoverageRatio >= 0.25f)) {
          PdfPageClassification.SCANNED_IMAGE_ONLY
        } else {
          PdfPageClassification.EMPTY
        }
      }
      val hasFullPageBackground = fullPageImageCount > 0 || imageCoverageRatio >= 0.78f
      val hasSubstantialScanBackground = hasFullPageBackground ||
        (imageCount > 0 && imageCoverageRatio >= 0.45f && textInsideLargeImageRatio >= 0.55f)
      return when {
        hasFullPageBackground && invisibleGlyphRatio >= 0.35f -> PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY
        invisibleGlyphRatio >= 0.35f && hasSubstantialScanBackground -> PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY
        hasSubstantialScanBackground -> PdfPageClassification.SCANNED_WITH_OCR_LAYER
        else -> PdfPageClassification.TRUE_TEXT
      }
    }

    fun classifyDocumentComposition(pages: List<ReflowPage>): PdfDocumentComposition {
      if (pages.isEmpty()) return PdfDocumentComposition.EMPTY
      val hasTrueText = pages.any { it.pageClassification == PdfPageClassification.TRUE_TEXT && it.blocks.isNotEmpty() }
      val hasScanOnly = pages.any { it.pageClassification == PdfPageClassification.SCANNED_IMAGE_ONLY }
      val hasScanWithOcr = pages.any {
        it.pageClassification == PdfPageClassification.SCANNED_WITH_OCR_LAYER ||
          it.pageClassification == PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY
      }
      return when {
        hasTrueText && (hasScanOnly || hasScanWithOcr) -> PdfDocumentComposition.MIXED_SCAN_AND_TEXT
        hasTrueText -> PdfDocumentComposition.TEXT_ONLY
        hasScanWithOcr -> PdfDocumentComposition.SCANNED_WITH_OCR
        hasScanOnly -> PdfDocumentComposition.SCANNED_ONLY
        else -> PdfDocumentComposition.EMPTY
      }
    }
  }

  @Volatile
  private var initialized = false

  fun prewarm(context: Context) {
    ensureInitialized(context)
  }

  private fun ensureInitialized(context: Context?) {
    if (!initialized && context != null) {
      synchronized(this) {
        if (!initialized) {
          PDFBoxResourceLoader.init(context.applicationContext)
          initialized = true
        }
      }
    }
  }

  inner class PdfExtractionSession(
    val documentId: String,
    val fileName: String,
    val title: String,
    val totalPages: Int,
    private val document: PDDocument,
    private val sourceFile: File,
    private val imageOutDir: File,
  ) : Closeable {
    private val mutex = Mutex()
    @Volatile
    private var closed = false
    val outlineEntries: List<PdfOutlineEntry> by lazy { extractOutlineEntries(document) }

    suspend fun extractPageRange(
      startPage: Int,
      endPage: Int,
      onProgress: (currentPage: Int, totalPages: Int) -> Unit = { _, _ -> },
    ): ReflowDocument = mutex.withLock {
      check(!closed) { "PDF session already closed" }
      val clampedStart = startPage.coerceIn(1, totalPages.coerceAtLeast(1))
      val clampedEnd = endPage.coerceIn(clampedStart, totalPages.coerceAtLeast(1))
      extractRangeFromDocument(
        document = document,
        sourceFile = sourceFile,
        documentId = documentId,
        fileName = fileName,
        docTitle = title,
        imageOutDir = imageOutDir,
        startPage = clampedStart,
        endPage = clampedEnd,
        preExtractedOutline = outlineEntries,
        onProgress = onProgress,
      )
    }

    override fun close() {
      if (!closed) {
        closed = true
        runCatching { document.close() }
      }
    }
  }

  fun openSession(
    context: Context,
    file: File,
    documentId: String,
    fileName: String,
  ): PdfExtractionSession {
    ensureInitialized(context)
    val baseCacheDir = context.cacheDir
    val imageOutDir = File(baseCacheDir, "reflow_images/$documentId").apply { mkdirs() }
    val document = PDDocument.load(file, MemoryUsageSetting.setupMixed(2L * 1024 * 1024))
    val docTitle = document.documentInformation?.title?.trim()?.takeIf { it.isNotBlank() }
      ?: fileName.substringBeforeLast('.')
    return PdfExtractionSession(
      documentId = documentId,
      fileName = fileName,
      title = docTitle,
      totalPages = document.numberOfPages,
      document = document,
      sourceFile = file,
      imageOutDir = imageOutDir,
    )
  }

  override suspend fun extractDocument(
    context: Context,
    file: File,
    documentId: String,
    fileName: String,
    onProgress: (currentPage: Int, totalPages: Int) -> Unit,
  ): ReflowDocument {
    ensureInitialized(context)
    val baseCacheDir = context.cacheDir
    val imageOutDir = File(baseCacheDir, "reflow_images/$documentId").apply { mkdirs() }
    return PDDocument.load(file, MemoryUsageSetting.setupMixed(2L * 1024 * 1024)).use { document ->
      val docTitle = document.documentInformation?.title?.trim()?.takeIf { it.isNotBlank() }
        ?: fileName.substringBeforeLast('.')
      extractRangeFromDocument(
        document = document,
        sourceFile = file,
        documentId = documentId,
        fileName = fileName,
        docTitle = docTitle,
        imageOutDir = imageOutDir,
        startPage = 1,
        endPage = document.numberOfPages,
        onProgress = onProgress,
      )
    }
  }

  suspend fun extractFromStream(
    context: Context?,
    inputStream: InputStream,
    documentId: String,
    fileName: String,
    onProgress: (currentPage: Int, totalPages: Int) -> Unit = { _, _ -> },
  ): ReflowDocument {
    ensureInitialized(context)
    val baseCacheDir = context?.cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")
    val imageOutDir = File(baseCacheDir, "reflow_images/$documentId").apply { mkdirs() }
    return PDDocument.load(inputStream, MemoryUsageSetting.setupMixed(2L * 1024 * 1024)).use { document ->
      val docTitle = document.documentInformation?.title?.trim()?.takeIf { it.isNotBlank() }
        ?: fileName.substringBeforeLast('.')
      extractRangeFromDocument(
        document = document,
        sourceFile = null,
        documentId = documentId,
        fileName = fileName,
        docTitle = docTitle,
        imageOutDir = imageOutDir,
        startPage = 1,
        endPage = document.numberOfPages,
        onProgress = onProgress,
      )
    }
  }

  private suspend fun extractRangeFromDocument(
    document: PDDocument,
    sourceFile: File?,
    documentId: String,
    fileName: String,
    docTitle: String,
    imageOutDir: File,
    startPage: Int,
    endPage: Int,
    preExtractedOutline: List<PdfOutlineEntry>? = null,
    onProgress: (currentPage: Int, totalPages: Int) -> Unit,
  ): ReflowDocument {
    val startMs = System.currentTimeMillis()
    val pages = mutableListOf<ReflowPage>()
    val detectedEncodings = linkedSetOf<String>()
    val scannedPages = mutableListOf<Int>()
    val multiColumnPages = mutableListOf<Int>()
    val allWarnings = mutableListOf<String>()
    val unsupportedElements = linkedSetOf<String>()
    val totalPages = document.numberOfPages
    var runningCharOffset = 0
    val noisyScanPages = mutableListOf<Int>()
    val ocrProcessedPages = mutableListOf<Int>()
    val verifiedEmbeddedOcrPages = mutableListOf<Int>()
    val imageOcrReplacedPages = mutableListOf<Int>()

    var sharedRenderer: PdfPageBitmapRenderer? = null
    var sharedRecognizer: OcrPageRecognizer? = null
    var ocrBackendUnavailable = false

    try {
      if (totalPages > 0) {
        val sPage = startPage.coerceIn(1, totalPages)
        val ePage = endPage.coerceIn(sPage, totalPages)
        for (pageNumber in sPage..ePage) {
          currentCoroutineContext().ensureActive()
          val pageIndex = pageNumber - 1
          onProgress(pageNumber, totalPages)

          val pdPage = document.getPage(pageIndex)
          val rawPage = extractRawPage(document, pdPage, pageNumber, imageOutDir)

          val analysis = layoutAnalyzer.analyzePage(rawPage, runningCharOffset)
          var finalPage = analysis.page

          // Render vector flowcharts or raster figures that have overlapping vector callouts
          val blocksNeedingRender = finalPage.blocks.mapIndexedNotNull { idx, block ->
            if (block.blockType != ReflowBlockType.Image) return@mapIndexedNotNull null
            val needsVectorRender = block.imagePath == null
            val hasOverlappingCallout = block.imagePath != null &&
              analysis.compositeImageBlockIds.contains(block.id)
            if (needsVectorRender || hasOverlappingCallout) idx to block else null
          }

          if (blocksNeedingRender.isNotEmpty()) {
            val regions = blocksNeedingRender.map { it.second.boundingBox }
            val fallbackLabels = analysis.diagramLabels
            val rendered = DiagramBitmapRenderer.renderRegions(
              pdfFile = sourceFile,
              pageNumber = pageNumber,
              pageWidthPt = rawPage.widthPt,
              pageHeightPt = rawPage.heightPt,
              regions = regions,
              outputDir = imageOutDir,
              filePrefix = "p${pageNumber}_diag",
              fallbackRects = rawPage.rectBoxes,
              fallbackLines = rawPage.vectorLines,
              fallbackLabels = fallbackLabels,
              fallbackImages = rawPage.images,
            )
            val updatedBlocks = finalPage.blocks.toMutableList()
            blocksNeedingRender.forEachIndexed { rIdx, (blockIdx, block) ->
              val res = rendered.getOrNull(rIdx)
              if (res != null) {
                // On JVM without PdfRenderer, prefer already-extracted PDImage bitmap for composite raster+callout if available
                val useCompositeOrExisting = if (block.imagePath != null && sourceFile == null) {
                  null
                } else {
                  res
                }
                if (useCompositeOrExisting != null) {
                  updatedBlocks[blockIdx] = block.copy(
                    imagePath = useCompositeOrExisting.filePath,
                    imageWidthPx = useCompositeOrExisting.widthPx,
                    imageHeightPx = useCompositeOrExisting.heightPx,
                  )
                }
              }
            }
            finalPage = finalPage.copy(blocks = updatedBlocks)
          }

          // Image-aware verification & OCR recovery integrated directly into normal Reflow flow
          val needsOcrVerification = rawPage.pageClassification == PdfPageClassification.SCANNED_IMAGE_ONLY ||
            rawPage.pageClassification == PdfPageClassification.SCANNED_WITH_OCR_LAYER ||
            rawPage.pageClassification == PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY

          if (needsOcrVerification && ocrProcessor != null && sourceFile != null && sourceFile.exists() && !ocrBackendUnavailable) {
            currentCoroutineContext().ensureActive()
            try {
              val renderer = sharedRenderer ?: ocrProcessor.openBitmapRenderer(sourceFile).also { sharedRenderer = it }
              val recognizer = sharedRecognizer ?: ocrProcessor.openRecognizer().also { sharedRecognizer = it }
              val verifiedPage = ocrProcessor.verifyOrRecoverPageForReflow(
                file = sourceFile,
                documentId = documentId,
                rawPage = rawPage,
                embeddedPage = finalPage,
                imageOutDir = imageOutDir,
                sharedRenderer = renderer,
                sharedRecognizer = recognizer,
                useCache = true,
              )
              finalPage = rebasePageOffsets(verifiedPage, runningCharOffset)
            } catch (c: CancellationException) {
              throw c
            } catch (_: Throwable) {
              ocrBackendUnavailable = true
            }
          }

          runningCharOffset = (finalPage.blocks.lastOrNull()?.endCharOffset?.plus(1)) ?: analysis.nextCharOffset
          detectedEncodings.addAll(analysis.encodings)
          if (finalPage.textSource == PageTextSource.SCANNED_IMAGE_ONLY) {
            scannedPages.add(pageNumber)
          }
          if (finalPage.isScannedWithNoisyText) {
            noisyScanPages.add(pageNumber)
          }
          if (finalPage.textSource == PageTextSource.OCR_GENERATED) {
            ocrProcessedPages.add(pageNumber)
          }
          when (finalPage.selectionDecision) {
            TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT -> verifiedEmbeddedOcrPages.add(pageNumber)
            TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED -> imageOcrReplacedPages.add(pageNumber)
            else -> Unit
          }
          if (analysis.hasMultiColumn || finalPage.blocks.any { it.columnIndex > 0 }) {
            multiColumnPages.add(pageNumber)
          }

          val unextractedImages = finalPage.blocks.count {
            it.blockType == ReflowBlockType.Image && it.imagePath.isNullOrBlank()
          }
          if (unextractedImages > 0) {
            unsupportedElements.add("Page $pageNumber: $unextractedImages figure(s) fell back to Original PDF mode")
          }
          allWarnings.addAll(finalPage.warnings)
          pages.add(finalPage)
        }
      }
    } finally {
      runCatching { sharedRenderer?.close() }
      runCatching { sharedRecognizer?.close() }
    }

    val durationMs = System.currentTimeMillis() - startMs
    val totalChars = pages.sumOf { p -> p.blocks.sumOf { it.text.length } }
    val totalBlocks = pages.sumOf { it.blocks.size }
    val tableCount = pages.sumOf { p -> p.blocks.count { it.blockType == ReflowBlockType.Table } }
    val composition = classifyDocumentComposition(pages)

    return ReflowDocument(
      documentId = documentId,
      title = docTitle,
      fileName = fileName,
      pages = pages,
      metadata = ReflowMetadata(
        totalPages = totalPages,
        totalCharacters = totalChars,
        totalBlocks = totalBlocks,
        scannedPages = scannedPages,
        noisyScanPages = noisyScanPages,
        ocrProcessedPages = ocrProcessedPages,
        detectedEncodings = detectedEncodings.toList(),
        multiColumnPages = multiColumnPages.distinct().sorted(),
        tableCount = tableCount,
        layoutWarnings = allWarnings,
        unsupportedElements = unsupportedElements.toList(),
        extractionDurationMs = durationMs,
        documentComposition = composition,
        verifiedEmbeddedOcrPages = verifiedEmbeddedOcrPages,
        imageOcrReplacedPages = imageOcrReplacedPages,
      ),
      outlineEntries = preExtractedOutline ?: extractOutlineEntries(document),
    )
  }

  private fun rebasePageOffsets(page: ReflowPage, startOffset: Int): ReflowPage {
    if (page.blocks.isEmpty()) return page
    var cursor = startOffset
    val rebased = page.blocks.map { block ->
      val s = cursor
      val e = s + block.text.length
      cursor = e + 1
      if (block.startCharOffset == s && block.endCharOffset == e) {
        block
      } else {
        block.copy(startCharOffset = s, endCharOffset = e)
      }
    }
    return page.copy(blocks = rebased)
  }

  private fun extractOutlineEntries(document: PDDocument): List<PdfOutlineEntry> {
    val root = runCatching { document.documentCatalog?.documentOutline }.getOrNull() ?: return emptyList()
    val totalPages = document.numberOfPages
    if (totalPages <= 0) return emptyList()

    val pageNumberByCos = HashMap<COSBase, Int>(totalPages)
    for (i in 0 until totalPages) {
      runCatching { document.getPage(i).cosObject }.getOrNull()?.let { cosObj ->
        pageNumberByCos[cosObj] = i + 1
      }
    }

    val result = mutableListOf<PdfOutlineEntry>()
    fun walk(node: PDOutlineNode, level: Int) {
      if (result.size >= 500 || level > 4) return
      val children = runCatching { node.children() }.getOrNull() ?: return
      for (item in children) {
        if (result.size >= 500) break
        if (item is PDOutlineItem) {
          val rawTitle = item.title?.trim().orEmpty()
          if (rawTitle.isNotEmpty()) {
            val destPage = runCatching { item.findDestinationPage(document) }.getOrNull()
            val pageNum = destPage?.cosObject?.let { pageNumberByCos[it] }
              ?: destPage?.let { p ->
                val idx = document.pages.indexOf(p)
                if (idx >= 0) idx + 1 else null
              }
            if (pageNum != null) {
              val cleanTitle = VietnameseEncodingDecoder.normalizeUnicodeNfc(rawTitle)
              result.add(
                PdfOutlineEntry(
                  title = cleanTitle,
                  pageNumber = pageNum.coerceIn(1, totalPages),
                  level = level,
                ),
              )
            }
          }
          walk(item, level + 1)
        }
      }
    }
    walk(root, 0)
    return result
  }

  private fun extractRawPage(
    document: PDDocument,
    pdPage: PDPage,
    pageNumber: Int,
    imageOutDir: File,
  ): RawPageExtraction {
    val cropBox: PDRectangle = pdPage.cropBox ?: pdPage.mediaBox
    val widthPt = cropBox.width
    val heightPt = cropBox.height
    val warnings = mutableListOf<String>()

    val glyphs = mutableListOf<RawGlyph>()
    val invisiblePositions = IdentityHashMap<TextPosition, Boolean>()
    try {
      val stripper = object : PDFTextStripper() {
        init {
          sortByPosition = false
          startPage = pageNumber
          endPage = pageNumber
        }

        override fun processTextPosition(text: TextPosition?) {
          if (text != null) {
            val mode = graphicsState?.textState?.renderingMode
            if (mode == RenderingMode.NEITHER) {
              invisiblePositions[text] = true
            }
          }
          super.processTextPosition(text)
        }

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
          if (textPositions.isNullOrEmpty()) return
          for (tp in textPositions) {
            val unicode = tp.unicode ?: continue
            if (unicode.isEmpty()) continue
            val font = tp.font
            val fontName = font?.name ?: ""
            val lowerFont = fontName.lowercase(Locale.ROOT)
            val descriptor = font?.fontDescriptor
            val isBold = lowerFont.contains("bold") ||
              lowerFont.contains("-bd") ||
              lowerFont.contains(",bold") ||
              (descriptor?.fontWeight ?: 400f) >= 600f
            val isItalic = lowerFont.contains("italic") ||
              lowerFont.contains("oblique") ||
              (descriptor?.italicAngle ?: 0f) != 0f

            val fontSize = tp.fontSizeInPt.takeIf { it > 0.5f } ?: tp.heightDir.coerceAtLeast(8f)
            val left = tp.xDirAdj
            val baselineY = tp.yDirAdj
            val glyphHeight = max(tp.heightDir, fontSize * 0.85f)
            val top = (baselineY - glyphHeight).coerceAtLeast(0f)
            val right = left + tp.widthDirAdj.coerceAtLeast(0.5f)
            val bottom = baselineY + fontSize * 0.2f

            glyphs.add(
              RawGlyph(
                rawText = unicode,
                fontName = fontName,
                fontSizePt = fontSize,
                isBold = isBold,
                isItalic = isItalic,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                baselineY = baselineY,
                spaceWidth = tp.widthOfSpace.takeIf { it > 0.5f } ?: (fontSize * 0.28f),
                isInvisible = invisiblePositions[tp] == true,
              ),
            )
          }
        }
      }
      stripper.getText(document)
    } catch (c: CancellationException) {
      throw c
    } catch (e: Exception) {
      warnings.add("Page $pageNumber text extraction warning: ${e.message}")
    }

    val collector = PageGeometryCollector(
      page = pdPage,
      pageNumber = pageNumber,
      pageWidth = widthPt,
      pageHeight = heightPt,
      offsetX = cropBox.lowerLeftX,
      offsetY = cropBox.lowerLeftY,
      imageOutDir = imageOutDir,
    )
    try {
      collector.processPage(pdPage)
    } catch (c: CancellationException) {
      throw c
    } catch (_: Exception) {
      // Geometry collection is best-effort enhancement for tables, images, and scanned page detection
    } finally {
      collector.finalizeStrips()
    }

    val links = extractLinks(pdPage, cropBox)
    val pageArea = (widthPt * heightPt).coerceAtLeast(1f)
    val coverage = (collector.totalImageArea / pageArea).coerceIn(0f, 1f)

    val nonWsGlyphs = glyphs.filter { it.rawText.isNotBlank() }
    val invisibleRatio = if (nonWsGlyphs.isEmpty()) {
      0f
    } else {
      nonWsGlyphs.count { it.isInvisible }.toFloat() / nonWsGlyphs.size.toFloat()
    }
    val largeImages = collector.largeImageBoxes
    val insideLargeRatio = if (nonWsGlyphs.isEmpty() || largeImages.isEmpty()) {
      0f
    } else {
      val insideCount = nonWsGlyphs.count { g ->
        val cx = (g.left + g.right) * 0.5f
        val cy = (g.top + g.bottom) * 0.5f
        largeImages.any { box ->
          cx in (box.left - 4f)..(box.right + 4f) && cy in (box.top - 4f)..(box.bottom + 4f)
        }
      }
      insideCount.toFloat() / nonWsGlyphs.size.toFloat()
    }

    val pageClassification = classifyRawPage(
      nonWhitespaceGlyphCount = nonWsGlyphs.size,
      imageCount = collector.imageCount,
      imageCoverageRatio = coverage,
      fullPageImageCount = collector.fullPageImageCount,
      invisibleGlyphRatio = invisibleRatio,
      textInsideLargeImageRatio = insideLargeRatio,
    )

    return RawPageExtraction(
      pageNumber = pageNumber,
      widthPt = widthPt,
      heightPt = heightPt,
      glyphs = glyphs,
      vectorLines = collector.lines,
      rectBoxes = collector.rects,
      links = links,
      imageCount = collector.imageCount,
      imageCoverageRatio = coverage,
      warnings = warnings,
      images = collector.extractedImages,
      isOcrSource = false,
      fullPageImageCount = collector.fullPageImageCount,
      invisibleGlyphRatio = invisibleRatio,
      textInsideLargeImageRatio = insideLargeRatio,
      pageClassification = pageClassification,
    )
  }

  private fun extractLinks(pdPage: PDPage, cropBox: PDRectangle): List<LinkAnnotationInfo> {
    val result = mutableListOf<LinkAnnotationInfo>()
    try {
      for (annotation in pdPage.annotations) {
        if (annotation is PDAnnotationLink) {
          val action = annotation.action
          val uri = (action as? PDActionURI)?.uri
          val rect = annotation.rectangle
          if (!uri.isNullOrBlank() && rect != null) {
            val left = rect.lowerLeftX - cropBox.lowerLeftX
            val right = rect.upperRightX - cropBox.lowerLeftX
            val top = cropBox.upperRightY - rect.upperRightY
            val bottom = cropBox.upperRightY - rect.lowerLeftY
            result.add(
              LinkAnnotationInfo(
                bounds = ReflowBoundingBox(left, top, right, bottom),
                url = uri,
              ),
            )
          }
        }
      }
    } catch (_: Exception) {
    }
    return result
  }

  private class PageGeometryCollector(
    page: PDPage,
    private val pageNumber: Int,
    private val pageWidth: Float,
    private val pageHeight: Float,
    private val offsetX: Float,
    private val offsetY: Float,
    private val imageOutDir: File,
  ) : PDFGraphicsStreamEngine(page) {
    val lines = mutableListOf<VectorLine>()
    val rects = mutableListOf<ReflowBoundingBox>()
    val extractedImages = mutableListOf<ExtractedRawImage>()
    private data class TiledImageStrip(val bounds: ReflowBoundingBox, val bitmap: Bitmap)

    var imageCount = 0
    var totalImageArea = 0f
    var fullPageImageCount = 0
    val largeImageBoxes = mutableListOf<ReflowBoundingBox>()

    private var savedImgCounter = 0
    private var currentX = 0f
    private var currentY = 0f
    private var startX = 0f
    private var startY = 0f
    private val pendingSegments = mutableListOf<VectorLine>()
    private val pendingRects = mutableListOf<ReflowBoundingBox>()
    private val subpathPoints = mutableListOf<Pair<Float, Float>>()
    private val subpathSegments = mutableListOf<VectorLine>()
    private var subpathHasCurves = false
    private var subpathClosed = false
    private var lastClippedRect: ReflowBoundingBox? = null
    private val pendingStrips = mutableListOf<TiledImageStrip>()

    private fun ctmUnitToTopDown(x: Float, y: Float): Pair<Float, Float> {
      val matrix = graphicsState.currentTransformationMatrix
      val pt = matrix.transformPoint(x, y)
      return (pt.x - offsetX) to (pageHeight - (pt.y - offsetY))
    }

    private fun pagePointToTopDown(x: Float, y: Float): Pair<Float, Float> {
      return (x - offsetX) to (pageHeight - (y - offsetY))
    }

    private fun isOnPage(minX: Float, minY: Float, maxX: Float, maxY: Float): Boolean {
      return maxX > -2f && minX < pageWidth + 2f && maxY > -2f && minY < pageHeight + 2f
    }

    private fun addRectIfNew(box: ReflowBoundingBox) {
      if (!isOnPage(box.left, box.top, box.right, box.bottom)) return
      val isFullPage = box.width >= pageWidth * 0.90f && box.height >= pageHeight * 0.85f
      if (isFullPage) return
      val duplicate = rects.any { ex ->
        abs(ex.left - box.left) <= 3f &&
          abs(ex.top - box.top) <= 3f &&
          abs(ex.right - box.right) <= 3f &&
          abs(ex.bottom - box.bottom) <= 3f
      }
      if (!duplicate) {
        rects.add(box)
      }
    }

    private fun finalizeSubpathAsBoxIfApplicable(allowImplicitClose: Boolean) {
      if (subpathPoints.size < 3) {
        subpathPoints.clear()
        subpathSegments.clear()
        subpathHasCurves = false
        subpathClosed = false
        return
      }
      val minX = subpathPoints.minOf { it.first }
      val maxX = subpathPoints.maxOf { it.first }
      val minY = subpathPoints.minOf { it.second }
      val maxY = subpathPoints.maxOf { it.second }
      val w = maxX - minX
      val h = maxY - minY
      val hEdges = subpathSegments.count { it.isHorizontal && abs(it.x2 - it.x1) >= 12f }
      val vEdges = subpathSegments.count { it.isVertical && abs(it.y2 - it.y1) >= 10f }
      val looksLikeBox = w in 22f..(pageWidth * 0.88f) &&
        h in 13f..(pageHeight * 0.65f) &&
        isOnPage(minX, minY, maxX, maxY) &&
        ((subpathClosed || allowImplicitClose) && (
          (hEdges >= 2 && vEdges >= 2) ||
            (subpathHasCurves && subpathPoints.size >= 5) ||
            (hEdges >= 1 && vEdges >= 1 && subpathPoints.size >= 4)
          ))
      if (looksLikeBox) {
        pendingRects.add(ReflowBoundingBox(minX, minY, maxX, maxY))
      }
      subpathPoints.clear()
      subpathSegments.clear()
      subpathHasCurves = false
      subpathClosed = false
    }

    private fun flushPath(allowImplicitCloseForSubpath: Boolean, keepAllSegments: Boolean) {
      finalizeSubpathAsBoxIfApplicable(allowImplicitCloseForSubpath)
      for (r in pendingRects) {
        addRectIfNew(r)
      }
      pendingRects.clear()
      val visibleLines = pendingSegments.filter { seg ->
        isOnPage(min(seg.x1, seg.x2), min(seg.y1, seg.y2), max(seg.x1, seg.x2), max(seg.y1, seg.y2)) &&
          (keepAllSegments || seg.isHorizontal || seg.isVertical)
      }
      lines.addAll(visibleLines)
      pendingSegments.clear()
    }

    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
      val pts = listOf(p0, p1, p2, p3).map { pagePointToTopDown(it.x, it.y) }
      val minX = pts.minOf { it.first }
      val maxX = pts.maxOf { it.first }
      val minY = pts.minOf { it.second }
      val maxY = pts.maxOf { it.second }
      val w = maxX - minX
      val h = maxY - minY
      if (!isOnPage(minX, minY, maxX, maxY)) return
      if (w >= 14f && h >= 10f) {
        pendingRects.add(ReflowBoundingBox(minX, minY, maxX, maxY))
        pendingSegments.add(VectorLine(minX, minY, maxX, minY))
        pendingSegments.add(VectorLine(minX, maxY, maxX, maxY))
        pendingSegments.add(VectorLine(minX, minY, minX, maxY))
        pendingSegments.add(VectorLine(maxX, minY, maxX, maxY))
      } else if (w >= 12f && h <= 6f) {
        pendingSegments.add(VectorLine(minX, (minY + maxY) / 2f, maxX, (minY + maxY) / 2f))
      } else if (h >= 10f && w <= 6f) {
        pendingSegments.add(VectorLine((minX + maxX) / 2f, minY, (minX + maxX) / 2f, maxY))
      }
    }

    override fun drawImage(pdImage: PDImage?) {
      if (pdImage == null) return
      imageCount++
      val ctm = graphicsState.currentTransformationMatrix
      val corners = listOf(
        ctmUnitToTopDown(0f, 0f),
        ctmUnitToTopDown(1f, 0f),
        ctmUnitToTopDown(0f, 1f),
        ctmUnitToTopDown(1f, 1f),
      )
      val left = corners.minOf { it.first }.coerceIn(0f, pageWidth)
      val right = corners.maxOf { it.first }.coerceIn(0f, pageWidth)
      val top = corners.minOf { it.second }.coerceIn(0f, pageHeight)
      val bottom = corners.maxOf { it.second }.coerceIn(0f, pageHeight)
      val w = (right - left).coerceAtLeast(abs(ctm.scalingFactorX))
      val h = (bottom - top).coerceAtLeast(abs(ctm.scalingFactorY))
      totalImageArea += (w * h)

      val box = ReflowBoundingBox(left, top, right, bottom)
      val isFullPageBg = box.width >= pageWidth * 0.82f && box.height >= pageHeight * 0.80f
      val isLargeRaster = box.width >= pageWidth * 0.50f && box.height >= pageHeight * 0.45f
      if (isLargeRaster) {
        largeImageBoxes.add(box)
      }
      if (isFullPageBg) {
        fullPageImageCount++
        return
      }

      val isTiledStrip = box.width < 20f || box.height < 20f || pdImage.width < 16 || pdImage.height < 16
      if (isTiledStrip) {
        if (box.width >= 6f && box.height >= 0.1f && pdImage.width >= 8 && pdImage.height >= 1) {
          try {
            var stripBmp = decodePdImageSafe(pdImage) ?: return
            if (ctm.scaleY < 0f || ctm.scaleX < 0f) {
              val matrix = Matrix().apply {
                postScale(if (ctm.scaleX < 0f) -1f else 1f, if (ctm.scaleY < 0f) -1f else 1f)
              }
              val flipped = Bitmap.createBitmap(stripBmp, 0, 0, stripBmp.width, stripBmp.height, matrix, true)
              if (flipped !== stripBmp) {
                stripBmp.recycle()
                stripBmp = flipped
              }
            }
            pendingStrips.add(TiledImageStrip(box, stripBmp))
          } catch (c: CancellationException) {
            throw c
          } catch (_: Throwable) {
          }
        }
        return
      }

      // Deduplicate near-identical image/mask overlay placements
      val isDuplicatePlacement = extractedImages.any { existing ->
        abs(existing.bounds.left - box.left) <= 4f &&
          abs(existing.bounds.top - box.top) <= 4f &&
          abs(existing.bounds.right - box.right) <= 4f &&
          abs(existing.bounds.bottom - box.bottom) <= 4f
      }
      if (isDuplicatePlacement) return

      try {
        var bmp = decodePdImageSafe(pdImage) ?: return
        try {
          // Handle vertical flip when CTM scaleY is negative
          if (ctm.scaleY < 0f || ctm.scaleX < 0f) {
            val matrix = Matrix().apply {
              postScale(if (ctm.scaleX < 0f) -1f else 1f, if (ctm.scaleY < 0f) -1f else 1f)
            }
            val flipped = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (flipped !== bmp) {
              bmp.recycle()
              bmp = flipped
            }
          }
          // Cap overly large embedded bitmaps to max 1080px to keep Reflow fast and storage lean
          val maxDim = max(bmp.width, bmp.height)
          if (maxDim > 1080) {
            val scale = 1080f / maxDim.toFloat()
            val scaled = Bitmap.createScaledBitmap(
              bmp,
              (bmp.width * scale).roundToInt().coerceAtLeast(1),
              (bmp.height * scale).roundToInt().coerceAtLeast(1),
              true,
            )
            if (scaled !== bmp) {
              bmp.recycle()
              bmp = scaled
            }
          }

          savedImgCounter++
          val useWebpAlpha = bmp.hasAlpha()
          val ext = if (useWebpAlpha) "webp" else "jpg"
          val outFile = File(imageOutDir, "p${pageNumber}_img$savedImgCounter.$ext")
          outFile.outputStream().use {
            if (useWebpAlpha) {
              @Suppress("DEPRECATION")
              val fmt = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
              } else {
                Bitmap.CompressFormat.WEBP
              }
              bmp.compress(fmt, 82, it)
            } else {
              bmp.compress(Bitmap.CompressFormat.JPEG, 82, it)
            }
          }
          extractedImages.add(
            ExtractedRawImage(
              bounds = box,
              filePath = outFile.absolutePath,
              pixelWidth = bmp.width,
              pixelHeight = bmp.height,
              isFullPageBackground = false,
            ),
          )
        } finally {
          bmp.recycle()
        }
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
      }
    }

    private sealed class CosColorSpaceInfo {
      data class Direct(val components: Int, val isIccBased: Boolean) : CosColorSpaceInfo()
      data class Indexed(
        val baseComponents: Int,
        val hival: Int,
        val lookupData: ByteArray,
        val isIccBased: Boolean,
      ) : CosColorSpaceInfo()
    }

    private fun inspectCosColorSpace(pdImage: PDImage): CosColorSpaceInfo? {
      val csBase: COSBase? = (pdImage as? PDImageXObject)?.cosObject?.getDictionaryObject(COSName.COLORSPACE)
      return parseCosColorSpace(csBase)
    }

    private fun parseCosColorSpace(csBase: COSBase?): CosColorSpaceInfo? {
      if (csBase == null) return null
      if (csBase is COSName) {
        return when (csBase) {
          COSName.DEVICEGRAY -> CosColorSpaceInfo.Direct(1, isIccBased = false)
          COSName.DEVICERGB -> CosColorSpaceInfo.Direct(3, isIccBased = false)
          COSName.DEVICECMYK -> CosColorSpaceInfo.Direct(4, isIccBased = false)
          else -> null
        }
      }
      if (csBase is COSArray && csBase.size() >= 1) {
        val kind = csBase.getObject(0) as? COSName ?: return null
        return when (kind) {
          COSName.ICCBASED -> {
            val profileStream = csBase.getObject(1) as? COSStream
            val n = (profileStream?.getDictionaryObject(COSName.N) as? COSNumber)?.intValue() ?: 3
            CosColorSpaceInfo.Direct(n.coerceIn(1, 4), isIccBased = true)
          }
          COSName.INDEXED -> {
            val baseInfo = parseCosColorSpace(csBase.getObject(1)) as? CosColorSpaceInfo.Direct
              ?: CosColorSpaceInfo.Direct(3, isIccBased = false)
            val hival = (csBase.getObject(2) as? COSNumber)?.intValue()?.coerceAtLeast(0) ?: 255
            val lookupObj = csBase.getObject(3)
            val lookupBytes = when (lookupObj) {
              is COSStream -> runCatching { lookupObj.createInputStream().use { it.readBytes() } }.getOrNull()
              is COSString -> lookupObj.bytes
              else -> null
            } ?: return null
            CosColorSpaceInfo.Indexed(
              baseComponents = baseInfo.components,
              hival = hival,
              lookupData = lookupBytes,
              isIccBased = baseInfo.isIccBased,
            )
          }
          COSName.CALGRAY -> CosColorSpaceInfo.Direct(1, isIccBased = false)
          COSName.CALRGB -> CosColorSpaceInfo.Direct(3, isIccBased = false)
          COSName.DEVICEGRAY -> CosColorSpaceInfo.Direct(1, isIccBased = false)
          COSName.DEVICERGB -> CosColorSpaceInfo.Direct(3, isIccBased = false)
          COSName.DEVICECMYK -> CosColorSpaceInfo.Direct(4, isIccBased = false)
          else -> null
        }
      }
      return null
    }

    private fun decodePdImageSafe(pdImage: PDImage): Bitmap? {
      val cosCs = inspectCosColorSpace(pdImage)
      val isIcc = when (cosCs) {
        is CosColorSpaceInfo.Direct -> cosCs.isIccBased
        is CosColorSpaceInfo.Indexed -> cosCs.isIccBased
        null -> false
      }
      if (!pdImage.isStencil && isIcc) {
        val iccBmp = decodeRawSampledBitmap(pdImage, cosCs)
        if (iccBmp != null) return iccBmp
      }
      try {
        val bmp = pdImage.image
        if (bmp != null) return bmp
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
        // Fallback below when 1-bit mask / ALPHA_8 copy fails on JVM Robolectric or exotic color space
      }
      // Try opaqueImage (without 1-bit SMask/Mask)
      val opaque = runCatching {
        pdImage.javaClass.getMethod("getOpaqueImage").invoke(pdImage) as? Bitmap
      }.getOrNull()
      if (opaque != null) return opaque

      return decodeRawSampledBitmap(pdImage, cosCs)
    }

    private fun decodeRawSampledBitmap(pdImage: PDImage, cosCs: CosColorSpaceInfo? = inspectCosColorSpace(pdImage)): Bitmap? {
      return try {
        val w = pdImage.width
        val h = pdImage.height
        if (w <= 0 || h <= 0) return null

        val bpc = pdImage.bitsPerComponent

        // Fast native path for RGB/Grayscale DCTDecode (JPEG) streams using ICCBased color space
        if (pdImage.suffix.equals("jpg", ignoreCase = true) || pdImage.suffix.equals("jpeg", ignoreCase = true)) {
          if (cosCs is CosColorSpaceInfo.Direct && cosCs.components != 4) {
            val jpegBmp = runCatching {
              pdImage.createInputStream(listOf(COSName.DCT_DECODE.name)).use { jpegStream ->
                BitmapFactory.decodeStream(jpegStream)
              }
            }.getOrNull()
            if (jpegBmp != null) {
              val argbBmp = if (jpegBmp.config == Bitmap.Config.ARGB_8888) {
                jpegBmp
              } else {
                jpegBmp.copy(Bitmap.Config.ARGB_8888, true).also { jpegBmp.recycle() }
              }
              return applySoftMaskIfPresent(pdImage, argbBmp)
            }
          }
        }

        if (bpc != 1 && bpc != 2 && bpc != 4 && bpc != 8) return null

        val rawBytes = pdImage.createInputStream().use { it.readBytes() }
        val decodeNums = pdImage.decode?.let { arr ->
          (0 until arr.size()).mapNotNull { (arr.getObject(it) as? COSNumber)?.floatValue() }
        }.orEmpty()

        val argb = IntArray(w * h)
        when (cosCs) {
          is CosColorSpaceInfo.Indexed -> {
            val rowBytes = (w * bpc + 7) / 8
            if (rawBytes.size < rowBytes * h) return null
            val mask = (1 shl bpc) - 1
            var outIdx = 0
            for (row in 0 until h) {
              val rowOff = row * rowBytes
              for (col in 0 until w) {
                val bitPos = col * bpc
                val b = rawBytes[rowOff + (bitPos shr 3)].toInt() and 0xFF
                val shift = 8 - bpc - (bitPos and 7)
                val idx = ((b shr shift) and mask).coerceIn(0, cosCs.hival)
                val pOff = idx * cosCs.baseComponents
                argb[outIdx++] = if (pOff + cosCs.baseComponents <= cosCs.lookupData.size) {
                  componentsToArgb(cosCs.lookupData, pOff, cosCs.baseComponents)
                } else {
                  0xFFFFFFFF.toInt()
                }
              }
            }
          }
          else -> {
            val comps = (cosCs as? CosColorSpaceInfo.Direct)?.components
              ?: pdImage.colorSpace?.numberOfComponents
              ?: 3
            if (comps != 1 && comps != 3 && comps != 4) return null
            val rowBytes = (w * comps * bpc + 7) / 8
            if (rawBytes.size < rowBytes * h) return null

            if (bpc == 8 && decodeNums.isEmpty()) {
              var p: Int
              for (row in 0 until h) {
                p = row * rowBytes
                val rowOut = row * w
                for (col in 0 until w) {
                  argb[rowOut + col] = componentsToArgb(rawBytes, p, comps)
                  p += comps
                }
              }
            } else {
              val maxSample = ((1 shl bpc) - 1).toFloat()
              val sampleBuf = ByteArray(comps)
              for (row in 0 until h) {
                val rowOff = row * rowBytes
                val rowOut = row * w
                for (col in 0 until w) {
                  for (c in 0 until comps) {
                    val sampleIdx = col * comps + c
                    val bitPos = sampleIdx * bpc
                    val b = rawBytes[rowOff + (bitPos shr 3)].toInt() and 0xFF
                    val shift = 8 - bpc - (bitPos and 7)
                    val rawVal = (b shr shift) and ((1 shl bpc) - 1)
                    val norm = rawVal / maxSample
                    val mapped = if (decodeNums.size >= (c + 1) * 2) {
                      val dMin = decodeNums[c * 2]
                      val dMax = decodeNums[c * 2 + 1]
                      dMin + norm * (dMax - dMin)
                    } else {
                      norm
                    }
                    sampleBuf[c] = (mapped * 255f).roundToInt().coerceIn(0, 255).toByte()
                  }
                  argb[rowOut + col] = componentsToArgb(sampleBuf, 0, comps)
                }
              }
            }
          }
        }

        val bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
        applySoftMaskIfPresent(pdImage, bmp)
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
        null
      }
    }

    private fun componentsToArgb(buf: ByteArray, offset: Int, comps: Int): Int {
      return when (comps) {
        1 -> {
          val y = buf[offset].toInt() and 0xFF
          (0xFF shl 24) or (y shl 16) or (y shl 8) or y
        }
        4 -> {
          val c = buf[offset].toInt() and 0xFF
          val m = buf[offset + 1].toInt() and 0xFF
          val y = buf[offset + 2].toInt() and 0xFF
          val k = buf[offset + 3].toInt() and 0xFF
          val invK = 255 - k
          val r = ((255 - c) * invK) / 255
          val g = ((255 - m) * invK) / 255
          val b = ((255 - y) * invK) / 255
          (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        else -> {
          val r = buf[offset].toInt() and 0xFF
          val g = buf[offset + 1].toInt() and 0xFF
          val b = buf[offset + 2].toInt() and 0xFF
          (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
      }
    }

    private fun applySoftMaskIfPresent(pdImage: PDImage, bmp: Bitmap): Bitmap {
      val smask = (pdImage as? PDImageXObject)?.softMask ?: return bmp
      return try {
        val mw = smask.width
        val mh = smask.height
        if (mw <= 0 || mh <= 0 || smask.bitsPerComponent != 8) return bmp
        val maskBytes = smask.createInputStream().use { it.readBytes() }
        if (maskBytes.size < mw * mh) return bmp
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (y in 0 until h) {
          val sy = (y * mh) / h
          val srcRow = sy * mw
          val dstRow = y * w
          for (x in 0 until w) {
            val sx = (x * mw) / w
            val a = maskBytes[srcRow + sx].toInt() and 0xFF
            pixels[dstRow + x] = (a shl 24) or (pixels[dstRow + x] and 0x00FFFFFF)
          }
        }
        val masked = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        bmp.recycle()
        masked
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
        bmp
      }
    }

    override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
      when (operator.name) {
        "cs", "CS", "sc", "SC", "scn", "SCN", "g", "G", "rg", "RG", "k", "K" -> return
      }
      super.processOperator(operator, operands)
    }

    fun finalizeStrips() {
      if (pendingStrips.isEmpty()) return
      try {
        val visited = BooleanArray(pendingStrips.size)
        val clusters = mutableListOf<List<TiledImageStrip>>()
        for (i in pendingStrips.indices) {
          if (visited[i]) continue
          visited[i] = true
          val cluster = mutableListOf(pendingStrips[i])
          val queue = java.util.ArrayDeque<TiledImageStrip>()
          queue.add(pendingStrips[i])
          while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (j in pendingStrips.indices) {
              if (visited[j]) continue
              val cand = pendingStrips[j]
              val nearX = cand.bounds.left <= cur.bounds.right + 4f && cand.bounds.right >= cur.bounds.left - 4f
              val nearY = cand.bounds.top <= cur.bounds.bottom + 4f && cand.bounds.bottom >= cur.bounds.top - 4f
              if (nearX && nearY) {
                visited[j] = true
                cluster.add(cand)
                queue.add(cand)
              }
            }
          }
          clusters.add(cluster)
        }

        for (cluster in clusters) {
          if (cluster.size < 2) continue
          val left = cluster.minOf { it.bounds.left }
          val top = cluster.minOf { it.bounds.top }
          val right = cluster.maxOf { it.bounds.right }
          val bottom = cluster.maxOf { it.bounds.bottom }
          val wPt = right - left
          val hPt = bottom - top
          if (wPt < 40f || hPt < 40f) continue
          if (wPt >= pageWidth * 0.50f && hPt >= pageHeight * 0.45f) {
            largeImageBoxes.add(ReflowBoundingBox(left, top, right, bottom))
          }
          if (wPt >= pageWidth * 0.82f && hPt >= pageHeight * 0.80f) {
            fullPageImageCount++
            continue
          }

          val clusterBox = ReflowBoundingBox(left, top, right, bottom)
          val overlapsExisting = extractedImages.any { ex ->
            ex.bounds.left <= clusterBox.right && ex.bounds.right >= clusterBox.left &&
              ex.bounds.top <= clusterBox.bottom && ex.bounds.bottom >= clusterBox.top
          }
          if (overlapsExisting) continue

          val maxSrcWidth = cluster.maxOf { it.bitmap.width }.coerceAtLeast(1)
          val totalSrcHeight = cluster.sumOf { it.bitmap.height }.coerceAtLeast(1)
          val scaleX = (maxSrcWidth.toFloat() / wPt).coerceIn(1.5f, 3.0f)
          val scaleY = (totalSrcHeight.toFloat() / hPt).coerceIn(1.5f, 3.0f)
          val scale = max(scaleX, scaleY).let { s ->
            val maxDim = max(wPt * s, hPt * s)
            if (maxDim > 1080f) 1080f / max(wPt, hPt) else s
          }
          val outW = (wPt * scale).roundToInt().coerceIn(32, 1080)
          val outH = (hPt * scale).roundToInt().coerceIn(32, 1080)
          val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565)
          try {
            val canvas = android.graphics.Canvas(outBmp)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            for (strip in cluster) {
              val dst = android.graphics.RectF(
                (strip.bounds.left - left) * scale,
                (strip.bounds.top - top) * scale,
                (strip.bounds.right - left) * scale,
                (strip.bounds.bottom - top) * scale,
              )
              canvas.drawBitmap(strip.bitmap, null, dst, paint)
            }
            savedImgCounter++
            val outFile = File(imageOutDir, "p${pageNumber}_tiled_$savedImgCounter.jpg")
            outFile.outputStream().use { outBmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            extractedImages.add(
              ExtractedRawImage(
                bounds = clusterBox,
                filePath = outFile.absolutePath,
                pixelWidth = outW,
                pixelHeight = outH,
                isFullPageBackground = false,
              ),
            )
          } finally {
            outBmp.recycle()
          }
        }
      } finally {
        for (strip in pendingStrips) {
          runCatching { strip.bitmap.recycle() }
        }
        pendingStrips.clear()
      }
    }

    override fun clip(windingRule: Path.FillType) {
      val cand = pendingRects.lastOrNull() ?: run {
        if (subpathPoints.size >= 3) {
          val minX = subpathPoints.minOf { it.first }
          val maxX = subpathPoints.maxOf { it.first }
          val minY = subpathPoints.minOf { it.second }
          val maxY = subpathPoints.maxOf { it.second }
          ReflowBoundingBox(minX, minY, maxX, maxY)
        } else null
      }
      if (cand != null &&
        cand.width in 22f..(pageWidth * 0.88f) &&
        cand.height in 13f..(pageHeight * 0.65f) &&
        isOnPage(cand.left, cand.top, cand.right, cand.bottom)
      ) {
        lastClippedRect = cand
      }
    }

    override fun moveTo(x: Float, y: Float) {
      finalizeSubpathAsBoxIfApplicable(allowImplicitClose = false)
      val (tx, ty) = pagePointToTopDown(x, y)
      currentX = tx
      currentY = ty
      startX = tx
      startY = ty
      subpathPoints.add(tx to ty)
    }

    override fun lineTo(x: Float, y: Float) {
      val (tx, ty) = pagePointToTopDown(x, y)
      val seg = VectorLine(currentX, currentY, tx, ty)
      pendingSegments.add(seg)
      subpathSegments.add(seg)
      subpathPoints.add(tx to ty)
      currentX = tx
      currentY = ty
    }

    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
      val (tx1, ty1) = pagePointToTopDown(x1, y1)
      val (tx2, ty2) = pagePointToTopDown(x2, y2)
      val (tx3, ty3) = pagePointToTopDown(x3, y3)
      subpathPoints.add(tx1 to ty1)
      subpathPoints.add(tx2 to ty2)
      subpathPoints.add(tx3 to ty3)
      subpathHasCurves = true
      currentX = tx3
      currentY = ty3
    }

    override fun getCurrentPoint(): PointF = PointF(currentX, currentY)

    override fun closePath() {
      if (abs(currentX - startX) > 1f || abs(currentY - startY) > 1f) {
        val seg = VectorLine(currentX, currentY, startX, startY)
        pendingSegments.add(seg)
        subpathSegments.add(seg)
      }
      subpathClosed = true
      finalizeSubpathAsBoxIfApplicable(allowImplicitClose = true)
      currentX = startX
      currentY = startY
    }

    override fun endPath() {
      pendingSegments.clear()
      pendingRects.clear()
      subpathPoints.clear()
      subpathSegments.clear()
      subpathHasCurves = false
      subpathClosed = false
    }

    override fun strokePath() {
      lastClippedRect = null
      flushPath(allowImplicitCloseForSubpath = false, keepAllSegments = true)
    }

    override fun fillPath(windingRule: Path.FillType) {
      lastClippedRect = null
      flushPath(allowImplicitCloseForSubpath = true, keepAllSegments = false)
    }

    override fun fillAndStrokePath(windingRule: Path.FillType) {
      lastClippedRect = null
      flushPath(allowImplicitCloseForSubpath = true, keepAllSegments = true)
    }

    override fun shadingFill(shadingName: COSName?) {
      val r = lastClippedRect
      if (r != null) {
        addRectIfNew(r)
        lastClippedRect = null
      }
    }
  }
}
