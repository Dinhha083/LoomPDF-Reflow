package com.example.pdf.layout

import com.example.pdf.extraction.ExtractedRawImage
import com.example.pdf.extraction.LinkAnnotationInfo
import com.example.pdf.extraction.RawGlyph
import com.example.pdf.extraction.RawPageExtraction
import com.example.pdf.extraction.VectorLine
import com.example.pdf.extraction.VectorTextLabel
import com.example.pdf.extraction.VietnameseEncodingDecoder
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.PdfPageClassification
import com.example.pdf.model.ReflowBlock
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowBoundingBox
import com.example.pdf.model.ReflowListItem
import com.example.pdf.model.ReflowPage
import com.example.pdf.model.ReflowTableData
import com.example.pdf.model.ReflowTextStyle
import com.example.pdf.model.TextLayerSelectionDecision
import com.example.pdf.ocr.NormalizedTextLine
import com.example.pdf.ocr.OcrTextVerifier
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DetectedTableGrid(
  val bounds: ReflowBoundingBox,
  val columnDividersX: List<Float>,
  val rowDividersY: List<Float>,
)

data class PageAnalysisResult(
  val page: ReflowPage,
  val encodings: Set<String>,
  val hasMultiColumn: Boolean,
  val hasVectorDiagramOrFlowchart: Boolean,
  val nextCharOffset: Int,
  val compositeImageBlockIds: Set<String> = emptySet(),
  val diagramLabels: List<VectorTextLabel> = emptyList(),
  val detectedTableGrids: List<DetectedTableGrid> = emptyList(),
)

private data class DecodedRun(
  val text: String,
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
  val hadTrailingSpace: Boolean,
)

private data class TextSegment(
  val text: String,
  val fontName: String,
  val fontSizePt: Float,
  val isBold: Boolean,
  val isItalic: Boolean,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val baselineY: Float,
) {
  val width: Float get() = right - left
  val centerX: Float get() = (left + right) / 2f
}

private data class VisualLine(
  val segments: List<TextSegment>,
  val top: Float,
  val bottom: Float,
  val baselineY: Float,
) {
  val fullText: String
    get() = segments.joinToString(" ") { it.text }.trim()
  val left: Float get() = segments.minOf { it.left }
  val right: Float get() = segments.maxOf { it.right }
}

class ReflowLayoutAnalyzer {

  fun extractNormalizedLines(rawPage: RawPageExtraction): List<NormalizedTextLine> {
    val nonWhitespaceGlyphs = rawPage.glyphs.filter { it.rawText.isNotBlank() }
    if (nonWhitespaceGlyphs.isEmpty()) return emptyList()
    val encodings = linkedSetOf<String>()
    val runs = buildAndDecodeRuns(rawPage.glyphs, encodings, rawPage.isOcrSource)
    val visualLines = reconstructVisualLines(runs, rawPage.isOcrSource)
    return visualLines.mapNotNull { vl ->
      val text = vl.fullText
      if (text.isBlank()) return@mapNotNull null
      NormalizedTextLine(
        text = text,
        bounds = ReflowBoundingBox(vl.left, vl.top, vl.right, vl.bottom),
        baselineY = vl.baselineY,
      )
    }
  }

