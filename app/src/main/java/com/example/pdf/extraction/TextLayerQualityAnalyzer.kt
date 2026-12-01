package com.example.pdf.extraction

import java.util.Locale

/**
 * Lightweight token quality checks for detecting corrupted embedded OCR layers
 * inside scanned PDFs (without bundling any OCR engine).
 */
object TextLayerQualityAnalyzer {

  private val brokenPunctChars = charArrayOf(
    '€', '¥', '¢', '\\', '{', '}', '|', '~', ';', '&', '>', '<', '^', '*', '`',
  )

  private val allowedAlphaNumMedical = setOf(
    "spo2", "fev1", "fvc", "co2", "o2", "h5n1", "h1n1", "covid19", "b1", "b2", "b6", "b12",
    "t3", "t4", "igg", "igm", "iga", "ige", "il6", "cd4", "cd8", "ph", "kpa", "mmhg", "hb1ac",
  )

  fun isGarbledToken(tok: String): Boolean {
    if ('\uFFFD' in tok) return true
    val hasLetter = tok.any { it.isLetter() }
    if (!hasLetter) return false
    val lower = tok.lowercase(Locale.ROOT).trim('.', ',', ':', ';', '(', ')', '"', '\'', '!', '?', '–', '-')
    if (lower in allowedAlphaNumMedical) return false

    val core = tok.trim('.', ',', ':', ';', '(', ')')
    if (core.length >= 3) {
      val middle = core.substring(1, core.length - 1)
      val hasDigitInMiddle = middle.any { it.isDigit() }
      val isKnownPattern = core.contains('-') || core.contains('/') || core.contains('.') ||
        core.matches(Regex("""^\d+[a-zA-Z]+$""")) ||
        core.matches(Regex("""^[A-Za-z]{1,4}\d{1,3}[A-Za-z]?$"""))
      if (hasDigitInMiddle && !isKnownPattern) return true
    }

    val inner = if (core.length >= 3) core.substring(1, core.length - 1) else core
    if (inner.any { it in brokenPunctChars }) return true
    if (tok.any { it in charArrayOf('€', '¥', '¢', '\\', '{', '}', '|', '~', '^') }) return true

    val combiningCount = tok.count { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
    if (combiningCount >= 2 && tok.length <= 4) return true

    return false
  }
}
