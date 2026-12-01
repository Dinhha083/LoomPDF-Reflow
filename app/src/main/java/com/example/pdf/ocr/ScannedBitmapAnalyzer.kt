package com.example.pdf.ocr

import android.graphics.Bitmap
import com.example.pdf.extraction.VectorLine
import com.example.pdf.model.ReflowBoundingBox
import java.io.File
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ScannedGeometryResult(
  val vectorLines: List<VectorLine>,
  val rectBoxes: List<ReflowBoundingBox>,
)

data class CroppedImageResult(
  val filePath: String,
  val widthPx: Int,
  val heightPx: Int,
)

object ScannedBitmapAnalyzer {

  fun detectGridLinesAndBoxes(
    pixels: IntArray,
    widthPx: Int,
    heightPx: Int,
    scaleFactor: Float,
  ): ScannedGeometryResult {
    if (widthPx < 40 || heightPx < 40 || pixels.size < widthPx * heightPx) {
      return ScannedGeometryResult(emptyList(), emptyList())
    }

    val minHRunPx = max(50, (widthPx * 0.14f).roundToInt())
    val minVRunPx = max(36, (heightPx * 0.03f).roundToInt())

    val hSegments = mutableListOf<VectorLine>()
    val vSegments = mutableListOf<VectorLine>()

    fun isDark(x: Int, y: Int): Boolean {
      val px = pixels[y * widthPx + x]
      val a = (px ushr 24) and 0xFF
      if (a < 64) return false
      val r = (px ushr 16) and 0xFF
      val g = (px ushr 8) and 0xFF
      val b = px and 0xFF
      return (r * 30 + g * 59 + b * 11) / 100 < 175
    }

    // 1. Scan horizontal thin rules (excluding solid filled dark image blocks)
    val yStart = 6
    val yEnd = heightPx - 6
    for (y in yStart until yEnd) {
      var x = 4
      while (x < widthPx - 4) {
        if (!isDark(x, y)) {
          x++
          continue
        }
        val runStart = x
        var gap = 0
        var runEnd = x
        while (x < widthPx - 4) {
          if (isDark(x, y)) {
            runEnd = x
            gap = 0
          } else {
            gap++
            if (gap > 3) break
          }
          x++
        }
        val len = runEnd - runStart + 1
        if (len >= minHRunPx) {
          // Verify it's a thin horizontal stroke (light pixels above and below at midpoint/quartiles)
          var thinSamples = 0
          val probes = 3
          for (p in 1..probes) {
            val px = runStart + (len * p) / (probes + 1)
            val lightAbove = (1..7).any { dy -> y - dy >= 0 && !isDark(px, y - dy) }
            val lightBelow = (1..7).any { dy -> y + dy < heightPx && !isDark(px, y + dy) }
            if (lightAbove && lightBelow) thinSamples++
          }
          if (thinSamples >= 2) {
            hSegments.add(
              VectorLine(
                x1 = runStart / scaleFactor,
                y1 = y / scaleFactor,
                x2 = runEnd / scaleFactor,
                y2 = y / scaleFactor,
              ),
            )
          }
        }
      }
    }

    // 2. Scan vertical thin rules
    val xStart = 6
    val xEnd = widthPx - 6
    for (x in xStart until xEnd) {
      var y = 4
      while (y < heightPx - 4) {
        if (!isDark(x, y)) {
          y++
          continue
        }
        val runStart = y
        var gap = 0
        var runEnd = y
        while (y < heightPx - 4) {
          if (isDark(x, y)) {
            runEnd = y
            gap = 0
          } else {
            gap++
            if (gap > 3) break
          }
          y++
        }
        val len = runEnd - runStart + 1
        if (len >= minVRunPx) {
          var thinSamples = 0
          val probes = 3
          for (p in 1..probes) {
            val py = runStart + (len * p) / (probes + 1)
            val lightLeft = (1..7).any { dx -> x - dx >= 0 && !isDark(x - dx, py) }
            val lightRight = (1..7).any { dx -> x + dx < widthPx && !isDark(x + dx, py) }
            if (lightLeft && lightRight) thinSamples++
          }
          if (thinSamples >= 2) {
            vSegments.add(
              VectorLine(
                x1 = x / scaleFactor,
                y1 = runStart / scaleFactor,
                x2 = x / scaleFactor,
                y2 = runEnd / scaleFactor,
              ),
            )
          }
        }
      }
    }

    val mergedH = mergeAlignedHorizontal(hSegments)
    val mergedV = mergeAlignedVertical(vSegments)
    val rectBoxes = inferRectBoxesFromLines(mergedH, mergedV)

    return ScannedGeometryResult(
      vectorLines = mergedH + mergedV,
      rectBoxes = rectBoxes,
    )
  }