  fun analyzePage(rawPage: RawPageExtraction, startCharOffset: Int): PageAnalysisResult {
    val warnings = rawPage.warnings.toMutableList()
    val encodings = linkedSetOf<String>()

    val nonWhitespaceGlyphs = rawPage.glyphs.filter { it.rawText.isNotBlank() }
    if (nonWhitespaceGlyphs.isEmpty()) {
      val isScanned = rawPage.pageClassification == PdfPageClassification.SCANNED_IMAGE_ONLY ||
        (rawPage.imageCount > 0 && rawPage.imageCoverageRatio >= 0.25f)
      val source = if (isScanned) PageTextSource.SCANNED_IMAGE_ONLY else PageTextSource.EMPTY
      val classification = if (isScanned) PdfPageClassification.SCANNED_IMAGE_ONLY else PdfPageClassification.EMPTY
      val decision = if (isScanned) TextLayerSelectionDecision.SCANNED_NO_TEXT else TextLayerSelectionDecision.EMBEDDED_TEXT_NO_SCAN
      if (isScanned) {
        warnings.add(
          "Page ${rawPage.pageNumber}: Scanned image page detected (no embedded text layer; ${(rawPage.imageCoverageRatio * 100).toInt()}% image coverage).",
        )
      } else {
        warnings.add("Page ${rawPage.pageNumber}: No embedded text found on this page.")
      }
      return PageAnalysisResult(
        page = ReflowPage(
          pageNumber = rawPage.pageNumber,
          widthPt = rawPage.widthPt,
          heightPt = rawPage.heightPt,
          blocks = emptyList(),
          textSource = source,
          rawText = "",
          hasImages = rawPage.imageCount > 0,
          imageCoverageRatio = rawPage.imageCoverageRatio,
          warnings = warnings,
          pageClassification = classification,
          selectionDecision = decision,
        ),
        encodings = encodings,
        hasMultiColumn = false,
        hasVectorDiagramOrFlowchart = false,
        nextCharOffset = startCharOffset,
      )
    }

    val runs = buildAndDecodeRuns(rawPage.glyphs, encodings, rawPage.isOcrSource)
    val visualLines = reconstructVisualLines(runs, rawPage.isOcrSource)
    if (visualLines.isEmpty()) {
      return PageAnalysisResult(
        page = ReflowPage(
          pageNumber = rawPage.pageNumber,
          widthPt = rawPage.widthPt,
          heightPt = rawPage.heightPt,
          blocks = emptyList(),
          textSource = PageTextSource.EMPTY,
          rawText = "",
          hasImages = rawPage.imageCount > 0,
          imageCoverageRatio = rawPage.imageCoverageRatio,
          warnings = warnings,
        ),
        encodings = encodings,
        hasMultiColumn = false,
        hasVectorDiagramOrFlowchart = false,
        nextCharOffset = startCharOffset,
      )
    }

    val bodyFontSize = computeCharWeightedBodyFontSize(runs)

    // Detect vector-bordered (or OCR-grid-bordered) tables
    val tableRegions = detectTableRegions(
      vectorLines = rawPage.vectorLines,
      rectBoxes = rawPage.rectBoxes,
      visualLines = visualLines,
      pageWidth = rawPage.widthPt,
      pageHeight = rawPage.heightPt,
      bodyFontSize = bodyFontSize,
    )

    val consumedLineIndices = mutableSetOf<Int>()
    val consumedImageIndices = mutableSetOf<Int>()
    val structuredItems = mutableListOf<PositionedBlockDraft>()

    for (tableRegion in tableRegions) {
      val tableLines = mutableListOf<VisualLine>()
      val candidateIndices = mutableListOf<Int>()
      visualLines.forEachIndexed { idx, line ->
        if (idx !in consumedLineIndices &&
          lineIntersectsRegion(line, tableRegion.bounds) &&
          !isCaptionLine(line.fullText)
        ) {
          tableLines.add(line)
          candidateIndices.add(idx)
        }
      }
      if (tableLines.isNotEmpty()) {
        val tableDraft = buildTableFromGrid(
          lines = tableLines,
          region = tableRegion,
          bodyFontSize = bodyFontSize,
          pageImages = rawPage.images,
          consumedImageIndices = consumedImageIndices,
        )
        if (tableDraft != null) {
          consumedLineIndices.addAll(candidateIndices)
          structuredItems.add(tableDraft)
        }
      }
    }

    // Detect vector flowchart / diagram regions outside tables (e.g. Page 4, 9, 18, 19)
    val diagramLabels = mutableListOf<VectorTextLabel>()
    val diagramRegions = detectVectorDiagramRegions(
      rectBoxes = rawPage.rectBoxes,
      vectorLines = rawPage.vectorLines,
      tableRegions = tableRegions,
      visualLines = visualLines,
      pageWidth = rawPage.widthPt,
      pageHeight = rawPage.heightPt,
      bodyFontSize = bodyFontSize,
    )
    for (diag in diagramRegions) {
      val insideTexts = mutableListOf<String>()
      visualLines.forEachIndexed { idx, vl ->
        if (idx !in consumedLineIndices &&
          vl.baselineY in (diag.top - 2f)..(diag.bottom + 4f) &&
          vl.right >= diag.left - 4f &&
          vl.left <= diag.right + 4f &&
          !isCaptionLine(vl.fullText) &&
          !isFootnoteLine(vl, vl.fullText, bodyFontSize, rawPage.heightPt)
        ) {
          consumedLineIndices.add(idx)
          insideTexts.add(vl.fullText)
          for (seg in vl.segments) {
            diagramLabels.add(
              VectorTextLabel(
                text = seg.text,
                bounds = ReflowBoundingBox(seg.left, seg.top, seg.right, seg.bottom),
                fontSizePt = seg.fontSizePt,
                isBold = seg.isBold,
              ),
            )
          }
        }
      }
      val diagText = insideTexts.joinToString("\n").ifBlank {
        "Diagram on page ${rawPage.pageNumber}"
      }
      structuredItems.add(
        PositionedBlockDraft(
          blockType = ReflowBlockType.Image,
          text = diagText,
          boundingBox = diag,
          style = ReflowTextStyle(fontSizePt = bodyFontSize),
          needsCompositeRender = true,
          columnIndex = 0,
          sortTop = diag.top,
        ),
      )
    }

    // Track bounding bands that start immediately above a Biểu đồ/Chart caption
    val visualLinesAfterDiagramRegions = visualLines
    val columnAnalysis = orderLinesWithColumnDetection(
      visualLines.filterIndexed { idx, _ -> idx !in consumedLineIndices },
      rawPage.widthPt,
    )

    // Add standalone embedded pictures (plus nearby callout boxes like Page 11 or sub-labels like Page 12)
    rawPage.images.forEachIndexed { imgIdx, img ->
      if (imgIdx in consumedImageIndices) return@forEachIndexed
      // If this image sits inside a detected vector diagram, the composite diagram already captures it
      if (diagramRegions.any { boxesOverlap(it, img.bounds) }) {
        consumedImageIndices.add(imgIdx)
        return@forEachIndexed
      }

      var figBounds = img.bounds
      var needsComposite = false
      val attachedTexts = mutableListOf<String>()

      // Check for callout boxes/lines adjacent horizontally to this image (e.g. Page 11 "Phế quản hơi")
      val adjacentCalloutRects = rawPage.rectBoxes.filter { rect ->
        tableRegions.none { boxesOverlap(it.bounds, rect) } &&
          rect.height <= img.bounds.height * 0.9f &&
          rect.top >= img.bounds.top - 16f &&
          rect.bottom <= img.bounds.bottom + 16f &&
          horizontalGap(rect, img.bounds) <= 80f
      }
      if (adjacentCalloutRects.isNotEmpty()) {
        needsComposite = true
        for (r in adjacentCalloutRects) {
          figBounds = unionBoxes(figBounds, r)
        }
        visualLines.forEachIndexed { lineIdx, vl ->
          if (lineIdx !in consumedLineIndices &&
            vl.baselineY in (figBounds.top - 2f)..(figBounds.bottom + 4f) &&
            vl.right >= figBounds.left - 4f &&
            vl.left <= figBounds.right + 4f &&
            !isCaptionLine(vl.fullText) &&
            !isHeadingLine(vl, vl.fullText, bodyFontSize, rawPage.heightPt)
          ) {
            consumedLineIndices.add(lineIdx)
            attachedTexts.add(vl.fullText)
          }
        }
      } else {
        // Check for a short horizontal sub-label immediately under the image (e.g. "a: Trên phim thẳng")
        visualLines.forEachIndexed { lineIdx, vl ->
          if (lineIdx !in consumedLineIndices &&
            vl.top in (img.bounds.bottom - 4f)..(img.bounds.bottom + 26f) &&
            vl.left >= img.bounds.left - 35f &&
            vl.right <= img.bounds.right + 40f &&
            vl.fullText.length <= 60 &&
            !isCaptionLine(vl.fullText) &&
            !isHeadingLine(vl, vl.fullText, bodyFontSize, rawPage.heightPt) &&
            !isListStart(vl.fullText)
          ) {
            consumedLineIndices.add(lineIdx)
            attachedTexts.add(vl.fullText)
          }
        }
      }

      consumedImageIndices.add(imgIdx)
      val figureText = attachedTexts.joinToString(" — ").ifBlank {
        "Figure on page ${rawPage.pageNumber}"
      }
      val imgColIndex = if (columnAnalysis.hasMultiColumn && columnAnalysis.gutterX > 0f) {
        when {
          figBounds.right <= columnAnalysis.gutterX + 10f -> 1
          figBounds.left >= columnAnalysis.gutterX - 10f -> 2
          else -> 0
        }
      } else {
        0
      }
      structuredItems.add(
        PositionedBlockDraft(
          blockType = ReflowBlockType.Image,
          text = figureText,
          boundingBox = figBounds,
          style = ReflowTextStyle(fontSizePt = bodyFontSize),
          imagePath = img.filePath,
          imageWidthPx = img.pixelWidth,
          imageHeightPx = img.pixelHeight,
          needsCompositeRender = needsComposite,
          columnIndex = imgColIndex,
          sortTop = figBounds.top,
        ),
      )
    }

    // Recompute column analysis after image callout/sub-label consumption so remaining prose order is exact
    val remainingLines = visualLinesAfterDiagramRegions.filterIndexed { idx, _ -> idx !in consumedLineIndices }
    val finalColumnAnalysis = orderLinesWithColumnDetection(remainingLines, rawPage.widthPt)
    if (finalColumnAnalysis.hasMultiColumn && finalColumnAnalysis.ambiguousWarning != null) {
      warnings.add("Page ${rawPage.pageNumber}: ${finalColumnAnalysis.ambiguousWarning}")
    }

    for (region in finalColumnAnalysis.orderedRegions) {
      val drafts = groupRegionIntoBlocks(
        lines = region.lines,
        columnIndex = region.columnIndex,
        bodyFontSize = bodyFontSize,
        pageWidth = rawPage.widthPt,
        pageHeight = rawPage.heightPt,
        links = rawPage.links,
      )
      structuredItems.addAll(drafts)
    }

    val finalOrderedDrafts = mergeNonProseAndTextDrafts(structuredItems)
    val compositeBlockIds = mutableSetOf<String>()

    var charCursor = startCharOffset
    val blocks = finalOrderedDrafts.mapIndexed { index, draft ->
      val startOff = charCursor
      val endOff = startOff + draft.text.length
      charCursor = endOff + 1
      val blockId = "p${rawPage.pageNumber}_b${index + 1}"
      if (draft.needsCompositeRender) {
        compositeBlockIds.add(blockId)
      }
      ReflowBlock(
        id = blockId,
        blockType = draft.blockType,
        text = draft.text,
        boundingBox = draft.boundingBox,
        readingOrder = index + 1,
        style = draft.style,
        sourcePage = rawPage.pageNumber,
        textSource = if (rawPage.isOcrSource) PageTextSource.OCR_GENERATED else PageTextSource.EMBEDDED_PDF,
        ocrConfidence = null,
        headingLevel = draft.headingLevel,
        listItems = draft.listItems,
        tableData = draft.tableData,
        linkUrl = draft.linkUrl,
        imagePath = draft.imagePath,
        imageWidthPx = draft.imageWidthPx,
        imageHeightPx = draft.imageHeightPx,
        columnIndex = draft.columnIndex,
        startCharOffset = startOff,
        endCharOffset = endOff,
      )
    }

    val rawText = blocks.joinToString("\n") { it.text }
    val noisyScanOverlay = if (rawPage.isOcrSource) {
      false
    } else {
      detectNoisyScanOcrOverlay(rawPage, rawText, visualLines)
    }
    if (noisyScanOverlay) {
      warnings.add(
        "Page ${rawPage.pageNumber}: Full-page scanned image (${(rawPage.imageCoverageRatio * 100).toInt()}%) with low-quality embedded OCR layer; re-running on-device OCR or viewing Original PDF is recommended.",
      )
    }

    val defaultDecision = when {
      rawPage.isOcrSource -> TextLayerSelectionDecision.IMAGE_OCR_FROM_SCAN_ONLY
      rawPage.pageClassification == PdfPageClassification.SCANNED_WITH_OCR_LAYER ||
        rawPage.pageClassification == PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY ->
        TextLayerSelectionDecision.EMBEDDED_OCR_UNVERIFIED
      else -> TextLayerSelectionDecision.EMBEDDED_TEXT_NO_SCAN
    }

    val flowchartHint = diagramRegions.isNotEmpty() || (rawPage.rectBoxes.size >= 6 && tableRegions.isEmpty())

    return PageAnalysisResult(
      page = ReflowPage(
        pageNumber = rawPage.pageNumber,
        widthPt = rawPage.widthPt,
        heightPt = rawPage.heightPt,
        blocks = blocks,
        textSource = if (rawPage.isOcrSource) PageTextSource.OCR_GENERATED else PageTextSource.EMBEDDED_PDF,
        rawText = rawText,
        hasImages = rawPage.imageCount > 0 || diagramRegions.isNotEmpty(),
        imageCoverageRatio = rawPage.imageCoverageRatio,
        isScannedWithNoisyText = noisyScanOverlay,
        warnings = warnings,
        pageClassification = rawPage.pageClassification,
        selectionDecision = defaultDecision,
      ),
      encodings = encodings,
      hasMultiColumn = finalColumnAnalysis.hasMultiColumn,
      hasVectorDiagramOrFlowchart = flowchartHint,
      nextCharOffset = charCursor,
      compositeImageBlockIds = compositeBlockIds,
      diagramLabels = diagramLabels,
      detectedTableGrids = tableRegions.map {
        DetectedTableGrid(it.bounds, it.columnDividersX, it.rowDividersY)
      },
    )
  }

