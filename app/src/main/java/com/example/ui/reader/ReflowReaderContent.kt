package com.example.ui.reader

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.pdf.data.ReaderFontFamily
import com.example.pdf.data.ReaderPaginationMode
import com.example.pdf.data.ReflowReadingPreferences
import com.example.pdf.extraction.PdfBoxExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.ReflowBlock
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowDocument
import com.example.pdf.model.ReflowPage
import com.example.pdf.model.ReflowTableData
import com.example.pdf.model.TextLayerSelectionDecision
import com.example.pdf.ocr.OcrProgress
import com.example.ui.theme.InterFamily
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LoomIcons
import com.example.ui.theme.NewsreaderFamily
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged

sealed interface ReflowDisplayItem {
  val key: String
  val pageNumber: Int
  val blockId: String?

  data class PageHeader(
    val page: ReflowPage,
    val totalPages: Int,
  ) : ReflowDisplayItem {
    override val key = "page_header_${page.pageNumber}"
    override val pageNumber = page.pageNumber
    override val blockId: String? = page.blocks.firstOrNull()?.id
  }

  data class ScannedNotice(
    val page: ReflowPage,
    val isNoisyEmbedded: Boolean,
  ) : ReflowDisplayItem {
    override val key = "scanned_notice_${page.pageNumber}"
    override val pageNumber = page.pageNumber
    override val blockId: String? = page.blocks.firstOrNull()?.id
  }

  data class BlockItem(
    val block: ReflowBlock,
  ) : ReflowDisplayItem {
    override val key = "block_${block.id}"
    override val pageNumber = block.sourcePage
    override val blockId: String = block.id
  }
}

