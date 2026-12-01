package com.example.ui.reader

import android.graphics.Bitmap
import android.graphics.Color
import com.example.pdf.data.AutoCropLevel
import kotlin.math.roundToInt

data class CropInsets(
  val left: Float = 0f,
  val top: Float = 0f,
  val right: Float = 0f,
  val bottom: Float = 0f,
) {
  fun clamped(): CropInsets {
    var l = left.coerceIn(0f, 0.44f)
    var r = right.coerceIn(0f, 0.44f)
    var t = top.coerceIn(0f, 0.44f)
    var b = bottom.coerceIn(0f, 0.44f)
    if (l + r > 0.84f) {
      val scale = 0.84f / (l + r)
      l *= scale
      r *= scale
    }
    if (t + b > 0.84f) {
      val scale = 0.84f / (t + b)
      t *= scale
      b *= scale
    }
    return CropInsets(l, t, r, b)
  }

  fun isEffectivelyZero(): Boolean =
    left <= 0.005f && top <= 0.005f && right <= 0.005f && bottom <= 0.005f
}

object AutoMarginCropper {

  /**
   * Scans the bitmap row-by-row using a tiny single-row buffer (avoiding multi-MB IntArray
   * allocations on low-RAM devices) and returns tight 0-padding ink bounding insets.
   */
  fun detectRawInkBounds(bitmap: Bitmap): CropInsets {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 32 || h < 32 || bitmap.isRecycled) return CropInsets()

    val stepX = (w / 140).coerceIn(2, 6)
    val stepY = (h / 180).coerceIn(2, 6)
    val rowPixels = IntArray(w)

    var minX = w
    var maxX = -1
    var minY = h
    var maxY = -1

    var y = 0
    while (y < h) {
      bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
      var x = 0
      while (x < w) {
        val c = rowPixels[x]
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        if (r < 242 || g < 242 || b < 242) {
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
        }
        x += stepX
      }
      y += stepY
    }

    if (maxX <= minX || maxY <= minY) return CropInsets()