  private fun detectNoisyScanOcrOverlay(
    rawPage: RawPageExtraction,
    text: String,
    visualLines: List<VisualLine>,
  ): Boolean {
    val isScanOverlayCandidate = rawPage.pageClassification == PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY ||
      rawPage.pageClassification == PdfPageClassification.SCANNED_WITH_OCR_LAYER ||
      rawPage.imageCoverageRatio >= 0.78f ||
      rawPage.invisibleGlyphRatio >= 0.35f
    if (!isScanOverlayCandidate || text.isBlank()) return false

    val replacementCount = text.count { it == '\uFFFD' }
    val allTokens = text.split(whitespaceRegex).filter { it.isNotEmpty() }
    val tokens = allTokens.filter { it.length >= 2 }
    if (tokens.isEmpty()) return true

    val garbledTokens = tokens.count { tok -> OcrTextVerifier.isGarbledToken(tok) }
    val garbleRatio = garbledTokens.toFloat() / tokens.size.toFloat()

    // Check fragmented 1-char OCR artifacts (common when OCR splits words into stray glyphs)
    val singleCharAlpha = allTokens.count { it.length == 1 && it[0].isLetter() }
    val singleCharRatio = singleCharAlpha.toFloat() / allTokens.size.toFloat().coerceAtLeast(1f)

    // Check overlapping/out-of-order visual lines on scanned overlay
    var overlapAnomalies = 0
    for (i in 1 until visualLines.size) {
      val prev = visualLines[i - 1]
      val curr = visualLines[i]
      val yOverlap = min(prev.bottom, curr.bottom) - max(prev.top, curr.top)
      val xOverlap = min(prev.right, curr.right) - max(prev.left, curr.left)
      if (yOverlap > 4f && xOverlap > 20f && prev.fullText != curr.fullText) {
        overlapAnomalies++
      }
    }

    return replacementCount >= 2 ||
      garbleRatio >= 0.08f ||
      (singleCharRatio >= 0.32f && allTokens.size >= 12) ||
      overlapAnomalies >= 3
  }

  private fun buildAndDecodeRuns(
    glyphs: List<RawGlyph>,
    encodingsOut: MutableSet<String>,
    isOcrSource: Boolean = false,
  ): List<DecodedRun> {
    if (glyphs.isEmpty()) return emptyList()

    val sorted = glyphs.sortedWith(compareBy<RawGlyph> { (it.baselineY / 3f).toInt() }.thenBy { it.left })

    val rawRuns = mutableListOf<MutableList<RawGlyph>>()
    for (g in sorted) {
      val current = rawRuns.lastOrNull()
      if (current == null) {
        rawRuns.add(mutableListOf(g))
      } else {
        val last = current.last()
        val lineTol = if (isOcrSource) max(3.5f, last.fontSizePt * 0.45f) else max(2.5f, last.fontSizePt * 0.35f)
        val fontTol = if (isOcrSource) 2.2f else 1.2f
        val sameLine = abs(g.baselineY - last.baselineY) <= lineTol
        val sameFont = g.fontName == last.fontName && abs(g.fontSizePt - last.fontSizePt) <= fontTol
        val gap = g.left - last.right
        val adjacent = gap >= -last.fontSizePt * 0.5f && gap <= max(last.spaceWidth * 1.9f, last.fontSizePt * 0.7f)
        if (sameLine && sameFont && adjacent) {
          current.add(g)
        } else {
          rawRuns.add(mutableListOf(g))
        }
      }
    }

    return rawRuns.mapNotNull { group ->
      val hadTrailingSpace = group.lastOrNull()?.rawText?.isBlank() == true
      // Trim leading/trailing whitespace glyphs BEFORE computing bounding box so gaps remain accurate!
      val trimmedGroup = group.dropWhile { it.rawText.isBlank() }.dropLastWhile { it.rawText.isBlank() }
      if (trimmedGroup.isEmpty()) return@mapNotNull null

      val sb = StringBuilder()
      var prev: RawGlyph? = null
      for (g in trimmedGroup) {
        if (prev != null) {
          val gap = g.left - prev.right
          val isCombining = VietnameseEncodingDecoder.isCombiningOnly(g.rawText)
          val spaceGapThreshold = if (isOcrSource) {
            min(prev.spaceWidth * 0.30f, 1.2f)
          } else {
            max(prev.spaceWidth * 0.42f, prev.fontSizePt * 0.14f)
          }
          if (!isCombining &&
            gap > spaceGapThreshold &&
            !sb.endsWith(" ") &&
            g.rawText != " "
          ) {
            sb.append(' ')
          }
        }
        sb.append(g.rawText)
        prev = g
      }
      val first = trimmedGroup.first()
      val decoded: String
      val encodingName: String
      if (isOcrSource) {
        decoded = VietnameseEncodingDecoder.normalizeUnicodeNfc(sb.toString())
        encodingName = "MLKit-OCR"
      } else {
        val res = VietnameseEncodingDecoder.decodeIfNeeded(sb.toString(), first.fontName)
        decoded = res.first
        encodingName = res.second
      }
      if (encodingName != "empty" && decoded.isNotBlank()) {
        encodingsOut.add(encodingName)
      }
      val trimmed = decoded.trim()
      if (trimmed.isEmpty()) return@mapNotNull null

      DecodedRun(
        text = trimmed,
        fontName = first.fontName,
        fontSizePt = trimmedGroup.map { it.fontSizePt }.average().toFloat(),
        isBold = trimmedGroup.count { it.isBold } > trimmedGroup.size / 2,
        isItalic = trimmedGroup.count { it.isItalic } > trimmedGroup.size / 2,
        left = trimmedGroup.minOf { it.left },
        top = trimmedGroup.minOf { it.top },
        right = trimmedGroup.maxOf { it.right },
        bottom = trimmedGroup.maxOf { it.bottom },
        baselineY = trimmedGroup.map { it.baselineY }.average().toFloat(),
        spaceWidth = first.spaceWidth,
        hadTrailingSpace = hadTrailingSpace,
      )
    }
  }

  private fun reconstructVisualLines(
    runs: List<DecodedRun>,
    isOcrSource: Boolean = false,
  ): List<VisualLine> {
    if (runs.isEmpty()) return emptyList()
    val sorted = runs.sortedWith(compareBy<DecodedRun> { it.baselineY }.thenBy { it.left })
    val lines = mutableListOf<VisualLine>()

    val currentLineRuns = mutableListOf<DecodedRun>()
    var currentBaseline = sorted.first().baselineY

    fun flushLine() {
      if (currentLineRuns.isEmpty()) return
      val ordered = currentLineRuns.sortedBy { it.left }
      val segments = mutableListOf<TextSegment>()
      var accRuns = mutableListOf<DecodedRun>()
      for (run in ordered) {
        if (accRuns.isEmpty()) {
          accRuns.add(run)
        } else {
          val prev = accRuns.last()
          val gap = run.left - prev.right
          val segmentSplitThreshold = if (isOcrSource) {
            max(prev.fontSizePt * 1.35f, 12f)
          } else {
            max(prev.fontSizePt * 1.45f, 14f)
          }
          if (gap > segmentSplitThreshold) {
            segments.add(mergeRunsToSegment(accRuns))
            accRuns = mutableListOf(run)
          } else {
            accRuns.add(run)
          }
        }
      }
      if (accRuns.isNotEmpty()) {
        segments.add(mergeRunsToSegment(accRuns))
      }
      lines.add(
        VisualLine(
          segments = segments,
          top = ordered.minOf { it.top },
          bottom = ordered.maxOf { it.bottom },
          baselineY = ordered.map { it.baselineY }.average().toFloat(),
        ),
      )
      currentLineRuns.clear()
    }

    for (run in sorted) {
      val tol = if (isOcrSource) max(3.5f, run.fontSizePt * 0.45f) else max(3.0f, run.fontSizePt * 0.42f)
      if (abs(run.baselineY - currentBaseline) <= tol) {
        currentLineRuns.add(run)
        currentBaseline = currentLineRuns.map { it.baselineY }.average().toFloat()
      } else {
        flushLine()
        currentLineRuns.add(run)
        currentBaseline = run.baselineY
      }
    }
    flushLine()
    return lines
  }

  private fun mergeRunsToSegment(runs: List<DecodedRun>): TextSegment {
    val sb = StringBuilder()
    var prev: DecodedRun? = null
    for (r in runs) {
      if (prev != null) {
        val gap = r.left - prev.right
        val needsSpace = prev.hadTrailingSpace || gap > max(prev.spaceWidth * 0.30f, 1.4f)
        if (needsSpace && !sb.endsWith(" ") && !r.text.startsWith(" ")) {
          sb.append(' ')
        }
      }
      sb.append(r.text)
      prev = r
    }
    val text = VietnameseEncodingDecoder.normalizeUnicodeNfc(sb.toString().trim())
    val primary = runs.maxByOrNull { it.text.length } ?: runs.first()
    return TextSegment(
      text = text,
      fontName = primary.fontName,
      fontSizePt = runs.map { it.fontSizePt }.average().toFloat(),
      isBold = runs.count { it.isBold && it.text.isNotBlank() } >= (runs.size + 1) / 2,
      isItalic = runs.count { it.isItalic && it.text.isNotBlank() } > runs.size / 2,
      left = runs.minOf { it.left },
      top = runs.minOf { it.top },
      right = runs.maxOf { it.right },
      bottom = runs.maxOf { it.bottom },
      baselineY = runs.map { it.baselineY }.average().toFloat(),
    )
  }

  private fun computeCharWeightedBodyFontSize(runs: List<DecodedRun>): Float {
    val countsByBucket = mutableMapOf<Int, Int>()
    for (r in runs) {
      if (r.text.length < 3) continue
      val bucket = (r.fontSizePt * 2f).roundToInt() // 0.5pt precision
      countsByBucket[bucket] = (countsByBucket[bucket] ?: 0) + r.text.length
    }
    // Prefer standard prose sizes (10.5pt - 13pt) if substantial prose exists so small table/caption text doesn't lower bodyFontSize
    val proseCounts = countsByBucket.filterKeys { it in 21..26 }
    val proseChars = proseCounts.values.sum()
    val totalChars = countsByBucket.values.sum().coerceAtLeast(1)
    val bestBucket = if (proseChars >= 120 || proseChars >= totalChars * 0.28f) {
      proseCounts.maxByOrNull { it.value }?.key ?: 22
    } else {
      countsByBucket.maxByOrNull { it.value }?.key ?: 22
    }
    return (bestBucket / 2f).coerceIn(10f, 14f)
  }