  private fun mergeAlignedHorizontal(lines: List<VectorLine>): List<VectorLine> {
    if (lines.isEmpty()) return emptyList()
    val sorted = lines.sortedBy { it.y1 }
    val groups = mutableListOf<MutableList<VectorLine>>()
    for (line in sorted) {
      val last = groups.lastOrNull()
      if (last == null || abs(line.y1 - last.first().y1) > 3.5f) {
        groups.add(mutableListOf(line))
      } else {
        last.add(line)
      }
    }
    val merged = mutableListOf<VectorLine>()
    for (g in groups) {
      val avgY = g.map { it.y1 }.average().toFloat()
      val byX = g.sortedBy { min(it.x1, it.x2) }
      var curS = min(byX.first().x1, byX.first().x2)
      var curE = max(byX.first().x1, byX.first().x2)
      for (i in 1 until byX.size) {
        val nextS = min(byX[i].x1, byX[i].x2)
        val nextE = max(byX[i].x1, byX[i].x2)
        if (nextS <= curE + 6f) {
          curE = max(curE, nextE)
        } else {
          merged.add(VectorLine(curS, avgY, curE, avgY))
          curS = nextS
          curE = nextE
        }
      }
      merged.add(VectorLine(curS, avgY, curE, avgY))
    }
    return merged
  }

  private fun mergeAlignedVertical(lines: List<VectorLine>): List<VectorLine> {
    if (lines.isEmpty()) return emptyList()
    val sorted = lines.sortedBy { it.x1 }
    val groups = mutableListOf<MutableList<VectorLine>>()
    for (line in sorted) {
      val last = groups.lastOrNull()
      if (last == null || abs(line.x1 - last.first().x1) > 3.5f) {
        groups.add(mutableListOf(line))
      } else {
        last.add(line)
      }
    }
    val merged = mutableListOf<VectorLine>()
    for (g in groups) {
      val avgX = g.map { it.x1 }.average().toFloat()
      val byY = g.sortedBy { min(it.y1, it.y2) }
      var curS = min(byY.first().y1, byY.first().y2)
      var curE = max(byY.first().y1, byY.first().y2)
      for (i in 1 until byY.size) {
        val nextS = min(byY[i].y1, byY[i].y2)
        val nextE = max(byY[i].y1, byY[i].y2)
        if (nextS <= curE + 6f) {
          curE = max(curE, nextE)
        } else {
          merged.add(VectorLine(avgX, curS, avgX, curE))
          curS = nextS
          curE = nextE
        }
      }
      merged.add(VectorLine(avgX, curS, avgX, curE))
    }
    return merged
  }

  private fun inferRectBoxesFromLines(
    hLines: List<VectorLine>,
    vLines: List<VectorLine>,
  ): List<ReflowBoundingBox> {
    if (hLines.size < 2 || vLines.size < 2) return emptyList()
    val boxes = mutableListOf<ReflowBoundingBox>()
    val tol = 6f

    for (vl in vLines) {
      val vxLeft = vl.x1
      val vyTop = min(vl.y1, vl.y2)
      val vyBottom = max(vl.y1, vl.y2)
      if (vyBottom - vyTop < 14f) continue

      val topH = hLines.firstOrNull { h ->
        abs(h.y1 - vyTop) <= tol && min(h.x1, h.x2) <= vxLeft + tol && max(h.x1, h.x2) > vxLeft + 20f
      } ?: continue
      val bottomH = hLines.firstOrNull { h ->
        abs(h.y1 - vyBottom) <= tol && min(h.x1, h.x2) <= vxLeft + tol && max(h.x1, h.x2) > vxLeft + 20f
      } ?: continue

      val rightTarget = min(max(topH.x1, topH.x2), max(bottomH.x1, bottomH.x2))
      val vr = vLines.firstOrNull { cand ->
        cand.x1 > vxLeft + 20f &&
          abs(cand.x1 - rightTarget) <= tol &&
          min(cand.y1, cand.y2) <= vyTop + tol &&
          max(cand.y1, cand.y2) >= vyBottom - tol
      } ?: continue

      val box = ReflowBoundingBox(vxLeft, vyTop, vr.x1, vyBottom)
      if (box.width >= 20f && box.height >= 14f) {
        boxes.add(box)
      }
    }
    return boxes
  }

