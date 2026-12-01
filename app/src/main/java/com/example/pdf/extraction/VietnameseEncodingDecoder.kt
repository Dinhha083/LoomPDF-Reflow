package com.example.pdf.extraction

import java.text.Normalizer
import java.util.Locale

/**
 * Decodes legacy Vietnamese encodings (TCVN3 / ABC) encountered in older Vietnamese PDFs
 * (such as `.VnTime`, `.VnArial`, `.VnCenturySchoolbook`, `.VnTimeH`) into normalized
 * Unicode NFC strings, while leaving genuine Unicode fonts untouched.
 */
object VietnameseEncodingDecoder {

  private val tcvn3Map: Map<Char, Char> = mapOf(
    '\u00A1' to 'Ă',
    '\u00A2' to 'Â',
    '\u00A3' to 'Ê',
    '\u00A4' to 'Ô',
    '\u00A5' to 'Ơ',
    '\u00A6' to 'Ư',
    '\u00A7' to 'Đ',
    '\u00A8' to 'ă',
    '\u00A9' to 'â',
    '\u00AA' to 'ê',
    '\u00AB' to 'ô',
    '\u00AC' to 'ơ',
    '\u00AD' to 'ư',
    '\u00AE' to 'đ',
    // a + tone
    '\u00B5' to 'à',
    '\u00B6' to 'ả',
    '\u00B7' to 'ã',
    '\u00B8' to 'á',
    '\u00B9' to 'ạ',
    // ă + tone
    '\u00BB' to 'ằ',
    '\u00BC' to 'ẳ',
    '\u00BD' to 'ẵ',
    '\u00BE' to 'ắ',
    '\u00C6' to 'ặ',
    // â + tone
    '\u00C7' to 'ầ',
    '\u00C8' to 'ẩ',
    '\u00C9' to 'ẫ',
    '\u00CA' to 'ấ',
    '\u00CB' to 'ậ',
    // e + tone
    '\u00CC' to 'è',
    '\u00CE' to 'ẻ',
    '\u00CF' to 'ẽ',
    '\u00D0' to 'é',
    '\u00D1' to 'ẹ',
    // ê + tone
    '\u00D2' to 'ề',
    '\u00D3' to 'ể',
    '\u00D4' to 'ễ',
    '\u00D5' to 'ế',
    '\u00D6' to 'ệ',
    // i + tone
    '\u00D7' to 'ì',
    '\u00D8' to 'ỉ',
    '\u00DC' to 'ĩ',
    '\u00DD' to 'í',
    '\u00DE' to 'ị',
    // o + tone
    '\u00DF' to 'ò',
    '\u00E1' to 'ỏ',
    '\u00E2' to 'õ',
    '\u00E3' to 'ó',
    '\u00E4' to 'ọ',
    // ô + tone
    '\u00E5' to 'ồ',
    '\u00E6' to 'ổ',
    '\u00E7' to 'ỗ',
    '\u00E8' to 'ố',
    '\u00E9' to 'ộ',
    // ơ + tone
    '\u00EA' to 'ờ',
    '\u00EB' to 'ở',
    '\u00EC' to 'ỡ',
    '\u00ED' to 'ớ',
    '\u00EE' to 'ợ',
    // u + tone
    '\u00EF' to 'ù',
    '\u00F1' to 'ủ',
    '\u00F2' to 'ũ',
    '\u00F3' to 'ú',
    '\u00F4' to 'ụ',
    // ư + tone
    '\u00F5' to 'ừ',
    '\u00F6' to 'ử',
    '\u00F7' to 'ữ',
    '\u00F8' to 'ứ',
    '\u00F9' to 'ự',
    // y + tone
    '\u00FA' to 'ỳ',
    '\u00FB' to 'ỷ',
    '\u00FC' to 'ỹ',
    '\u00FD' to 'ý',
    '\u00FE' to 'ỵ',
  )

  // Unambiguous TCVN3-only bytes that NEVER appear in normal Unicode Vietnamese prose
  private val strictTcvn3Markers = setOf(
    '\u00A7', '\u00A8', '\u00A9', '\u00AA', '\u00AB', '\u00AC', '\u00AD', '\u00AE',
    '\u00B5', '\u00B6', '\u00B7', '\u00B8', '\u00B9', '\u00BB', '\u00BC', '\u00BD',
    '\u00BE', '\u00C6', '\u00C7', '\u00C8', '\u00CA', '\u00CB', '\u00D2', '\u00D5',
    '\u00D6', '\u00D7', '\u00D8', '\u00DE', '\u00E5', '\u00E6', '\u00EB', '\u00EE',
    '\u00EF', '\u00F1', '\u00F5', '\u00F6', '\u00F8', '\u00F9', '\u00FE',
  )

