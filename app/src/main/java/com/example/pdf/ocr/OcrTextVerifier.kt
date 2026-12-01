package com.example.pdf.ocr

import com.example.pdf.model.OcrVerificationMetrics
import com.example.pdf.model.ReflowBoundingBox
import com.example.pdf.model.TextLayerSelectionDecision
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class NormalizedTextLine(
  val text: String,
  val bounds: ReflowBoundingBox,
  val baselineY: Float,
  val confidence: Float? = null,
)

/**
 * Verifies an embedded PDF OCR text layer (e.g. ABBYY FineReader) against text recognized directly
 * from the rendered page bitmap (Image Layer) using line-by-line and region-by-region alignment.
 *
 * Neither source is assumed unconditionally superior: accurate ABBYY layers with clean Vietnamese
 * diacritics and full coverage are retained, while corrupted, truncated, missing, or misordered
 * embedded OCR layers are replaced by the Image-OCR layer.
 */
object OcrTextVerifier {

  private val whitespaceRegex = Regex("""\s+""")
  private val numericTokenRegex = Regex("""\d+(?:[.,:/\-]\d+)*""")
  private val brokenPunctChars = charArrayOf('€', '¥', '¢', '\\', '{', '}', '|', '~', ';', '&', '>', '<', '^', '*', '`')
  private val validSingleCharVietnamese = setOf("a", "à", "á", "ả", "ã", "ạ", "e", "è", "é", "ê", "ì", "í", "o", "ò", "ó", "ô", "ơ", "u", "ù", "ú", "ư", "y", "ý", "đ")
  private val allowedAlphaNumMedical = setOf(
    "spo2", "fev1", "fvc", "co2", "o2", "h5n1", "h1n1", "covid19", "b1", "b2", "b6", "b12",
    "t3", "t4", "igg", "igm", "iga", "ige", "il6", "cd4", "cd8", "ph", "kpa", "mmhg", "hb1ac",
  )

  fun toNormalizedOcrLines(
    observation: OcrPageObservation,
    pageWidthPt: Float,
    pageHeightPt: Float,
  ): List<NormalizedTextLine> {
    if (observation.widthPx <= 0 || observation.heightPx <= 0) return emptyList()
    val scaleX = observation.widthPx.toFloat() / pageWidthPt.coerceAtLeast(1f)
    val scaleY = observation.heightPx.toFloat() / pageHeightPt.coerceAtLeast(1f)
    return observation.lines.mapNotNull { line ->
      val text = Normalizer.normalize(line.text.trim(), Normalizer.Form.NFC)
      if (text.isBlank()) return@mapNotNull null
      val box = ReflowBoundingBox(
        left = (line.boundsPx.left / scaleX).coerceIn(0f, pageWidthPt),
        top = (line.boundsPx.top / scaleY).coerceIn(0f, pageHeightPt),
        right = (line.boundsPx.right / scaleX).coerceIn(0f, pageWidthPt),
        bottom = (line.boundsPx.bottom / scaleY).coerceIn(0f, pageHeightPt),
      )
      NormalizedTextLine(
        text = text,
        bounds = box,
        baselineY = box.bottom - box.height * 0.16f,
        confidence = line.confidence,
      )
    }
  }