@Composable
fun ReflowReaderContent(
  document: ReflowDocument,
  preferences: ReflowReadingPreferences,
  currentPage: Int,
  targetScrollBlockId: String?,
  scrollSyncNonce: Int,
  ocrProgress: OcrProgress?,
  ocrErrorMessage: String? = null,
  isLoadingMorePages: Boolean = false,
  loadingBatchRange: IntRange? = null,
  onDismissOcrError: () -> Unit = {},
  onPaginationModeChange: (ReaderPaginationMode) -> Unit = {},
  onLoadNextBatch: () -> Unit = {},
  onLoadPreviousBatch: () -> Unit = {},
  onScrollPositionChanged: (pageNumber: Int, blockId: String?, itemIndex: Int, itemOffsetPx: Int) -> Unit,
  onViewOriginalPage: (Int) -> Unit,
  onRunOcrForPage: (Int) -> Unit,
  onRunOcrAllScanned: (List<Int>) -> Unit,
  isFullScreen: Boolean = false,
  onToggleFullScreen: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val displayItems = remember(document) {
    buildList {
      for (page in document.pages) {
        add(ReflowDisplayItem.PageHeader(page, document.metadata.totalPages))
        if (page.textSource == PageTextSource.SCANNED_IMAGE_ONLY) {
          add(ReflowDisplayItem.ScannedNotice(page, isNoisyEmbedded = false))
        } else if (page.isScannedWithNoisyText) {
          add(ReflowDisplayItem.ScannedNotice(page, isNoisyEmbedded = true))
        }
        for (block in page.blocks) {
          add(ReflowDisplayItem.BlockItem(block))
        }
      }
    }
  }

  val listState = rememberLazyListState()
  val coroutineScope = rememberCoroutineScope()
  val currentOnToggleFullScreen by rememberUpdatedState(onToggleFullScreen)
  val isTapPaged = preferences.paginationMode == ReaderPaginationMode.TAP_PAGED

  LaunchedEffect(scrollSyncNonce, targetScrollBlockId) {
    val targetIdx = if (!targetScrollBlockId.isNullOrBlank()) {
      displayItems.indexOfFirst { it.blockId == targetScrollBlockId }
        .takeIf { it >= 0 }
        ?: displayItems.indexOfFirst { it.pageNumber >= currentPage }.coerceAtLeast(0)
    } else {
      displayItems.indexOfFirst { it.pageNumber >= currentPage }.coerceAtLeast(0)
    }
    if (displayItems.isNotEmpty() && targetIdx in displayItems.indices) {
      listState.scrollToItem(targetIdx)
    }
  }

  val totalPages = document.metadata.totalPages
  val firstLoadedPage = document.pages.firstOrNull()?.pageNumber ?: 1
  val lastLoadedPage = document.pages.lastOrNull()?.pageNumber ?: 0
  val hasMoreAfter = lastLoadedPage < totalPages
  val hasMoreBefore = firstLoadedPage > 1

  LaunchedEffect(listState, displayItems, hasMoreAfter, isLoadingMorePages, isTapPaged) {
    snapshotFlow {
      val firstIdx = listState.firstVisibleItemIndex
      val offset = listState.firstVisibleItemScrollOffset
      val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
      Triple(firstIdx, offset, lastVisibleIdx)
    }
      .distinctUntilChanged()
      .collect { (firstIdx, offset, lastVisibleIdx) ->
        val item = displayItems.getOrNull(firstIdx)
        if (item != null) {
          onScrollPositionChanged(item.pageNumber, item.blockId, firstIdx, offset)
        }
        if (!isTapPaged && hasMoreAfter && !isLoadingMorePages && firstIdx > 0 &&
          displayItems.isNotEmpty() && lastVisibleIdx >= displayItems.lastIndex - 2
        ) {
          onLoadNextBatch()
        }
      }
  }

  suspend fun turnBookPage(direction: Int) {
    val layoutInfo = listState.layoutInfo
    val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(200)
    val stepPx = (viewportHeight * 0.88f).roundToInt().coerceAtLeast(120)

    if (direction > 0) {
      if (!listState.canScrollForward) {
        if (hasMoreAfter && !isLoadingMorePages) {
          onLoadNextBatch()
        }
        return
      }
      val clippedItem = layoutInfo.visibleItemsInfo.lastOrNull {
        it.offset + it.size > layoutInfo.viewportEndOffset && it.index > listState.firstVisibleItemIndex
      }
      if (clippedItem != null) {
        listState.animateScrollToItem(clippedItem.index, 0)
      } else {
        listState.animateScrollBy(stepPx.toFloat())
      }
    } else {
      if (!listState.canScrollBackward) {
        if (hasMoreBefore && !isLoadingMorePages) {
          onLoadPreviousBatch()
        }
        return
      }
      listState.animateScrollBy(-stepPx.toFloat())
    }
  }

  val readerBg = Color(preferences.backgroundColorArgb)
  val readerText = Color(preferences.textColorArgb)
  val fontFamily = remember(preferences.fontFamily) {
    when (preferences.fontFamily) {
      ReaderFontFamily.NEWSREADER -> NewsreaderFamily
      ReaderFontFamily.INTER -> InterFamily
      ReaderFontFamily.JETBRAINS_MONO -> JetBrainsMonoFamily
      ReaderFontFamily.SYSTEM_SERIF -> FontFamily.Serif
      ReaderFontFamily.SYSTEM_SANS -> FontFamily.SansSerif
    }
  }

  val allNeedingOcr = remember(document) {
    document.pages
      .filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY || it.isScannedWithNoisyText }
      .map { it.pageNumber }
  }

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .background(readerBg),
    contentAlignment = Alignment.TopCenter,
  ) {
    val isNarrowViewport = maxWidth < 520.dp
    val sideMargin = preferences.horizontalMarginDp.dp

    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = 720.dp),
    ) {
      if (ocrProgress != null) {
        Surface(
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = "${stringResource(R.string.loading_ocr_progress)} Page ${ocrProgress.currentPage} (${ocrProgress.processedCount}/${ocrProgress.totalToProcess})",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            LinearProgressIndicator(
              progress = {
                if (ocrProgress.totalToProcess > 0) {
                  ocrProgress.processedCount.toFloat() / ocrProgress.totalToProcess.toFloat()
                } else 0f
              },
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      }

      if (!ocrErrorMessage.isNullOrBlank()) {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("ocr_error_banner"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = ocrErrorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismissOcrError) {
              Text(stringResource(R.string.action_cancel))
            }
          }
        }
      }

      var horizontalDragAccum by remember { mutableFloatStateOf(0f) }

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .pointerInput(isTapPaged, hasMoreBefore, hasMoreAfter, isLoadingMorePages, displayItems.size) {
            detectTapGestures(
              onTap = { offset ->
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                if (isCenterScreenTap(offset, w, h)) {
                  currentOnToggleFullScreen()
                } else if (isTapPaged) {
                  val nx = offset.x / w.coerceAtLeast(1f)
                  if (nx < 0.35f) {
                    coroutineScope.launch { turnBookPage(-1) }
                  } else if (nx > 0.65f) {
                    coroutineScope.launch { turnBookPage(+1) }
                  }
                }
              },
            )
          }
          .then(
            if (isTapPaged) {
              Modifier.pointerInput(isTapPaged, hasMoreBefore, hasMoreAfter, isLoadingMorePages, displayItems.size) {
                detectHorizontalDragGestures(
                  onDragStart = { horizontalDragAccum = 0f },
                  onHorizontalDrag = { _, dragAmount -> horizontalDragAccum += dragAmount },
                  onDragEnd = {
                    if (horizontalDragAccum < -60f) {
                      coroutineScope.launch { turnBookPage(+1) }
                    } else if (horizontalDragAccum > 60f) {
                      coroutineScope.launch { turnBookPage(-1) }
                    }
                    horizontalDragAccum = 0f
                  },
                )
              }
            } else {
              Modifier
            },
          ),
      ) {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
          LazyColumn(
            state = listState,
            userScrollEnabled = !isTapPaged,
            modifier = Modifier
              .fillMaxSize()
              .testTag("reflow_lazy_column"),
            contentPadding = PaddingValues(
              start = sideMargin,
              end = sideMargin,
              top = if (isFullScreen) 24.dp else 8.dp,
              bottom = if (isTapPaged) 16.dp else 28.dp,
            ),
          ) {
            if (hasMoreBefore) {
              item(key = "batch_load_prev") {
                val batchSize = PdfBoxExtractor.DEFAULT_PAGE_BATCH_SIZE
                val prevEnd = firstLoadedPage - 1
                val prevStart = (prevEnd - (batchSize - 1)).coerceAtLeast(1)
                PageBatchBoundaryCard(
                  title = stringResource(
                    R.string.action_load_prev_pages,
                    prevStart,
                    prevEnd,
                  ),
                  subtitle = "Currently loaded from page $firstLoadedPage of $totalPages",
                  isLoading = isLoadingMorePages,
                  loadingRange = loadingBatchRange,
                  onClick = onLoadPreviousBatch,
                  testTag = "load_prev_batch_button",
                )
              }
            }

            items(displayItems, key = { it.key }) { item ->
              when (item) {
                is ReflowDisplayItem.PageHeader -> {
                  PageReferenceDivider(
                    page = item.page,
                    totalPages = item.totalPages,
                    textColor = readerText,
                    onViewOriginal = { onViewOriginalPage(item.page.pageNumber) },
                  )
                }

                is ReflowDisplayItem.ScannedNotice -> {
                  ScannedOrNoisyBanner(
                    page = item.page,
                    isNoisyEmbedded = item.isNoisyEmbedded,
                    isOcrRunning = ocrProgress != null,
                    allScannedPagesCount = allNeedingOcr.size,
                    onRunOcrPage = { onRunOcrForPage(item.page.pageNumber) },
                    onRunOcrAll = { onRunOcrAllScanned(allNeedingOcr) },
                    onViewOriginal = { onViewOriginalPage(item.page.pageNumber) },
                  )
                }

                is ReflowDisplayItem.BlockItem -> {
                  ReflowBlockRenderer(
                    block = item.block,
                    preferences = preferences,
                    fontFamily = fontFamily,
                    textColor = readerText,
                    isNarrowViewport = isNarrowViewport,
                    onViewOriginalPage = onViewOriginalPage,
                  )
                  Spacer(Modifier.height(preferences.paragraphSpacingDp.dp))
                }
              }
            }

            if (hasMoreAfter) {
              item(key = "batch_load_next") {
                val batchSize = PdfBoxExtractor.DEFAULT_PAGE_BATCH_SIZE
                val remaining = (totalPages - lastLoadedPage).coerceAtLeast(1)
                val nextCount = remaining.coerceAtMost(batchSize)
                PageBatchBoundaryCard(
                  title = stringResource(R.string.action_load_next_pages, nextCount),
                  subtitle = "Loaded up to page $lastLoadedPage / $totalPages ($remaining remaining)",
                  isLoading = isLoadingMorePages,
                  loadingRange = loadingBatchRange,
                  onClick = onLoadNextBatch,
                  testTag = "load_next_batch_button",
                )
              }
            }
          }
        }
      }

      if (!isFullScreen) {
        Surface(
          tonalElevation = 2.dp,
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Page $currentPage / $totalPages • ${firstLoadedPage}–${lastLoadedPage}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                  .weight(1f)
                  .testTag("reader_page_indicator"),
              )

              Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {

                FilterChip(
                  selected = isTapPaged,
                  onClick = {
                    val next = if (isTapPaged) {
                      ReaderPaginationMode.CONTINUOUS_SCROLL
                    } else {
                      ReaderPaginationMode.TAP_PAGED
                    }
                    onPaginationModeChange(next)
                  },
                  leadingIcon = {
                    Icon(
                      imageVector = if (isTapPaged) {
                        LoomIcons.MenuBook
                      } else {
                        LoomIcons.SwapVert
                      },
                      contentDescription = null,
                      modifier = Modifier.size(16.dp),
                    )
                  },
                  label = {
                    Text(
                      text = stringResource(
                        if (isTapPaged) R.string.pagination_tap_pages else R.string.pagination_scroll,
                      ),
                      style = MaterialTheme.typography.labelMedium,
                      maxLines = 1,
                    )
                  },
                  modifier = Modifier.testTag("pagination_mode_toggle"),
                )
              }
            }

            if (isTapPaged) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("tap_pagination_footer"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                FilledTonalIconButton(
                  onClick = { coroutineScope.launch { turnBookPage(-1) } },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("tap_zone_prev"),
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.action_previous_page),
                  )
                }
                Text(
                  text = "Page $currentPage / $totalPages • ${stringResource(R.string.tap_mode_hint)}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center,
                  maxLines = 1,
                  softWrap = false,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier
                    .weight(1f)
                    .testTag("tap_mode_hint_text"),
                )
                FilledTonalIconButton(
                  onClick = { coroutineScope.launch { turnBookPage(+1) } },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("tap_zone_next"),
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.action_next_page),
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PageReferenceDivider(
  page: ReflowPage,
  totalPages: Int,
  textColor: Color,
  onViewOriginal: () -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(top = 8.dp, bottom = 12.dp),
  ) {
    HorizontalDivider(color = textColor.copy(alpha = 0.14f))
    Spacer(Modifier.height(8.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "Page ${page.pageNumber} of $totalPages",
          style = MaterialTheme.typography.labelMedium,
          color = textColor.copy(alpha = 0.72f),
          modifier = Modifier.testTag("reflow_page_header_${page.pageNumber}"),
        )

        val badgeLabel = when (page.textSource) {
          PageTextSource.OCR_GENERATED -> {
            val pct = page.ocrConfidence?.let { " ${(it * 100).roundToInt()}%" } ?: ""
            "OCR$pct"
          }
          PageTextSource.SCANNED_IMAGE_ONLY -> "Scan Only"
          PageTextSource.EMBEDDED_PDF -> when {
            page.isScannedWithNoisyText -> "Scan + Noisy Text"
            page.selectionDecision == TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT -> "OCR Verified"
            else -> "Embedded"
          }
          PageTextSource.EMPTY -> "Empty"
        }

        Surface(
          shape = RoundedCornerShape(6.dp),
          color = when (page.textSource) {
            PageTextSource.OCR_GENERATED -> MaterialTheme.colorScheme.secondaryContainer
            PageTextSource.SCANNED_IMAGE_ONLY -> MaterialTheme.colorScheme.errorContainer
            else -> textColor.copy(alpha = 0.08f)
          },
        ) {
          Text(
            text = badgeLabel,
            style = MaterialTheme.typography.labelSmall,
            color = when (page.textSource) {
              PageTextSource.OCR_GENERATED -> MaterialTheme.colorScheme.onSecondaryContainer
              PageTextSource.SCANNED_IMAGE_ONLY -> MaterialTheme.colorScheme.onErrorContainer
              else -> textColor.copy(alpha = 0.78f)
            },
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }

      TextButton(
        onClick = onViewOriginal,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("view_original_page_${page.pageNumber}"),
      ) {
        Text(
          text = stringResource(R.string.action_view_original),
          style = MaterialTheme.typography.labelMedium,
        )
      }
    }
  }
}

