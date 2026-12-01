package com.example.pdf.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ReaderBgOledBlack
import com.example.ui.theme.ReaderBgPaper
import com.example.ui.theme.ReaderBgPureWhite
import com.example.ui.theme.ReaderBgSage
import com.example.ui.theme.ReaderBgSepia
import com.example.ui.theme.ReaderBgSlateDark
import com.example.ui.theme.ReaderTextCoolLight
import com.example.ui.theme.ReaderTextForest
import com.example.ui.theme.ReaderTextInk
import com.example.ui.theme.ReaderTextLight
import com.example.ui.theme.ReaderTextSepia
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.readingPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "loom_pdf_reading_prefs",
)

enum class DocumentAccessStatus {
  ACCESSIBLE,
  PERMISSION_REVOKED,
  MISSING,
}

enum class ReaderViewMode(val label: String) {
  ORIGINAL("Original PDF"),
  REFLOW("Reflow"),
}

enum class ReaderPaginationMode(val label: String) {
  CONTINUOUS_SCROLL("Scroll"),
  TAP_PAGED("Tap Pages"),
}

enum class OriginalScrollDirection(val label: String) {
  HORIZONTAL("Left → Right"),
  VERTICAL("Top → Bottom");

  companion object {
    fun fromPersisted(raw: String?): OriginalScrollDirection = when (raw) {
      "VERTICAL", "TOP_TO_BOTTOM", "BOTTOM_TO_TOP" -> VERTICAL
      else -> HORIZONTAL
    }
  }
}

enum class OriginalCropMode(val label: String) {
  NONE("Original"),
  AUTO("Auto Crop"),
  MANUAL("Manual Crop"),
}

enum class AutoCropLevel(
  val label: String,
  val paddingFraction: Float,
  val extraTrimFraction: Float,
) {
  LIGHT("Light", paddingFraction = 0.048f, extraTrimFraction = 0f),
  MEDIUM("Medium", paddingFraction = 0.022f, extraTrimFraction = 0f),
  TIGHT("Tight", paddingFraction = 0.004f, extraTrimFraction = 0f),
  MAX("Max", paddingFraction = 0f, extraTrimFraction = 0.012f),
}

enum class ReaderFontFamily(val label: String) {
  NEWSREADER("Newsreader (Serif)"),
  INTER("Inter (Sans)"),
  JETBRAINS_MONO("JetBrains Mono"),
  SYSTEM_SERIF("System Serif"),
  SYSTEM_SANS("System Sans"),
}

enum class ReaderThemeMode(val label: String) {
  LIGHT("Light"),
  DARK("Dark"),
}

enum class BackgroundColorSwatch(val label: String, val color: Color, val isDark: Boolean) {
  PAPER("Paper", ReaderBgPaper, false),
  WHITE("Pure White", ReaderBgPureWhite, false),
  SEPIA("Warm Sepia", ReaderBgSepia, false),
  SAGE("Soft Sage", ReaderBgSage, false),
  SLATE_DARK("Charcoal", ReaderBgSlateDark, true),
  OLED_BLACK("OLED Black", ReaderBgOledBlack, true),
}

enum class TextColorSwatch(val label: String, val color: Color, val forDarkBg: Boolean) {
  INK("Charcoal Ink", ReaderTextInk, false),
  SEPIA_INK("Espresso", ReaderTextSepia, false),
  FOREST_INK("Forest Ink", ReaderTextForest, false),
  WARM_LIGHT("Warm Ivory", ReaderTextLight, true),
  COOL_LIGHT("Cool Silver", ReaderTextCoolLight, true),
}