  fun verifyAndSelect(
    embeddedLines: List<NormalizedTextLine>,
    imageOcrLines: List<NormalizedTextLine>,
    pageWidthPt: Float,
    pageHeightPt: Float,
  ): OcrVerificationMetrics {
    val embNonEmpty = embeddedLines.filter { it.text.isNotBlank() }
    val ocrNonEmpty = imageOcrLines.filter { it.text.isNotBlank() }

    if (embNonEmpty.isEmpty() && ocrNonEmpty.isEmpty()) {
      return OcrVerificationMetrics(
        embeddedQualityScore = 0f,
        imageOcrQualityScore = 0f,
        lineSimilarityScore = 1f,
        regionCoverageScore = 1f,
        vietnameseDiacriticScore = 1f,
        numericConsistencyScore = 1f,
        readingOrderScore = 1f,
        missingTextRatio = 0f,
        decision = TextLayerSelectionDecision.SCANNED_NO_TEXT,
        reason = "Neither embedded layer nor image OCR found readable text.",
      )
    }

    if (embNonEmpty.isEmpty()) {
      val ocrHealth = evaluateSourceHealth(ocrNonEmpty, pageWidthPt, pageHeightPt)
      return OcrVerificationMetrics(
        embeddedQualityScore = 0f,
        imageOcrQualityScore = ocrHealth.overallScore,
        lineSimilarityScore = 0f,
        regionCoverageScore = 0f,
        vietnameseDiacriticScore = ocrHealth.vietnameseRichness,
        numericConsistencyScore = ocrHealth.numericHealth,
        readingOrderScore = ocrHealth.readingOrderHealth,
        missingTextRatio = 1f,
        decision = TextLayerSelectionDecision.IMAGE_OCR_FROM_SCAN_ONLY,
        reason = "Embedded text layer is empty; using Image-OCR text (${ocrNonEmpty.size} lines).",
      )
    }

    if (ocrNonEmpty.isEmpty()) {
      val embHealth = evaluateSourceHealth(embNonEmpty, pageWidthPt, pageHeightPt)
      return OcrVerificationMetrics(
        embeddedQualityScore = embHealth.overallScore,
        imageOcrQualityScore = 0f,
        lineSimilarityScore = 0f,
        regionCoverageScore = 1f,
        vietnameseDiacriticScore = embHealth.vietnameseRichness,
        numericConsistencyScore = embHealth.numericHealth,
        readingOrderScore = embHealth.readingOrderHealth,
        missingTextRatio = 0f,
        decision = TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT,
        reason = "Image OCR produced no lines; keeping embedded text layer.",
      )
    }

    // 1. Align lines spatially between Image OCR and Embedded Text Layer
    val alignment = alignLinesByRegion(embNonEmpty, ocrNonEmpty, pageWidthPt, pageHeightPt)

    // 2. Intrinsic health of each source
    val embHealth = evaluateSourceHealth(embNonEmpty, pageWidthPt, pageHeightPt)
    val ocrHealth = evaluateSourceHealth(ocrNonEmpty, pageWidthPt, pageHeightPt)

    // 3. Relative Vietnamese diacritic preservation across aligned line pairs
    val diacriticComparison = compareVietnameseDiacritics(alignment.matchedPairs)
    val embViScore = (embHealth.vietnameseRichness * 0.55f + diacriticComparison.embeddedRelativeScore * 0.45f).coerceIn(0f, 1f)
    val ocrViScore = (ocrHealth.vietnameseRichness * 0.55f + diacriticComparison.ocrRelativeScore * 0.45f).coerceIn(0f, 1f)

    // 4. Numeric & data consistency across aligned pairs
    val numComparison = compareNumericTokens(alignment.matchedPairs, embNonEmpty, ocrNonEmpty)

    // 5. Coverage (detect missing lines/regions in either source)
    val embCoverageOfOcr = alignment.ocrLinesCoveredRatio
    val ocrCoverageOfEmb = alignment.embeddedLinesCoveredRatio
    val missingInEmbeddedRatio = (1f - embCoverageOfOcr).coerceIn(0f, 1f)
    val missingInOcrRatio = (1f - ocrCoverageOfEmb).coerceIn(0f, 1f)

    // 6. Reading order score (embedded vs image OCR)
    val embOrderScore = embHealth.readingOrderHealth
    val ocrOrderScore = ocrHealth.readingOrderHealth

    // 7. Combine multi-factor quality scores (0..1)
    val embScore = (
      embHealth.cleanTokenRatio * 0.30f +
        embCoverageOfOcr * 0.24f +
        embViScore * 0.20f +
        numComparison.embeddedNumericScore * 0.14f +
        embOrderScore * 0.12f -
        embHealth.severeNoisePenalty
      ).coerceIn(0f, 1f)

    val ocrConfBonus = (ocrHealth.avgConfidence?.let { ((it - 0.70f) * 0.15f).coerceIn(-0.08f, 0.05f) } ?: 0f)
    val ocrScore = (
      ocrHealth.cleanTokenRatio * 0.30f +
        ocrCoverageOfEmb * 0.24f +
        ocrViScore * 0.20f +
        numComparison.ocrNumericScore * 0.14f +
        ocrOrderScore * 0.12f +
        ocrConfBonus -
        ocrHealth.severeNoisePenalty
      ).coerceIn(0f, 1f)

    // Determine selection without bias toward ML Kit
    val reasons = mutableListOf<String>()
    if (embHealth.garbleRatio >= 0.06f || embHealth.replacementCount >= 2) {
      reasons.add("embedded OCR noise ${(embHealth.garbleRatio * 100).toInt()}%")
    }
    if (missingInEmbeddedRatio >= 0.18f && ocrHealth.cleanTokenRatio >= 0.80f) {
      reasons.add("embedded missing ${(missingInEmbeddedRatio * 100).toInt()}% of image lines")
    }
    if (diacriticComparison.embeddedRelativeScore + 0.12f < diacriticComparison.ocrRelativeScore) {
      reasons.add("embedded Vietnamese diacritic errors")
    }
    if (diacriticComparison.ocrRelativeScore + 0.12f < diacriticComparison.embeddedRelativeScore) {
      reasons.add("embedded preserves better Vietnamese diacritics")
    }
    if (numComparison.embeddedNumericScore + 0.12f < numComparison.ocrNumericScore) {
      reasons.add("embedded numeric corruption")
    }
    if (embOrderScore + 0.15f < ocrOrderScore) {
      reasons.add("embedded reading-order anomaly")
    }

    val embeddedClearlyBroken = (embHealth.garbleRatio >= 0.07f || embHealth.replacementCount >= 2) &&
      ocrHealth.garbleRatio < embHealth.garbleRatio * 0.65f
    val embeddedMissingSubstantialText = missingInEmbeddedRatio >= 0.20f &&
      ocrHealth.cleanTokenRatio >= 0.78f &&
      missingInOcrRatio < missingInEmbeddedRatio

    val chooseImageOcr = when {
      // If Image OCR has much worse Vietnamese diacritics or heavy noise while embedded is clean -> keep embedded!
      embHealth.garbleRatio < 0.03f &&
        missingInEmbeddedRatio < 0.10f &&
        embOrderScore >= 0.82f &&
        diacriticComparison.embeddedRelativeScore >= diacriticComparison.ocrRelativeScore + 0.08f -> false
      embeddedClearlyBroken && ocrScore >= embScore - 0.02f -> true
      embeddedMissingSubstantialText && ocrScore >= embScore -> true
      ocrScore > embScore + 0.04f -> true
      else -> false
    }

    val decision = if (chooseImageOcr) {
      TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED
    } else {
      TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT
    }

    val reasonText = if (reasons.isEmpty()) {
      if (decision == TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT) {
        "Embedded OCR verified accurate against Image OCR (similarity ${(alignment.avgLineSimilarity * 100).toInt()}%)."
      } else {
        "Image OCR scored higher (${(ocrScore * 100).toInt()}% vs ${(embScore * 100).toInt()}%)."
      }
    } else {
      val prefix = if (decision == TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED) {
        "Selected Image OCR: "
      } else {
        "Kept Embedded OCR: "
      }
      prefix + reasons.joinToString("; ")
    }

    return OcrVerificationMetrics(
      embeddedQualityScore = embScore,
      imageOcrQualityScore = ocrScore,
      lineSimilarityScore = alignment.avgLineSimilarity,
      regionCoverageScore = if (chooseImageOcr) ocrCoverageOfEmb else embCoverageOfOcr,
      vietnameseDiacriticScore = if (chooseImageOcr) ocrViScore else embViScore,
      numericConsistencyScore = if (chooseImageOcr) numComparison.ocrNumericScore else numComparison.embeddedNumericScore,
      readingOrderScore = if (chooseImageOcr) ocrOrderScore else embOrderScore,
      missingTextRatio = missingInEmbeddedRatio,
      decision = decision,
      reason = reasonText,
    )
  }