    return CropInsets(
      left = minX.toFloat() / w.toFloat(),
      top = minY.toFloat() / h.toFloat(),
      right = (w - 1 - maxX).coerceAtLeast(0).toFloat() / w.toFloat(),
      bottom = (h - 1 - maxY).coerceAtLeast(0).toFloat() / h.toFloat(),
    ).clamped()
  }

  fun applyAutoCropLevel(rawInkBounds: CropInsets, level: AutoCropLevel): CropInsets {
    if (rawInkBounds.isEffectivelyZero() && level.extraTrimFraction <= 0f) return CropInsets()
    val delta = level.extraTrimFraction - level.paddingFraction
    return CropInsets(
      left = (rawInkBounds.left + delta).coerceAtLeast(0f),
      top = (rawInkBounds.top + delta).coerceAtLeast(0f),
      right = (rawInkBounds.right + delta).coerceAtLeast(0f),
      bottom = (rawInkBounds.bottom + delta).coerceAtLeast(0f),
    ).clamped()
  }

  fun detectContentMargins(bitmap: Bitmap, level: AutoCropLevel): CropInsets {
    return applyAutoCropLevel(detectRawInkBounds(bitmap), level)
  }

  fun detectContentMargins(bitmap: Bitmap, paddingFraction: Float = 0.022f): CropInsets {
    val raw = detectRawInkBounds(bitmap)
    if (raw.isEffectivelyZero()) return CropInsets()
    return CropInsets(
      left = (raw.left - paddingFraction).coerceAtLeast(0f),
      top = (raw.top - paddingFraction).coerceAtLeast(0f),
      right = (raw.right - paddingFraction).coerceAtLeast(0f),
      bottom = (raw.bottom - paddingFraction).coerceAtLeast(0f),
    ).clamped()
  }

  /**
   * Finds the clearest vertical whitespace gutter near the center of a 2-column page bitmap
   * inside [outerCrop], reading only the center 20% slice row-by-row for low memory usage.
   */
  fun detectColumnSplitX(bitmap: Bitmap, outerCrop: CropInsets = CropInsets()): Float {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 64 || h < 64 || bitmap.isRecycled) return 0.5f

    val safeOuter = outerCrop.clamped()
    val contentLeft = (w * safeOuter.left).roundToInt().coerceIn(0, w - 4)
    val contentRight = (w * (1f - safeOuter.right)).roundToInt().coerceIn(contentLeft + 4, w)
    val contentWidth = contentRight - contentLeft
    if (contentWidth < 32) return 0.5f

    val yStart = (h * (safeOuter.top + 0.08f)).roundToInt().coerceIn(0, h - 2)
    val yEnd = (h * (1f - safeOuter.bottom - 0.08f)).roundToInt().coerceIn(yStart + 2, h)
    val stepY = ((yEnd - yStart) / 110).coerceIn(2, 6)

    val scanStart = (contentLeft + contentWidth * 0.40f).roundToInt().coerceIn(0, w - 1)
    val scanEnd = (contentLeft + contentWidth * 0.60f).roundToInt().coerceIn(scanStart + 1, w - 1)
    val sliceWidth = scanEnd - scanStart + 1
    val inkCounts = IntArray(sliceWidth)
    val sliceRow = IntArray(sliceWidth)

    var y = yStart
    var sampledRows = 0
    while (y < yEnd) {
      bitmap.getPixels(sliceRow, 0, sliceWidth, scanStart, y, sliceWidth, 1)
      for (i in 0 until sliceWidth) {
        val c = sliceRow[i]
        if (Color.red(c) < 238 || Color.green(c) < 238 || Color.blue(c) < 238) {
          inkCounts[i]++
        }
      }
      sampledRows++
      y += stepY
    }
    if (sampledRows == 0) return 0.5f

    val halfWin = (sliceWidth / 16).coerceIn(2, 6)
    var bestX = (scanStart + scanEnd) / 2
    var bestScore = Float.MAX_VALUE
    val midX = (scanStart + scanEnd) / 2f

    for (i in 0 until sliceWidth) {
      val lo = (i - halfWin).coerceAtLeast(0)
      val hi = (i + halfWin).coerceAtMost(sliceWidth - 1)
      var sum = 0
      for (k in lo..hi) sum += inkCounts[k]
      val avgInk = sum.toFloat() / (hi - lo + 1).toFloat()
      val centerBias = kotlin.math.abs((scanStart + i) - midX) * 0.01f
      val score = avgInk + centerBias
      if (score < bestScore) {
        bestScore = score
        bestX = scanStart + i
      }
    }

    val minInkThreshold = sampledRows * 0.14f
    if (bestScore > minInkThreshold) {
      return 0.5f
    }

    return (bestX.toFloat() / w.toFloat()).coerceIn(0.42f, 0.58f)
  }

  fun columnCropInsets(
    outer: CropInsets,
    columnIndex: Int,
    splitX: Float = 0.5f,
    overlapFraction: Float = 0.014f,
  ): CropInsets {
    val safeOuter = outer.clamped()
    val clampedSplit = splitX.coerceIn(0.40f, 0.60f)
    return if (columnIndex == 0) {
      val rightCrop = (1f - (clampedSplit + overlapFraction)).coerceIn(0.32f, 0.62f)
      CropInsets(
        left = safeOuter.left,
        top = safeOuter.top,
        right = rightCrop.coerceAtLeast(safeOuter.right),
        bottom = safeOuter.bottom,
      )
    } else {
      val leftCrop = (clampedSplit - overlapFraction).coerceIn(0.32f, 0.62f)
      CropInsets(
        left = leftCrop.coerceAtLeast(safeOuter.left),
        top = safeOuter.top,
        right = safeOuter.right,
        bottom = safeOuter.bottom,
      )
    }
  }
}