data class ReflowReadingPreferences(
  val reflowEnabled: Boolean = true,
  val readerViewMode: ReaderViewMode = ReaderViewMode.REFLOW,
  val paginationMode: ReaderPaginationMode = ReaderPaginationMode.CONTINUOUS_SCROLL,
  val originalScrollDirection: OriginalScrollDirection = OriginalScrollDirection.HORIZONTAL,
  val originalTwoColumnMode: Boolean = false,
  val fullScreenMode: Boolean = false,
  val originalCropMode: OriginalCropMode = OriginalCropMode.NONE,
  val autoCropLevel: AutoCropLevel = AutoCropLevel.MEDIUM,
  val manualCropLeft: Float = 0.06f,
  val manualCropTop: Float = 0.06f,
  val manualCropRight: Float = 0.06f,
  val manualCropBottom: Float = 0.06f,
  val fontScale: Float = 1.0f,
  val lineSpacingMultiplier: Float = 1.5f,
  val paragraphSpacingDp: Float = 14f,
  val horizontalMarginDp: Float = 20f,
  val fontFamily: ReaderFontFamily = ReaderFontFamily.NEWSREADER,
  val themeMode: ReaderThemeMode = ReaderThemeMode.LIGHT,
  val backgroundColorArgb: Int = ReaderBgPaper.toArgb(),
  val textColorArgb: Int = ReaderTextInk.toArgb(),
  val stackedTablesOnNarrow: Boolean = true,
) {
  fun toJsonString(): String = JSONObject().apply {
    put("readerViewMode", readerViewMode.name)
    put("paginationMode", paginationMode.name)
    put("originalScrollDirection", originalScrollDirection.name)
    put("originalTwoColumnMode", originalTwoColumnMode)
    put("fullScreenMode", fullScreenMode)
    put("originalCropMode", originalCropMode.name)
    put("autoCropLevel", autoCropLevel.name)
    put("manualCropLeft", manualCropLeft.toDouble())
    put("manualCropTop", manualCropTop.toDouble())
    put("manualCropRight", manualCropRight.toDouble())
    put("manualCropBottom", manualCropBottom.toDouble())
    put("fontScale", fontScale.toDouble())
    put("lineSpacingMultiplier", lineSpacingMultiplier.toDouble())
    put("paragraphSpacingDp", paragraphSpacingDp.toDouble())
    put("horizontalMarginDp", horizontalMarginDp.toDouble())
    put("fontFamily", fontFamily.name)
    put("themeMode", themeMode.name)
    put("backgroundColorArgb", backgroundColorArgb)
    put("textColorArgb", textColorArgb)
    put("stackedTablesOnNarrow", stackedTablesOnNarrow)
  }.toString()

  companion object {
    val FONT_PRESETS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f)

    fun fromJsonString(raw: String?): ReflowReadingPreferences? {
      if (raw.isNullOrBlank()) return null
      return runCatching {
        val obj = JSONObject(raw)
        val viewMode = when (obj.optString("readerViewMode")) {
          ReaderViewMode.ORIGINAL.name -> ReaderViewMode.ORIGINAL
          else -> ReaderViewMode.REFLOW
        }
        val mode = obj.optString("themeMode")
          .let { runCatching { ReaderThemeMode.valueOf(it) }.getOrNull() }
          ?: ReaderThemeMode.LIGHT
        ReflowReadingPreferences(
          reflowEnabled = viewMode != ReaderViewMode.ORIGINAL,
          readerViewMode = viewMode,
          paginationMode = runCatching {
            ReaderPaginationMode.valueOf(obj.optString("paginationMode"))
          }.getOrDefault(ReaderPaginationMode.CONTINUOUS_SCROLL),
          originalScrollDirection = OriginalScrollDirection.fromPersisted(
            obj.optString("originalScrollDirection"),
          ),
          originalTwoColumnMode = obj.optBoolean("originalTwoColumnMode", false),
          fullScreenMode = obj.optBoolean("fullScreenMode", false),
          originalCropMode = runCatching {
            OriginalCropMode.valueOf(obj.optString("originalCropMode"))
          }.getOrDefault(OriginalCropMode.NONE),
          autoCropLevel = runCatching {
            AutoCropLevel.valueOf(obj.optString("autoCropLevel"))
          }.getOrDefault(AutoCropLevel.MEDIUM),
          manualCropLeft = obj.optDouble("manualCropLeft", 0.06).toFloat().coerceIn(0f, 0.40f),
          manualCropTop = obj.optDouble("manualCropTop", 0.06).toFloat().coerceIn(0f, 0.40f),
          manualCropRight = obj.optDouble("manualCropRight", 0.06).toFloat().coerceIn(0f, 0.40f),
          manualCropBottom = obj.optDouble("manualCropBottom", 0.06).toFloat().coerceIn(0f, 0.40f),
          fontScale = obj.optDouble("fontScale", 1.0).toFloat().coerceIn(0.75f, 2.25f),
          lineSpacingMultiplier = obj.optDouble("lineSpacingMultiplier", 1.5).toFloat().coerceIn(1.15f, 2.2f),
          paragraphSpacingDp = obj.optDouble("paragraphSpacingDp", 14.0).toFloat().coerceIn(6f, 32f),
          horizontalMarginDp = obj.optDouble("horizontalMarginDp", 20.0).toFloat().coerceIn(8f, 48f),
          fontFamily = runCatching {
            ReaderFontFamily.valueOf(obj.optString("fontFamily"))
          }.getOrDefault(ReaderFontFamily.NEWSREADER),
          themeMode = mode,
          backgroundColorArgb = obj.optInt(
            "backgroundColorArgb",
            if (mode == ReaderThemeMode.DARK) ReaderBgSlateDark.toArgb() else ReaderBgPaper.toArgb(),
          ),
          textColorArgb = obj.optInt(
            "textColorArgb",
            if (mode == ReaderThemeMode.DARK) ReaderTextLight.toArgb() else ReaderTextInk.toArgb(),
          ),
          stackedTablesOnNarrow = obj.optBoolean("stackedTablesOnNarrow", true),
        )
      }.getOrNull()
    }
  }
}

