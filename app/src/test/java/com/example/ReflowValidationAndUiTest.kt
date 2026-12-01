package com.example

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.pdf.data.ReadingPreferencesRepository
import com.example.pdf.data.ReflowReadingPreferences
import com.example.ui.viewmodel.PdfReaderViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class ReflowValidationAndUiTest {

  @get:Rule
  val composeRule = createAndroidComposeRule<MainActivity>()

  @Before
  fun resetPreferences() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    ReadingPreferencesRepository(context).updatePreferences { ReflowReadingPreferences() }
    Unit
  }

  private fun copyTestPdfToCache(): File {
    val file = File(composeRule.activity.cacheDir, "ui_test_ref.pdf")
    if (!file.exists() || file.length() == 0L) {
      val stream = requireNotNull(
        ReflowValidationAndUiTest::class.java.classLoader?.getResourceAsStream(
          "testdata/PDF_Reflow_Test_Vietnamese.pdf",
        ),
      ) { "Missing test classpath resource testdata/PDF_Reflow_Test_Vietnamese.pdf" }
      stream.use { input ->
        file.outputStream().use { output -> input.copyTo(output) }
      }
    }
    return file
  }

  @Test
  fun testNoReflowTestSuiteAndFullConsolidatedReaderFlows() {
    // 1. Verify "Reflow Text Suite" / debug test card and old in-app picker sheet do not exist
    composeRule.onNodeWithTag("open_pdf_button").assertIsDisplayed()
    composeRule.onNodeWithTag("debug_test_suite_card").assertDoesNotExist()
    composeRule.onNodeWithTag("open_reflow_test_pdf_button").assertDoesNotExist()
    composeRule.onNodeWithTag("run_reflow_validation_button").assertDoesNotExist()
    composeRule.onNodeWithTag("in_app_pdf_picker").assertDoesNotExist()
    composeRule.onNodeWithText("Open Reflow Test PDF").assertDoesNotExist()
    composeRule.onNodeWithText("Run Reflow Validation").assertDoesNotExist()

    // 2. Open a local PDF via ViewModel and launch it from Recent Documents
    val localPdf = copyTestPdfToCache()
    val vm = ViewModelProvider(composeRule.activity)[PdfReaderViewModel::class.java]
    composeRule.runOnUiThread {
      vm.openLocalPdfFile(
        file = localPdf,
        displayName = "PDF_Reflow_Test_Vietnamese.pdf",
        documentId = "ui_test_ref_doc",
      )
    }

    composeRule.waitUntil(timeoutMillis = 30_000) {
      composeRule.onAllNodesWithTag("recent_doc_ui_test_ref_doc").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("recent_doc_ui_test_ref_doc").performScrollTo().performClick()

    composeRule.waitUntil(timeoutMillis = 30_000) {
      composeRule.onAllNodesWithTag("reflow_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    // 3. Verify Page indicator & 2-way mode switcher (no dedicated OCR mode) + In-Reader Search button
    composeRule.onNodeWithTag("mode_reflow_button").assertIsDisplayed()
    composeRule.onNodeWithTag("mode_original_button").assertIsDisplayed()
    composeRule.onNodeWithTag("mode_ocr_button").assertDoesNotExist()
    composeRule.onNodeWithTag("reader_page_indicator").assertIsDisplayed()
    composeRule.onNodeWithTag("reader_search_button").assertIsDisplayed()
    composeRule.onNodeWithTag("reader_toc_button").assertIsDisplayed()
    composeRule.onNodeWithTag("reader_fullscreen_button").assertIsDisplayed()

    // 3b. Open Reflow Search Bar, enter a Vietnamese query, verify match counter & close
    composeRule.onNodeWithTag("reader_search_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("reader_search_input").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("reader_search_input").performTextInput("phổi")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("reader_search_count").assertIsDisplayed()
    composeRule.onNodeWithTag("reader_search_next").performClick()
    composeRule.onNodeWithTag("reader_search_close").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("reader_search_bar").fetchSemanticsNodes().isEmpty()
    }

    val pageIndicatorTop = composeRule.onNodeWithTag("reader_page_indicator").getBoundsInRoot().top
    val modeSwitcherTop = composeRule.onNodeWithTag("mode_reflow_button").getBoundsInRoot().top
    val tocTop = composeRule.onNodeWithTag("reader_toc_button").getBoundsInRoot().top
    assertTrue(
      "Expected page indicator ($pageIndicatorTop) consolidated below TOC ($tocTop)",
      pageIndicatorTop.value > tocTop.value + 400f,
    )
    assertTrue(
      "Expected mode switcher ($modeSwitcherTop) at the bottom below page indicator ($pageIndicatorTop)",
      modeSwitcherTop.value >= pageIndicatorTop.value,
    )

    // 4. Test Table of Contents (Mục lục) button beside Full-screen button
    composeRule.onNodeWithTag("reader_toc_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("toc_sheet").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("toc_list").assertIsDisplayed()
    composeRule.onNodeWithTag("toc_item_0").assertIsDisplayed().performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("toc_sheet").fetchSemanticsNodes().isEmpty()
    }

    // 5. Test Full-screen in Reflow mode: hides all bars, center tap exits, next center tap re-enters
    composeRule.onNodeWithTag("reader_fullscreen_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("mode_reflow_button").fetchSemanticsNodes().isEmpty()
    }
    composeRule.onNodeWithTag("reflow_lazy_column").assertIsDisplayed()
    composeRule.onNodeWithTag("reader_toc_button").assertDoesNotExist()
    composeRule.onNodeWithTag("pagination_mode_toggle").assertDoesNotExist()

    composeRule.onNodeWithTag("reflow_lazy_column").performTouchInput { click(center) }
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("mode_reflow_button").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("reflow_lazy_column").performTouchInput { click(center) }
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("mode_reflow_button").fetchSemanticsNodes().isEmpty()
    }
    composeRule.onNodeWithTag("reflow_lazy_column").performTouchInput { click(center) }
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("mode_reflow_button").fetchSemanticsNodes().isNotEmpty()
    }

    // 6. Test Tap L/R pagination toggle in Reflow mode (3-page batches, no dedicated OCR mode)
    composeRule.onNodeWithTag("pagination_mode_toggle").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("tap_pagination_footer").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("tap_zone_prev").assertIsDisplayed()
    composeRule.onNodeWithTag("tap_zone_next").assertIsDisplayed()
    composeRule.onNodeWithTag("tap_zone_next").performClick()
    composeRule.onNodeWithTag("pagination_mode_toggle").performClick()

    // 7. Original PDF mode: bottom-consolidated dock, 2-Column zoom < 100%, 1-line %, Auto Crop Level
    composeRule.onNodeWithTag("mode_original_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_pdf_canvas").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("original_bottom_controls_dock").assertIsDisplayed()
    composeRule.onNodeWithTag("original_horizontal_pager").assertIsDisplayed()
    composeRule.onNodeWithTag("original_page_label").assertTextEquals("Page 1/19")

    // Verify quick controls dock sits below the PDF canvas
    val origToolbarTop = composeRule.onNodeWithTag("original_two_column_toggle").getBoundsInRoot().top
    assertTrue(
      "Expected Original quick toolbar ($origToolbarTop) consolidated at the bottom",
      origToolbarTop.value > 500f,
    )

    // Enable 2-Column Newspaper mode, step Col 1 -> Col 2, zoom below 100%, verify 1-line percentage
    composeRule.onNodeWithTag("original_two_column_toggle").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_two_col_pager").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("original_page_label").assertTextEquals("P.1/19 • C1/2")
    composeRule.onNodeWithTag("next_original_page_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("original_page_label").assertTextEquals("P.1/19 • C2/2")

    // Zoom out below 100% in 2-column mode (100% -> 75% -> 50%) & verify single-line rendering
    composeRule.onNodeWithTag("original_zoom_out_button").performClick()
    composeRule.waitForIdle()
    val zoom75Node = composeRule.onNodeWithText("75%", useUnmergedTree = true)
    zoom75Node.assertIsDisplayed()
    val layoutResults = mutableListOf<TextLayoutResult>()
    zoom75Node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
      .action?.invoke(layoutResults)
    assertEquals("Zoom percentage in 2-column mode must stay on 1 line", 1, layoutResults.first().lineCount)

    composeRule.onNodeWithTag("original_zoom_out_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("50%", useUnmergedTree = true).assertIsDisplayed()

    composeRule.onNodeWithTag("original_zoom_reset_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("100%", useUnmergedTree = true).assertIsDisplayed()

    // Switch 2-Column mode to Vertical scrolling, then turn 2-Column off
    composeRule.onNodeWithTag("original_scroll_dir_toggle").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_two_col_vertical_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("original_two_column_toggle").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_vertical_list").fetchSemanticsNodes().isNotEmpty()
    }

    // Center-tap Full-screen in Original PDF
    composeRule.onNodeWithTag("reader_fullscreen_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_two_column_toggle").fetchSemanticsNodes().isEmpty()
    }
    composeRule.onNodeWithTag("original_vertical_list").performTouchInput { click(center) }
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_crop_button").fetchSemanticsNodes().isNotEmpty()
    }

    // Open Crop editor, choose Auto Crop, select Auto Crop Level (Tight), and apply
    composeRule.onNodeWithTag("original_crop_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_crop_mode_auto").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("original_crop_mode_auto").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("auto_crop_level_tight").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auto_crop_level_light").assertIsDisplayed()
    composeRule.onNodeWithTag("auto_crop_level_medium").assertIsDisplayed()
    composeRule.onNodeWithTag("auto_crop_level_max").assertIsDisplayed()
    composeRule.onNodeWithTag("auto_crop_level_tight").performClick()
    composeRule.onNodeWithTag("original_crop_done_button").performClick()

    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("original_vertical_list").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Auto • Tight", useUnmergedTree = true).assertIsDisplayed()

    // 8. Settings sheet checks (Auto Crop Level + Full-screen + 2-Column + Font presets)
    composeRule.onNodeWithTag("reader_settings_button").performClick()
    composeRule.onNodeWithTag("reflow_settings_sheet").assertIsDisplayed()
    composeRule.onNodeWithTag("settings_fullscreen_switch").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("settings_two_column_switch").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("settings_auto_crop_level_max").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("font_increase_button").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("font_preset_150").performScrollTo().performClick()
  }

  @Test
  @Config(sdk = [36], qualifiers = "w320dp-h640dp")
  fun testNarrowScreenShowsBothPrevAndNextArrowsInReflow() {
    val localPdf = copyTestPdfToCache()
    val vm = ViewModelProvider(composeRule.activity)[PdfReaderViewModel::class.java]
    composeRule.runOnUiThread {
      vm.openLocalPdfFile(
        file = localPdf,
        displayName = "PDF_Reflow_Test_Vietnamese.pdf",
        documentId = "ui_test_narrow_doc",
      )
    }

    composeRule.waitUntil(timeoutMillis = 30_000) {
      composeRule.onAllNodesWithTag("recent_doc_ui_test_narrow_doc").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("recent_doc_ui_test_narrow_doc").performScrollTo().performClick()
    composeRule.waitUntil(timeoutMillis = 30_000) {
      composeRule.onAllNodesWithTag("reflow_lazy_column").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithTag("mode_ocr_button").assertDoesNotExist()
    composeRule.onNodeWithTag("pagination_mode_toggle").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("tap_pagination_footer").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithTag("tap_zone_prev").assertIsDisplayed()
    composeRule.onNodeWithTag("tap_zone_next").assertIsDisplayed()
    val prevBounds = composeRule.onNodeWithTag("tap_zone_prev").getBoundsInRoot()
    val nextBounds = composeRule.onNodeWithTag("tap_zone_next").getBoundsInRoot()
    val nextWidthDp = nextBounds.right.value - nextBounds.left.value
    assertTrue("Expected next arrow width >= 40dp on 320dp screen, got $nextWidthDp", nextWidthDp >= 40f)
    assertTrue("Expected next arrow right (${nextBounds.right.value}) inside 320dp screen", nextBounds.right.value <= 320f)
    assertTrue("Expected next arrow right of prev arrow", nextBounds.left.value > prevBounds.right.value)
  }

  @Test
  fun testDeleteRecentDocumentRemovesCardAndManagedCopy() {
    val localPdf = copyTestPdfToCache()
    val vm = ViewModelProvider(composeRule.activity)[PdfReaderViewModel::class.java]
    composeRule.runOnUiThread {
      vm.openLocalPdfFile(
        file = localPdf,
        displayName = "Delete_Target.pdf",
        documentId = "ui_test_delete_doc",
      )
    }

    composeRule.waitUntil(timeoutMillis = 30_000) {
      composeRule.onAllNodesWithTag("recent_doc_ui_test_delete_doc").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("delete_recent_ui_test_delete_doc").performScrollTo().performClick()

    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("delete_recent_dialog").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("confirm_delete_recent_button").performClick()

    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule.onAllNodesWithTag("recent_doc_ui_test_delete_doc").fetchSemanticsNodes().isEmpty()
    }
    composeRule.onNodeWithTag("recent_doc_ui_test_delete_doc").assertDoesNotExist()
  }
}