  fun isTcvn3Font(fontName: String?): Boolean {
    if (fontName.isNullOrBlank()) return false
    val clean = fontName.substringAfter('+').lowercase(Locale.ROOT)
    return clean.startsWith(".vn") ||
      clean.contains("tcvn") ||
      (clean.startsWith("vn") && (clean.contains("time") || clean.contains("arial") || clean.contains("century") || clean.contains("helv") || clean.contains("avant")))
  }

  fun isAllCapsTcvn3Font(fontName: String?): Boolean {
    if (fontName.isNullOrBlank()) return false
    val cleanBase = fontName.substringAfter('+').substringBefore(',').substringBefore('-')
    return isTcvn3Font(fontName) && cleanBase.endsWith("H")
  }

  fun isSymbolFont(fontName: String?): Boolean {
    if (fontName.isNullOrBlank()) return false
    val lower = fontName.lowercase(Locale.ROOT)
    return lower.contains("symbol") || lower.contains("wingding") || lower.contains("dingbat")
  }

  fun looksLikeTcvn3Text(text: String): Boolean {
    if (text.isEmpty()) return false
    val hasUnicodeVi = text.any { it.code in 0x0102..0x1EFF }
    if (hasUnicodeVi) return false
    var hits = 0
    for (ch in text) {
      if (ch in strictTcvn3Markers) hits++
    }
    return hits >= 1
  }

  fun decodeIfNeeded(text: String, fontName: String?): Pair<String, String> {
    if (text.isEmpty()) return "" to "empty"

    if (isSymbolFont(fontName)) {
      val mapped = decodeSymbolChars(text)
      return normalizeUnicodeNfc(mapped) to "Symbol"
    }

    // Never run TCVN3 decoding on known Unicode fonts (Times New Roman, Arial, UTM, Helvetica, etc.)
    val explicitTcvn3Font = isTcvn3Font(fontName)
    val unknownFontTcvn3 = fontName.isNullOrBlank() && looksLikeTcvn3Text(text)
    if (!explicitTcvn3Font && !unknownFontTcvn3) {
      return normalizeUnicodeNfc(text) to "Unicode"
    }

    val sb = StringBuilder(text.length)
    for (i in text.indices) {
      val ch = text[i]
      // Preserve micro unit symbol `µL` / `µg` when PDF embeds 0x00B5 in `.VnArial`
      if (ch == '\u00B5' && i + 1 < text.length && (text[i + 1] == 'L' || text[i + 1] == 'l' || text[i + 1] == 'g' || text[i + 1] == 'm')) {
        sb.append('µ')
      } else {
        sb.append(tcvn3Map[ch] ?: ch)
      }
    }
    var decoded = sb.toString()
    if (isAllCapsTcvn3Font(fontName)) {
      decoded = decoded.uppercase(Locale.forLanguageTag("vi"))
    }
    return normalizeUnicodeNfc(decoded) to if (isAllCapsTcvn3Font(fontName)) "TCVN3-AllCaps" else "TCVN3"
  }

  private fun decodeSymbolChars(text: String): String {
    val sb = StringBuilder(text.length)
    for (ch in text) {
      val mapped = when (ch) {
        '\uF02D' -> '-'
        '\uF02B' -> '+'
        '\uF0B7' -> '•'
        '\uF0AE' -> '→'
        '\uF0A3' -> '≤'
        '\uF0B3' -> '≥'
        '\uF0B9' -> '≠'
        '\uF06D', 'm' -> 'µ'
        '\uF020' -> ' '
        else -> ch
      }
      sb.append(mapped)
    }
    return sb.toString()
  }

  private val combiningMarkRegex = Regex("""[ \t]+([\u0300-\u036F\u1AB0-\u1AFF])""")

  fun isCombiningOnly(text: String): Boolean {
    if (text.isEmpty()) return false
    return text.all { ch ->
      ch.code in 0x0300..0x036F ||
        ch.code in 0x1AB0..0x1AFF ||
        Character.getType(ch) == Character.NON_SPACING_MARK.toInt()
    }
  }

  fun normalizeUnicodeNfc(text: String): String {
    if (text.isEmpty()) return text
    var cleaned = text
      .replace('\u00A0', ' ')
      .replace("\uF02D", "-")
      .replace("\uF02B", "+")
      .replace("\uF0B7", "•")
      .replace("\uF0AE", "→")
      .replace("\uF0A3", "≤")
      .replace("\uF0B3", "≥")
      .replace("\uF0B9", "≠")
      .replace("\uF06D", "µ")
    if (cleaned.any { it.code in 0x0300..0x036F || it.code in 0x1AB0..0x1AFF }) {
      cleaned = combiningMarkRegex.replace(cleaned, "$1")
    }
    return Normalizer.normalize(cleaned, Normalizer.Form.NFC)
  }
}