  private data class MatchedLinePair(
    val embedded: NormalizedTextLine,
    val ocr: NormalizedTextLine,
    val similarity: Float,
  )

  private data class AlignmentResult(
    val matchedPairs: List<MatchedLinePair>,
    val ocrLinesCoveredRatio: Float,
    val embeddedLinesCoveredRatio: Float,
    val avgLineSimilarity: Float,
  )

  private fun alignLinesByRegion(
    embeddedLines: List<NormalizedTextLine>,
    ocrLines: List<NormalizedTextLine>,
    pageWidthPt: Float,
    pageHeightPt: Float,
  ): AlignmentResult {
    // Group overlapping embedded lines within the same vertical & column band to handle minor segmentation diffs
    val matchedPairs = mutableListOf<MatchedLinePair>()
    val matchedEmbIndices = mutableSetOf<Int>()
    var coveredOcrChars = 0
    val totalOcrChars = ocrLines.sumOf { it.text.length }.coerceAtLeast(1)

    for (ocrLine in ocrLines) {
      val oBox = ocrLine.bounds
      val oHeight = oBox.height.coerceAtLeast(8f)
      val candidates = embeddedLines.withIndex().filter { (_, emb) ->
        val eBox = emb.bounds
        val vOverlap = min(oBox.bottom, eBox.bottom) - max(oBox.top, eBox.top)
        val minH = min(oHeight, eBox.height.coerceAtLeast(8f))
        val verticalMatch = vOverlap >= minH * 0.25f || abs(oBox.centerY - eBox.centerY) <= max(oHeight, 10f) * 0.65f
        val hGap = when {
          oBox.right < eBox.left -> eBox.left - oBox.right
          eBox.right < oBox.left -> oBox.left - eBox.right
          else -> 0f
        }
        val horizontalMatch = hGap <= pageWidthPt * 0.12f
        verticalMatch && horizontalMatch
      }

      if (candidates.isNotEmpty()) {
        // Combine candidate embedded segments in that same horizontal band if they overlap the OCR line horizontally
        val overlappingHoriz = candidates.filter { (_, emb) ->
          val hOverlap = min(oBox.right, emb.bounds.right) - max(oBox.left, emb.bounds.left)
          hOverlap >= min(oBox.width, emb.bounds.width).coerceAtLeast(8f) * 0.20f
        }.ifEmpty { candidates }

        overlappingHoriz.forEach { matchedEmbIndices.add(it.index) }
        val combinedEmbText = overlappingHoriz
          .sortedBy { it.value.bounds.left }
          .joinToString(" ") { it.value.text }
        val combinedEmbBox = ReflowBoundingBox(
          left = overlappingHoriz.minOf { it.value.bounds.left },
          top = overlappingHoriz.minOf { it.value.bounds.top },
          right = overlappingHoriz.maxOf { it.value.bounds.right },
          bottom = overlappingHoriz.maxOf { it.value.bounds.bottom },
        )
        val mergedEmbLine = NormalizedTextLine(
          text = combinedEmbText,
          bounds = combinedEmbBox,
          baselineY = overlappingHoriz.map { it.value.baselineY }.average().toFloat(),
        )
        val sim = computeLineSimilarity(combinedEmbText, ocrLine.text)
        matchedPairs.add(MatchedLinePair(mergedEmbLine, ocrLine, sim))

        val lengthRatio = (combinedEmbText.length.toFloat() / ocrLine.text.length.coerceAtLeast(1)).coerceIn(0f, 1f)
        // Only count as full coverage if embedded actually contains meaningful words in that line
        coveredOcrChars += (ocrLine.text.length * lengthRatio).toInt()
      }
    }

    val totalEmbChars = embeddedLines.sumOf { it.text.length }.coerceAtLeast(1)
    val coveredEmbChars = embeddedLines
      .filterIndexed { idx, _ -> idx in matchedEmbIndices }
      .sumOf { it.text.length }

    val avgSim = if (matchedPairs.isNotEmpty()) {
      matchedPairs.map { it.similarity }.average().toFloat()
    } else 0f

    return AlignmentResult(
      matchedPairs = matchedPairs,
      ocrLinesCoveredRatio = (coveredOcrChars.toFloat() / totalOcrChars.toFloat()).coerceIn(0f, 1f),
      embeddedLinesCoveredRatio = (coveredEmbChars.toFloat() / totalEmbChars.toFloat()).coerceIn(0f, 1f),
      avgLineSimilarity = avgSim,
    )
  }

