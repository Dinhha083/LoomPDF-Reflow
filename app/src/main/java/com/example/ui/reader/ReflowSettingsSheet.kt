package com.example.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pdf.data.AutoCropLevel
import com.example.pdf.data.BackgroundColorSwatch
import com.example.pdf.data.OriginalCropMode
import com.example.pdf.data.OriginalScrollDirection
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderPaginationMode
import com.example.pdf.data.ReaderThemeMode
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.data.TextColorSwatch
import com.example.ui.theme.LoomIcons
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReflowSettingsSheet(
  preferences: ReflowReadingPreferences,
  viewMode: ReaderViewMode,
  onSelectViewMode: (ReaderViewMode) -> Unit,
  onPaginationModeChange: (ReaderPaginationMode) -> Unit,
  onOriginalScrollDirectionChange: (OriginalScrollDirection) -> Unit,
  onOriginalTwoColumnModeChange: (Boolean) -> Unit,
  onFullScreenModeChange: (Boolean) -> Unit,
  onOriginalCropModeChange: (OriginalCropMode) -> Unit,
  onAutoCropLevelChange: (AutoCropLevel) -> Unit = {},
  onDecreaseFont: () -> Unit,
  onIncreaseFont: () -> Unit,
  onSelectFontScale: (Float) -> Unit,
  onLineSpacingChange: (Float) -> Unit,
  onParagraphSpacingChange: (Float) -> Unit,
  onMarginsChange: (Float) -> Unit,
  onFontFamilySelect: (ReaderFontFamily) -> Unit,
  onThemeModeSelect: (ReaderThemeMode) -> Unit,
  onBackgroundColorSelect: (Int, Boolean) -> Unit,
  onTextColorSelect: (Int) -> Unit,
  onStackedTablesChange: (Boolean) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    modifier = Modifier.testTag("reflow_settings_sheet"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp)
        .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Text(
        text = stringResource(R.string.settings_sheet_title),
        style = MaterialTheme.typography.titleLarge,
      )

      // Reading Mode (Original PDF / Reflow)
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = "Reading Mode",
          style = MaterialTheme.typography.titleSmall,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          ReaderViewMode.entries.forEachIndexed { index, mode ->
            SegmentedButton(
              selected = viewMode == mode,
              onClick = { onSelectViewMode(mode) },
              shape = SegmentedButtonDefaults.itemShape(index, ReaderViewMode.entries.size),
              modifier = Modifier.testTag("settings_mode_${mode.name.lowercase()}"),
            ) {
              Text(mode.label)
            }
          }
        }
      }

      // Full-screen Reading Toggle (Original PDF & Reflow)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("settings_fullscreen_section"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.settings_fullscreen_mode),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text = stringResource(R.string.settings_fullscreen_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Switch(
          checked = preferences.fullScreenMode,
          onCheckedChange = onFullScreenModeChange,
          modifier = Modifier.testTag("settings_fullscreen_switch"),
        )
      }

      // 2-Column Newspaper Reading Mode (Original PDF) + Original Scroll Direction
      Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("settings_original_layout_section"),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.original_two_column_title),
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text = stringResource(R.string.original_two_column_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(
            checked = preferences.originalTwoColumnMode,
            onCheckedChange = onOriginalTwoColumnModeChange,
            modifier = Modifier.testTag("settings_two_column_switch"),
          )
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          OriginalScrollDirection.entries.forEachIndexed { index, dir ->
            val labelRes = if (dir == OriginalScrollDirection.HORIZONTAL) {
              R.string.original_scroll_horizontal
            } else {
              R.string.original_scroll_vertical
            }
            SegmentedButton(
              selected = preferences.originalScrollDirection == dir,
              onClick = { onOriginalScrollDirectionChange(dir) },
              shape = SegmentedButtonDefaults.itemShape(index, OriginalScrollDirection.entries.size),
              modifier = Modifier.testTag("settings_orig_dir_${dir.name.lowercase()}"),
            ) {
              Text(stringResource(labelRes))
            }
          }
        }
      }

      // Page Navigation (Scroll vs Tap Left/Right like an e-book reader) for Reflow
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_pagination_mode),
          style = MaterialTheme.typography.titleSmall,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          ReaderPaginationMode.entries.forEachIndexed { index, pMode ->
            SegmentedButton(
              selected = preferences.paginationMode == pMode,
              onClick = { onPaginationModeChange(pMode) },
              shape = SegmentedButtonDefaults.itemShape(index, ReaderPaginationMode.entries.size),
              modifier = Modifier.testTag("settings_pagination_${pMode.name.lowercase()}"),
            ) {
              Text(
                stringResource(
                  if (pMode == ReaderPaginationMode.CONTINUOUS_SCROLL) {
                    R.string.pagination_scroll
                  } else {
                    R.string.pagination_tap_pages
                  },
                ),
              )
            }
          }
        }
      }

      // Original PDF Margin Cropping
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = "Original PDF Margins",
          style = MaterialTheme.typography.titleSmall,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          OriginalCropMode.entries.forEachIndexed { index, cMode ->
            SegmentedButton(
              selected = preferences.originalCropMode == cMode,
              onClick = { onOriginalCropModeChange(cMode) },
              shape = SegmentedButtonDefaults.itemShape(index, OriginalCropMode.entries.size),
              modifier = Modifier.testTag("settings_orig_crop_${cMode.name.lowercase()}"),
            ) {
              Text(cMode.label)
            }
          }
        }
        if (preferences.originalCropMode == OriginalCropMode.AUTO) {
          Text(
            text = stringResource(R.string.original_crop_auto_level),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            AutoCropLevel.entries.forEachIndexed { index, level ->
              SegmentedButton(
                selected = preferences.autoCropLevel == level,
                onClick = { onAutoCropLevelChange(level) },
                shape = SegmentedButtonDefaults.itemShape(index, AutoCropLevel.entries.size),
                modifier = Modifier.testTag("settings_auto_crop_level_${level.name.lowercase()}"),
              ) {
                Text(level.label, maxLines = 1)
              }
            }
          }
        }
      }

      HorizontalDivider()

      // Font Size controls (- / + and Presets)
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "${stringResource(R.string.settings_font_size)}: ${(preferences.fontScale * 100).roundToInt()}%",
            style = MaterialTheme.typography.titleSmall,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton(
              onClick = onDecreaseFont,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("font_decrease_button"),
            ) {
              Icon(LoomIcons.Remove, contentDescription = stringResource(R.string.action_decrease_font))
            }
            FilledTonalIconButton(
              onClick = onIncreaseFont,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("font_increase_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.action_increase_font))
            }
          }
        }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          ReflowReadingPreferences.FONT_PRESETS.forEach { preset ->
            val selected = abs(preferences.fontScale - preset) < 0.04f
            FilterChip(
              selected = selected,
              onClick = { onSelectFontScale(preset) },
              label = { Text("${(preset * 100).roundToInt()}%") },
              modifier = Modifier.testTag("font_preset_${(preset * 100).roundToInt()}"),
            )
          }
        }
      }

      // Line Spacing, Paragraph Spacing, Reading Margins
      SliderControlRow(
        label = stringResource(R.string.settings_line_spacing),
        valueText = String.format("%.2fx", preferences.lineSpacingMultiplier),
        value = preferences.lineSpacingMultiplier,
        range = 1.15f..2.1f,
        onValueChange = onLineSpacingChange,
        tag = "line_spacing_slider",
      )

      SliderControlRow(
        label = stringResource(R.string.settings_paragraph_spacing),
        valueText = "${preferences.paragraphSpacingDp.roundToInt()} dp",
        value = preferences.paragraphSpacingDp,
        range = 6f..30f,
        onValueChange = onParagraphSpacingChange,
        tag = "paragraph_spacing_slider",
      )

      SliderControlRow(
        label = stringResource(R.string.settings_margins),
        valueText = "${preferences.horizontalMarginDp.roundToInt()} dp",
        value = preferences.horizontalMarginDp,
        range = 8f..44f,
        onValueChange = onMarginsChange,
        tag = "margins_slider",
      )

      // Font Family
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_font_family),
          style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          ReaderFontFamily.entries.forEach { family ->
            FilterChip(
              selected = preferences.fontFamily == family,
              onClick = { onFontFamilySelect(family) },
              label = { Text(family.label) },
              modifier = Modifier.testTag("font_family_${family.name.lowercase()}"),
            )
          }
        }
      }

      HorizontalDivider()

      // Light / Dark Mode
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_theme_mode),
          style = MaterialTheme.typography.titleSmall,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          ReaderThemeMode.entries.forEachIndexed { index, mode ->
            SegmentedButton(
              selected = preferences.themeMode == mode,
              onClick = { onThemeModeSelect(mode) },
              shape = SegmentedButtonDefaults.itemShape(index, ReaderThemeMode.entries.size),
              icon = {
                Icon(
                  imageVector = if (mode == ReaderThemeMode.LIGHT) LoomIcons.LightMode else LoomIcons.DarkMode,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}"),
            ) {
              Text(mode.label)
            }
          }
        }
      }

      // Background Color Swatches
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_background_color),
          style = MaterialTheme.typography.titleSmall,
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          BackgroundColorSwatch.entries.forEach { swatch ->
            val argb = swatch.color.toArgb()
            val selected = preferences.backgroundColorArgb == argb
            ColorSwatchCircle(
              color = swatch.color,
              label = swatch.label,
              selected = selected,
              checkTint = if (swatch.isDark) Color.White else Color.Black,
              onClick = { onBackgroundColorSelect(argb, swatch.isDark) },
              tag = "bg_swatch_${swatch.name.lowercase()}",
            )
          }
        }
      }

      // Text Color Swatches
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.settings_text_color),
          style = MaterialTheme.typography.titleSmall,
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          TextColorSwatch.entries.forEach { swatch ->
            val argb = swatch.color.toArgb()
            val selected = preferences.textColorArgb == argb
            ColorSwatchCircle(
              color = swatch.color,
              label = swatch.label,
              selected = selected,
              checkTint = if (swatch.forDarkBg) Color.Black else Color.White,
              onClick = { onTextColorSelect(argb) },
              tag = "text_swatch_${swatch.name.lowercase()}",
            )
          }
        }
      }

      // Table rendering mode preference
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Stack tables on narrow screens",
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text = "Converts multi-column tables into readable row cards below 520dp.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Switch(
          checked = preferences.stackedTablesOnNarrow,
          onCheckedChange = onStackedTablesChange,
          modifier = Modifier.testTag("settings_stacked_tables_switch"),
        )
      }

      Spacer(Modifier.height(16.dp))
    }
  }
}

@Composable
private fun SliderControlRow(
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
  tag: String,
) {
  Column {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(text = label, style = MaterialTheme.typography.titleSmall)
      Text(
        text = valueText,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
      )
    }
    Slider(
      value = value,
      onValueChange = onValueChange,
      valueRange = range,
      modifier = Modifier
        .fillMaxWidth()
        .testTag(tag),
    )
  }
}

@Composable
private fun ColorSwatchCircle(
  color: Color,
  label: String,
  selected: Boolean,
  checkTint: Color,
  onClick: () -> Unit,
  tag: String,
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onClick)
      .padding(4.dp)
      .testTag(tag),
  ) {
    Box(
      modifier = Modifier
        .size(44.dp)
        .clip(CircleShape)
        .background(color)
        .border(
          BorderStroke(
            width = if (selected) 3.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
          ),
          shape = CircleShape,
        ),
      contentAlignment = Alignment.Center,
    ) {
      if (selected) {
        Icon(
          imageVector = Icons.Filled.Check,
          contentDescription = "$label selected",
          tint = checkTint,
          modifier = Modifier.size(20.dp),
        )
      }
    }
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
