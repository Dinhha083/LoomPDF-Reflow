package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.example.pdf.data.PdfDocumentCache
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.PdfDocumentComposition
import com.example.pdf.model.PdfPageClassification
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.TextLayerSelectionDecision
import com.example.pdf.ocr.OcrObservedElement
import com.example.pdf.ocr.OcrObservedLine
import com.example.pdf.ocr.OcrPageObservation
import com.example.pdf.ocr.OcrPageRecognizer
import com.example.pdf.ocr.OcrResultCache
import com.example.pdf.ocr.PdfOcrProcessor
import com.example.pdf.ocr.PdfPageBitmapRenderer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImageAwareReflowTest {

  private lateinit var context: Context
  private lateinit var tempDir: File

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    PDFBoxResourceLoader.init(context)
    OcrResultCache.clearAll()
    tempDir = File(context.cacheDir, "image_aware_reflow_tests").apply {
      deleteRecursively()
      mkdirs()
    }
  }

  @After
  fun tearDown() {
    OcrResultCache.clearAll()
    tempDir.deleteRecursively()
  }

  private enum class TestPageSpec {
    TRUE_TEXT,
    TRUE_TEXT_WITH_FIGURE,
    SCAN_IMAGE_ONLY,
    SCAN_WITH_VISIBLE_OCR,
    FULL_PAGE_IMAGE_INVISIBLE_OCR,
  }

  private data class SyntheticPageConfig(
    val kind: TestPageSpec,
    val lines: List<String> = emptyList(),
    val scrambledOrder: Boolean = false,
  )

  private fun createSyntheticPdf(
    fileName: String,
    pages: List<SyntheticPageConfig>,
  ): File {
    val outFile = File(tempDir, fileName)
    val doc = PDDocument()
    doc.use { pd ->
      val font = context.resources.openRawResource(R.font.inter).use { stream ->
        PDType0Font.load(pd, stream)
      }

      // Reusable clean white raster bitmap encoded as JPEG for scanned backgrounds / figures
      val bgBmp = Bitmap.createBitmap(600, 850, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
      }
      val figBmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.LTGRAY)
      }

      try {
        val bgImage = JPEGFactory.createFromImage(pd, bgBmp)
        val figImage = JPEGFactory.createFromImage(pd, figBmp)

        for (spec in pages) {
          val page = PDPage(PDRectangle(600f, 850f))
          pd.addPage(page)

          PDPageContentStream(pd, page).use { cs ->
            when (spec.kind) {
              TestPageSpec.TRUE_TEXT -> Unit
              TestPageSpec.TRUE_TEXT_WITH_FIGURE -> {
                cs.drawImage(figImage, 180f, 120f, 240f, 180f)
              }
              TestPageSpec.SCAN_IMAGE_ONLY,
              TestPageSpec.SCAN_WITH_VISIBLE_OCR,
              TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR, -> {
                cs.drawImage(bgImage, 0f, 0f, 600f, 850f)
              }
            }

            if (spec.kind != TestPageSpec.SCAN_IMAGE_ONLY && spec.lines.isNotEmpty()) {
              val isInvisible = spec.kind == TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR
              cs.setRenderingMode(if (isInvisible) RenderingMode.NEITHER else RenderingMode.FILL)
              cs.setFont(font, 12f)

              if (spec.scrambledOrder && spec.lines.size >= 3) {
                // Emit bottom line first, then top lines to simulate scrambled ABBYY reading order
                val indexed = spec.lines.withIndex().toList()
                val reordered = indexed.reversed()
                for ((origIdx, lineText) in reordered) {
                  val y = 760f - origIdx * 24f
                  cs.beginText()
                  cs.newLineAtOffset(54f, y)
                  cs.showText(lineText)
                  cs.endText()
                }
              } else {
                var y = 760f
                for (lineText in spec.lines) {
                  cs.beginText()
                  cs.newLineAtOffset(54f, y)
                  cs.showText(lineText)
                  cs.endText()
                  y -= 24f
                }
              }
            }
          }
        }
      } finally {
        bgBmp.recycle()
        figBmp.recycle()
      }

      pd.save(outFile)
    }
    return outFile
  }

  private fun makeOcrLine(
    text: String,
    leftPt: Float,
    topPt: Float,
    rightPt: Float,
    bottomPt: Float,
    scale: Float = 2.0f,
    confidence: Float = 0.93f,
    explicitElements: List<Pair<String, Float>>? = null,
  ): OcrObservedLine {
    fun rectPx(l: Float, t: Float, r: Float, b: Float) = Rect(
      (l * scale).toInt(),
      (t * scale).toInt(),
      (r * scale).toInt(),
      (b * scale).toInt(),
    )
    val lineBox = rectPx(leftPt, topPt, rightPt, bottomPt)
    val elems = if (explicitElements != null) {
      explicitElements.mapIndexed { idx, (tok, xStart) ->
        val nextX = explicitElements.getOrNull(idx + 1)?.second?.minus(6f) ?: rightPt
        OcrObservedElement(tok, rectPx(xStart, topPt, nextX.coerceAtLeast(xStart + 20f), bottomPt))
      }
    } else {
      val words = text.split(' ').filter { it.isNotEmpty() }
      val step = (rightPt - leftPt) / words.size.coerceAtLeast(1)
      words.mapIndexed { idx, w ->
        OcrObservedElement(
          text = w,
          boundsPx = rectPx(leftPt + idx * step, topPt, leftPt + (idx + 1) * step - 2f, bottomPt),
        )
      }
    }
    return OcrObservedLine(text = text, boundsPx = lineBox, confidence = confidence, elements = elems)
  }

  private class FakePdfBitmapRenderer(
    private val pageCountValue: Int,
    private val bitmapFactory: (pageNumber: Int, scale: Float) -> Bitmap = { _, scale ->
      Bitmap.createBitmap((600f * scale).toInt(), (850f * scale).toInt(), Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
      }
    },
  ) : PdfPageBitmapRenderer {
    val renderCalls = AtomicInteger(0)
    val closed = AtomicBoolean(false)
    val createdBitmaps = mutableListOf<Bitmap>()

    override val pageCount: Int get() = pageCountValue

    override fun getPageSizePt(pageNumber: Int): Pair<Float, Float> = 600f to 850f

    override fun renderPageBitmap(pageNumber: Int, scale: Float): Bitmap? {
      renderCalls.incrementAndGet()
      return bitmapFactory(pageNumber, scale).also { createdBitmaps.add(it) }
    }

    override fun close() {
      closed.set(true)
    }
  }

  private class FakeOcrRecognizer(
    private val onRecognize: suspend (bitmap: Bitmap, callIndex: Int) -> OcrPageObservation,
  ) : OcrPageRecognizer {
    val recognizeCalls = AtomicInteger(0)
    val closed = AtomicBoolean(false)

    override suspend fun recognize(bitmap: Bitmap): OcrPageObservation {
      val idx = recognizeCalls.incrementAndGet()
      return onRecognize(bitmap, idx)
    }

    override fun close() {
      closed.set(true)
    }
  }

  @Test
  fun testPageAndDocumentClassificationDetectsAllRequiredTypes() = runBlocking {
    val pdf = createSyntheticPdf(
      fileName = "classification_suite.pdf",
      pages = listOf(
        // Page 1: true text with short sentence (proves low char count alone doesn't misclassify as scan)
        SyntheticPageConfig(TestPageSpec.TRUE_TEXT, listOf("Trang văn bản ngắn gọn.")),
        // Page 2: true text with mid-size embedded illustration
        SyntheticPageConfig(TestPageSpec.TRUE_TEXT_WITH_FIGURE, listOf("Trang có hình minh họa và văn bản thực.")),
        // Page 3: scan image only
        SyntheticPageConfig(TestPageSpec.SCAN_IMAGE_ONLY),
        // Page 4: scan image + visible OCR text layer
        SyntheticPageConfig(TestPageSpec.SCAN_WITH_VISIBLE_OCR, listOf("Lớp văn bản OCR hiển thị trên ảnh quét.")),
        // Page 5: full-page background image + invisible (3 Tr) OCR overlay
        SyntheticPageConfig(TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR, listOf("Lớp OCR ẩn (3 Tr) phủ trên ảnh nền toàn trang.")),
      ),
    )

    // Without OCR recovery, verify raw classification directly via PdfBoxExtractor
    val extractor = PdfBoxExtractor()
    val doc = extractor.extractDocument(context, pdf, "cls_doc", pdf.name)

    assertEquals(PdfPageClassification.TRUE_TEXT, doc.pages[0].pageClassification)
    assertEquals(PdfPageClassification.TRUE_TEXT, doc.pages[1].pageClassification)
    assertEquals(PdfPageClassification.SCANNED_IMAGE_ONLY, doc.pages[2].pageClassification)
    assertEquals(PdfPageClassification.SCANNED_WITH_OCR_LAYER, doc.pages[3].pageClassification)
    assertEquals(PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY, doc.pages[4].pageClassification)
    assertEquals(PdfDocumentComposition.MIXED_SCAN_AND_TEXT, doc.metadata.documentComposition)

    // Verify reference PDF Page 12 (with two X-ray photos) remains TRUE_TEXT while Pages 1..5 are scan+OCR
    val refStream = requireNotNull(
      ImageAwareReflowTest::class.java.classLoader?.getResourceAsStream("testdata/PDF_Reflow_Test_Vietnamese.pdf"),
    )
    val refDoc = refStream.use { extractor.extractFromStream(context, it, "ref_cls", "PDF_Reflow_Test_Vietnamese.pdf") }
    assertTrue(
      "Page 12 of reference PDF has true text + X-ray thumbnails, must stay TRUE_TEXT",
      refDoc.pageByNumber(12)?.pageClassification == PdfPageClassification.TRUE_TEXT,
    )
    for (p in 1..5) {
      val cls = refDoc.pageByNumber(p)?.pageClassification
      assertTrue(
        "Page $p should be detected as scanned with OCR overlay, got $cls",
        cls == PdfPageClassification.SCANNED_WITH_OCR_LAYER ||
          cls == PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY,
      )
    }
    assertEquals(PdfDocumentComposition.MIXED_SCAN_AND_TEXT, refDoc.metadata.documentComposition)
  }

  @Test
  fun testAccurateAbbyyTextLayerIsVerifiedAndKeptOverWeakerMlKitOcr() = runBlocking {
    val cleanAbbyyLines = listOf(
      "Chẩn đoán và điều trị viêm phổi mắc phải cộng đồng",
      "Nhiệt độ đo được 38,5°C và bão hòa oxy SpO2 đạt 96%.",
      "Phác đồ khuyến cáo theo dõi sát trong 48 giờ đầu tiên.",
    )
    val pdf = createSyntheticPdf(
      fileName = "accurate_abbyy.pdf",
      pages = listOf(
        SyntheticPageConfig(TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR, cleanAbbyyLines),
      ),
    )

    // Simulate ML Kit dropping Vietnamese diacritics slightly while ABBYY is 100% accurate
    val mlKitDroppedAccents = listOf(
      makeOcrLine("Chan doan va dieu tri viem phoi mac phai cong dong", 54f, 80f, 520f, 96f, confidence = 0.84f),
      makeOcrLine("Nhiet do do duoc 38,5°C va bao hoa oxy SpO2 dat 96%.", 54f, 104f, 520f, 120f, confidence = 0.85f),
      makeOcrLine("Phac do khuyen cao theo doi sat trong 48 gio dau tien.", 54f, 128f, 520f, 144f, confidence = 0.86f),
    )

    val renderer = FakePdfBitmapRenderer(1)
    val recognizer = FakeOcrRecognizer { bmp, _ ->
      OcrPageObservation(bmp.width, bmp.height, mlKitDroppedAccents)
    }
    val processor = PdfOcrProcessor(
      bitmapRendererFactory = { renderer },
      recognizerFactory = { recognizer },
    )
    val extractor = PdfBoxExtractor(ocrProcessor = processor)
    val doc = extractor.extractDocument(context, pdf, "acc_abbyy_doc", pdf.name)

    val page = doc.pages.single()
    assertEquals(1, recognizer.recognizeCalls.get())
    assertEquals(PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY, page.pageClassification)
    assertEquals(TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT, page.selectionDecision)
    assertEquals(PageTextSource.EMBEDDED_PDF, page.textSource)
    assertFalse(page.isScannedWithNoisyText)
    assertEquals(listOf(1), doc.metadata.verifiedEmbeddedOcrPages)
    assertTrue(doc.metadata.imageOcrReplacedPages.isEmpty())

    val fullText = page.blocks.joinToString("\n") { it.text }
    assertTrue("Must keep accurate Vietnamese diacritics from ABBYY", fullText.contains("viêm phổi mắc phải cộng đồng"))
    assertTrue("Must keep accurate number 38,5", fullText.contains("38,5"))
  }

  @Test
  fun testFaultyAbbyyTextLayerIsReplacedByImageOcrInNormalReflow() = runBlocking {
    // Faulty ABBYY text has: corrupted Vietnamese accents, garbled digits/words, missing lower lines, and scrambled order
    val faultyAbbyyLines = listOf(
      "Tr1eu ch0ng l@m s@ng b3nh nh€n b1 nh13m tr\$ng.",
      "Huyet ap 12O/8O mmHg, nhip th0 32 lan/phut.",
      "Dòng cuối bị đảo lộn thứ tự đọc ở trên.",
    )
    val pdf = createSyntheticPdf(
      fileName = "faulty_abbyy.pdf",
      pages = listOf(
        SyntheticPageConfig(
          kind = TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR,
          lines = faultyAbbyyLines,
          scrambledOrder = true,
        ),
      ),
    )

    // Actual clean Image Layer recognized lines (plus two extra paragraphs missing from ABBYY)
    val actualImageLines = listOf(
      makeOcrLine("1. TRIỆU CHỨNG LÂM SÀNG", 54f, 80f, 320f, 102f, confidence = 0.94f),
      makeOcrLine("Triệu chứng lâm sàng bệnh nhân bị nhiễm trùng đường hô hấp.", 54f, 114f, 520f, 130f, confidence = 0.93f),
      makeOcrLine("Huyết áp 120/80 mmHg, nhịp thở 32 lần/phút, nhiệt độ 38,5°C.", 54f, 138f, 520f, 154f, confidence = 0.92f),
      makeOcrLine("Cần chỉ định chụp X-quang ngực thẳng và xét nghiệm công thức máu.", 54f, 162f, 520f, 178f, confidence = 0.93f),
      makeOcrLine("Theo dõi đáp ứng kháng sinh sau 72 giờ điều trị nội trú.", 54f, 186f, 520f, 202f, confidence = 0.95f),
    )

    val renderer = FakePdfBitmapRenderer(1)
    val recognizer = FakeOcrRecognizer { bmp, _ ->
      OcrPageObservation(bmp.width, bmp.height, actualImageLines)
    }
    val processor = PdfOcrProcessor(
      bitmapRendererFactory = { renderer },
      recognizerFactory = { recognizer },
    )
    val extractor = PdfBoxExtractor(ocrProcessor = processor)
    val doc = extractor.extractDocument(context, pdf, "faulty_abbyy_doc", pdf.name)

    val page = doc.pages.single()
    assertEquals(PdfPageClassification.FULL_PAGE_IMAGE_WITH_OCR_OVERLAY, page.pageClassification)
    assertEquals(TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED, page.selectionDecision)
    assertEquals(PageTextSource.OCR_GENERATED, page.textSource)
    assertFalse(page.isScannedWithNoisyText)
    assertEquals(listOf(1), doc.metadata.imageOcrReplacedPages)
    assertEquals(listOf(1), doc.metadata.ocrProcessedPages)

    val reflowText = page.blocks.joinToString("\n") { it.text }
    assertTrue("Replaced text must contain real heading", reflowText.contains("TRIỆU CHỨNG LÂM SÀNG"))
    assertTrue("Replaced text must fix corrupted number 120/80", reflowText.contains("120/80 mmHg"))
    assertTrue("Replaced text must recover missing lines", reflowText.contains("kháng sinh sau 72 giờ"))
    assertFalse("Must not leak garbled ABBYY tokens", reflowText.contains("Tr1eu") || reflowText.contains("12O/8O"))
  }

  @Test
  fun testScannedImageOnlyPageAutomaticallyRecoversTextInNormalReflow() = runBlocking {
    val pdf = createSyntheticPdf(
      fileName = "scan_only.pdf",
      pages = listOf(SyntheticPageConfig(TestPageSpec.SCAN_IMAGE_ONLY)),
    )

    val imageLines = listOf(
      makeOcrLine("CHƯƠNG 2. ĐIỀU TRỊ NGOẠI TRÚ", 54f, 80f, 340f, 102f),
      makeOcrLine("Bệnh nhân được hướng dẫn uống đủ nước và nghỉ ngơi tại nhà.", 54f, 118f, 520f, 134f),
    )
    val renderer = FakePdfBitmapRenderer(1)
    val recognizer = FakeOcrRecognizer { bmp, _ ->
      OcrPageObservation(bmp.width, bmp.height, imageLines)
    }
    val extractor = PdfBoxExtractor(
      ocrProcessor = PdfOcrProcessor(
        bitmapRendererFactory = { renderer },
        recognizerFactory = { recognizer },
      ),
    )

    val doc = extractor.extractDocument(context, pdf, "scan_only_doc", pdf.name)
    val page = doc.pages.single()
    assertEquals(PdfPageClassification.SCANNED_IMAGE_ONLY, page.pageClassification)
    assertEquals(TextLayerSelectionDecision.IMAGE_OCR_FROM_SCAN_ONLY, page.selectionDecision)
    assertEquals(PageTextSource.OCR_GENERATED, page.textSource)
    assertTrue(doc.fullExtractedText.contains("CHƯƠNG 2. ĐIỀU TRỊ NGOẠI TRÚ"))
    assertTrue(doc.fullExtractedText.contains("uống đủ nước"))
  }

  @Test
  fun testTrueTextPdfSkipsOcrCompletely() = runBlocking {
    val pdf = createSyntheticPdf(
      fileName = "true_text_only.pdf",
      pages = listOf(
        SyntheticPageConfig(
          TestPageSpec.TRUE_TEXT,
          listOf(
            "1. NGUYÊN TẮC CHUNG",
            "Tài liệu văn bản thực không cần chạy lại OCR từ ảnh.",
            "Các ký tự tiếng Việt chuẩn được giữ nguyên vẹn.",
          ),
        ),
        SyntheticPageConfig(
          TestPageSpec.TRUE_TEXT_WITH_FIGURE,
          listOf("Hình 1. Biểu đồ kết quả đo chức năng hô hấp."),
        ),
      ),
    )

    val renderer = FakePdfBitmapRenderer(2)
    val recognizer = FakeOcrRecognizer { bmp, _ -> OcrPageObservation(bmp.width, bmp.height, emptyList()) }
    val extractor = PdfBoxExtractor(
      ocrProcessor = PdfOcrProcessor(
        bitmapRendererFactory = { renderer },
        recognizerFactory = { recognizer },
      ),
    )

    val doc = extractor.extractDocument(context, pdf, "true_text_doc", pdf.name)
    assertEquals(0, recognizer.recognizeCalls.get())
    assertEquals(0, renderer.renderCalls.get())
    assertEquals(PdfDocumentComposition.TEXT_ONLY, doc.metadata.documentComposition)
    assertTrue(doc.pages.all { it.selectionDecision == TextLayerSelectionDecision.EMBEDDED_TEXT_NO_SCAN })
    assertTrue(doc.fullExtractedText.contains("NGUYÊN TẮC CHUNG"))
  }

  @Test
  fun testMultiColumnAndTableLayoutPreservedWhenImageOcrSelected() = runBlocking {
    // Page has full-page background image + corrupted invisible ABBYY overlay
    val faultyAbbyy = listOf(
      "B1 loi c0t va b@ng b1eu g@rbl3d ###",
    )
    val pdf = createSyntheticPdf(
      fileName = "multicol_table_scan.pdf",
      pages = listOf(
        SyntheticPageConfig(TestPageSpec.FULL_PAGE_IMAGE_INVISIBLE_OCR, faultyAbbyy),
      ),
    )

    val scale = 2.0f
    val pageW = 600f
    val pageH = 850f
    val bmpW = (pageW * scale).toInt()
    val bmpH = (pageH * scale).toInt()

    // Draw a real 3-column x 3-row bordered table on the rendered page bitmap (y = 320..520 pt)
    fun buildTableBitmap(): Bitmap {
      val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
      val px = IntArray(bmpW * bmpH) { Color.WHITE }
      fun fillRectPx(x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in y0.coerceIn(0, bmpH - 1)..y1.coerceIn(0, bmpH - 1)) {
          val rowOff = y * bmpW
          for (x in x0.coerceIn(0, bmpW - 1)..x1.coerceIn(0, bmpW - 1)) {
            px[rowOff + x] = color
          }
        }
      }
      val tLeft = (50f * scale).toInt()
      val tRight = (550f * scale).toInt()
      val colX = listOf(50f, 190f, 380f, 550f).map { (it * scale).toInt() }
      val rowY = listOf(320f, 370f, 445f, 520f).map { (it * scale).toInt() }
      for (ry in rowY) fillRectPx(tLeft, ry - 1, tRight, ry + 1, Color.BLACK)
      for (cx in colX) fillRectPx(cx - 1, rowY.first(), cx + 1, rowY.last(), Color.BLACK)
      bmp.setPixels(px, 0, bmpW, 0, 0, bmpW, bmpH)
      return bmp
    }

    // Two-column prose lines above the table + 3-column table rows + caption below
    val imageLines = mutableListOf<OcrObservedLine>()
    // Left column (x = 48..270, y = 70..210)
    val leftColTexts = listOf(
      "1. Cột bên trái",
      "Nội dung thứ nhất ở cột trái.",
      "Đoạn văn cột trái tiếp tục",
      "và đọc trọn vẹn trước cột phải.",
      "Dòng năm kết thúc cột trái.",
    )
    leftColTexts.forEachIndexed { idx, txt ->
      val top = 70f + idx * 24f
      imageLines.add(makeOcrLine(txt, 48f, top, 270f, top + 16f, scale = scale))
    }
    // Right column (x = 320..545, y = 70..210)
    val rightColTexts = listOf(
      "2. Cột bên phải",
      "Nội dung thứ hai ở cột phải.",
      "Đoạn văn cột phải chỉ đọc",
      "sau khi xong toàn bộ cột trái.",
      "Dòng năm kết thúc cột phải.",
    )
    rightColTexts.forEachIndexed { idx, txt ->
      val top = 70f + idx * 24f
      imageLines.add(makeOcrLine(txt, 320f, top, 545f, top + 16f, scale = scale))
    }

    // Bordered table lines at y = 335, 392, 468
    imageLines.add(
      makeOcrLine(
        text = "Chỉ số Ngưỡng chuẩn Đơn vị",
        leftPt = 60f,
        topPt = 335f,
        rightPt = 520f,
        bottomPt = 352f,
        scale = scale,
        explicitElements = listOf("Chỉ số" to 60f, "Ngưỡng chuẩn" to 205f, "Đơn vị" to 395f),
      ),
    )
    imageLines.add(
      makeOcrLine(
        text = "FEV1 > 80 %",
        leftPt = 60f,
        topPt = 392f,
        rightPt = 480f,
        bottomPt = 410f,
        scale = scale,
        explicitElements = listOf("FEV1" to 60f, "> 80" to 205f, "%" to 395f),
      ),
    )
    imageLines.add(
      makeOcrLine(
        text = "SpO2 ≥ 95 %",
        leftPt = 60f,
        topPt = 468f,
        rightPt = 480f,
        bottomPt = 486f,
        scale = scale,
        explicitElements = listOf("SpO2" to 60f, "≥ 95" to 205f, "%" to 395f),
      ),
    )
    // Caption below table
    imageLines.add(makeOcrLine("Bảng 1.1. Chỉ số chức năng hô hấp chuẩn", 120f, 545f, 470f, 562f, scale = scale))

    val renderer = FakePdfBitmapRenderer(1) { _, _ -> buildTableBitmap() }
    val recognizer = FakeOcrRecognizer { bmp, _ ->
      OcrPageObservation(bmp.width, bmp.height, imageLines)
    }
    val extractor = PdfBoxExtractor(
      ocrProcessor = PdfOcrProcessor(
        bitmapRendererFactory = { renderer },
        recognizerFactory = { recognizer },
      ),
    )

    val doc = extractor.extractDocument(context, pdf, "multicol_table_doc", pdf.name)
    val page = doc.pages.single()

    assertEquals(TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED, page.selectionDecision)
    assertTrue("Multi-column must be recorded in metadata", 1 in doc.metadata.multiColumnPages)

    // Verify bounding boxes & reading order: all column 1 blocks precede column 2 blocks
    val colIndices = page.blocks.map { it.columnIndex }.filter { it > 0 }
    val firstCol2Idx = colIndices.indexOfFirst { it == 2 }
    assertTrue("Expected col 1 and col 2 blocks, got $colIndices", firstCol2Idx > 0)
    assertFalse("Col 1 must not appear after Col 2 begins", colIndices.drop(firstCol2Idx).any { it == 1 })

    val text = page.blocks.joinToString("\n") { it.text }
    val idxLeft = text.indexOf("Cột bên trái")
    val idxLeftEnd = text.indexOf("kết thúc cột trái")
    val idxRight = text.indexOf("Cột bên phải")
    assertTrue(idxLeft >= 0 && idxLeftEnd > idxLeft && idxRight > idxLeftEnd)

    // Verify table & caption preserved
    val tableBlock = page.blocks.firstOrNull { it.blockType == ReflowBlockType.Table }
    assertTrue("Expected Table block reconstructed from OCR + bitmap grid", tableBlock != null)
    val td = requireNotNull(tableBlock!!.tableData)
    assertEquals(3, td.columnCount)
    assertEquals(2, td.rows.size)
    assertTrue("Expected non-zero bounding box preserved", tableBlock.boundingBox.width > 200f && tableBlock.boundingBox.height > 100f)
    assertTrue("Expected Caption block preserved", page.blocks.any { it.blockType == ReflowBlockType.Caption && it.text.contains("Bảng 1.1") })
  }

  @Test
  fun testOcrResultCacheReusesVerifiedPagesAndCancellationStopsBatchCleanly() = runBlocking {
    val pdf = createSyntheticPdf(
      fileName = "cache_cancel_test.pdf",
      pages = listOf(
        SyntheticPageConfig(TestPageSpec.SCAN_IMAGE_ONLY),
        SyntheticPageConfig(TestPageSpec.SCAN_IMAGE_ONLY),
        SyntheticPageConfig(TestPageSpec.SCAN_IMAGE_ONLY),
      ),
    )

    val renderer1 = FakePdfBitmapRenderer(3)
    val recognizer1 = FakeOcrRecognizer { bmp, idx ->
      OcrPageObservation(
        bmp.width,
        bmp.height,
        listOf(makeOcrLine("Nội dung trang quét số $idx đã nhận dạng.", 54f, 90f, 450f, 108f)),
      )
    }
    val processor1 = PdfOcrProcessor(
      bitmapRendererFactory = { renderer1 },
      recognizerFactory = { recognizer1 },
    )
    val extractor1 = PdfBoxExtractor(ocrProcessor = processor1)

    // First extraction recognizes pages 1..3 once each
    val doc1 = extractor1.extractDocument(context, pdf, "cached_doc_id", pdf.name)
    assertEquals(3, doc1.pages.size)
    assertEquals(3, renderer1.renderCalls.get())
    assertEquals(3, recognizer1.recognizeCalls.get())
    assertTrue("Renderer must be closed after batch", renderer1.closed.get())
    assertTrue("Recognizer must be closed after batch", recognizer1.closed.get())
    assertTrue("Bitmaps must be recycled", renderer1.createdBitmaps.all { it.isRecycled })

    // Second extraction for same documentId must hit OcrResultCache -> 0 render/OCR calls!
    val renderer2 = FakePdfBitmapRenderer(3)
    val recognizer2 = FakeOcrRecognizer { bmp, _ -> OcrPageObservation(bmp.width, bmp.height, emptyList()) }
    val extractor2 = PdfBoxExtractor(
      ocrProcessor = PdfOcrProcessor(
        bitmapRendererFactory = { renderer2 },
        recognizerFactory = { recognizer2 },
      ),
    )
    val doc2 = extractor2.extractDocument(context, pdf, "cached_doc_id", pdf.name)
    assertEquals(0, renderer2.renderCalls.get())
    assertEquals(0, recognizer2.recognizeCalls.get())
    assertEquals(doc1.fullExtractedText, doc2.fullExtractedText)

    // Verify invalidation clears cache and forces fresh OCR when invalidated
    PdfDocumentCache.invalidateDocument("cached_doc_id")
    val page1Gate = CompletableDeferred<Unit>()
    val unblockPage1 = CompletableDeferred<Unit>()
    val cancelRenderer = FakePdfBitmapRenderer(3)
    val cancelRecognizer = FakeOcrRecognizer { bmp, idx ->
      if (idx == 1) {
        page1Gate.complete(Unit)
        unblockPage1.await()
      }
      OcrPageObservation(
        bmp.width,
        bmp.height,
        listOf(makeOcrLine("Trang $idx", 54f, 90f, 220f, 108f)),
      )
    }
    val cancelExtractor = PdfBoxExtractor(
      ocrProcessor = PdfOcrProcessor(
        bitmapRendererFactory = { cancelRenderer },
        recognizerFactory = { cancelRecognizer },
      ),
    )

    val caughtCancel = AtomicBoolean(false)
    val job = launch {
      try {
        cancelExtractor.extractDocument(context, pdf, "cancel_doc_id", pdf.name)
      } catch (c: CancellationException) {
        caughtCancel.set(true)
        throw c
      }
    }

    page1Gate.await()
    job.cancelAndJoin()

    assertTrue("CancellationException must propagate cleanly", caughtCancel.get())
    assertEquals("Must stop at page 1 without OCRing pages 2..3", 1, cancelRecognizer.recognizeCalls.get())
    assertTrue("Renderer must close on cancellation", cancelRenderer.closed.get())
    assertTrue("Recognizer must close on cancellation", cancelRecognizer.closed.get())
    assertTrue("Rendered bitmap must be recycled on cancellation", cancelRenderer.createdBitmaps.all { it.isRecycled })
  }
}
