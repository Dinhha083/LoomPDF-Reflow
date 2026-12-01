package com.example.pdf.extraction

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import com.example.pdf.data.ResolvedPdfSource
import com.example.pdf.model.ReflowBoundingBox
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

data class RenderedRegionBitmap(
  val filePath: String,
  val widthPx: Int,
  val heightPx: Int,
)

data class VectorTextLabel(
  val text: String,
  val bounds: ReflowBoundingBox,
  val fontSizePt: Float,
  val isBold: Boolean,
)

object DiagramBitmapRenderer {

  /**
   * Renders one or more PDF page regions (vector flowcharts, or raster figures with vector callouts)
   * using Android PdfRenderer directly from the backing File or SAF Content URI, with a Canvas
   * vector+label fallback when PdfRenderer cannot run (e.g. JVM Robolectric or stream-only tests).
   */
  fun renderRegions(
    context: Context?,
    source: ResolvedPdfSource?,
    pageNumber: Int,
    pageWidthPt: Float,
    pageHeightPt: Float,
    regions: List<ReflowBoundingBox>,
    outputDir: File,
    filePrefix: String,
    fallbackRects: List<ReflowBoundingBox> = emptyList(),
    fallbackLines: List<VectorLine> = emptyList(),
    fallbackLabels: List<VectorTextLabel> = emptyList(),
    fallbackImages: List<ExtractedRawImage> = emptyList(),
  ): List<RenderedRegionBitmap?> {
    if (regions.isEmpty()) return emptyList()
    outputDir.mkdirs()

    val renderedFromPdf = if (source != null) {
      tryRenderViaPdfRenderer(context, source, pageNumber, pageWidthPt, pageHeightPt, regions, outputDir, filePrefix)
    } else {
      null
    }
    if (renderedFromPdf != null) return renderedFromPdf

    // Fallback: draw overlapping extracted raster images + vector boxes, lines, and enclosed text onto a Canvas bitmap
    return regions.mapIndexed { idx, region ->
      try {
        renderVectorFallback(
          region = region,
          rects = fallbackRects,
          lines = fallbackLines,
          labels = fallbackLabels,
          images = fallbackImages,
          outFile = File(outputDir, "${filePrefix}_$idx.jpg"),
        )
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
        null
      }
    }
  }