data class DocumentReadingPosition(
  val documentId: String,
  val pageNumber: Int = 1,
  val blockId: String? = null,
  val charOffset: Int = 0,
  val scrollItemIndex: Int = 0,
  val scrollItemOffsetPx: Int = 0,
  val isReflowMode: Boolean = true,
  val updatedAtEpochMs: Long = 0L,
  val viewMode: ReaderViewMode = if (isReflowMode) ReaderViewMode.REFLOW else ReaderViewMode.ORIGINAL,
)

data class RecentDocumentRecord(
  val documentId: String,
  val displayName: String,
  val contentUri: String? = null,
  val filePath: String = "",
  val sizeBytes: Long? = null,
  val lastModifiedMs: Long? = null,
  val mimeType: String? = null,
  val addedAtMs: Long = 0L,
  val pageCount: Int = 1,
  val lastPage: Int = 1,
  val lastBlockId: String? = null,
  val lastCharOffset: Int = 0,
  val scrollItemIndex: Int = 0,
  val scrollItemOffsetPx: Int = 0,
  val lastViewMode: ReaderViewMode = ReaderViewMode.REFLOW,
  val lastOpenedMs: Long = 0L,
  val accessStatus: DocumentAccessStatus = DocumentAccessStatus.ACCESSIBLE,
  val cacheFingerprint: String = "",
  val perDocPreferences: ReflowReadingPreferences? = null,
)

class ReadingPreferencesRepository(private val context: Context) {