  private data class SourceHealth(
    val cleanTokenRatio: Float,
    val garbleRatio: Float,
    val replacementCount: Int,
    val vietnameseRichness: Float,
    val numericHealth: Float,
    val readingOrderHealth: Float,
    val avgConfidence: Float?,
    val severeNoisePenalty: Float,
    val overallScore: Float,
  )

  private fun evaluateSourceHealth(
    lines: List<NormalizedTextLine>,
    pageWidthPt: Float,
    pageHeightPt: Float,
  ): SourceHealth {
    val fullText = lines.joinToString("\n") { it.text }
    val replacementCount = fullText.count { it == '\uFFFD' }
    val allTokens = fullText.split(whitespaceRegex).filter { it.isNotEmpty() }
    val multiCharTokens = allTokens.filter { it.length >= 2 }

    var garbledCount = 0
    for (tok in multiCharTokens) {
      if (isGarbledToken(tok)) garbledCount++
    }
    // Check excessive isolated 1-char fragments (classic broken OCR like "n g ư ờ i" or stray glyphs)
    val suspiciousSingleChars = allTokens.count { tok ->
      tok.length == 1 && tok[0].isLetter() && tok.lowercase(Locale.ROOT) !in validSingleCharVietnamese
    }
    val singleCharNoiseRatio = if (allTokens.size >= 8) {
      (suspiciousSingleChars.toFloat() / allTokens.size.toFloat()).let { if (it > 0.22f) it - 0.15f else 0f }
    } else 0f

    val garbleRatio = if (multiCharTokens.isNotEmpty()) {
      (garbledCount.toFloat() / multiCharTokens.size.toFloat()) + singleCharNoiseRatio
    } else if (replacementCount > 0) 1f else 0f

    val cleanTokenRatio = (1f - garbleRatio * 1.4f - (replacementCount * 0.04f)).coerceIn(0f, 1f)

    // Vietnamese diacritic richness among alphabetic characters
    val letterChars = fullText.count { it.isLetter() }.coerceAtLeast(1)
    val viAccentedChars = fullText.count { it.code in 0x00C0..0x1EF9 }
    val viRatio = (viAccentedChars.toFloat() / letterChars.toFloat())
    // Typical Vietnamese prose has ~18%-38% accented letters; map smoothly to 0..1 (neutral 0.75 for pure English/digits)
    val vietnameseRichness = when {
      viAccentedChars == 0 && letterChars > 20 -> 0.55f
      viRatio >= 0.12f -> (0.72f + (viRatio - 0.12f) * 1.2f).coerceIn(0.72f, 1f)
      else -> (0.55f + viRatio * 1.4f).coerceIn(0.55f, 0.75f)
    }

    // Numeric health: check for letter-in-number corruptions (e.g. "1O0", "39,S", "l20")
    val mixedNumericTokens = allTokens.filter { tok ->
      tok.any { it.isDigit() } && tok.any { it.isLetter() }
    }
    val corruptedNumbers = mixedNumericTokens.count { tok ->
      val lower = tok.lowercase(Locale.ROOT).trim('.', ',', ';', ':', ')', '(', '%')
      lower !in allowedAlphaNumMedical &&
        !lower.matches(Regex("""^\d+(mg|ml|g|kg|l|cm|mm|m|h|s|giờ|phút|ngày|tuần|tháng|năm|pt|dp|px|x)$""")) &&
        !lower.matches(Regex("""^[a-z]\d{1,2}$""")) &&
        !lower.matches(Regex("""^\d+\.$""")) &&
        tok.any { it in charArrayOf('O', 'o', 'l', 'I', 'S', '$') }
    }
    val totalNumLike = allTokens.count { it.any { c -> c.isDigit() } }.coerceAtLeast(1)
    val numericHealth = (1f - (corruptedNumbers.toFloat() / totalNumLike.toFloat()) * 1.5f).coerceIn(0f, 1f)

    // Reading order health: detect vertical reversals within same column & severe bounding box overlaps
    val readingOrderHealth = evaluateReadingOrder(lines, pageWidthPt, pageHeightPt)

    val confidences = lines.mapNotNull { it.confidence }
    val avgConf = if (confidences.isNotEmpty()) confidences.average().toFloat() else null

    val severeNoisePenalty = when {
      replacementCount >= 3 || garbleRatio >= 0.18f -> 0.25f
      replacementCount >= 1 || garbleRatio >= 0.08f -> 0.12f
      else -> 0f
    }

    val overall = (
      cleanTokenRatio * 0.40f +
        vietnameseRichness * 0.25f +
        numericHealth * 0.20f +
        readingOrderHealth * 0.15f -
        severeNoisePenalty
      ).coerceIn(0f, 1f)

    return SourceHealth(
      cleanTokenRatio = cleanTokenRatio,
      garbleRatio = garbleRatio.coerceIn(0f, 1f),
      replacementCount = replacementCount,
      vietnameseRichness = vietnameseRichness,
      numericHealth = numericHealth,
      readingOrderHealth = readingOrderHealth,
      avgConfidence = avgConf,
      severeNoisePenalty = severeNoisePenalty,
      overallScore = overall,
    )
  }