@Composable
private fun ScannedOrNoisyBanner(
  page: ReflowPage,
  isNoisyEmbedded: Boolean,
  isOcrRunning: Boolean,
  allScannedPagesCount: Int,
  onRunOcrPage: () -> Unit,
  onRunOcrAll: () -> Unit,
  onViewOriginal: () -> Unit,
) {
  Card(
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
    colors = CardDefaults.cardColors(
      containerColor = if (isNoisyEmbedded) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
      } else {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
      },
    ),
    modifier = Modifier
      .fillMaxWidth()
      .padding(bottom = 14.dp)
      .testTag("scanned_banner_page_${page.pageNumber}"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = if (isNoisyEmbedded) LoomIcons.WarningAmber else LoomIcons.ImageSearch,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.secondary,
        )
        Text(
          text = stringResource(
            if (isNoisyEmbedded) R.string.noisy_ocr_notice_title else R.string.scanned_page_notice_title,
          ),
          style = MaterialTheme.typography.titleSmall,
        )
      }
      Text(
        text = stringResource(
          if (isNoisyEmbedded) R.string.noisy_ocr_notice_body else R.string.scanned_page_notice_body,
        ),
        style = MaterialTheme.typography.bodySmall,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = onRunOcrPage,
          enabled = !isOcrRunning,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("run_ocr_button_page_${page.pageNumber}"),
        ) {
          Icon(LoomIcons.DocumentScanner, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(if (isNoisyEmbedded) R.string.action_rerun_ocr else R.string.action_run_ocr))
        }
        if (allScannedPagesCount > 1) {
          OutlinedButton(
            onClick = onRunOcrAll,
            enabled = !isOcrRunning,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Text("OCR All ($allScannedPagesCount)")
          }
        }
        TextButton(
          onClick = onViewOriginal,
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Text(stringResource(R.string.action_view_original))
        }
      }
    }
  }
}