  private object Keys {
    val REFLOW_ENABLED = booleanPreferencesKey("reflow_enabled")
    val READER_VIEW_MODE = stringPreferencesKey("reader_view_mode")
    val PAGINATION_MODE = stringPreferencesKey("pagination_mode")
    val ORIGINAL_SCROLL_DIR = stringPreferencesKey("original_scroll_dir")
    val ORIGINAL_TWO_COLUMN = booleanPreferencesKey("original_two_column_mode")
    val FULL_SCREEN_MODE = booleanPreferencesKey("full_screen_mode")
    val ORIGINAL_CROP_MODE = stringPreferencesKey("original_crop_mode")
    val AUTO_CROP_LEVEL = stringPreferencesKey("auto_crop_level")
    val MANUAL_CROP_LEFT = floatPreferencesKey("manual_crop_left")
    val MANUAL_CROP_TOP = floatPreferencesKey("manual_crop_top")
    val MANUAL_CROP_RIGHT = floatPreferencesKey("manual_crop_right")
    val MANUAL_CROP_BOTTOM = floatPreferencesKey("manual_crop_bottom")
    val FONT_SCALE = floatPreferencesKey("font_scale")
    val LINE_SPACING = floatPreferencesKey("line_spacing")
    val PARAGRAPH_SPACING = floatPreferencesKey("paragraph_spacing")
    val HORIZONTAL_MARGIN = floatPreferencesKey("horizontal_margin")
    val FONT_FAMILY = stringPreferencesKey("font_family")
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val BG_COLOR = intPreferencesKey("bg_color")
    val TEXT_COLOR = intPreferencesKey("text_color")
    val STACKED_TABLES = booleanPreferencesKey("stacked_tables")
    val RECENT_DOCS = stringPreferencesKey("recent_docs_v1")

    fun docPosKey(docId: String) = stringPreferencesKey("doc_pos_$docId")
  }

  val preferencesFlow: Flow<ReflowReadingPreferences> = context.readingPrefsDataStore.data.map { prefs ->
    val mode = prefs[Keys.THEME_MODE]?.let { runCatching { ReaderThemeMode.valueOf(it) }.getOrNull() }
      ?: ReaderThemeMode.LIGHT
    val defaultBg = if (mode == ReaderThemeMode.DARK) ReaderBgSlateDark.toArgb() else ReaderBgPaper.toArgb()
    val defaultText = if (mode == ReaderThemeMode.DARK) ReaderTextLight.toArgb() else ReaderTextInk.toArgb()
    val legacyReflow = prefs[Keys.REFLOW_ENABLED] ?: true
    val viewMode = when (prefs[Keys.READER_VIEW_MODE]) {
      ReaderViewMode.ORIGINAL.name -> ReaderViewMode.ORIGINAL
      ReaderViewMode.REFLOW.name, "OCR" -> ReaderViewMode.REFLOW
      else -> if (legacyReflow) ReaderViewMode.REFLOW else ReaderViewMode.ORIGINAL
    }
    val paginationMode = prefs[Keys.PAGINATION_MODE]?.let {
      runCatching { ReaderPaginationMode.valueOf(it) }.getOrNull()
    } ?: ReaderPaginationMode.CONTINUOUS_SCROLL
    val scrollDir = OriginalScrollDirection.fromPersisted(prefs[Keys.ORIGINAL_SCROLL_DIR])
    val cropMode = prefs[Keys.ORIGINAL_CROP_MODE]?.let {
      runCatching { OriginalCropMode.valueOf(it) }.getOrNull()
    } ?: OriginalCropMode.NONE
    val autoCropLevel = prefs[Keys.AUTO_CROP_LEVEL]?.let {
      runCatching { AutoCropLevel.valueOf(it) }.getOrNull()
    } ?: AutoCropLevel.MEDIUM

    ReflowReadingPreferences(
      reflowEnabled = viewMode != ReaderViewMode.ORIGINAL,
      readerViewMode = viewMode,
      paginationMode = paginationMode,
      originalScrollDirection = scrollDir,
      originalTwoColumnMode = prefs[Keys.ORIGINAL_TWO_COLUMN] ?: false,
      fullScreenMode = prefs[Keys.FULL_SCREEN_MODE] ?: false,
      originalCropMode = cropMode,
      autoCropLevel = autoCropLevel,
      manualCropLeft = (prefs[Keys.MANUAL_CROP_LEFT] ?: 0.06f).coerceIn(0f, 0.40f),
      manualCropTop = (prefs[Keys.MANUAL_CROP_TOP] ?: 0.06f).coerceIn(0f, 0.40f),
      manualCropRight = (prefs[Keys.MANUAL_CROP_RIGHT] ?: 0.06f).coerceIn(0f, 0.40f),
      manualCropBottom = (prefs[Keys.MANUAL_CROP_BOTTOM] ?: 0.06f).coerceIn(0f, 0.40f),
      fontScale = (prefs[Keys.FONT_SCALE] ?: 1.0f).coerceIn(0.75f, 2.25f),
      lineSpacingMultiplier = (prefs[Keys.LINE_SPACING] ?: 1.5f).coerceIn(1.15f, 2.2f),
      paragraphSpacingDp = (prefs[Keys.PARAGRAPH_SPACING] ?: 14f).coerceIn(6f, 32f),
      horizontalMarginDp = (prefs[Keys.HORIZONTAL_MARGIN] ?: 20f).coerceIn(8f, 48f),
      fontFamily = prefs[Keys.FONT_FAMILY]?.let { runCatching { ReaderFontFamily.valueOf(it) }.getOrNull() }
        ?: ReaderFontFamily.NEWSREADER,
      themeMode = mode,
      backgroundColorArgb = prefs[Keys.BG_COLOR] ?: defaultBg,
      textColorArgb = prefs[Keys.TEXT_COLOR] ?: defaultText,
      stackedTablesOnNarrow = prefs[Keys.STACKED_TABLES] ?: true,
    )
  }