  private data class MergedLine(val coord: Float, val start: Float, val end: Float)

  private fun mergeCollinearSegments(segments: List<MergedLine>, coordTol: Float = 3.5f, gapTol: Float = 6f): List<MergedLine> {
    if (segments.isEmpty()) return emptyList()
    val sortedByCoord = segments.sortedBy { it.coord }
    val groups = mutableListOf<MutableList<MergedLine>>()
    for (seg in sortedByCoord) {
      val lastGroup = groups.lastOrNull()
      if (lastGroup == null || abs(seg.coord - lastGroup.first().coord) > coordTol) {
        groups.add(mutableListOf(seg))
      } else {
        lastGroup.add(seg)
      }
    }
    val merged = mutableListOf<MergedLine>()
    for (g in groups) {
      val avgCoord = g.map { it.coord }.average().toFloat()
      val byStart = g.sortedBy { it.start }
      var curStart = byStart.first().start
      var curEnd = byStart.first().end
      for (i in 1 until byStart.size) {
        val next = byStart[i]
        if (next.start <= curEnd + gapTol) {
          curEnd = max(curEnd, next.end)
        } else {
          merged.add(MergedLine(avgCoord, curStart, curEnd))
          curStart = next.start
          curEnd = next.end
        }
      }
      merged.add(MergedLine(avgCoord, curStart, curEnd))
    }
    return merged
  }

  private data class TableGridRegion(
    val bounds: ReflowBoundingBox,
    val columnDividersX: List<Float>,
    val rowDividersY: List<Float>,
  )

  private fun detectTableRegions(
    vectorLines: List<VectorLine>,
    rectBoxes: List<ReflowBoundingBox>,
    visualLines: List<VisualLine>,
    pageWidth: Float,
    pageHeight: Float,
    bodyFontSize: Float,
  ): List<TableGridRegion> {
    val rawH = vectorLines.filter { it.isHorizontal }.map {
      val y = (it.y1 + it.y2) / 2f
      MergedLine(y, min(it.x1, it.x2), max(it.x1, it.x2))
    }
    val rawV = vectorLines.filter { it.isVertical }.map {
      val x = (it.x1 + it.x2) / 2f
      MergedLine(x, min(it.y1, it.y2), max(it.y1, it.y2))
    }

    val mergedV = mergeCollinearSegments(rawV, coordTol = 4.5f, gapTol = 12f)
      .filter { (it.end - it.start) >= 16f }

    // Exclude lone running-header / footer rules that have no vertical border connecting to them
    val mergedH = mergeCollinearSegments(rawH, coordTol = 4.5f, gapTol = 12f)
      .filter { h ->
        val wideEnough = (h.end - h.start) >= pageWidth * 0.35f
        val isHeaderOrFooterRule = h.coord < pageHeight * 0.115f || h.coord > pageHeight * 0.90f
        val hasConnectingV = mergedV.any { v -> v.start <= h.coord + 8f && v.end >= h.coord - 8f }
        wideEnough && (!isHeaderOrFooterRule || hasConnectingV)
      }

    if (mergedH.size < 2) return emptyList()

    val distinctYs = clusterCoordinates(mergedH.map { it.coord }, 4.5f)
    if (distinctYs.size < 2) return emptyList()

    // Group horizontal rules vertically only when they belong to the same continuous table
    val bandGroups = mutableListOf<MutableList<Float>>()
    for (y in distinctYs) {
      val lastGroup = bandGroups.lastOrNull()
      if (lastGroup == null) {
        bandGroups.add(mutableListOf(y))
      } else {
        val prevY = lastGroup.last()
        val dy = y - prevY
        val hasSpanningVerticalBorder = mergedV.any { v -> v.start <= prevY + 8f && v.end >= y - 8f }
        val hasHeadingOrCaptionBetween = visualLines.any { vl ->
          vl.baselineY in (prevY + 4f)..(y - 4f) && (
            isCaptionLine(vl.fullText) ||
              (!hasSpanningVerticalBorder && vl.left < pageWidth * 0.25f && isHeadingLine(vl, vl.fullText, bodyFontSize, pageHeight))
            )
        }
        val shouldSplit = hasHeadingOrCaptionBetween ||
          (!hasSpanningVerticalBorder && dy > 160f) ||
          dy > 460f
        if (shouldSplit) {
          bandGroups.add(mutableListOf(y))
        } else {
          lastGroup.add(y)
        }
      }
    }

    val regions = mutableListOf<TableGridRegion>()
    for (yGroup in bandGroups) {
      if (yGroup.size < 2) continue
      val top = yGroup.first() - 3f
      val bottom = yGroup.last() + 3f
      val tableHeight = bottom - top
      val matchingH = mergedH.filter { it.coord in top..bottom }
      val maxHWidth = matchingH.maxOfOrNull { it.end - it.start } ?: 0f

      val matchingV = mergedV.filter { v ->
        val overlap = min(v.end, bottom) - max(v.start, top)
        overlap >= max(14f, min(tableHeight * 0.25f, 40f))
      }
      val colXsFromV = clusterCoordinates(matchingV.map { it.coord }, 5f)

      // Guard against misclassifying a flowchart diagram of floating boxes as a table:
      val candLeft = min(colXsFromV.firstOrNull() ?: Float.MAX_VALUE, matchingH.minOf { it.start })
      val candRight = max(colXsFromV.lastOrNull() ?: 0f, matchingH.maxOf { it.end })
      val candWidth = (candRight - candLeft).coerceAtLeast(1f)

      val maxVertSpanRatio = (matchingV.maxOfOrNull { v ->
        (min(v.end, bottom) - max(v.start, top)) / tableHeight.coerceAtLeast(1f)
      } ?: 0f)
      val subBoxRects = rectBoxes.count { r ->
        r.centerY in top..bottom &&
          r.left >= candLeft - 12f &&
          r.right <= candRight + 12f &&
          r.width < candWidth * 0.60f &&
          r.height < tableHeight * 0.55f
      }
      val fullWidthHRules = matchingH.count { (it.end - it.start) >= candWidth * 0.78f }
      val hasChartCaptionBelow = visualLines.any { vl ->
        vl.top in (bottom - 4f)..(bottom + 85f) &&
          chartCaptionRegex.matches(vl.fullText.trim())
      }
      val diagonalConnectorLines = vectorLines.count { l ->
        val midY = (l.y1 + l.y2) / 2f
        !l.isHorizontal && !l.isVertical && midY in (top - 4f)..(bottom + 4f)
      }

      if (hasChartCaptionBelow && (subBoxRects >= 3 || diagonalConnectorLines >= 2)) {
        continue
      }
      if (subBoxRects >= 6) {
        continue
      }
      if (subBoxRects >= 4 && (maxVertSpanRatio < 0.72f || fullWidthHRules < 2)) {
        continue
      }
      if (diagonalConnectorLines >= 4 && subBoxRects >= 3) {
        continue
      }

      val linesInside = visualLines.filter {
        it.baselineY in (yGroup.first() + 1f)..bottom &&
          it.right >= (matchingH.minOf { h -> h.start } - 4f) &&
          it.left <= (matchingH.maxOf { h -> h.end } + 4f) &&
          !isCaptionLine(it.fullText)
      }
      if (linesInside.size < 3) continue

      val left = min(colXsFromV.firstOrNull() ?: Float.MAX_VALUE, matchingH.minOf { it.start }) - 2f
      val right = max(colXsFromV.lastOrNull() ?: 0f, matchingH.maxOf { it.end }) + 2f

      val rawColDividers = if (colXsFromV.size >= 3) {
        colXsFromV
      } else if (maxHWidth >= pageWidth * 0.50f && yGroup.size >= 2) {
        inferColumnDividersFromSegments(linesInside, left, right)
      } else {
        emptyList()
      }

      // Prune inner image-frame padding borders (narrow vertical borders inside an outer cell that contain zero text)
      val finalColDividers = if (rawColDividers.size >= 4) {
        val kept = mutableListOf(rawColDividers.first())
        for (i in 1 until rawColDividers.size - 1) {
          val x = rawColDividers[i]
          val prevX = kept.last()
          val nextX = rawColDividers[i + 1]
          val leftStripEmpty = (x - prevX) < 28f && linesInside.none { vl ->
            vl.segments.any { seg -> seg.text.isNotBlank() && seg.centerX in (prevX + 1f)..(x - 1f) }
          }
          val rightStripEmpty = (nextX - x) < 28f && linesInside.none { vl ->
            vl.segments.any { seg -> seg.text.isNotBlank() && seg.centerX in (x + 1f)..(nextX - 1f) }
          }
          if (!leftStripEmpty && !rightStripEmpty) {
            kept.add(x)
          }
        }
        kept.add(rawColDividers.last())
        kept
      } else {
        rawColDividers
      }

      if (finalColDividers.size >= 3) {
        regions.add(
          TableGridRegion(
            bounds = ReflowBoundingBox(left, top, right, bottom),
            columnDividersX = finalColDividers,
            rowDividersY = yGroup,
          ),
        )
      }
    }
    return regions
  }