  fun computeDarkPixelRatio(
    pixels: IntArray,
    widthPx: Int,
    heightPx: Int,
    boxPt: ReflowBoundingBox,
    scaleFactor: Float,
    insetPx: Int = 5,
  ): Float {
    val l = ((boxPt.left * scaleFactor).roundToInt() + insetPx).coerceIn(0, widthPx - 1)
    val t = ((boxPt.top * scaleFactor).roundToInt() + insetPx).coerceIn(0, heightPx - 1)
    val r = ((boxPt.right * scaleFactor).roundToInt() - insetPx).coerceIn(l + 1, widthPx)
    val b = ((boxPt.bottom * scaleFactor).roundToInt() - insetPx).coerceIn(t + 1, heightPx)

    var darkCount = 0
    var total = 0
    var y = t
    while (y < b) {
      var x = l
      while (x < r) {
        val px = pixels[y * widthPx + x]
        val alpha = (px ushr 24) and 0xFF
        if (alpha >= 64) {
          val red = (px ushr 16) and 0xFF
          val green = (px ushr 8) and 0xFF
          val blue = px and 0xFF
          val lum = (red * 30 + green * 59 + blue * 11) / 100
          val chroma = max(red, max(green, blue)) - min(red, min(green, blue))
          if (lum < 205 || chroma > 28) darkCount++
        }
        total++
        x += 2
      }
      y += 2
    }
    return if (total > 0) darkCount.toFloat() / total.toFloat() else 0f
  }

  fun detectNonTextPictureRegions(
    pixels: IntArray,
    widthPx: Int,
    heightPx: Int,
    scaleFactor: Float,
    pageWidthPt: Float,
    pageHeightPt: Float,
    occupiedRegionsPt: List<ReflowBoundingBox>,
  ): List<ReflowBoundingBox> {
    if (widthPx < 40 || heightPx < 40) return emptyList()
    val cellPt = 6f
    val cols = ceil(pageWidthPt / cellPt).toInt().coerceAtLeast(1)
    val rows = ceil(pageHeightPt / cellPt).toInt().coerceAtLeast(1)

    val blocked = BooleanArray(cols * rows)
    fun markBoxBlocked(box: ReflowBoundingBox, padPt: Float) {
      val c0 = ((box.left - padPt) / cellPt).toInt().coerceIn(0, cols - 1)
      val c1 = ((box.right + padPt) / cellPt).toInt().coerceIn(0, cols - 1)
      val r0 = ((box.top - padPt) / cellPt).toInt().coerceIn(0, rows - 1)
      val r1 = ((box.bottom + padPt) / cellPt).toInt().coerceIn(0, rows - 1)
      for (r in r0..r1) {
        for (c in c0..c1) {
          blocked[r * cols + c] = true
        }
      }
    }

    for (box in occupiedRegionsPt) {
      markBoxBlocked(box, padPt = 3f)
    }

    // Block outer page running header / footer / scan margin edges
    val topMarginRows = ((pageHeightPt * 0.06f) / cellPt).toInt().coerceIn(0, rows)
    val bottomStartRow = ((pageHeightPt * 0.935f) / cellPt).toInt().coerceIn(0, rows)
    for (r in 0 until topMarginRows) {
      for (c in 0 until cols) blocked[r * cols + c] = true
    }
    for (r in bottomStartRow until rows) {
      for (c in 0 until cols) blocked[r * cols + c] = true
    }

    val hasInk = BooleanArray(cols * rows)
    val cellPx = max(2f, cellPt * scaleFactor)
    for (r in 0 until rows) {
      val y0 = (r * cellPx).roundToInt().coerceIn(0, heightPx - 1)
      val y1 = ((r + 1) * cellPx).roundToInt().coerceIn(y0 + 1, heightPx)
      for (c in 0 until cols) {
        if (blocked[r * cols + c]) continue
        val x0 = (c * cellPx).roundToInt().coerceIn(0, widthPx - 1)
        val x1 = ((c + 1) * cellPx).roundToInt().coerceIn(x0 + 1, widthPx)

        var dark = 0
        var samples = 0
        var y = y0
        while (y < y1) {
          var x = x0
          while (x < x1) {
            val px = pixels[y * widthPx + x]
            val alpha = (px ushr 24) and 0xFF
            if (alpha >= 64) {
              val red = (px ushr 16) and 0xFF
              val green = (px ushr 8) and 0xFF
              val blue = px and 0xFF
              val lum = (red * 30 + green * 59 + blue * 11) / 100
              val chroma = max(red, max(green, blue)) - min(red, min(green, blue))
              if (lum < 210 || chroma > 28) dark++
            }
            samples++
            x += 2
          }
          y += 2
        }
        if (samples > 0 && dark.toFloat() / samples.toFloat() >= 0.08f) {
          hasInk[r * cols + c] = true
        }
      }
    }

    // Connected components over ink cells with radius-2 bridging so internal figure whitespace stays together
    val visited = BooleanArray(cols * rows)
    val rawRegions = mutableListOf<ReflowBoundingBox>()
    val queue = ArrayDeque<Int>()

    for (r in 0 until rows) {
      for (c in 0 until cols) {
        val startIdx = r * cols + c
        if (!hasInk[startIdx] || visited[startIdx]) continue

        visited[startIdx] = true
        queue.add(startIdx)
        var minC = c
        var maxC = c
        var minR = r
        var maxR = r
        var inkCellCount = 0

        while (queue.isNotEmpty()) {
          val cur = queue.removeFirst()
          val cr = cur / cols
          val cc = cur % cols
          inkCellCount++
          if (cc < minC) minC = cc
          if (cc > maxC) maxC = cc
          if (cr < minR) minR = cr
          if (cr > maxR) maxR = cr

          val nr0 = (cr - 2).coerceAtLeast(0)
          val nr1 = (cr + 2).coerceAtMost(rows - 1)
          val nc0 = (cc - 2).coerceAtLeast(0)
          val nc1 = (cc + 2).coerceAtMost(cols - 1)
          for (nr in nr0..nr1) {
            for (nc in nc0..nc1) {
              val nIdx = nr * cols + nc
              if (hasInk[nIdx] && !visited[nIdx]) {
                visited[nIdx] = true
                queue.add(nIdx)
              }
            }
          }
        }

        val boxW = (maxC - minC + 1) * cellPt
        val boxH = (maxR - minR + 1) * cellPt
        if (boxW >= 72f && boxH >= 52f && inkCellCount >= 18) {
          rawRegions.add(
            ReflowBoundingBox(
              left = (minC * cellPt - 4f).coerceAtLeast(0f),
              top = (minR * cellPt - 4f).coerceAtLeast(0f),
              right = ((maxC + 1) * cellPt + 4f).coerceAtMost(pageWidthPt),
              bottom = ((maxR + 1) * cellPt + 4f).coerceAtMost(pageHeightPt),
            ),
          )
        }
      }
    }

    return rawRegions.sortedBy { it.top }
  }

