package com.example.ui.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.R
import com.example.pdf.data.AutoCropLevel
import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.OriginalCropMode
import com.example.pdf.data.OriginalScrollDirection
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderPaginationMode
import com.example.pdf.data.ReaderThemeMode
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.ReflowReadingPreferences
import com.example.ui.theme.LoomIcons
import com.example.ui.viewmodel.ReaderUiState

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
  state: ReaderUiState,
  preferences: ReflowReadingPreferences,
  onNavigateBack: () -> Unit,
  onSelectViewMode: (ReaderViewMode) -> Unit,
  onOriginalPageSelected: (Int) -> Unit,
  onReflowScrollChanged: (pageNumber: Int, blockId: String?, itemIndex: Int, itemOffsetPx: Int) -> Unit,
  onViewOriginalPage: (Int) -> Unit,
  onRelinkDocument: (String) -> Unit = {},
  onToggleSearch: (Boolean) -> Unit = {},
  onSearchQueryChange: (String) -> Unit = {},
  onNextSearchMatch: () -> Unit = {},
  onPreviousSearchMatch: () -> Unit = {},
  onPaginationModeChange: (ReaderPaginationMode) -> Unit,
  onOriginalScrollDirectionChange: (OriginalScrollDirection) -> Unit,
  onOriginalTwoColumnModeChange: (Boolean) -> Unit,
  onFullScreenModeChange: (Boolean) -> Unit,
  onOriginalCropModeChange: (OriginalCropMode) -> Unit,
  onAutoCropLevelChange: (AutoCropLevel) -> Unit,
  onManualCropChange: (CropInsets) -> Unit,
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
  onLoadNextBatch: () -> Unit = {},
  onLoadPreviousBatch: () -> Unit = {},
  onJumpToPage: (pageNumber: Int, blockId: String?) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  var showSettingsSheet by remember { mutableStateOf(false) }
  var showTocSheet by remember { mutableStateOf(false) }
  val isFullScreen = preferences.fullScreenMode
  val view = LocalView.current

  BackHandler(enabled = isFullScreen || state.isSearchOpen) {
    if (state.isSearchOpen) {
      onToggleSearch(false)
    } else if (isFullScreen) {
      onFullScreenModeChange(false)
    }
  }

  LaunchedEffect(isFullScreen, view) {
    val window = view.context.findActivity()?.window ?: return@LaunchedEffect
    val controller = WindowCompat.getInsetsController(window, view)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (isFullScreen) {
      controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
      controller.show(WindowInsetsCompat.Type.systemBars())
    }
  }

  DisposableEffect(view) {
    onDispose {
      val window = view.context.findActivity()?.window ?: return@onDispose
      WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
    }
  }

  val docTitle = state.source?.displayName ?: state.document?.title ?: "Document"

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = if (isFullScreen) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing,
    topBar = {
      if (!isFullScreen) {
        TopAppBar(
          navigationIcon = {
            IconButton(
              onClick = onNavigateBack,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_back_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
              )
            }
          },
          title = {
            Text(
              text = docTitle,
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          actions = {
            if (state.document != null && state.viewMode == ReaderViewMode.REFLOW) {
              IconButton(
                onClick = { onToggleSearch(!state.isSearchOpen) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_search_button"),
              ) {
                Icon(
                  imageVector = LoomIcons.Search,
                  contentDescription = stringResource(R.string.action_search),
                )
              }
            }
            if (state.document != null) {
              IconButton(
                onClick = { showTocSheet = true },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("reader_toc_button"),
              ) {
                Icon(
                  imageVector = LoomIcons.Toc,
                  contentDescription = stringResource(R.string.action_toc),
                )
              }
            }
            IconButton(
              onClick = { onFullScreenModeChange(true) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_fullscreen_button"),
            ) {
              Icon(
                imageVector = LoomIcons.Fullscreen,
                contentDescription = stringResource(R.string.action_fullscreen_enter),
              )
            }
            IconButton(
              onClick = { showSettingsSheet = true },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("reader_settings_button"),
            ) {
              Icon(
                imageVector = LoomIcons.Tune,
                contentDescription = stringResource(R.string.action_settings),
              )
            }
          },
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
          ),
        )
      }
    },
    bottomBar = {
      if (!isFullScreen && state.document != null) {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 3.dp,
          modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
          ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
              SegmentedButton(
                selected = state.viewMode == ReaderViewMode.ORIGINAL,
                onClick = { onSelectViewMode(ReaderViewMode.ORIGINAL) },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                modifier = Modifier.testTag("mode_original_button"),
              ) {
                Text(stringResource(R.string.mode_original), maxLines = 1)
              }
              SegmentedButton(
                selected = state.viewMode == ReaderViewMode.REFLOW,
                onClick = { onSelectViewMode(ReaderViewMode.REFLOW) },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                modifier = Modifier.testTag("mode_reflow_button"),
              ) {
                Text(stringResource(R.string.mode_reflow), maxLines = 1)
              }
            }
          }
        }
      }
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      if (!isFullScreen && state.isSearchOpen && state.viewMode == ReaderViewMode.REFLOW && state.document != null) {
        ReflowSearchBar(
          query = state.searchQuery,
          matchCount = state.searchMatches.size,
          activeIndex = state.activeSearchMatchIndex,
          onQueryChange = onSearchQueryChange,
          onPrevious = onPreviousSearchMatch,
          onNext = onNextSearchMatch,
          onClose = { onToggleSearch(false) },
        )
      }

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
        contentAlignment = Alignment.Center,
      ) {
        when {
          state.isLoading -> {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.padding(24.dp),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(40.dp))
              Text(
                text = stringResource(R.string.loading_extracting_pdf),
                style = MaterialTheme.typography.titleSmall,
              )
              if (state.extractionTotalPages > 0) {
                Text(
                  text = "Page ${state.extractionCurrentPage} / ${state.extractionTotalPages}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinearProgressIndicator(
                  progress = {
                    state.extractionCurrentPage.toFloat() / state.extractionTotalPages.toFloat()
                  },
                  modifier = Modifier.width(220.dp),
                )
              }
            }
          }

          state.errorMessage != null -> {
            Surface(
              shape = RoundedCornerShape(16.dp),
              color = MaterialTheme.colorScheme.errorContainer,
              modifier = Modifier.padding(24.dp),
            ) {
              Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
              ) {
                Text(
                  text = state.errorMessage,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
                if (state.errorAccessStatus != DocumentAccessStatus.ACCESSIBLE && state.source != null) {
                  Button(
                    onClick = { onRelinkDocument(state.source.documentId) },
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("reader_reselect_pdf_button"),
                  ) {
                    Text(stringResource(R.string.action_reselect_pdf))
                  }
                }
              }
            }
          }

          state.document != null && state.source != null -> {
            val activeSearchBlockId = if (state.isSearchOpen) {
              state.searchMatches.getOrNull(state.activeSearchMatchIndex)?.blockId
            } else {
              null
            }
            when (state.viewMode) {
              ReaderViewMode.REFLOW -> {
                ReflowReaderContent(
                  document = state.document,
                  preferences = preferences,
                  currentPage = state.currentPage,
                  targetScrollBlockId = state.restoredScrollBlockId,
                  scrollSyncNonce = state.scrollSyncNonce,
                  isLoadingMorePages = state.isLoadingMorePages,
                  loadingBatchRange = state.loadingBatchRange,
                  searchQuery = if (state.isSearchOpen) state.searchQuery else "",
                  activeSearchBlockId = activeSearchBlockId,
                  onPaginationModeChange = onPaginationModeChange,
                  onLoadNextBatch = onLoadNextBatch,
                  onLoadPreviousBatch = onLoadPreviousBatch,
                  onScrollPositionChanged = onReflowScrollChanged,
                  onViewOriginalPage = onViewOriginalPage,
                  isFullScreen = isFullScreen,
                  onToggleFullScreen = { onFullScreenModeChange(!isFullScreen) },
                )
              }

              ReaderViewMode.ORIGINAL -> {
                OriginalPdfViewer(
                  source = state.source,
                  currentPage = state.currentPage,
                  totalPages = state.document.metadata.totalPages,
                  scrollDirection = preferences.originalScrollDirection,
                  twoColumnMode = preferences.originalTwoColumnMode,
                  isFullScreen = isFullScreen,
                  cropMode = preferences.originalCropMode,
                  autoCropLevel = preferences.autoCropLevel,
                  manualCropInsets = CropInsets(
                    left = preferences.manualCropLeft,
                    top = preferences.manualCropTop,
                    right = preferences.manualCropRight,
                    bottom = preferences.manualCropBottom,
                  ),
                  onPageSelected = onOriginalPageSelected,
                  onScrollDirectionChange = onOriginalScrollDirectionChange,
                  onTwoColumnModeChange = onOriginalTwoColumnModeChange,
                  onCropModeChange = onOriginalCropModeChange,
                  onAutoCropLevelChange = onAutoCropLevelChange,
                  onManualCropChange = onManualCropChange,
                  onToggleFullScreen = { onFullScreenModeChange(!isFullScreen) },
                  onRelinkRequested = { onRelinkDocument(state.source.documentId) },
                )
              }
            }
          }
        }
      }
    }
  }

  val loadedDoc = state.document
  if (showTocSheet && loadedDoc != null) {
    TableOfContentsSheet(
      entries = loadedDoc.effectiveTocEntries(),
      currentPage = state.currentPage,
      onSelectEntry = { entry ->
        showTocSheet = false
        onJumpToPage(entry.pageNumber, entry.blockId)
      },
      onDismiss = { showTocSheet = false },
    )
  }

  if (showSettingsSheet) {
    ReflowSettingsSheet(
      preferences = preferences,
      viewMode = state.viewMode,
      onSelectViewMode = onSelectViewMode,
      onPaginationModeChange = onPaginationModeChange,
      onOriginalScrollDirectionChange = onOriginalScrollDirectionChange,
      onOriginalTwoColumnModeChange = onOriginalTwoColumnModeChange,
      onFullScreenModeChange = onFullScreenModeChange,
      onOriginalCropModeChange = onOriginalCropModeChange,
      onAutoCropLevelChange = onAutoCropLevelChange,
      onDecreaseFont = onDecreaseFont,
      onIncreaseFont = onIncreaseFont,
      onSelectFontScale = onSelectFontScale,
      onLineSpacingChange = onLineSpacingChange,
      onParagraphSpacingChange = onParagraphSpacingChange,
      onMarginsChange = onMarginsChange,
      onFontFamilySelect = onFontFamilySelect,
      onThemeModeSelect = onThemeModeSelect,
      onBackgroundColorSelect = onBackgroundColorSelect,
      onTextColorSelect = onTextColorSelect,
      onStackedTablesChange = onStackedTablesChange,
      onDismiss = { showSettingsSheet = false },
    )
  }
}