  private fun detectVectorDiagramRegions(
    rectBoxes: List<ReflowBoundingBox>,
    vectorLines: List<VectorLine>,
    tableRegions: List<TableGridRegion>,
    visualLines: List<VisualLine>,
    pageWidth: Float,
    pageHeight: Float,
    bodyFontSize: Float,
  ): List<ReflowBoundingBox> {
    val nonTableRects = rectBoxes.filter { rect ->
      val isFullPageFrame = rect.width >= pageWidth * 0.90f && rect.height >= pageHeight * 0.85f
      !isFullPageFrame && tableRegions.none { boxesOverlap(it.bounds, rect) }
    }
    if (nonTableRects.size < 4) return emptyList()

    val sortedRects = nonTableRects.sortedBy { it.top }
    val clusters = mutableListOf<MutableList<ReflowBoundingBox>>()
    for (r in sortedRects) {
      val last = clusters.lastOrNull()
      if (last == null) {
        clusters.add(mutableListOf(r))
      } else {
        val lastBottom = last.maxOf { it.bottom }
        if (r.top - lastBottom <= 90f) {
          last.add(r)
        } else {
          clusters.add(mutableListOf(r))
        }
      }
    }

    val diagramRegions = mutableListOf<ReflowBoundingBox>()
    for (cluster in clusters) {
      if (cluster.size < 4) continue
      var minL = cluster.minOf { it.left }
      var minT = cluster.minOf { it.top }
      var maxR = cluster.maxOf { it.right }
      var maxB = cluster.maxOf { it.bottom }
      if ((maxR - minL) < 130f || (maxB - minT) < 90f) continue

      // Expand slightly for connecting arrow shafts just outside boxes
      for (line in vectorLines) {
        val lx1 = min(line.x1, line.x2)
        val lx2 = max(line.x1, line.x2)
        val ly1 = min(line.y1, line.y2)
        val ly2 = max(line.y1, line.y2)
        val touchesCluster = lx2 >= minL - 12f && lx1 <= maxR + 12f &&
          ly2 >= minT - 12f && ly1 <= maxB + 12f &&
          (lx2 - lx1) < pageWidth * 0.92f
        if (touchesCluster) {
          minL = min(minL, lx1)
          minT = min(minT, ly1)
          maxR = max(maxR, lx2)
          maxB = max(maxB, ly2)
        }
      }

      // Include text labels sitting immediately inside/on top of the diagram cluster (not captions/headings/footnotes)
      visualLines.forEach { vl ->
        if (vl.baselineY in (minT - 4f)..(maxB + 6f) &&
          vl.right >= minL - 6f &&
          vl.left <= maxR + 6f &&
          !isCaptionLine(vl.fullText) &&
          !isFootnoteLine(vl, vl.fullText, bodyFontSize, pageHeight)
        ) {
          minL = min(minL, vl.left)
          maxR = max(maxR, vl.right)
          minT = min(minT, vl.top)
          maxB = max(maxB, vl.bottom)
        }
      }

      diagramRegions.add(
        ReflowBoundingBox(
          left = (minL - 8f).coerceAtLeast(0f),
          top = (minT - 8f).coerceAtLeast(0f),
          right = (maxR + 8f).coerceAtMost(pageWidth),
          bottom = (maxB + 8f).coerceAtMost(pageHeight),
        ),
      )
    }
    return diagramRegions
  }

  private fun inferColumnDividersFromSegments(
    linesInside: List<VisualLine>,
    tableLeft: Float,
    tableRight: Float,
  ): List<Float> {
    val multiSegLines = linesInside.filter { it.segments.size >= 2 }
    if (multiSegLines.size < 2) return emptyList()
    val segLefts = multiSegLines.flatMap { it.segments.map { s -> s.left } }
    val anchors = clusterCoordinates(segLefts, 24f)
    if (anchors.size < 2) return emptyList()

    val dividers = mutableListOf(min(tableLeft, anchors.first() - 2f))
    for (i in 0 until anchors.size - 1) {
      dividers.add((anchors[i] + anchors[i + 1]) / 2f)
    }
    dividers.add(max(tableRight, linesInside.maxOf { it.right } + 2f))
    return dividers
  }

  private fun clusterCoordinates(values: List<Float>, tolerance: Float): List<Float> {
    if (values.isEmpty()) return emptyList()
    val sorted = values.sorted()
    val clusters = mutableListOf<MutableList<Float>>()
    for (v in sorted) {
      val last = clusters.lastOrNull()
      if (last == null || v - last.average().toFloat() > tolerance) {
        clusters.add(mutableListOf(v))
      } else {
        last.add(v)
      }
    }
    return clusters.map { it.average().toFloat() }
  }

  private fun lineIntersectsRegion(line: VisualLine, region: ReflowBoundingBox): Boolean {
    return line.baselineY in (region.top - 2f)..(region.bottom + 4f) &&
      line.right >= region.left - 4f &&
      line.left <= region.right + 4f
  }

  private fun buildTableFromGrid(
    lines: List<VisualLine>,
    region: TableGridRegion,
    bodyFontSize: Float,
    pageImages: List<ExtractedRawImage> = emptyList(),
    consumedImageIndices: MutableSet<Int> = mutableSetOf(),
  ): PositionedBlockDraft? {
    val colBounds = region.columnDividersX
    val rowBounds = region.rowDividersY
    if (colBounds.size < 3 || rowBounds.size < 2) return null

    val numCols = colBounds.size - 1
    val parsedRows = mutableListOf<List<String>>()
    val cellImages = linkedMapOf<String, String>()

    for (r in 0 until rowBounds.size - 1) {
      val rTop = rowBounds[r] - 2f
      val rBottom = rowBounds[r + 1] + 2f
      val bandLines = lines.filter { it.baselineY in rTop..rBottom }.sortedBy { it.baselineY }
      if (bandLines.isEmpty()) continue

      // Split into sub-rows if a single tall row band (e.g. Page 7 continuation) contains multiple numbered items or spaced groups
      val subRowGroups = splitBandIntoLogicalSubRows(bandLines, colBounds)
      for (rowLines in subRowGroups) {
        val cells = Array(numCols) { StringBuilder() }
        for (vl in rowLines) {
          for (seg in vl.segments) {
            if (seg.text.isBlank()) continue
            var colIdx = -1
            for (c in 0 until numCols) {
              if (seg.centerX >= colBounds[c] - 4f && seg.centerX <= colBounds[c + 1] + 4f) {
                colIdx = c
                break
              }
            }
            if (colIdx == -1) {
              colIdx = (0 until numCols).minByOrNull { c ->
                abs(seg.centerX - (colBounds[c] + colBounds[c + 1]) / 2f)
              } ?: 0
            }
            if (cells[colIdx].isNotEmpty()) cells[colIdx].append(" ")
            cells[colIdx].append(seg.text)
          }
        }
        val rowValues = cells.map { it.toString().trim() }
        val rowBandTop = if (subRowGroups.size == 1) rTop else (rowLines.minOf { it.top } - 4f)
        val rowBandBottom = if (subRowGroups.size == 1) rBottom else (rowLines.maxOf { it.bottom } + 4f)
        val matchingImgs = pageImages.withIndex().filter { (imgIdx, img) ->
          imgIdx !in consumedImageIndices &&
            img.bounds.centerY in (rowBandTop - 4f)..(rowBandBottom + 4f) &&
            img.bounds.centerX in (colBounds.first() - 6f)..(colBounds.last() + 6f)
        }
        if (rowValues.any { it.isNotEmpty() } || matchingImgs.isNotEmpty()) {
          val dataRowIndex = parsedRows.size - 1
          if (dataRowIndex >= 0) {
            for ((imgIdx, img) in matchingImgs) {
              val cIdx = (0 until numCols).firstOrNull { c ->
                img.bounds.centerX >= colBounds[c] - 6f && img.bounds.centerX <= colBounds[c + 1] + 6f
              } ?: (0 until numCols).minByOrNull { c ->
                abs(img.bounds.centerX - (colBounds[c] + colBounds[c + 1]) / 2f)
              } ?: 0
              cellImages.putIfAbsent("$dataRowIndex:$cIdx", img.filePath)
              consumedImageIndices.add(imgIdx)
            }
          }
          parsedRows.add(rowValues)
        }
      }
    }

    if (parsedRows.size < 2) return null
    val headers = parsedRows.first()
    val dataRows = parsedRows.drop(1)
    val flatText = parsedRows.joinToString("\n") { row -> row.joinToString(" | ") }

    return PositionedBlockDraft(
      blockType = ReflowBlockType.Table,
      text = flatText,
      boundingBox = region.bounds,
      style = ReflowTextStyle(fontSizePt = bodyFontSize),
      tableData = ReflowTableData(headers = headers, rows = dataRows, cellImages = cellImages),
      columnIndex = 0,
      sortTop = region.bounds.top,
    )
  }

  private fun splitBandIntoLogicalSubRows(
    bandLines: List<VisualLine>,
    colBounds: List<Float>,
  ): List<List<VisualLine>> {
    if (bandLines.size <= 3) return listOf(bandLines)
    val firstColDivider = colBounds[1]
    val numberedStarts = bandLines.count { vl ->
      val col0Seg = vl.segments.firstOrNull { it.left < firstColDivider }
      col0Seg != null && numberedRowRegex.matches(col0Seg.text.trim())
    }
    if (numberedStarts < 2) return listOf(bandLines)

    val groups = mutableListOf<MutableList<VisualLine>>()
    for (vl in bandLines) {
      val col0Seg = vl.segments.firstOrNull { it.left < firstColDivider }
      val startsNewItem = col0Seg != null && numberedRowRegex.matches(col0Seg.text.trim())
      if (groups.isEmpty() || startsNewItem) {
        groups.add(mutableListOf(vl))
      } else {
        groups.last().add(vl)
      }
    }
    return groups
  }