  fun cropAndSaveRegion(
    bitmap: Bitmap,
    boxPt: ReflowBoundingBox,
    scaleFactor: Float,
    outFile: File,
    insetPx: Int = 0,
  ): CroppedImageResult? {
    val l = ((boxPt.left * scaleFactor).roundToInt() + insetPx).coerceIn(0, bitmap.width - 1)
    val t = ((boxPt.top * scaleFactor).roundToInt() + insetPx).coerceIn(0, bitmap.height - 1)
    val r = ((boxPt.right * scaleFactor).roundToInt() - insetPx).coerceIn(l + 1, bitmap.width)
    val b = ((boxPt.bottom * scaleFactor).roundToInt() - insetPx).coerceIn(t + 1, bitmap.height)
    val w = r - l
    val h = b - t
    if (w < 18 || h < 18) return null

    outFile.parentFile?.mkdirs()
    val rawCrop = Bitmap.createBitmap(bitmap, l, t, w, h)
    var finalCrop = rawCrop
    return try {
      val maxDim = max(rawCrop.width, rawCrop.height)
      if (maxDim > 1080) {
        val ratio = 1080f / maxDim.toFloat()
        val scaled = Bitmap.createScaledBitmap(
          rawCrop,
          (rawCrop.width * ratio).roundToInt().coerceAtLeast(1),
          (rawCrop.height * ratio).roundToInt().coerceAtLeast(1),
          true,
        )
        if (scaled !== rawCrop) {
          rawCrop.recycle()
          finalCrop = scaled
        }
      }
      val isJpeg = outFile.name.endsWith(".jpg", ignoreCase = true) ||
        outFile.name.endsWith(".jpeg", ignoreCase = true)
      outFile.outputStream().use {
        if (isJpeg) {
          finalCrop.compress(Bitmap.CompressFormat.JPEG, 82, it)
        } else {
          finalCrop.compress(Bitmap.CompressFormat.PNG, 90, it)
        }
      }
      CroppedImageResult(outFile.absolutePath, finalCrop.width, finalCrop.height)
    } finally {
      finalCrop.recycle()
    }
  }
}