  fun isGarbledToken(tok: String): Boolean {
    if ('\uFFFD' in tok) return true
    val hasLetter = tok.any { it.isLetter() }
    if (!hasLetter) return false
    val lower = tok.lowercase(Locale.ROOT).trim('.', ',', ':', ';', '(', ')', '"', '\'', '!', '?', '–', '-')
    if (lower in allowedAlphaNumMedical) return false

    // Internal digit sandwiched inside letters (e.g. "TR1eu", "ph6i", "b3nh", "m1ch", "c0ng")
    val core = tok.trim('.', ',', ':', ';', '(', ')')
    if (core.length >= 3) {
      val middle = core.substring(1, core.length - 1)
      val hasDigitInMiddle = middle.any { it.isDigit() }
      val isKnownPattern = core.contains('-') || core.contains('/') || core.contains('.') ||
        core.matches(Regex("""^\d+[a-zA-Z]+$""")) ||
        core.matches(Regex("""^[A-Za-z]{1,4}\d{1,3}[A-Za-z]?$"""))
      if (hasDigitInMiddle && !isKnownPattern) return true
    }

    // Broken OCR punctuation glued inside a word
    val inner = if (core.length >= 3) core.substring(1, core.length - 1) else core
    if (inner.any { it in brokenPunctChars }) return true
    if (tok.any { it in charArrayOf('€', '¥', '¢', '\\', '{', '}', '|', '~', '^') }) return true

    // Isolated combining marks not attached to a base letter or malformed multiple consecutive accents
    val combiningCount = tok.count { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
    if (combiningCount >= 2 && tok.length <= 4) return true

    return false
  }

  private fun evaluateReadingOrder(
    lines: List<NormalizedTextLine>,
    pageWidthPt: Float,
    pageHeightPt: Float,
  ): Float {
    if (lines.size <= 2) return 1f
    val midX = pageWidthPt * 0.5f
    var anomalies = 0

    for (i in 1 until lines.size) {
      val prev = lines[i - 1]
      val curr = lines[i]
      val lineH = max(prev.bounds.height, curr.bounds.height).coerceIn(8f, 30f)

      // 1. Overlapping lines with different text (duplicate/corrupted overlay boxes)
      val xOverlap = min(prev.bounds.right, curr.bounds.right) - max(prev.bounds.left, curr.bounds.left)
      val yOverlap = min(prev.bounds.bottom, curr.bounds.bottom) - max(prev.bounds.top, curr.bounds.top)
      if (xOverlap > min(prev.bounds.width, curr.bounds.width) * 0.55f &&
        yOverlap > lineH * 0.55f &&
        prev.text != curr.text
      ) {
        anomalies++
      }

      // 2. Large upward jump within the same horizontal column (not a column-1 -> column-2 transition)
      val sameColumnSide = (prev.bounds.centerX < midX && curr.bounds.centerX < midX + pageWidthPt * 0.08f) ||
        (prev.bounds.centerX >= midX - pageWidthPt * 0.08f && curr.bounds.centerX >= midX - pageWidthPt * 0.08f)
      val horizontalOverlap = xOverlap > 0f
      if ((sameColumnSide || horizontalOverlap) && curr.baselineY < prev.baselineY - lineH * 1.4f) {
        // Ignore a legitimate column-1 -> column-2 switch
        val isColumnSwitch = prev.bounds.right <= midX + 12f && curr.bounds.left >= midX - 12f
        if (!isColumnSwitch) {
          anomalies++
        }
      }
    }

    val anomalyRatio = anomalies.toFloat() / (lines.size - 1).toFloat()
    return (1f - anomalyRatio * 2.0f).coerceIn(0f, 1f)
  }

  private data class DiacriticComparison(
    val embeddedRelativeScore: Float,
    val ocrRelativeScore: Float,
  )

  private fun compareVietnameseDiacritics(pairs: List<MatchedLinePair>): DiacriticComparison {
    if (pairs.isEmpty()) return DiacriticComparison(0.75f, 0.75f)
    var embWins = 0f
    var ocrWins = 0f
    var totalCompared = 0f

    for (pair in pairs) {
      val embAccents = pair.embedded.text.count { it.code in 0x00C0..0x1EF9 }
      val ocrAccents = pair.ocr.text.count { it.code in 0x00C0..0x1EF9 }
      val embGarbled = pair.embedded.text.split(whitespaceRegex).count { isGarbledToken(it) }
      val ocrGarbled = pair.ocr.text.split(whitespaceRegex).count { isGarbledToken(it) }
      val embBase = foldVietnameseAccents(pair.embedded.text.lowercase(Locale.ROOT))
      val ocrBase = foldVietnameseAccents(pair.ocr.text.lowercase(Locale.ROOT))

      // Only compare accent fidelity on lines that represent roughly the same underlying words
      if (computeLineSimilarity(embBase, ocrBase) >= 0.45f) {
        totalCompared += 1f
        val embCleanAccents = (embAccents - embGarbled * 2).coerceAtLeast(0)
        val ocrCleanAccents = (ocrAccents - ocrGarbled * 2).coerceAtLeast(0)
        when {
          embCleanAccents > ocrCleanAccents + 1 -> embWins += 1f
          ocrCleanAccents > embCleanAccents + 1 -> ocrWins += 1f
          embGarbled == 0 && ocrGarbled == 0 -> {
            embWins += 0.85f
            ocrWins += 0.85f
          }
          embGarbled < ocrGarbled -> embWins += 0.9f
          ocrGarbled < embGarbled -> ocrWins += 0.9f
        }
      }
    }

    if (totalCompared == 0f) return DiacriticComparison(0.75f, 0.75f)
    return DiacriticComparison(
      embeddedRelativeScore = (embWins / totalCompared).coerceIn(0f, 1f),
      ocrRelativeScore = (ocrWins / totalCompared).coerceIn(0f, 1f),
    )
  }

  private data class NumericComparison(
    val embeddedNumericScore: Float,
    val ocrNumericScore: Float,
  )

  private fun compareNumericTokens(
    pairs: List<MatchedLinePair>,
    allEmbedded: List<NormalizedTextLine>,
    allOcr: List<NormalizedTextLine>,
  ): NumericComparison {
    val embNumsAll = allEmbedded.flatMap { numericTokenRegex.findAll(it.text).map { m -> m.value }.toList() }
    val ocrNumsAll = allOcr.flatMap { numericTokenRegex.findAll(it.text).map { m -> m.value }.toList() }
    if (embNumsAll.isEmpty() && ocrNumsAll.isEmpty()) {
      return NumericComparison(1f, 1f)
    }

    var embPenalty = 0f
    var ocrPenalty = 0f
    var checks = 0f

    for (pair in pairs) {
      val eNums = numericTokenRegex.findAll(pair.embedded.text).map { it.value }.toList()
      val oNums = numericTokenRegex.findAll(pair.ocr.text).map { it.value }.toList()
      if (eNums.isEmpty() && oNums.isEmpty()) continue
      checks += 1f
      val eGarbledNum = pair.embedded.text.split(whitespaceRegex).count { tok ->
        tok.any { it.isDigit() } && isGarbledToken(tok)
      }
      val oGarbledNum = pair.ocr.text.split(whitespaceRegex).count { tok ->
        tok.any { it.isDigit() } && isGarbledToken(tok)
      }
      if (eGarbledNum > 0) embPenalty += 0.8f
      if (oGarbledNum > 0) ocrPenalty += 0.8f
      if (oNums.isNotEmpty() && eNums.isEmpty()) embPenalty += 0.7f
      if (eNums.isNotEmpty() && oNums.isEmpty() && eGarbledNum == 0) ocrPenalty += 0.4f
    }

    if (checks == 0f) return NumericComparison(0.9f, 0.9f)
    return NumericComparison(
      embeddedNumericScore = (1f - embPenalty / checks).coerceIn(0f, 1f),
      ocrNumericScore = (1f - ocrPenalty / checks).coerceIn(0f, 1f),
    )
  }

  fun computeLineSimilarity(a: String, b: String): Float {
    val s1 = a.trim().replace(whitespaceRegex, " ").lowercase(Locale.ROOT)
    val s2 = b.trim().replace(whitespaceRegex, " ").lowercase(Locale.ROOT)
    if (s1 == s2) return 1f
    if (s1.isEmpty() || s2.isEmpty()) return 0f

    // Token overlap + normalized edit distance
    val t1 = s1.split(' ').toSet()
    val t2 = s2.split(' ').toSet()
    val unionSize = (t1 + t2).size.coerceAtLeast(1)
    val jaccard = t1.intersect(t2).size.toFloat() / unionSize.toFloat()

    val maxLen = max(s1.length, s2.length)
    val dist = levenshtein(s1, s2)
    val charSim = (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 1f)
    return (charSim * 0.65f + jaccard * 0.35f).coerceIn(0f, 1f)
  }

  private fun levenshtein(a: String, b: String): Int {
    if (a.length > 220 || b.length > 220) {
      // Bound worst-case DP cost on ultra-long lines
      return levenshteinShort(a.take(220), b.take(220)) + abs(a.length - b.length)
    }
    return levenshteinShort(a, b)
  }

  private fun levenshteinShort(a: String, b: String): Int {
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
      curr[0] = i
      for (j in 1..b.length) {
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
      }
      val tmp = prev
      prev = curr
      curr = tmp
    }
    return prev[b.length]
  }

  private fun foldVietnameseAccents(input: String): String {
    val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
    val sb = StringBuilder(decomposed.length)
    for (ch in decomposed) {
      when {
        ch == 'đ' -> sb.append('d')
        ch == 'Đ' -> sb.append('D')
        Character.getType(ch) == Character.NON_SPACING_MARK.toInt() -> Unit
        else -> sb.append(ch)
      }
    }
    return sb.toString()
  }
}