  private data class OrderedRegion(
    val lines: List<VisualLine>,
    val columnIndex: Int,
  )

  private data class ColumnAnalysisResult(
    val orderedRegions: List<OrderedRegion>,
    val hasMultiColumn: Boolean,
    val ambiguousWarning: String?,
    val gutterX: Float = -1f,
  )

  private fun orderLinesWithColumnDetection(
    lines: List<VisualLine>,
    pageWidth: Float,
  ): ColumnAnalysisResult {
    if (lines.size < 6) {
      return ColumnAnalysisResult(listOf(OrderedRegion(lines, 0)), false, null, -1f)
    }

    val midMin = pageWidth * 0.36f
    val midMax = pageWidth * 0.64f
    var bestGutterX = -1f
    var bestMultiCount = 0
    var crossingCount = 0

    var candidateX = midMin
    while (candidateX <= midMax) {
      var leftOnly = 0
      var rightOnly = 0
      var splitBoth = 0
      var crosses = 0
      for (line in lines) {
        val segs = line.segments.filter { it.text.isNotBlank() }
        if (segs.isEmpty()) continue
        val hasCrossingSeg = segs.any { it.left < candidateX - 6f && it.right > candidateX + 6f }
        if (hasCrossingSeg) {
          crosses++
        } else {
          val hasLeft = segs.any { it.right <= candidateX + 4f }
          val hasRight = segs.any { it.left >= candidateX - 4f }
          when {
            hasLeft && hasRight -> splitBoth++
            hasLeft -> leftOnly++
            hasRight -> rightOnly++
          }
        }
      }
      if (splitBoth >= 4 && leftOnly + splitBoth >= 5 && rightOnly + splitBoth >= 5) {
        val score = splitBoth * 3 + min(leftOnly, rightOnly) - crosses
        if (score > bestMultiCount) {
          bestMultiCount = score
          bestGutterX = candidateX
          crossingCount = crosses
        }
      }
      candidateX += 6f
    }

    if (bestGutterX < 0f) {
      return ColumnAnalysisResult(listOf(OrderedRegion(lines, 0)), false, null)
    }

    val splitLines = lines.filter { line ->
      val segs = line.segments
      segs.any { it.right <= bestGutterX + 4f } && segs.any { it.left >= bestGutterX - 4f } &&
        segs.none { it.left < bestGutterX - 8f && it.right > bestGutterX + 8f }
    }
    val avgLeftWords = splitLines.map { line ->
      line.segments.filter { it.right <= bestGutterX + 4f }.sumOf { it.text.split(' ').size }
    }.average()
    val avgRightWords = splitLines.map { line ->
      line.segments.filter { it.left >= bestGutterX - 4f }.sumOf { it.text.split(' ').size }
    }.average()

    if (avgLeftWords < 2.2 && avgRightWords < 2.2 && splitLines.size < 7) {
      return ColumnAnalysisResult(listOf(OrderedRegion(lines, 0)), false, null)
    }

    val regions = mutableListOf<OrderedRegion>()
    val topSpanning = mutableListOf<VisualLine>()
    val twoColLines = mutableListOf<VisualLine>()
    val bottomSpanning = mutableListOf<VisualLine>()

    var seenTwoCol = false
    for (line in lines) {
      val crossesGutter = line.segments.any { it.left < bestGutterX - 8f && it.right > bestGutterX + 8f }
      if (crossesGutter) {
        if (!seenTwoCol) {
          topSpanning.add(line)
        } else {
          if (twoColLines.isNotEmpty()) {
            flushTwoColumnBand(twoColLines, bestGutterX, regions)
            twoColLines.clear()
          }
          bottomSpanning.add(line)
        }
      } else {
        if (bottomSpanning.isNotEmpty()) {
          regions.add(OrderedRegion(bottomSpanning.toList(), 0))
          bottomSpanning.clear()
        }
        seenTwoCol = true
        twoColLines.add(line)
      }
    }

    if (topSpanning.isNotEmpty()) {
      regions.add(0, OrderedRegion(topSpanning, 0))
    }
    if (twoColLines.isNotEmpty()) {
      flushTwoColumnBand(twoColLines, bestGutterX, regions)
    }
    if (bottomSpanning.isNotEmpty()) {
      regions.add(OrderedRegion(bottomSpanning, 0))
    }

    val warning = if (crossingCount > lines.size / 2) {
      "Mixed full-width and two-column blocks detected around x=${bestGutterX.toInt()}pt; check reading order."
    } else null

    return ColumnAnalysisResult(regions, hasMultiColumn = true, ambiguousWarning = warning, gutterX = bestGutterX)
  }

  private fun flushTwoColumnBand(
    bandLines: List<VisualLine>,
    gutterX: Float,
    outRegions: MutableList<OrderedRegion>,
  ) {
    val leftLines = mutableListOf<VisualLine>()
    val rightLines = mutableListOf<VisualLine>()
    for (line in bandLines) {
      val leftSegs = line.segments.filter { it.right <= gutterX + 4f }
      val rightSegs = line.segments.filter { it.left >= gutterX - 4f }
      if (leftSegs.isNotEmpty()) {
        leftLines.add(
          VisualLine(
            segments = leftSegs,
            top = leftSegs.minOf { it.top },
            bottom = leftSegs.maxOf { it.bottom },
            baselineY = leftSegs.map { it.baselineY }.average().toFloat(),
          ),
        )
      }
      if (rightSegs.isNotEmpty()) {
        rightLines.add(
          VisualLine(
            segments = rightSegs,
            top = rightSegs.minOf { it.top },
            bottom = rightSegs.maxOf { it.bottom },
            baselineY = rightSegs.map { it.baselineY }.average().toFloat(),
          ),
        )
      }
    }
    if (leftLines.isNotEmpty()) outRegions.add(OrderedRegion(leftLines, columnIndex = 1))
    if (rightLines.isNotEmpty()) outRegions.add(OrderedRegion(rightLines, columnIndex = 2))
  }

  private data class PositionedBlockDraft(
    val blockType: ReflowBlockType,
    val text: String,
    val boundingBox: ReflowBoundingBox,
    val style: ReflowTextStyle,
    val headingLevel: Int = 2,
    val listItems: List<ReflowListItem> = emptyList(),
    val tableData: ReflowTableData? = null,
    val linkUrl: String? = null,
    val imagePath: String? = null,
    val imageWidthPx: Int = 0,
    val imageHeightPx: Int = 0,
    val needsCompositeRender: Boolean = false,
    val columnIndex: Int = 0,
    val sortTop: Float,
  )