  suspend fun updatePreferences(transform: (ReflowReadingPreferences) -> ReflowReadingPreferences) {
    val current = preferencesFlow.first()
    val updated = transform(current)
    writePreferences(updated)
  }

  suspend fun writePreferences(updated: ReflowReadingPreferences) {
    context.readingPrefsDataStore.edit { prefs ->
      prefs[Keys.REFLOW_ENABLED] = updated.readerViewMode != ReaderViewMode.ORIGINAL
      prefs[Keys.READER_VIEW_MODE] = updated.readerViewMode.name
      prefs[Keys.PAGINATION_MODE] = updated.paginationMode.name
      prefs[Keys.ORIGINAL_SCROLL_DIR] = updated.originalScrollDirection.name
      prefs[Keys.ORIGINAL_TWO_COLUMN] = updated.originalTwoColumnMode
      prefs[Keys.FULL_SCREEN_MODE] = updated.fullScreenMode
      prefs[Keys.ORIGINAL_CROP_MODE] = updated.originalCropMode.name
      prefs[Keys.AUTO_CROP_LEVEL] = updated.autoCropLevel.name
      prefs[Keys.MANUAL_CROP_LEFT] = updated.manualCropLeft.coerceIn(0f, 0.40f)
      prefs[Keys.MANUAL_CROP_TOP] = updated.manualCropTop.coerceIn(0f, 0.40f)
      prefs[Keys.MANUAL_CROP_RIGHT] = updated.manualCropRight.coerceIn(0f, 0.40f)
      prefs[Keys.MANUAL_CROP_BOTTOM] = updated.manualCropBottom.coerceIn(0f, 0.40f)
      prefs[Keys.FONT_SCALE] = updated.fontScale.coerceIn(0.75f, 2.25f)
      prefs[Keys.LINE_SPACING] = updated.lineSpacingMultiplier.coerceIn(1.15f, 2.2f)
      prefs[Keys.PARAGRAPH_SPACING] = updated.paragraphSpacingDp.coerceIn(6f, 32f)
      prefs[Keys.HORIZONTAL_MARGIN] = updated.horizontalMarginDp.coerceIn(8f, 48f)
      prefs[Keys.FONT_FAMILY] = updated.fontFamily.name
      prefs[Keys.THEME_MODE] = updated.themeMode.name
      prefs[Keys.BG_COLOR] = updated.backgroundColorArgb
      prefs[Keys.TEXT_COLOR] = updated.textColorArgb
      prefs[Keys.STACKED_TABLES] = updated.stackedTablesOnNarrow
    }
  }

