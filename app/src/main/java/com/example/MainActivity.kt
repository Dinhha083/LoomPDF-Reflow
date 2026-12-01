package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.pdf.data.ReaderThemeMode
import com.example.ui.home.LibraryHomeScreen
import com.example.ui.reader.ReaderScreen
import com.example.ui.theme.LoomPdfTheme
import com.example.ui.viewmodel.PdfReaderViewModel

const val ROUTE_LIBRARY = "library"
const val ROUTE_READER = "reader"

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      LoomPdfApp()
    }
  }
}

@Composable
fun LoomPdfApp(
  viewModel: PdfReaderViewModel = viewModel(),
) {
  val preferences by viewModel.preferences.collectAsStateWithLifecycle()
  val recentDocs by viewModel.recentDocuments.collectAsStateWithLifecycle()
  val readerState by viewModel.readerState.collectAsStateWithLifecycle()
  val cacheStats by viewModel.cacheStats.collectAsStateWithLifecycle()

  var pendingRelinkDocId by remember { mutableStateOf<String?>(null) }

  val navController = rememberNavController()
  val systemOpenLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.openPdfFromUri(uri)
      if (navController.currentDestination?.route != ROUTE_READER) {
        navController.navigate(ROUTE_READER)
      }
    }
  }

  val relinkLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    val targetDocId = pendingRelinkDocId
    pendingRelinkDocId = null
    if (uri != null && targetDocId != null) {
      viewModel.relinkRecentDocument(targetDocId, uri)
      if (navController.currentDestination?.route != ROUTE_READER) {
        navController.navigate(ROUTE_READER)
      }
    }
  }

  LoomPdfTheme(darkTheme = preferences.themeMode == ReaderThemeMode.DARK) {
    NavHost(
      navController = navController,
      startDestination = ROUTE_LIBRARY,
    ) {
      composable(ROUTE_LIBRARY) {
        LibraryHomeScreen(
          recentDocuments = recentDocs,
          cacheStats = cacheStats,
          onPickPdfClick = {
            systemOpenLauncher.launch(arrayOf("application/pdf"))
          },
          onOpenRecentDocument = { record ->
            viewModel.openRecentDocument(record)
            navController.navigate(ROUTE_READER)
          },
          onRelinkRecentDocument = { record ->
            pendingRelinkDocId = record.documentId
            relinkLauncher.launch(arrayOf("application/pdf"))
          },
          onDeleteRecentDocument = { record ->
            viewModel.deleteRecentDocument(record)
          },
          onClearCache = {
            viewModel.clearAllCaches()
          },
        )
      }

      composable(ROUTE_READER) {
        ReaderScreen(
          state = readerState,
          preferences = preferences,
          onNavigateBack = {
            viewModel.closeCurrentDocument()
            navController.popBackStack()
          },
          onSelectViewMode = { mode -> viewModel.setReaderViewMode(mode) },
          onOriginalPageSelected = { page -> viewModel.onOriginalPageChanged(page) },
          onReflowScrollChanged = { page, blockId, idx, offset ->
            viewModel.onReflowScrollChanged(page, blockId, idx, offset)
          },
          onViewOriginalPage = { page -> viewModel.jumpToOriginalPage(page) },
          onRelinkDocument = { docId ->
            pendingRelinkDocId = docId
            relinkLauncher.launch(arrayOf("application/pdf"))
          },
          onToggleSearch = { open -> viewModel.toggleSearch(open) },
          onSearchQueryChange = { q -> viewModel.updateSearchQuery(q) },
          onNextSearchMatch = { viewModel.nextSearchMatch() },
          onPreviousSearchMatch = { viewModel.previousSearchMatch() },
          onPaginationModeChange = { mode -> viewModel.setPaginationMode(mode) },
          onOriginalScrollDirectionChange = { dir -> viewModel.setOriginalScrollDirection(dir) },
          onOriginalTwoColumnModeChange = { enabled -> viewModel.setOriginalTwoColumnMode(enabled) },
          onFullScreenModeChange = { enabled -> viewModel.setFullScreenMode(enabled) },
          onOriginalCropModeChange = { mode -> viewModel.setOriginalCropMode(mode) },
          onAutoCropLevelChange = { level -> viewModel.setAutoCropLevel(level) },
          onManualCropChange = { insets -> viewModel.setManualCropInsets(insets) },
          onDecreaseFont = { viewModel.decreaseFontScale() },
          onIncreaseFont = { viewModel.increaseFontScale() },
          onSelectFontScale = { scale -> viewModel.setFontScale(scale) },
          onLineSpacingChange = { mult -> viewModel.setLineSpacing(mult) },
          onParagraphSpacingChange = { dp -> viewModel.setParagraphSpacing(dp) },
          onMarginsChange = { dp -> viewModel.setHorizontalMargin(dp) },
          onFontFamilySelect = { family -> viewModel.setFontFamily(family) },
          onThemeModeSelect = { mode -> viewModel.setThemeMode(mode) },
          onBackgroundColorSelect = { argb, isDark -> viewModel.setBackgroundColorArgb(argb, isDark) },
          onTextColorSelect = { argb -> viewModel.setTextColorArgb(argb) },
          onStackedTablesChange = { stacked -> viewModel.setStackedTablesOnNarrow(stacked) },
          onLoadNextBatch = { viewModel.loadNextPageBatch() },
          onLoadPreviousBatch = { viewModel.loadPreviousPageBatch() },
          onJumpToPage = { page, blockId -> viewModel.jumpToPage(page, blockId) },
        )
      }
    }
  }
}