  private fun groupRegionIntoBlocks(
    lines: List<VisualLine>,
    columnIndex: Int,
    bodyFontSize: Float,
    pageWidth: Float,
    pageHeight: Float,
    links: List<LinkAnnotationInfo>,
  ): List<PositionedBlockDraft> {
    if (lines.isEmpty()) return emptyList()

    val drafts = mutableListOf<PositionedBlockDraft>()
    var i = 0
    while (i < lines.size) {
      if (columnIndex == 0) {
        val afterCaptionHint = drafts.lastOrNull()?.blockType == ReflowBlockType.Caption
        val tableMatch = findBorderlessTableRun(lines, i, bodyFontSize, pageHeight, afterCaptionHint)
        if (tableMatch != null && tableMatch.endIndex - i >= 2) {
          val slice = lines.subList(i, tableMatch.endIndex)
          val tableDraft = buildBorderlessTable(slice, tableMatch.colAnchors, bodyFontSize, columnIndex)
          if (tableDraft != null) {
            drafts.add(tableDraft)
            i = tableMatch.endIndex
            continue
          }
        }
      }

      val line = lines[i]
      val lineText = line.fullText
      val firstSeg = line.segments.first()

      if (isCaptionLine(lineText)) {
        val captionLines = mutableListOf(line)
        var j = i + 1
        while (j < lines.size) {
          val next = lines[j]
          val gapY = next.top - captionLines.last().bottom
          if (gapY <= bodyFontSize * 0.9f &&
            !isCaptionLine(next.fullText) &&
            !isHeadingLine(next, next.fullText, bodyFontSize, pageHeight) &&
            !isListStart(next.fullText)
          ) {
            captionLines.add(next)
            j++
          } else break
        }
        val merged = mergeLinesIntoParagraphText(captionLines)
        drafts.add(
          PositionedBlockDraft(
            blockType = ReflowBlockType.Caption,
            text = merged,
            boundingBox = boundsOf(captionLines),
            style = ReflowTextStyle(firstSeg.fontSizePt, firstSeg.isBold, firstSeg.isItalic, firstSeg.fontName),
            columnIndex = columnIndex,
            sortTop = line.top,
          ),
        )
        i = j
        continue
      }

      if (isHeadingLine(line, lineText, bodyFontSize, pageHeight)) {
        val headingLevel = computeHeadingLevel(firstSeg.fontSizePt, bodyFontSize, lineText)
        drafts.add(
          PositionedBlockDraft(
            blockType = ReflowBlockType.Heading,
            text = lineText,
            boundingBox = ReflowBoundingBox(line.left, line.top, line.right, line.bottom),
            style = ReflowTextStyle(firstSeg.fontSizePt, firstSeg.isBold, firstSeg.isItalic, firstSeg.fontName),
            headingLevel = headingLevel,
            columnIndex = columnIndex,
            sortTop = line.top,
          ),
        )
        i++
        continue
      }

      if (isListStart(lineText)) {
        val listItems = mutableListOf<ReflowListItem>()
        val allListLines = mutableListOf<VisualLine>()
        var j = i
        while (j < lines.size) {
          val curr = lines[j]
          val currText = curr.fullText
          val parsedItem = parseListMarker(currText)
          if (parsedItem != null) {
            allListLines.add(curr)
            val itemLines = mutableListOf(parsedItem.second)
            var k = j + 1
            while (k < lines.size) {
              val cont = lines[k]
              val contText = cont.fullText
              val gapY = cont.top - allListLines.last().bottom
              if (gapY <= bodyFontSize * 0.95f &&
                !isListStart(contText) &&
                !isHeadingLine(cont, contText, bodyFontSize, pageHeight) &&
                !isCaptionLine(contText) &&
                !isFootnoteLine(cont, contText, bodyFontSize, pageHeight)
              ) {
                itemLines.add(contText)
                allListLines.add(cont)
                k++
              } else break
            }
            listItems.add(
              ReflowListItem(
                marker = parsedItem.first.marker,
                text = joinWrappedLines(itemLines),
                level = parsedItem.first.level,
                isOrdered = parsedItem.first.isOrdered,
              ),
            )
            j = k
          } else {
            break
          }
        }
        val combinedText = listItems.joinToString("\n") { "${it.marker} ${it.text}" }
        drafts.add(
          PositionedBlockDraft(
            blockType = ReflowBlockType.List,
            text = combinedText,
            boundingBox = boundsOf(allListLines),
            style = ReflowTextStyle(firstSeg.fontSizePt, false, false, firstSeg.fontName),
            listItems = listItems,
            columnIndex = columnIndex,
            sortTop = line.top,
          ),
        )
        i = j
        continue
      }

      if (isFootnoteLine(line, lineText, bodyFontSize, pageHeight)) {
        drafts.add(
          PositionedBlockDraft(
            blockType = ReflowBlockType.Footnote,
            text = lineText,
            boundingBox = ReflowBoundingBox(line.left, line.top, line.right, line.bottom),
            style = ReflowTextStyle(firstSeg.fontSizePt, firstSeg.isBold, firstSeg.isItalic, firstSeg.fontName),
            columnIndex = columnIndex,
            sortTop = line.top,
          ),
        )
        i++
        continue
      }

      val paraLines = mutableListOf(line)
      var j = i + 1
      val firstLineLeft = line.left
      while (j < lines.size) {
        val next = lines[j]
        val nextText = next.fullText
        val prev = paraLines.last()
        val gapY = next.top - prev.bottom
        val lineHeight = (prev.bottom - prev.top).coerceAtLeast(bodyFontSize)
        val isShortPrevLine = (prev.right - firstLineLeft) < (pageWidth * 0.45f) &&
          (prev.fullText.endsWith(".") || prev.fullText.endsWith(":") || prev.fullText.endsWith("?") || prev.fullText.endsWith("!"))
        val indentJump = next.left - firstLineLeft > bodyFontSize * 1.1f && !isShortPrevLine
        if (gapY <= lineHeight * 0.85f &&
          !isHeadingLine(next, nextText, bodyFontSize, pageHeight) &&
          !isListStart(nextText) &&
          !isCaptionLine(nextText) &&
          !isFootnoteLine(next, nextText, bodyFontSize, pageHeight) &&
          !isShortPrevLine &&
          !indentJump
        ) {
          paraLines.add(next)
          j++
        } else {
          break
        }
      }

      val paraText = mergeLinesIntoParagraphText(paraLines)
      val paraBox = boundsOf(paraLines)
      val matchedLink = links.firstOrNull { boxesOverlap(it.bounds, paraBox) }?.url
        ?: extractInlineUrl(paraText)

      drafts.add(
        PositionedBlockDraft(
          blockType = if (matchedLink != null && paraText.length <= 120) ReflowBlockType.Link else ReflowBlockType.Paragraph,
          text = paraText,
          boundingBox = paraBox,
          style = ReflowTextStyle(firstSeg.fontSizePt, firstSeg.isBold, firstSeg.isItalic, firstSeg.fontName),
          linkUrl = matchedLink,
          columnIndex = columnIndex,
          sortTop = line.top,
        ),
      )
      i = j
    }

    return drafts
  }

  private data class BorderlessTableMatch(val endIndex: Int, val colAnchors: List<Float>)

  private fun findBorderlessTableRun(
    lines: List<VisualLine>,
    startIndex: Int,
    bodyFontSize: Float,
    pageHeight: Float,
    afterCaptionHint: Boolean,
  ): BorderlessTableMatch? {
    if (startIndex + 1 >= lines.size) return null
    val first = lines[startIndex]
    if (first.segments.size < 2) return null
    if (isCaptionLine(first.fullText) || isFootnoteLine(first, first.fullText, bodyFontSize, pageHeight)) return null

    // Ignore regular single-line page header with page title + number or 2 short spaced figure labels unless part of multi-row table
    val minGapBetweenCols = if (first.segments.size == 2) 14f else 10f
    val hasClearGap = (0 until first.segments.size - 1).any { idx ->
      first.segments[idx + 1].left - first.segments[idx].right >= minGapBetweenCols
    }
    if (!hasClearGap) return null

    // Look ahead up to 14 lines to establish column anchors
    val lookahead = lines.subList(startIndex, min(lines.size, startIndex + 14))
    val multiSegInWindow = lookahead.filter { it.segments.size >= 2 }
    if (multiSegInWindow.size < 2) return null

    // Reject a lone 2-line figure label pair (e.g. "a: Trên phim thẳng | b: Trên phim nghiêng")
    val headerLikeFirst = first.segments.all { it.isBold || it.fontSizePt <= 10.2f }
    val hasRightAlignedContinuations = lookahead.any { line ->
      line.segments.size == 1 && first.segments.size >= 2 && line.left >= first.segments[1].left - 18f
    }
    if (!afterCaptionHint && !headerLikeFirst && !hasRightAlignedContinuations && multiSegInWindow.size < 3) {
      return null
    }

    val colAnchors = clusterCoordinates(multiSegInWindow.flatMap { l -> l.segments.map { it.left } }, 26f)
    if (colAnchors.size < 2) return null

    var end = startIndex + 1
    var multiSegCount = 1
    while (end < lines.size) {
      val curr = lines[end]
      val prev = lines[end - 1]
      val gapY = curr.top - prev.bottom
      if (gapY > 28f) break
      val currText = curr.fullText
      if (isCaptionLine(currText) || isFootnoteLine(curr, currText, bodyFontSize, pageHeight)) break
      // Stop if we hit a bold section heading outside column continuation (e.g. "8.3. Chẩn đoán mức độ nặng")
      if (curr.segments.size == 1 && isHeadingLine(curr, currText, bodyFontSize, pageHeight) &&
        curr.left <= colAnchors[0] + 10f && curr.segments.first().fontSizePt >= bodyFontSize * 0.98f
      ) {
        break
      }

      val matchesMulti = curr.segments.size >= 2 && curr.segments.all { seg ->
        colAnchors.any { anchor -> abs(seg.left - anchor) <= 34f }
      }
      val isWrappedColContinuation = curr.segments.size == 1 && (
        curr.left >= colAnchors[1] - 20f ||
          (curr.right <= colAnchors[1] + 6f && prev.segments.any { it.left <= colAnchors[0] + 20f })
        )
      if (matchesMulti) {
        multiSegCount++
        end++
      } else if (isWrappedColContinuation) {
        end++
      } else {
        break
      }
    }

    if (multiSegCount < 2 || end - startIndex < 2) return null
    if (!afterCaptionHint && multiSegCount == 2 && (end - startIndex) == 2 && !headerLikeFirst) return null
    return BorderlessTableMatch(endIndex = end, colAnchors = colAnchors)
  }

  private fun buildBorderlessTable(
    slice: List<VisualLine>,
    colAnchors: List<Float>,
    bodyFontSize: Float,
    columnIndex: Int,
  ): PositionedBlockDraft? {
    if (colAnchors.size < 2 || slice.size < 2) return null

    // Group visual lines into logical table rows (merging wrapped cell continuation lines)
    val logicalRowLineGroups = mutableListOf<MutableList<VisualLine>>()
    val col1Boundary = (colAnchors[0] + colAnchors[1]) / 2f
    val headerFontSize = slice.first().segments.first().fontSizePt

    for ((idx, line) in slice.withIndex()) {
      val hasCol0Seg = line.segments.any { it.left < col1Boundary }
      val prevGroup = logicalRowLineGroups.lastOrNull()
      val isHeaderLine = idx == 0 && line.segments.size >= 2 && line.segments.all { it.isBold }
      val prevHasCol1OrMore = prevGroup?.any { prevLine -> prevLine.segments.any { it.left >= col1Boundary } } == true
      val isBoldCol0Start = line.segments.firstOrNull { it.left < col1Boundary }?.isBold == true
      val gapFromPrev = if (prevGroup != null) line.top - prevGroup.last().bottom else 0f

      val startsNewRow = when {
        prevGroup == null -> true
        isHeaderLine -> true
        idx == 1 && slice.first().segments.all { it.isBold } -> true
        hasCol0Seg && (isBoldCol0Start || gapFromPrev > headerFontSize * 0.55f || prevHasCol1OrMore && line.segments.size >= 2) -> true
        else -> false
      }

      if (startsNewRow) {
        logicalRowLineGroups.add(mutableListOf(line))
      } else {
        prevGroup!!.add(line)
      }
    }

    val rows = logicalRowLineGroups.mapNotNull { rowGroup ->
      val cells = MutableList(colAnchors.size) { "" }
      for (vl in rowGroup) {
        for (seg in vl.segments) {
          val col = colAnchors.indices.minByOrNull { abs(seg.left - colAnchors[it]) } ?: 0
          cells[col] = if (cells[col].isEmpty()) seg.text else "${cells[col]} ${seg.text}"
        }
      }
      if (cells.any { it.isNotBlank() }) cells else null
    }
    if (rows.size < 2) return null

    val headers = rows.first()
    val body = rows.drop(1)
    return PositionedBlockDraft(
      blockType = ReflowBlockType.Table,
      text = rows.joinToString("\n") { it.joinToString(" | ") },
      boundingBox = boundsOf(slice),
      style = ReflowTextStyle(fontSizePt = bodyFontSize),
      tableData = ReflowTableData(headers = headers, rows = body),
      columnIndex = columnIndex,
      sortTop = slice.first().top,
    )
  }