@Composable
private fun ReflowBlockRenderer(
  block: ReflowBlock,
  preferences: ReflowReadingPreferences,
  fontFamily: FontFamily,
  textColor: Color,
  isNarrowViewport: Boolean,
  onViewOriginalPage: (Int) -> Unit,
) {
  val baseSp = 16.5f * preferences.fontScale
  val lineHeightSp = (baseSp * preferences.lineSpacingMultiplier).sp
  val uriHandler = LocalUriHandler.current

  when (block.blockType) {
    ReflowBlockType.Heading -> {
      val headingMultiplier = when (block.headingLevel) {
        1 -> 1.55f
        2 -> 1.30f
        else -> 1.15f
      }
      val headingSp = (baseSp * headingMultiplier).sp
      Text(
        text = block.text,
        color = textColor,
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = headingSp,
        lineHeight = (baseSp * headingMultiplier * 1.25f).sp,
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 6.dp)
          .semantics { heading() }
          .testTag("reflow_block_${block.id}"),
      )
    }

    ReflowBlockType.Caption -> {
      Text(
        text = block.text,
        color = textColor.copy(alpha = 0.78f),
        fontFamily = fontFamily,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Medium,
        fontSize = (baseSp * 0.90f).sp,
        lineHeight = (baseSp * 0.90f * preferences.lineSpacingMultiplier).sp,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("reflow_block_${block.id}"),
      )
    }

    ReflowBlockType.Footnote -> {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 4.dp)
          .testTag("reflow_block_${block.id}"),
      ) {
        HorizontalDivider(
          modifier = Modifier.width(64.dp),
          color = textColor.copy(alpha = 0.25f),
        )
        Spacer(Modifier.height(4.dp))
        Text(
          text = block.text,
          color = textColor.copy(alpha = 0.65f),
          fontFamily = fontFamily,
          fontSize = (baseSp * 0.82f).sp,
          lineHeight = (baseSp * 0.82f * 1.35f).sp,
        )
      }
    }

    ReflowBlockType.Link -> {
      val url = block.linkUrl
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
          .fillMaxWidth()
          .clickable(enabled = !url.isNullOrBlank()) {
            if (!url.isNullOrBlank()) runCatching { uriHandler.openUri(url) }
          }
          .padding(vertical = 4.dp)
          .testTag("reflow_block_${block.id}"),
      ) {
        Text(
          text = block.text,
          color = MaterialTheme.colorScheme.primary,
          fontFamily = fontFamily,
          fontSize = baseSp.sp,
          lineHeight = lineHeightSp,
          textDecoration = TextDecoration.Underline,
          modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Icon(
          imageVector = LoomIcons.OpenInNew,
          contentDescription = "Open link",
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(16.dp),
        )
      }
    }

    ReflowBlockType.List -> {
      Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("reflow_block_${block.id}"),
      ) {
        if (block.listItems.isEmpty()) {
          Text(
            text = block.text,
            color = textColor,
            fontFamily = fontFamily,
            fontSize = baseSp.sp,
            lineHeight = lineHeightSp,
          )
        } else {
          block.listItems.forEach { item ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = (item.level * 16 + 4).dp),
              verticalAlignment = Alignment.Top,
            ) {
              Text(
                text = item.marker,
                color = textColor.copy(alpha = 0.85f),
                fontFamily = fontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = baseSp.sp,
                lineHeight = lineHeightSp,
                modifier = Modifier.padding(end = 8.dp),
              )
              Text(
                text = item.text,
                color = textColor,
                fontFamily = fontFamily,
                fontSize = baseSp.sp,
                lineHeight = lineHeightSp,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    }

    ReflowBlockType.Table -> {
      val td = block.tableData
      if (td == null) {
        Text(
          text = block.text,
          color = textColor,
          fontFamily = fontFamily,
          fontSize = baseSp.sp,
          lineHeight = lineHeightSp,
          modifier = Modifier.testTag("reflow_block_${block.id}"),
        )
      } else {
        ReflowTableBlock(
          blockId = block.id,
          tableData = td,
          preferStacked = isNarrowViewport && preferences.stackedTablesOnNarrow,
          fontFamily = fontFamily,
          baseSp = baseSp * 0.90f,
          lineSpacingMultiplier = preferences.lineSpacingMultiplier,
          textColor = textColor,
        )
      }
    }

    ReflowBlockType.Image -> {
      ReflowImageBlock(
        block = block,
        fontFamily = fontFamily,
        baseSp = baseSp,
        textColor = textColor,
        onViewOriginal = { onViewOriginalPage(block.sourcePage) },
      )
    }

    ReflowBlockType.Paragraph,
    ReflowBlockType.Unknown -> {
      Text(
        text = block.text,
        color = textColor,
        fontFamily = fontFamily,
        fontWeight = if (block.style.isBold) FontWeight.SemiBold else FontWeight.Normal,
        fontStyle = if (block.style.isItalic) FontStyle.Italic else FontStyle.Normal,
        fontSize = baseSp.sp,
        lineHeight = lineHeightSp,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("reflow_block_${block.id}"),
      )
    }
  }
}

