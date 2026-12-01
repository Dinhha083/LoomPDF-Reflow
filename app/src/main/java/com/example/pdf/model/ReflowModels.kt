package com.example.pdf.model

enum class ReflowBlockType {
  Heading,
  Paragraph,
  List,
  Table,
  Caption,
  Footnote,
  Link,
  Image,
  Unknown,
}

enum class PageTextSource {
  EMBEDDED_PDF,
  OCR_GENERATED,
  SCANNED_IMAGE_ONLY,
  EMPTY,
}

enum class PdfPageClassification {
  TRUE_TEXT,
  SCANNED_IMAGE_ONLY,
  SCANNED_WITH_OCR_LAYER,
  FULL_PAGE_IMAGE_WITH_OCR_OVERLAY,
  EMPTY,
}

enum class PdfDocumentComposition {
  TEXT_ONLY,
  SCANNED_ONLY,
  SCANNED_WITH_OCR,
  MIXED_SCAN_AND_TEXT,
  EMPTY,
}

enum class TextLayerSelectionDecision {
  EMBEDDED_TEXT_NO_SCAN,
  EMBEDDED_OCR_VERIFIED_KEPT,
  IMAGE_OCR_REPLACED_EMBEDDED,
  IMAGE_OCR_FROM_SCAN_ONLY,
  EMBEDDED_OCR_UNVERIFIED,
  SCANNED_NO_TEXT,
}

data class OcrVerificationMetrics(
  val embeddedQualityScore: Float,
  val imageOcrQualityScore: Float,
  val lineSimilarityScore: Float,
  val regionCoverageScore: Float,
  val vietnameseDiacriticScore: Float,
  val numericConsistencyScore: Float,
  val readingOrderScore: Float,
  val missingTextRatio: Float,
  val decision: TextLayerSelectionDecision,
  val reason: String,
)

data class ReflowBoundingBox(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val centerX: Float get() = (left + right) / 2f
  val centerY: Float get() = (top + bottom) / 2f
}

data class ReflowTextStyle(
  val fontSizePt: Float,
  val isBold: Boolean = false,
  val isItalic: Boolean = false,
  val fontName: String = "",
)

data class ReflowListItem(
  val marker: String,
  val text: String,
  val level: Int = 0,
  val isOrdered: Boolean = false,
)

data class ReflowTableData(
  val headers: List<String>,
  val rows: List<List<String>>,
  val cellImages: Map<String, String> = emptyMap(),
) {
  val columnCount: Int
    get() = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
}

data class ReflowBlock(
  val id: String,
  val blockType: ReflowBlockType,
  val text: String,
  val boundingBox: ReflowBoundingBox,
  val readingOrder: Int,
  val style: ReflowTextStyle,
  val sourcePage: Int,
  val textSource: PageTextSource = PageTextSource.EMBEDDED_PDF,
  val ocrConfidence: Float? = null,
  val headingLevel: Int = 2,
  val listItems: List<ReflowListItem> = emptyList(),
  val tableData: ReflowTableData? = null,
  val linkUrl: String? = null,
  val imagePath: String? = null,
  val imageWidthPx: Int = 0,
  val imageHeightPx: Int = 0,
  val columnIndex: Int = 0,
  val startCharOffset: Int = 0,
  val endCharOffset: Int = 0,
)

data class ReflowPage(
  val pageNumber: Int,
  val widthPt: Float,
  val heightPt: Float,
  val blocks: List<ReflowBlock>,
  val textSource: PageTextSource,
  val ocrConfidence: Float? = null,
  val rawText: String = "",
  val hasImages: Boolean = false,
  val imageCoverageRatio: Float = 0f,
  val isScannedWithNoisyText: Boolean = false,
  val warnings: List<String> = emptyList(),
  val pageClassification: PdfPageClassification = PdfPageClassification.TRUE_TEXT,
  val selectionDecision: TextLayerSelectionDecision = TextLayerSelectionDecision.EMBEDDED_TEXT_NO_SCAN,
  val verificationMetrics: OcrVerificationMetrics? = null,
)

data class ReflowMetadata(
  val totalPages: Int,
  val totalCharacters: Int,
  val totalBlocks: Int,
  val scannedPages: List<Int> = emptyList(),
  val noisyScanPages: List<Int> = emptyList(),
  val ocrProcessedPages: List<Int> = emptyList(),
  val detectedEncodings: List<String> = emptyList(),
  val multiColumnPages: List<Int> = emptyList(),
  val tableCount: Int = 0,
  val layoutWarnings: List<String> = emptyList(),
  val unsupportedElements: List<String> = emptyList(),
  val extractionDurationMs: Long = 0L,
  val documentComposition: PdfDocumentComposition = PdfDocumentComposition.TEXT_ONLY,
  val verifiedEmbeddedOcrPages: List<Int> = emptyList(),
  val imageOcrReplacedPages: List<Int> = emptyList(),
)

data class PdfOutlineEntry(
  val title: String,
  val pageNumber: Int,
  val level: Int = 0,
  val blockId: String? = null,
)

data class ReflowDocument(
  val documentId: String,
  val title: String,
  val fileName: String,
  val pages: List<ReflowPage>,
  val metadata: ReflowMetadata,
  val outlineEntries: List<PdfOutlineEntry> = emptyList(),
) {
  val allBlocks: List<ReflowBlock>
    get() = pages.flatMap { it.blocks }

  val fullExtractedText: String
    get() = pages.joinToString("\n\n") { page -> page.blocks.joinToString("\n") { it.text } }

  val isFullyLoaded: Boolean
    get() = pages.size >= metadata.totalPages

  fun pageByNumber(pageNumber: Int): ReflowPage? = pages.firstOrNull { it.pageNumber == pageNumber }

  fun effectiveTocEntries(extraPages: Collection<ReflowPage> = emptyList()): List<PdfOutlineEntry> {
    if (outlineEntries.isNotEmpty()) return outlineEntries
    val mergedPages = if (extraPages.isEmpty()) {
      pages
    } else {
      val map = linkedMapOf<Int, ReflowPage>()
      pages.forEach { map[it.pageNumber] = it }
      extraPages.forEach { p -> if (p.blocks.isNotEmpty()) map[p.pageNumber] = p }
      map.values.sortedBy { it.pageNumber }
    }
    val seen = HashSet<String>()
    return mergedPages.flatMap { page ->
      page.blocks
        .filter { it.blockType == ReflowBlockType.Heading && it.text.isNotBlank() }
        .mapNotNull { block ->
          val cleanTitle = block.text.trim().replace(Regex("\\s+"), " ")
          val key = "${block.sourcePage}:$cleanTitle"
          if (seen.add(key)) {
            PdfOutlineEntry(
              title = cleanTitle,
              pageNumber = block.sourcePage,
              level = (block.headingLevel - 1).coerceIn(0, 3),
              blockId = block.id,
            )
          } else {
            null
          }
        }
    }
  }
}