  private fun isHeadingLine(line: VisualLine, text: String, bodyFontSize: Float, pageHeight: Float): Boolean {
    val trimmed = text.trim()
    if (trimmed.isBlank() || trimmed.length > 130) return false
    if (isCaptionLine(trimmed)) return false
    // Standalone page numbers, lowercase continuations, or running headers are not headings
    if (digitsOnlyRegex.matches(trimmed)) return false
    if (trimmed.first().isLowerCase()) return false
    if (line.top < pageHeight * 0.08f && trimmed.length <= 45) return false

    val firstSeg = line.segments.first()
    val isSignificantlyLarger = firstSeg.fontSizePt >= bodyFontSize * 1.25f &&
      (firstSeg.isBold || (!trimmed.endsWith(".") && trimmed.length < 55))
    val numberedSection = numberedHeadingRegex.matches(trimmed) && firstSeg.isBold
    val chapterHeading = chapterHeadingRegex.matches(trimmed) &&
      (firstSeg.isBold || firstSeg.fontSizePt >= bodyFontSize * 1.15f)
    val allUpperBold = firstSeg.isBold && trimmed.length in 4..80 &&
      trimmed == trimmed.uppercase() && trimmed.any { it.isLetter() }
    val boldTitleNoEndPeriod = firstSeg.isBold && trimmed.length in 5..90 &&
      !trimmed.endsWith(".") && !trimmed.startsWith("-") && !trimmed.startsWith("+")
    return isSignificantlyLarger || numberedSection || chapterHeading || allUpperBold || boldTitleNoEndPeriod
  }

  private fun computeHeadingLevel(fontSize: Float, bodyFontSize: Float, text: String): Int {
    return when {
      fontSize >= bodyFontSize * 1.45f || text.startsWith("Chương", ignoreCase = true) -> 1
      fontSize >= bodyFontSize * 1.22f || numberedRowRegex.matches(text) -> 2
      else -> 3
    }
  }

  private fun isCaptionLine(text: String): Boolean {
    return captionLineRegex.matches(text.trim())
  }

  private fun isFootnoteLine(line: VisualLine, text: String, bodyFontSize: Float, pageHeight: Float): Boolean {
    val seg = line.segments.first()
    val nearBottom = line.bottom >= pageHeight * 0.87f
    val smallerFont = seg.fontSizePt <= bodyFontSize * 0.90f
    val isPageNum = digitsOnlyRegex.matches(text.trim())
    val startsWithNote = footnoteNoteRegex.matches(text.trim())
    return (nearBottom && isPageNum) || (nearBottom && smallerFont && startsWithNote)
  }

  private data class ParsedMarker(val marker: String, val level: Int, val isOrdered: Boolean)

  private fun isListStart(text: String): Boolean = parseListMarker(text) != null

  private fun parseListMarker(text: String): Pair<ParsedMarker, String>? {
    val trimmed = text.trim()
    val bulletMatch = bulletListRegex.find(trimmed)
    if (bulletMatch != null) {
      val marker = bulletMatch.groupValues[1]
      val body = bulletMatch.groupValues[2].trim()
      val level = if (marker == "+") 1 else 0
      return ParsedMarker(marker, level, isOrdered = false) to body
    }
    val orderedMatch = orderedListRegex.find(trimmed)
    if (orderedMatch != null) {
      val marker = orderedMatch.groupValues[1]
      val body = orderedMatch.groupValues[2].trim()
      return ParsedMarker(marker, 0, isOrdered = true) to body
    }
    val degreeMatch = degreeListRegex.find(trimmed)
    if (degreeMatch != null) {
      return ParsedMarker(degreeMatch.groupValues[1], 0, isOrdered = true) to degreeMatch.groupValues[2].trim()
    }
    return null
  }

  private fun mergeLinesIntoParagraphText(lines: List<VisualLine>): String {
    return joinWrappedLines(lines.map { it.fullText })
  }

  private fun joinWrappedLines(lines: List<String>): String {
    if (lines.isEmpty()) return ""
    val sb = StringBuilder()
    for (raw in lines) {
      val line = raw.trim()
      if (line.isEmpty()) continue
      if (sb.isEmpty()) {
        sb.append(line)
      } else {
        val lastChar = sb[sb.length - 1]
        val prevChar = if (sb.length >= 2) sb[sb.length - 2] else ' '
        if (lastChar == '-' && prevChar.isLetter() && line.first().isLowerCase()) {
          sb.deleteCharAt(sb.length - 1)
          sb.append(line)
        } else {
          sb.append(' ').append(line)
        }
      }
    }
    return VietnameseEncodingDecoder.normalizeUnicodeNfc(sb.toString())
  }

  private fun boundsOf(lines: List<VisualLine>): ReflowBoundingBox {
    return ReflowBoundingBox(
      left = lines.minOf { it.left },
      top = lines.minOf { it.top },
      right = lines.maxOf { it.right },
      bottom = lines.maxOf { it.bottom },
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

  private fun unionBoxes(a: ReflowBoundingBox, b: ReflowBoundingBox): ReflowBoundingBox {
    return ReflowBoundingBox(
      left = min(a.left, b.left),
      top = min(a.top, b.top),
      right = max(a.right, b.right),
      bottom = max(a.bottom, b.bottom),
    )
  }

  private fun extractInlineUrl(text: String): String? {
    return inlineUrlRegex.find(text)?.value
  }

  private fun mergeNonProseAndTextDrafts(items: List<PositionedBlockDraft>): List<PositionedBlockDraft> {
    val floating = items.filter {
      it.blockType == ReflowBlockType.Table || it.blockType == ReflowBlockType.Image
    }.sortedWith(compareBy<PositionedBlockDraft> { (it.sortTop / 10f).toInt() }.thenBy { it.boundingBox.left })
    val others = items.filter {
      it.blockType != ReflowBlockType.Table && it.blockType != ReflowBlockType.Image
    }
    if (floating.isEmpty()) return others

    val result = mutableListOf<PositionedBlockDraft>()
    val emitted = BooleanArray(floating.size)
    for (item in others) {
      for (fIdx in floating.indices) {
        if (emitted[fIdx]) continue
        val f = floating[fIdx]
        // Keep Column 2 images inside Column 2 (do not emit before Column 1 finishes)
        val columnGateOk = when (f.columnIndex) {
          2 -> item.columnIndex == 2 || (item.columnIndex == 0 && item.sortTop > f.boundingBox.bottom)
          else -> true
        }
        if (columnGateOk && f.sortTop <= item.sortTop) {
          emitted[fIdx] = true
          result.add(f)
        }
      }
      result.add(item)
    }
    for (fIdx in floating.indices) {
      if (!emitted[fIdx]) {
        result.add(floating[fIdx])
      }
    }
    return result
  }

  private companion object {
    val whitespaceRegex = Regex("""\s+""")
    val chartCaptionRegex = Regex("""^(Biểu đồ|Sơ đồ|Hình|Chart|Diagram|Figure)\s+\d+.*""", RegexOption.IGNORE_CASE)
    val numberedRowRegex = Regex("""^\d+\.\s+.*""")
    val digitsOnlyRegex = Regex("""^\d{1,4}$""")
    val numberedHeadingRegex = Regex("""^(\d+(\.\d+){0,3}\.?)\s+\p{Lu}.*""")
    val chapterHeadingRegex = Regex("""^(Chương|CHƯƠNG|Phần|PHẦN|MỤC TIÊU|VIÊM PHẾ QUẢN CẤP)\b.*""")
    val captionLineRegex = Regex("""^(Hình|Bảng|Biểu đồ|Figure|Table|Chart)\s+\d+([.,]\d+)*.*""", RegexOption.IGNORE_CASE)
    val footnoteNoteRegex = Regex("""^(Lưu ý|Ghi chú|\*|\d+\.)\b.*""")
    val bulletListRegex = Regex("""^([\-–—•●◦\+])\s+(.+)$""")
    val orderedListRegex = Regex("""^(\d{1,3}[.)])\s+(.+)$""")
    val degreeListRegex = Regex("""^(Độ\s+\d+:)\s+(.+)$""")
    val inlineUrlRegex = Regex("""https?://[^\s)]+""")
  }
}