@Composable
private fun ReflowSearchBar(
  query: String,
  matchCount: Int,
  activeIndex: Int,
  onQueryChange: (String) -> Unit,
  onPrevious: () -> Unit,
  onNext: () -> Unit,
  onClose: () -> Unit,
) {
  Surface(
    tonalElevation = 2.dp,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("reader_search_bar"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1) },
        modifier = Modifier
          .weight(1f)
          .testTag("reader_search_input"),
      )
      if (query.isNotBlank()) {
        Text(
          text = if (matchCount == 0) {
            stringResource(R.string.search_no_results)
          } else {
            "${activeIndex + 1}/$matchCount"
          },
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          modifier = Modifier
            .padding(horizontal = 4.dp)
            .testTag("reader_search_count"),
        )
      }
      IconButton(
        onClick = onPrevious,
        enabled = matchCount > 0,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("reader_search_prev"),
      ) {
        Icon(
          imageVector = LoomIcons.KeyboardArrowUp,
          contentDescription = stringResource(R.string.search_prev_match),
        )
      }
      IconButton(
        onClick = onNext,
        enabled = matchCount > 0,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("reader_search_next"),
      ) {
        Icon(
          imageVector = LoomIcons.KeyboardArrowDown,
          contentDescription = stringResource(R.string.search_next_match),
        )
      }
      IconButton(
        onClick = onClose,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("reader_search_close"),
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = stringResource(R.string.search_close),
        )
      }
    }
  }
}