@Composable
private fun rememberDecodedImageBitmap(imagePath: String?): ImageBitmap? {
  val bitmapState by produceState<ImageBitmap?>(initialValue = null, key1 = imagePath) {
    value = if (imagePath.isNullOrBlank()) {
      null
    } else {
      withContext(Dispatchers.IO) {
        runCatching {
          BitmapFactory.decodeFile(imagePath)?.asImageBitmap()
        }.getOrNull()
      }
    }
  }
  return bitmapState
}

@Composable
private fun ReflowImageBlock(
  block: ReflowBlock,
  fontFamily: FontFamily,
  baseSp: Float,
  textColor: Color,
  onViewOriginal: () -> Unit,
) {
  val imageBitmap = rememberDecodedImageBitmap(block.imagePath)
  var showZoomDialog by remember { mutableStateOf(false) }
  var showDiagramTranscript by remember { mutableStateOf(false) }
  val borderColor = textColor.copy(alpha = 0.18f)
  val isGenericLabel = block.text.startsWith("Figure on page ") || block.text.startsWith("Diagram on page ")
  val isMultiLineTranscript = block.text.contains('\n') || block.text.length > 90

  Surface(
    shape = RoundedCornerShape(12.dp),
    color = textColor.copy(alpha = 0.04f),
    border = BorderStroke(1.dp, borderColor),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("reflow_block_${block.id}"),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (imageBitmap != null) {
        val ratio = (imageBitmap.width.toFloat() / imageBitmap.height.toFloat().coerceAtLeast(1f))
          .coerceIn(0.45f, 3.2f)
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFFAF8F4))
            .clickable { showZoomDialog = true }
            .padding(4.dp)
            .testTag("reflow_image_${block.id}"),
          contentAlignment = Alignment.Center,
        ) {
          Image(
            bitmap = imageBitmap,
            contentDescription = block.text,
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 84.dp, max = 440.dp)
              .aspectRatio(ratio),
          )
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = Color.Black.copy(alpha = 0.55f),
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(6.dp),
          ) {
            Icon(
              imageVector = LoomIcons.ZoomIn,
              contentDescription = "Zoom figure",
              tint = Color.White,
              modifier = Modifier
                .padding(4.dp)
                .size(16.dp),
            )
          }
        }

        if (!isGenericLabel && !isMultiLineTranscript) {
          Text(
            text = block.text,
            color = textColor.copy(alpha = 0.85f),
            fontFamily = fontFamily,
            fontSize = (baseSp * 0.88f).sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.fillMaxWidth(),
          )
        } else if (!isGenericLabel && isMultiLineTranscript) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Figure / Diagram (Page ${block.sourcePage})",
              style = MaterialTheme.typography.labelSmall,
              color = textColor.copy(alpha = 0.68f),
            )
            TextButton(
              onClick = { showDiagramTranscript = !showDiagramTranscript },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Text(
                text = if (showDiagramTranscript) "Hide text" else "Show text",
                style = MaterialTheme.typography.labelSmall,
              )
            }
          }
          if (showDiagramTranscript) {
            Text(
              text = block.text,
              color = textColor.copy(alpha = 0.82f),
              fontFamily = fontFamily,
              fontSize = (baseSp * 0.86f).sp,
              lineHeight = (baseSp * 0.86f * 1.35f).sp,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      } else {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
          ) {
            Icon(
              imageVector = LoomIcons.ImageSearch,
              contentDescription = null,
              tint = textColor.copy(alpha = 0.7f),
            )
            Text(
              text = if (!isGenericLabel) block.text else "Figure on page ${block.sourcePage}",
              color = textColor.copy(alpha = 0.8f),
              fontFamily = fontFamily,
              fontSize = (baseSp * 0.88f).sp,
            )
          }
          TextButton(
            onClick = onViewOriginal,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Text(stringResource(R.string.action_view_original), style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    }
  }

  if (showZoomDialog && imageBitmap != null) {
    Dialog(
      onDismissRequest = { showZoomDialog = false },
      properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
      Surface(
        color = Color(0xFF141413),
        modifier = Modifier.fillMaxSize(),
      ) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        ) {
          Image(
            bitmap = imageBitmap,
            contentDescription = block.text,
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxSize()
              .padding(vertical = 48.dp)
              .clip(RoundedCornerShape(8.dp))
              .background(Color(0xFFFAF8F4)),
          )
          IconButton(
            onClick = { showZoomDialog = false },
            modifier = Modifier
              .align(Alignment.TopEnd)
              .minimumInteractiveComponentSize(),
          ) {
            Icon(
              imageVector = Icons.Filled.Close,
              contentDescription = "Close figure preview",
              tint = Color.White,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun TableCellImage(
  imagePath: String,
  contentDescription: String,
  modifier: Modifier = Modifier,
) {
  val bitmap = rememberDecodedImageBitmap(imagePath)
  if (bitmap != null) {
    val ratio = (bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)).coerceIn(0.5f, 2.5f)
    Box(
      modifier = modifier
        .clip(RoundedCornerShape(6.dp))
        .background(Color(0xFFFAF8F4))
        .padding(3.dp),
      contentAlignment = Alignment.Center,
    ) {
      Image(
        bitmap = bitmap,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 56.dp, max = 160.dp)
          .aspectRatio(ratio),
      )
    }
  }
}

@Composable
private fun ReflowTableBlock(
  blockId: String,
  tableData: ReflowTableData,
  preferStacked: Boolean,
  fontFamily: FontFamily,
  baseSp: Float,
  lineSpacingMultiplier: Float,
  textColor: Color,
) {
  var stackedMode by remember(preferStacked) { mutableStateOf(preferStacked) }
  val lineHeightSp = (baseSp * lineSpacingMultiplier).sp
  val borderColor = textColor.copy(alpha = 0.22f)

  Surface(
    shape = RoundedCornerShape(12.dp),
    color = textColor.copy(alpha = 0.04f),
    border = BorderStroke(1.dp, borderColor),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("reflow_block_$blockId"),
  ) {
    Column(modifier = Modifier.padding(12.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Table (${tableData.rows.size + 1} rows × ${tableData.columnCount} cols)",
          style = MaterialTheme.typography.labelSmall,
          color = textColor.copy(alpha = 0.65f),
        )
        TextButton(
          onClick = { stackedMode = !stackedMode },
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Icon(
            imageVector = if (stackedMode) LoomIcons.TableChart else LoomIcons.ViewAgenda,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
          )
          Spacer(Modifier.width(4.dp))
          Text(
            text = stringResource(if (stackedMode) R.string.table_grid_view else R.string.table_stacked_view),
            style = MaterialTheme.typography.labelSmall,
          )
        }
      }

      Spacer(Modifier.height(6.dp))

      if (stackedMode) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          tableData.rows.forEachIndexed { rowIdx, row ->
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                .padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              val colCount = maxOf(tableData.columnCount, row.size)
              for (colIdx in 0 until colCount) {
                val cellValue = row.getOrNull(colIdx).orEmpty()
                val cellImagePath = tableData.cellImages["$rowIdx:$colIdx"]
                if (cellValue.isNotBlank() || !cellImagePath.isNullOrBlank()) {
                  val headerLabel = tableData.headers.getOrNull(colIdx)?.takeIf { it.isNotBlank() }
                    ?: "Column ${colIdx + 1}"
                  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                      text = headerLabel,
                      color = textColor.copy(alpha = 0.7f),
                      fontFamily = fontFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = (baseSp * 0.88f).sp,
                    )
                    if (!cellImagePath.isNullOrBlank()) {
                      TableCellImage(
                        imagePath = cellImagePath,
                        contentDescription = "$headerLabel row ${rowIdx + 1}",
                        modifier = Modifier.fillMaxWidth(),
                      )
                    }
                    if (cellValue.isNotBlank()) {
                      Text(
                        text = cellValue,
                        color = textColor,
                        fontFamily = fontFamily,
                        fontSize = baseSp.sp,
                        lineHeight = lineHeightSp,
                      )
                    }
                  }
                  if (colIdx < colCount - 1) {
                    HorizontalDivider(color = borderColor.copy(alpha = 0.5f))
                  }
                }
              }
            }
          }
        }
      } else {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        ) {
          val allRows = listOf(tableData.headers) + tableData.rows
          allRows.forEachIndexed { rowIdx, row ->
            val isHeader = rowIdx == 0
            Row(
              modifier = Modifier
                .background(if (isHeader) textColor.copy(alpha = 0.08f) else Color.Transparent)
                .border(0.5.dp, borderColor),
            ) {
              for (c in 0 until tableData.columnCount) {
                val cellText = row.getOrNull(c).orEmpty()
                val cellImagePath = if (isHeader) null else tableData.cellImages["${rowIdx - 1}:$c"]
                Box(
                  modifier = Modifier
                    .width(150.dp)
                    .padding(8.dp),
                ) {
                  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!cellImagePath.isNullOrBlank()) {
                      TableCellImage(
                        imagePath = cellImagePath,
                        contentDescription = "Cell ${rowIdx}_$c",
                        modifier = Modifier.fillMaxWidth(),
                      )
                    }
                    if (cellText.isNotBlank() || cellImagePath.isNullOrBlank()) {
                      Text(
                        text = cellText,
                        color = textColor,
                        fontFamily = fontFamily,
                        fontWeight = if (isHeader) FontWeight.Bold else FontWeight.Normal,
                        fontSize = baseSp.sp,
                        lineHeight = lineHeightSp,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PageBatchBoundaryCard(
  title: String,
  subtitle: String,
  isLoading: Boolean,
  loadingRange: IntRange?,
  onClick: () -> Unit,
  testTag: String,
) {
  Card(
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 10.dp),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (isLoading) {
        val label = if (loadingRange != null) {
          stringResource(R.string.loading_more_pages_range, loadingRange.first, loadingRange.last)
        } else {
          stringResource(R.string.loading_extracting_pdf)
        }
        Text(
          text = label,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
        )
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
      } else {
        OutlinedButton(
          onClick = onClick,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(testTag),
        ) {
          Text(text = title)
        }
      }
    }
  }
}