  suspend fun setThemeMode(mode: ReaderThemeMode) {
    updatePreferences { current ->
      val bg = if (mode == ReaderThemeMode.DARK) ReaderBgSlateDark.toArgb() else ReaderBgPaper.toArgb()
      val text = if (mode == ReaderThemeMode.DARK) ReaderTextLight.toArgb() else ReaderTextInk.toArgb()
      current.copy(themeMode = mode, backgroundColorArgb = bg, textColorArgb = text)
    }
  }

  suspend fun saveDocumentPosition(position: DocumentReadingPosition) {
    context.readingPrefsDataStore.edit { prefs ->
      val encoded = listOf(
        position.pageNumber.toString(),
        position.blockId.orEmpty(),
        position.charOffset.toString(),
        position.scrollItemIndex.toString(),
        position.scrollItemOffsetPx.toString(),
        position.isReflowMode.toString(),
        position.updatedAtEpochMs.toString(),
        position.viewMode.name,
      ).joinToString("|")
      prefs[Keys.docPosKey(position.documentId)] = encoded
    }
  }

  suspend fun loadDocumentPosition(documentId: String): DocumentReadingPosition? {
    val prefs = context.readingPrefsDataStore.data.first()
    val raw = prefs[Keys.docPosKey(documentId)] ?: return null
    val parts = raw.split("|")
    if (parts.size < 6) return null
    val legacyReflow = parts[5].toBooleanStrictOrNull() ?: true
    val parsedViewMode = when (parts.getOrNull(7)) {
      ReaderViewMode.ORIGINAL.name -> ReaderViewMode.ORIGINAL
      ReaderViewMode.REFLOW.name, "OCR" -> ReaderViewMode.REFLOW
      else -> if (legacyReflow) ReaderViewMode.REFLOW else ReaderViewMode.ORIGINAL
    }
    return DocumentReadingPosition(
      documentId = documentId,
      pageNumber = parts[0].toIntOrNull()?.coerceAtLeast(1) ?: 1,
      blockId = parts[1].ifBlank { null },
      charOffset = parts[2].toIntOrNull() ?: 0,
      scrollItemIndex = parts[3].toIntOrNull() ?: 0,
      scrollItemOffsetPx = parts[4].toIntOrNull() ?: 0,
      isReflowMode = parsedViewMode == ReaderViewMode.REFLOW,
      updatedAtEpochMs = parts.getOrNull(6)?.toLongOrNull() ?: 0L,
      viewMode = parsedViewMode,
    )
  }

  suspend fun drainLegacyRecentDocuments(): List<RecentDocumentRecord> {
    val prefs = context.readingPrefsDataStore.data.first()
    val raw = prefs[Keys.RECENT_DOCS].orEmpty()
    if (raw.isBlank()) return emptyList()
    val records = raw.lines().mapNotNull { line ->
      val p = line.split("\t")
      if (p.size < 7) null
      else {
        val docId = p[0]
        val pos = loadDocumentPosition(docId)
        val pathOrUri = p[2]
        val isUri = pathOrUri.startsWith("content://")
        RecentDocumentRecord(
          documentId = docId,
          displayName = p[1],
          contentUri = if (isUri) pathOrUri else null,
          filePath = if (isUri) "" else pathOrUri,
          addedAtMs = p[5].toLongOrNull() ?: 0L,
          pageCount = p[3].toIntOrNull()?.coerceAtLeast(1) ?: 1,
          lastPage = pos?.pageNumber ?: (p[4].toIntOrNull()?.coerceAtLeast(1) ?: 1),
          lastBlockId = pos?.blockId,
          lastCharOffset = pos?.charOffset ?: 0,
          scrollItemIndex = pos?.scrollItemIndex ?: 0,
          scrollItemOffsetPx = pos?.scrollItemOffsetPx ?: 0,
          lastViewMode = pos?.viewMode ?: ReaderViewMode.REFLOW,
          lastOpenedMs = p[5].toLongOrNull() ?: 0L,
        )
      }
    }
    context.readingPrefsDataStore.edit { it.remove(Keys.RECENT_DOCS) }
    return records
  }
}