  private fun tryRenderViaPdfRenderer(
    context: Context?,
    source: ResolvedPdfSource,
    pageNumber: Int,
    pageWidthPt: Float,
    pageHeightPt: Float,
    regions: List<ReflowBoundingBox>,
    outputDir: File,
    filePrefix: String,
  ): List<RenderedRegionBitmap?>? {
    var handle: ResolvedPdfSource.PfdHandle? = null
    var renderer: PdfRenderer? = null
    return try {
      handle = source.openSeekablePfd(context) ?: return null
      renderer = PdfRenderer(handle.pfd)
      val pageIdx = pageNumber - 1
      if (pageIdx !in 0 until renderer.pageCount) return null

      val pageBitmap = renderer.openPage(pageIdx).use { pdfPage ->
        val scale = (960f / pageWidthPt.coerceAtLeast(1f)).coerceIn(1.15f, 1.6f)
        val w = (pdfPage.width * scale).roundToInt().coerceIn(540, 1080)
        val h = (pdfPage.height * scale).roundToInt().coerceIn(540, 1520)
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
          eraseColor(Color.WHITE)
          pdfPage.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
      }

      try {
        val sx = pageBitmap.width / pageWidthPt.coerceAtLeast(1f)
        val sy = pageBitmap.height / pageHeightPt.coerceAtLeast(1f)
        regions.mapIndexed { idx, box ->
          val left = (box.left * sx).roundToInt().coerceIn(0, pageBitmap.width - 1)
          val top = (box.top * sy).roundToInt().coerceIn(0, pageBitmap.height - 1)
          val right = (box.right * sx).roundToInt().coerceIn(left + 1, pageBitmap.width)
          val bottom = (box.bottom * sy).roundToInt().coerceIn(top + 1, pageBitmap.height)
          val cropW = right - left
          val cropH = bottom - top
          if (cropW < 16 || cropH < 16) {
            null
          } else {
            val crop = Bitmap.createBitmap(pageBitmap, left, top, cropW, cropH)
            try {
              val outFile = File(outputDir, "${filePrefix}_$idx.jpg")
              outFile.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 82, it) }
              RenderedRegionBitmap(outFile.absolutePath, cropW, cropH)
            } finally {
              crop.recycle()
            }
          }
        }
      } finally {
        pageBitmap.recycle()
      }
    } catch (c: CancellationException) {
      throw c
    } catch (_: Throwable) {
      null
    } finally {
      runCatching { renderer?.close() }
      runCatching { handle?.close() }
    }
  }

  private fun renderVectorFallback(
    region: ReflowBoundingBox,
    rects: List<ReflowBoundingBox>,
    lines: List<VectorLine>,
    labels: List<VectorTextLabel>,
    images: List<ExtractedRawImage>,
    outFile: File,
  ): RenderedRegionBitmap? {
    val wPt = region.width.coerceAtLeast(1f)
    val hPt = region.height.coerceAtLeast(1f)
    val scale = (680f / wPt).coerceIn(1.1f, 1.6f)
    val bmpW = (wPt * scale).roundToInt().coerceIn(120, 1080)
    val bmpH = (hPt * scale).roundToInt().coerceIn(80, 1360)
    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.RGB_565)
    try {
      val canvas = Canvas(bmp)
      canvas.drawColor(Color.WHITE)

      // First composite any underlying raster images that overlap this figure region
      val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
      for (img in images) {
        val overlaps = img.bounds.left <= region.right &&
          img.bounds.right >= region.left &&
          img.bounds.top <= region.bottom &&
          img.bounds.bottom >= region.top
        if (!overlaps) continue
        val decoded = runCatching { android.graphics.BitmapFactory.decodeFile(img.filePath) }.getOrNull()
        if (decoded != null) {
          try {
            val dst = android.graphics.RectF(
              (img.bounds.left - region.left) * scale,
              (img.bounds.top - region.top) * scale,
              (img.bounds.right - region.left) * scale,
              (img.bounds.bottom - region.top) * scale,
            )
            canvas.drawBitmap(decoded, null, dst, imgPaint)
          } finally {
            decoded.recycle()
          }
        }
      }

      val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(38, 36, 33)
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
      }
      val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(28, 27, 25)
        style = Paint.Style.FILL
      }

      for (line in lines) {
        val midX = (line.x1 + line.x2) / 2f
        val midY = (line.y1 + line.y2) / 2f
        if (midX in (region.left - 8f)..(region.right + 8f) &&
          midY in (region.top - 8f)..(region.bottom + 8f)
        ) {
          canvas.drawLine(
            (line.x1 - region.left) * scale,
            (line.y1 - region.top) * scale,
            (line.x2 - region.left) * scale,
            (line.y2 - region.top) * scale,
            strokePaint,
          )
        }
      }

      for (box in rects) {
        if (box.centerX in (region.left - 4f)..(region.right + 4f) &&
          box.centerY in (region.top - 4f)..(region.bottom + 4f)
        ) {
          canvas.drawRect(
            (box.left - region.left) * scale,
            (box.top - region.top) * scale,
            (box.right - region.left) * scale,
            (box.bottom - region.top) * scale,
            strokePaint,
          )
        }
      }

      for (lbl in labels) {
        if (lbl.bounds.centerX in (region.left - 4f)..(region.right + 4f) &&
          lbl.bounds.centerY in (region.top - 4f)..(region.bottom + 4f)
        ) {
          textPaint.textSize = (lbl.fontSizePt * scale).coerceIn(14f, 44f)
          textPaint.isFakeBoldText = lbl.isBold
          canvas.drawText(
            lbl.text,
            (lbl.bounds.left - region.left) * scale,
            (lbl.bounds.bottom - region.top - 2f) * scale,
            textPaint,
          )
        }
      }

      outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
      return RenderedRegionBitmap(outFile.absolutePath, bmpW, bmpH)
    } finally {
      bmp.recycle()
    }
  }
}
