package com.example.ui.reader

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pdf.data.AutoCropLevel
import com.example.pdf.data.OriginalCropMode
import com.example.pdf.data.OriginalScrollDirection
import com.example.pdf.data.ResolvedPdfSource
import com.example.ui.theme.LoomIcons
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private class PooledPdfRenderer(context: Context, source: ResolvedPdfSource) {
  val mutex = Mutex()
  val pfdHandle: ResolvedPdfSource.PfdHandle = requireNotNull(source.openSeekablePfd(context)) {
    "Unable to open PDF descriptor for ${source.displayName}"
  }
  val renderer: PdfRenderer = PdfRenderer(pfdHandle.pfd)

  fun close() {
    runCatching { renderer.close() }
    runCatching { pfdHandle.close() }
  }
}

private data class RenderedPageEntry(
  val bitmap: Bitmap,
  val rawAutoCrop: CropInsets,
  val columnSplitX: Float,
)

internal fun isCenterScreenTap(offset: Offset, width: Float, height: Float): Boolean {
  if (width <= 0f || height <= 0f) return false
  val nx = offset.x / width
  val ny = offset.y / height
  return nx in 0.32f..0.68f && ny in 0.28f..0.72f
}

@Composable
fun OriginalPdfViewer(
  source: ResolvedPdfSource,
  currentPage: Int,
  totalPages: Int,
  scrollDirection: OriginalScrollDirection,
  twoColumnMode: Boolean,
  isFullScreen: Boolean,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel = AutoCropLevel.MEDIUM,
  manualCropInsets: CropInsets,
  onPageSelected: (Int) -> Unit,
  onScrollDirectionChange: (OriginalScrollDirection) -> Unit,
  onTwoColumnModeChange: (Boolean) -> Unit,
  onCropModeChange: (OriginalCropMode) -> Unit,
  onAutoCropLevelChange: (AutoCropLevel) -> Unit = {},
  onManualCropChange: (CropInsets) -> Unit,
  onToggleFullScreen: () -> Unit = {},
  onRelinkRequested: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val sourceKey = "${source.documentId}|${source.uri}|${source.file?.absolutePath}|${source.cacheFingerprint}"
  val isLowRam = remember(context) {
    (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
  }
  val minZoom = if (twoColumnMode) 0.50f else 1.0f

  var zoomScale by remember(sourceKey) { mutableFloatStateOf(1f) }
  var panOffset by remember(sourceKey) { mutableStateOf(Offset.Zero) }
  var activeColumnIndex by remember(sourceKey) { mutableIntStateOf(0) }
  var isEditingCrop by remember { mutableStateOf(false) }
  var draftManualInsets by remember(manualCropInsets) { mutableStateOf(manualCropInsets.clamped()) }
  val coroutineScope = rememberCoroutineScope()
  val currentOnToggleFullScreen by rememberUpdatedState(onToggleFullScreen)
  val currentAutoCropLevel by rememberUpdatedState(autoCropLevel)

  LaunchedEffect(twoColumnMode) {
    if (!twoColumnMode) {
      activeColumnIndex = 0
    }
    zoomScale = 1f
    panOffset = Offset.Zero
  }

  // Byte-budgeted LruCache keeps heap low on weak devices without recycling active Canvas bitmaps
  val bitmapCache = remember(sourceKey, isLowRam) {
    val budgetBytes = if (isLowRam) 10 * 1024 * 1024 else 24 * 1024 * 1024
    object : LruCache<Int, Bitmap>(budgetBytes) {
      override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
  }
  val rawAutoCropCache = remember(sourceKey) { mutableStateMapOf<Int, CropInsets>() }
  val columnSplitCache = remember(sourceKey) { mutableStateMapOf<Int, Float>() }

  val rendererInit = remember(sourceKey) {
    try {
      PooledPdfRenderer(context, source) to null
    } catch (t: Throwable) {
      null to (t.message ?: "Unable to open PDF renderer")
    }
  }
  val pooledRenderer = rendererInit.first
  var renderError by remember(sourceKey) { mutableStateOf(rendererInit.second) }

  DisposableEffect(sourceKey) {
    onDispose {
      bitmapCache.evictAll()
      rawAutoCropCache.clear()
      columnSplitCache.clear()
      pooledRenderer?.close()
    }
  }

  suspend fun loadRenderedPage(pageNumber: Int): RenderedPageEntry? {
    val cachedBmp = bitmapCache.get(pageNumber)
    if (cachedBmp != null && !cachedBmp.isRecycled) {
      val rawAuto = rawAutoCropCache[pageNumber] ?: withContext(Dispatchers.Default) {
        AutoMarginCropper.detectRawInkBounds(cachedBmp).also { rawAutoCropCache[pageNumber] = it }
      }
      val outer = AutoMarginCropper.applyAutoCropLevel(rawAuto, currentAutoCropLevel)
      val splitX = columnSplitCache[pageNumber] ?: withContext(Dispatchers.Default) {
        AutoMarginCropper.detectColumnSplitX(cachedBmp, outer).also { columnSplitCache[pageNumber] = it }
      }
      return RenderedPageEntry(cachedBmp, rawAuto, splitX)
    }

    return try {
      val rendered = withContext(Dispatchers.IO) {
        val holder = pooledRenderer ?: error(rendererInit.second ?: "Unable to open PDF renderer")
        holder.mutex.withLock {
          val idx = (pageNumber - 1).coerceIn(0, (holder.renderer.pageCount - 1).coerceAtLeast(0))
          holder.renderer.openPage(idx).use { page ->
            val scale = if (isLowRam) 1.25f else 1.5f
            val maxW = if (isLowRam) 1080 else 1440
            val maxH = if (isLowRam) 1560 else 2048
            val w = (page.width * scale).roundToInt().coerceIn(540, maxW)
            val h = (page.height * scale).roundToInt().coerceIn(540, maxH)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
              eraseColor(AndroidColor.WHITE)
              page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
          }
        }
      }
      val (rawAuto, detectedSplitX) = withContext(Dispatchers.Default) {
        val raw = AutoMarginCropper.detectRawInkBounds(rendered)
        val outer = AutoMarginCropper.applyAutoCropLevel(raw, currentAutoCropLevel)
        val split = AutoMarginCropper.detectColumnSplitX(rendered, outer)
        raw to split
      }
      bitmapCache.put(pageNumber, rendered)
      rawAutoCropCache[pageNumber] = rawAuto
      columnSplitCache[pageNumber] = detectedSplitX
      renderError = null
      RenderedPageEntry(rendered, rawAuto, detectedSplitX)
    } catch (c: CancellationException) {
      throw c
    } catch (t: Throwable) {
      renderError = t.message ?: "Unable to render PDF page in this environment"
      null
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.surfaceContainerHigh),
  ) {
    if (isEditingCrop && !isFullScreen) {
      CropEditorView(
        pageNumber = currentPage,
        loadPage = { loadRenderedPage(currentPage) },
        cropMode = cropMode,
        autoCropLevel = autoCropLevel,
        draftInsets = draftManualInsets,
        onDraftChange = { draftManualInsets = it.clamped() },
        onSelectMode = { mode ->
          onCropModeChange(mode)
          if (mode == OriginalCropMode.NONE) {
            isEditingCrop = false
          }
        },
        onSelectAutoCropLevel = onAutoCropLevelChange,
        onApplyCrop = {
          if (cropMode == OriginalCropMode.MANUAL) {
            onManualCropChange(draftManualInsets)
          }
          isEditingCrop = false
        },
        onResetManual = {
          draftManualInsets = CropInsets(0.06f, 0.06f, 0.06f, 0.06f)
        },
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      )
    } else {
      val safeTotalPages = totalPages.coerceAtLeast(1)
      val totalColumnSlots = safeTotalPages * 2
      val currentSlot = ((currentPage - 1).coerceIn(0, safeTotalPages - 1) * 2 + activeColumnIndex.coerceIn(0, 1))
        .coerceIn(0, totalColumnSlots - 1)

      val colPagerState = rememberPagerState(
        initialPage = currentSlot,
        pageCount = { totalColumnSlots },
      )
      val colVerticalState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentSlot,
      )

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .pointerInput(currentPage, scrollDirection, twoColumnMode) {
            detectTransformGestures { _, pan, zoom, _ ->
              val lowBound = if (twoColumnMode) 0.50f else 1.0f
              val newScale = (zoomScale * zoom).coerceIn(lowBound, 4.0f)
              zoomScale = newScale
              panOffset = if (newScale > 1.02f) {
                Offset(
                  x = (panOffset.x + pan.x).coerceIn(-1200f, 1200f),
                  y = (panOffset.y + pan.y).coerceIn(-1400f, 1400f),
                )
              } else {
                Offset.Zero
              }
            }
          }
          .testTag("original_pdf_canvas"),
        contentAlignment = Alignment.Center,
      ) {
        if (twoColumnMode) {
          if (scrollDirection == OriginalScrollDirection.HORIZONTAL) {
            LaunchedEffect(currentPage, activeColumnIndex) {
              val targetSlot = ((currentPage - 1).coerceIn(0, safeTotalPages - 1) * 2 +
                activeColumnIndex.coerceIn(0, 1)).coerceIn(0, totalColumnSlots - 1)
              if (colPagerState.currentPage != targetSlot) {
                colPagerState.animateScrollToPage(targetSlot)
              }
            }

            LaunchedEffect(colPagerState) {
              snapshotFlow { colPagerState.currentPage }
                .distinctUntilChanged()
                .collect { slot ->
                  val newPage = (slot / 2 + 1).coerceIn(1, safeTotalPages)
                  val newCol = slot % 2
                  activeColumnIndex = newCol
                  if (newPage != currentPage) {
                    if (zoomScale > 1.02f) {
                      zoomScale = 1f
                    }
                    panOffset = Offset.Zero
                    onPageSelected(newPage)
                  }
                }
            }

            HorizontalPager(
              state = colPagerState,
              userScrollEnabled = zoomScale <= 1.05f,
              modifier = Modifier
                .fillMaxSize()
                .testTag("original_two_col_pager"),
            ) { slotIdx ->
              val pageNum = (slotIdx / 2 + 1).coerceIn(1, safeTotalPages)
              val colIdx = slotIdx % 2
              OriginalTwoColumnSlotCard(
                pageNumber = pageNum,
                totalPages = safeTotalPages,
                columnIndex = colIdx,
                cropMode = cropMode,
                autoCropLevel = autoCropLevel,
                manualInsets = manualCropInsets,
                zoomScale = if (slotIdx == currentSlot) zoomScale else zoomScale.coerceAtMost(1f),
                panOffset = if (slotIdx == currentSlot) panOffset else Offset.Zero,
                renderError = renderError,
                onRelinkRequested = onRelinkRequested,
                loadPage = { loadRenderedPage(pageNum) },
                onToggleDoubleTapZoom = {
                  if (zoomScale > 1.2f || zoomScale < 0.95f) {
                    zoomScale = 1f
                    panOffset = Offset.Zero
                  } else {
                    zoomScale = 1.8f
                  }
                },
                onNavigateColumnStep = { step ->
                  val targetSlot = (slotIdx + step).coerceIn(0, totalColumnSlots - 1)
                  if (targetSlot != slotIdx) {
                    coroutineScope.launch {
                      colPagerState.animateScrollToPage(targetSlot)
                    }
                  }
                },
                onToggleFullScreen = { currentOnToggleFullScreen() },
                modifier = Modifier.fillMaxSize(),
              )
            }
          } else {
            LaunchedEffect(currentPage, activeColumnIndex) {
              val targetSlot = ((currentPage - 1).coerceIn(0, safeTotalPages - 1) * 2 +
                activeColumnIndex.coerceIn(0, 1)).coerceIn(0, totalColumnSlots - 1)
              val visibleIndices = colVerticalState.layoutInfo.visibleItemsInfo.map { it.index }
              if (targetSlot !in visibleIndices) {
                colVerticalState.scrollToItem(targetSlot)
              }
            }

            LaunchedEffect(colVerticalState) {
              snapshotFlow { colVerticalState.firstVisibleItemIndex }
                .distinctUntilChanged()
                .collect { slot ->
                  val newPage = (slot / 2 + 1).coerceIn(1, safeTotalPages)
                  val newCol = slot % 2
                  activeColumnIndex = newCol
                  if (newPage != currentPage) {
                    onPageSelected(newPage)
                  }
                }
            }

            val layerZoom = zoomScale.coerceAtLeast(1f)
            LazyColumn(
              state = colVerticalState,
              userScrollEnabled = zoomScale <= 1.05f,
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (isFullScreen) 18.dp else 10.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                  scaleX = layerZoom
                  scaleY = layerZoom
                  translationX = panOffset.x
                  translationY = panOffset.y
                }
                .pointerInput(Unit) {
                  detectTapGestures(
                    onDoubleTap = {
                      if (zoomScale > 1.2f || zoomScale < 0.95f) {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                      } else {
                        zoomScale = 1.8f
                      }
                    },
                    onTap = { offset ->
                      if (isCenterScreenTap(offset, size.width.toFloat(), size.height.toFloat())) {
                        currentOnToggleFullScreen()
                      }
                    },
                  )
                }
                .testTag("original_two_col_vertical_list"),
            ) {
              items(totalColumnSlots, key = { "col_slot_$it" }) { slotIdx ->
                val pageNum = (slotIdx / 2 + 1).coerceIn(1, safeTotalPages)
                val colIdx = slotIdx % 2
                OriginalVerticalColumnItem(
                  pageNumber = pageNum,
                  totalPages = safeTotalPages,
                  columnIndex = colIdx,
                  cropMode = cropMode,
                  autoCropLevel = autoCropLevel,
                  manualInsets = manualCropInsets,
                  widthFraction = zoomScale.coerceIn(0.50f, 1.0f),
                  renderError = renderError,
                  loadPage = { loadRenderedPage(pageNum) },
                )
              }
            }
          }
        } else if (scrollDirection == OriginalScrollDirection.HORIZONTAL) {
          val pagerState = rememberPagerState(
            initialPage = (currentPage - 1).coerceIn(0, safeTotalPages - 1),
            pageCount = { safeTotalPages },
          )

          LaunchedEffect(currentPage) {
            val targetIdx = (currentPage - 1).coerceIn(0, safeTotalPages - 1)
            if (pagerState.currentPage != targetIdx) {
              pagerState.animateScrollToPage(targetIdx)
            }
          }

          LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.currentPage + 1 }
              .distinctUntilChanged()
              .collect { page ->
                if (page != currentPage) {
                  zoomScale = 1f
                  panOffset = Offset.Zero
                  onPageSelected(page)
                }
              }
          }

          HorizontalPager(
            state = pagerState,
            userScrollEnabled = zoomScale <= 1.05f,
            modifier = Modifier
              .fillMaxSize()
              .pointerInput(Unit) {
                detectTapGestures(
                  onDoubleTap = {
                    if (zoomScale > 1.2f) {
                      zoomScale = 1f
                      panOffset = Offset.Zero
                    } else {
                      zoomScale = 2.0f
                    }
                  },
                  onTap = { offset ->
                    if (isCenterScreenTap(offset, size.width.toFloat(), size.height.toFloat())) {
                      currentOnToggleFullScreen()
                    }
                  },
                )
              }
              .testTag("original_horizontal_pager"),
          ) { pageIdx ->
            val pageNum = pageIdx + 1
            OriginalSinglePageCard(
              pageNumber = pageNum,
              totalPages = safeTotalPages,
              cropMode = cropMode,
              autoCropLevel = autoCropLevel,
              manualInsets = manualCropInsets,
              zoomScale = if (pageNum == currentPage) zoomScale else 1f,
              panOffset = if (pageNum == currentPage) panOffset else Offset.Zero,
              renderError = renderError,
              onRelinkRequested = onRelinkRequested,
              loadPage = { loadRenderedPage(pageNum) },
              modifier = Modifier.fillMaxSize(),
            )
          }
        } else {
          val verticalState = rememberLazyListState(
            initialFirstVisibleItemIndex = (currentPage - 1).coerceIn(0, safeTotalPages - 1),
          )

          LaunchedEffect(currentPage) {
            val targetIdx = (currentPage - 1).coerceIn(0, safeTotalPages - 1)
            val visibleIndices = verticalState.layoutInfo.visibleItemsInfo.map { it.index }
            if (targetIdx !in visibleIndices) {
              verticalState.scrollToItem(targetIdx)
            }
          }

          LaunchedEffect(verticalState) {
            snapshotFlow { verticalState.firstVisibleItemIndex + 1 }
              .distinctUntilChanged()
              .collect { page ->
                if (page != currentPage) {
                  onPageSelected(page)
                }
              }
          }

          LazyColumn(
            state = verticalState,
            userScrollEnabled = zoomScale <= 1.05f,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = if (isFullScreen) 18.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer {
                scaleX = zoomScale
                scaleY = zoomScale
                translationX = panOffset.x
                translationY = panOffset.y
              }
              .pointerInput(Unit) {
                detectTapGestures(
                  onDoubleTap = {
                    if (zoomScale > 1.2f) {
                      zoomScale = 1f
                      panOffset = Offset.Zero
                    } else {
                      zoomScale = 2.0f
                    }
                  },
                  onTap = { offset ->
                    if (isCenterScreenTap(offset, size.width.toFloat(), size.height.toFloat())) {
                      currentOnToggleFullScreen()
                    }
                  },
                )
              }
              .testTag("original_vertical_list"),
          ) {
            items(safeTotalPages, key = { it + 1 }) { pageIdx ->
              val pageNum = pageIdx + 1
              OriginalVerticalPageItem(
                pageNumber = pageNum,
                totalPages = safeTotalPages,
                cropMode = cropMode,
                autoCropLevel = autoCropLevel,
                manualInsets = manualCropInsets,
                renderError = renderError,
                loadPage = { loadRenderedPage(pageNum) },
              )
            }
          }
        }
      }
    }

    if (!isFullScreen) {
      val safeTotalPages = totalPages.coerceAtLeast(1)
      val totalColumnSlots = safeTotalPages * 2
      val currentSlot = ((currentPage - 1).coerceIn(0, safeTotalPages - 1) * 2 + activeColumnIndex.coerceIn(0, 1))
        .coerceIn(0, totalColumnSlots - 1)

      Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("original_bottom_controls_dock"),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilterChip(
              selected = scrollDirection == OriginalScrollDirection.VERTICAL,
              onClick = {
                val next = if (scrollDirection == OriginalScrollDirection.HORIZONTAL) {
                  OriginalScrollDirection.VERTICAL
                } else {
                  OriginalScrollDirection.HORIZONTAL
                }
                zoomScale = 1f
                panOffset = Offset.Zero
                onScrollDirectionChange(next)
              },
              leadingIcon = {
                Icon(
                  imageVector = if (scrollDirection == OriginalScrollDirection.HORIZONTAL) {
                    LoomIcons.SwapHoriz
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
                    if (scrollDirection == OriginalScrollDirection.HORIZONTAL) {
                      R.string.original_scroll_horizontal
                    } else {
                      R.string.original_scroll_vertical
                    },
                  ),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              },
              modifier = Modifier.testTag("original_scroll_dir_toggle"),
            )

            FilterChip(
              selected = twoColumnMode,
              onClick = {
                zoomScale = 1f
                panOffset = Offset.Zero
                onTwoColumnModeChange(!twoColumnMode)
              },
              leadingIcon = {
                Icon(
                  imageVector = LoomIcons.ViewColumn,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              label = {
                Text(
                  text = stringResource(R.string.original_two_column),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              },
              modifier = Modifier.testTag("original_two_column_toggle"),
            )

            FilterChip(
              selected = cropMode != OriginalCropMode.NONE || isEditingCrop,
              onClick = {
                draftManualInsets = manualCropInsets.clamped()
                isEditingCrop = !isEditingCrop
              },
              leadingIcon = {
                Icon(
                  imageVector = LoomIcons.Crop,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              label = {
                val chipText = when (cropMode) {
                  OriginalCropMode.NONE -> stringResource(R.string.original_crop_off)
                  OriginalCropMode.AUTO -> "Auto • ${autoCropLevel.label}"
                  OriginalCropMode.MANUAL -> stringResource(R.string.original_crop_manual)
                }
                Text(
                  text = chipText,
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              },
              modifier = Modifier.testTag("original_crop_button"),
            )
          }

          if (safeTotalPages > 1 && !isEditingCrop) {
            Slider(
              value = currentPage.toFloat(),
              onValueChange = {
                activeColumnIndex = 0
                onPageSelected(it.roundToInt())
              },
              valueRange = 1f..safeTotalPages.toFloat(),
              steps = (safeTotalPages - 2).coerceAtLeast(0),
              modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .testTag("original_page_slider"),
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              val canStepPrev = if (twoColumnMode) currentSlot > 0 else currentPage > 1
              val canStepNext = if (twoColumnMode) currentSlot < totalColumnSlots - 1 else currentPage < safeTotalPages

              FilledTonalIconButton(
                onClick = {
                  if (twoColumnMode) {
                    val prevSlot = (currentSlot - 1).coerceAtLeast(0)
                    activeColumnIndex = prevSlot % 2
                    onPageSelected((prevSlot / 2 + 1).coerceIn(1, safeTotalPages))
                  } else {
                    onPageSelected((currentPage - 1).coerceAtLeast(1))
                  }
                },
                enabled = canStepPrev,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("prev_original_page_button"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                  contentDescription = stringResource(R.string.action_previous_page),
                )
              }
              Spacer(Modifier.width(4.dp))
              Text(
                text = if (twoColumnMode) {
                  "P.$currentPage/$safeTotalPages • C${activeColumnIndex + 1}/2"
                } else {
                  "Page $currentPage/$safeTotalPages"
                },
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                  .weight(1f, fill = false)
                  .testTag("original_page_label"),
              )
              Spacer(Modifier.width(4.dp))
              FilledTonalIconButton(
                onClick = {
                  if (twoColumnMode) {
                    val nextSlot = (currentSlot + 1).coerceAtMost(totalColumnSlots - 1)
                    activeColumnIndex = nextSlot % 2
                    onPageSelected((nextSlot / 2 + 1).coerceIn(1, safeTotalPages))
                  } else {
                    onPageSelected((currentPage + 1).coerceAtMost(safeTotalPages))
                  }
                },
                enabled = canStepNext,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("next_original_page_button"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                  contentDescription = stringResource(R.string.action_next_page),
                )
              }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
              val zoomStep = if (twoColumnMode) 0.25f else 0.35f
              IconButton(
                onClick = {
                  zoomScale = (zoomScale - zoomStep).coerceAtLeast(minZoom)
                  if (zoomScale <= 1.02f) panOffset = Offset.Zero
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("original_zoom_out_button"),
              ) {
                Icon(imageVector = LoomIcons.ZoomOut, contentDescription = "Zoom out")
              }
              TextButton(
                onClick = {
                  zoomScale = 1f
                  panOffset = Offset.Zero
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                modifier = Modifier
                  .defaultMinSize(minWidth = 52.dp)
                  .testTag("original_zoom_reset_button"),
              ) {
                Text(
                  text = "${(zoomScale * 100).roundToInt()}%",
                  style = MaterialTheme.typography.labelSmall,
                  maxLines = 1,
                  softWrap = false,
                )
              }
              IconButton(
                onClick = { zoomScale = (zoomScale + zoomStep).coerceAtMost(4.0f) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("original_zoom_in_button"),
              ) {
                Icon(imageVector = LoomIcons.ZoomIn, contentDescription = "Zoom in")
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun rememberCroppedPainter(
  entry: RenderedPageEntry,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  manualInsets: CropInsets,
  columnIndex: Int? = null,
): BitmapPainter? {
  val bmp = entry.bitmap
  if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
  val outerInsets = when (cropMode) {
    OriginalCropMode.NONE -> CropInsets()
    OriginalCropMode.AUTO -> AutoMarginCropper.applyAutoCropLevel(entry.rawAutoCrop, autoCropLevel)
    OriginalCropMode.MANUAL -> manualInsets.clamped()
  }
  val activeInsets = if (columnIndex != null) {
    AutoMarginCropper.columnCropInsets(
      outer = outerInsets,
      columnIndex = columnIndex,
      splitX = entry.columnSplitX,
    )
  } else {
    outerInsets
  }
  return remember(bmp, activeInsets) {
    val srcX = (bmp.width * activeInsets.left).roundToInt().coerceIn(0, bmp.width - 2)
    val srcY = (bmp.height * activeInsets.top).roundToInt().coerceIn(0, bmp.height - 2)
    val srcR = (bmp.width * (1f - activeInsets.right)).roundToInt().coerceIn(srcX + 2, bmp.width)
    val srcB = (bmp.height * (1f - activeInsets.bottom)).roundToInt().coerceIn(srcY + 2, bmp.height)
    BitmapPainter(
      image = bmp.asImageBitmap(),
      srcOffset = IntOffset(srcX, srcY),
      srcSize = IntSize((srcR - srcX).coerceAtLeast(2), (srcB - srcY).coerceAtLeast(2)),
      filterQuality = FilterQuality.Medium,
    )
  }
}

@Composable
private fun OriginalTwoColumnSlotCard(
  pageNumber: Int,
  totalPages: Int,
  columnIndex: Int,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  manualInsets: CropInsets,
  zoomScale: Float,
  panOffset: Offset,
  renderError: String?,
  onRelinkRequested: (() -> Unit)?,
  loadPage: suspend () -> RenderedPageEntry?,
  onToggleDoubleTapZoom: () -> Unit,
  onNavigateColumnStep: (Int) -> Unit,
  onToggleFullScreen: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val entry by produceState<RenderedPageEntry?>(initialValue = null, key1 = pageNumber) {
    value = loadPage()
  }
  val scrollState = rememberScrollState()
  val coroutineScope = rememberCoroutineScope()
  val currentOnToggleFullScreen by rememberUpdatedState(onToggleFullScreen)
  var viewportHeightPx by remember { mutableIntStateOf(600) }
  var viewportWidthPx by remember { mutableIntStateOf(400) }

  Box(
    modifier = modifier
      .fillMaxSize()
      .onSizeChanged {
        if (it.width > 0) viewportWidthPx = it.width
        if (it.height > 0) viewportHeightPx = it.height
      }
      .pointerInput(pageNumber, columnIndex, zoomScale) {
        detectTapGestures(
          onDoubleTap = { onToggleDoubleTapZoom() },
          onTap = { offset ->
            val w = viewportWidthPx.toFloat().coerceAtLeast(1f)
            val h = viewportHeightPx.toFloat().coerceAtLeast(1f)
            val nx = offset.x / w
            val ny = offset.y / h
            val stepPx = (viewportHeightPx * 0.80f).coerceAtLeast(160f)
            if (nx > 0.68f || ny > 0.72f) {
              if (scrollState.canScrollForward) {
                coroutineScope.launch { scrollState.animateScrollBy(stepPx) }
              } else {
                onNavigateColumnStep(+1)
              }
            } else if (nx < 0.32f || ny < 0.28f) {
              if (scrollState.canScrollBackward) {
                coroutineScope.launch { scrollState.animateScrollBy(-stepPx) }
              } else {
                onNavigateColumnStep(-1)
              }
            } else if (isCenterScreenTap(offset, w, h)) {
              currentOnToggleFullScreen()
            }
          },
        )
      },
    contentAlignment = Alignment.TopCenter,
  ) {
    val loaded = entry
    if (loaded != null && !loaded.bitmap.isRecycled) {
      val painter = rememberCroppedPainter(loaded, cropMode, autoCropLevel, manualInsets, columnIndex = columnIndex)
      if (painter != null) {
        val intrinsic = painter.intrinsicSize
        val aspect = (intrinsic.width / intrinsic.height.coerceAtLeast(1f)).coerceIn(0.20f, 2.0f)
        val widthFraction = zoomScale.coerceIn(0.50f, 1.0f)
        val layerScale = zoomScale.coerceAtLeast(1.0f)
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = zoomScale <= 1.05f)
            .padding(horizontal = 6.dp, vertical = 8.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Surface(
            shadowElevation = 6.dp,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
              .fillMaxWidth(widthFraction)
              .graphicsLayer {
                scaleX = layerScale
                scaleY = layerScale
                translationX = panOffset.x
                translationY = panOffset.y
              },
          ) {
            Image(
              painter = painter,
              contentDescription = "Original PDF page $pageNumber of $totalPages column ${columnIndex + 1}",
              contentScale = ContentScale.FillWidth,
              modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(999.dp),
          color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
          tonalElevation = 2.dp,
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 12.dp, top = 12.dp)
            .testTag("original_col_badge"),
        ) {
          Text(
            text = if (columnIndex == 0) {
              "P$pageNumber • Col 1 (Left)"
            } else {
              "P$pageNumber • Col 2 (Right)"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }
    } else if (renderError != null) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
          .align(Alignment.Center)
          .padding(24.dp),
      ) {
        Text(
          text = renderError,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.error,
        )
        if (onRelinkRequested != null) {
          OutlinedButton(onClick = onRelinkRequested) {
            Text(stringResource(R.string.action_reselect_pdf))
          }
        }
      }
    } else {
      CircularProgressIndicator(
        modifier = Modifier
          .align(Alignment.Center)
          .size(36.dp),
      )
    }
  }
}

@Composable
private fun OriginalVerticalColumnItem(
  pageNumber: Int,
  totalPages: Int,
  columnIndex: Int,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  manualInsets: CropInsets,
  widthFraction: Float = 1f,
  renderError: String?,
  loadPage: suspend () -> RenderedPageEntry?,
) {
  val entry by produceState<RenderedPageEntry?>(initialValue = null, key1 = pageNumber) {
    value = loadPage()
  }

  val loaded = entry
  if (loaded != null && !loaded.bitmap.isRecycled) {
    val painter = rememberCroppedPainter(loaded, cropMode, autoCropLevel, manualInsets, columnIndex = columnIndex)
    if (painter != null) {
      val intrinsic = painter.intrinsicSize
      val aspect = (intrinsic.width / intrinsic.height.coerceAtLeast(1f)).coerceIn(0.20f, 2.0f)
      Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
      ) {
        Surface(
          shadowElevation = 4.dp,
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.fillMaxWidth(widthFraction.coerceIn(0.50f, 1.0f)),
        ) {
          Image(
            painter = painter,
            contentDescription = "Original PDF page $pageNumber of $totalPages column ${columnIndex + 1}",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
              .fillMaxWidth()
              .aspectRatio(aspect),
          )
        }
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
          tonalElevation = 2.dp,
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(8.dp),
        ) {
          Text(
            text = "P$pageNumber • Col ${columnIndex + 1}/2",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }
    }
  } else if (renderError != null) {
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = MaterialTheme.colorScheme.errorContainer,
      modifier = Modifier
        .fillMaxWidth()
        .height(240.dp),
    ) {
      Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(16.dp)) {
        Text(text = renderError, style = MaterialTheme.typography.bodySmall)
      }
    }
  } else {
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = MaterialTheme.colorScheme.surfaceContainerLowest,
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(0.45f),
    ) {
      Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp))
      }
    }
  }
}

@Composable
private fun OriginalSinglePageCard(
  pageNumber: Int,
  totalPages: Int,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  manualInsets: CropInsets,
  zoomScale: Float,
  panOffset: Offset,
  renderError: String?,
  onRelinkRequested: (() -> Unit)?,
  loadPage: suspend () -> RenderedPageEntry?,
  modifier: Modifier = Modifier,
) {
  val entry by produceState<RenderedPageEntry?>(initialValue = null, key1 = pageNumber) {
    value = loadPage()
  }

  Box(
    modifier = modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    val loaded = entry
    if (loaded != null && !loaded.bitmap.isRecycled) {
      val painter = rememberCroppedPainter(loaded, cropMode, autoCropLevel, manualInsets)
      if (painter != null) {
        Surface(
          shadowElevation = 6.dp,
          shape = RoundedCornerShape(4.dp),
          modifier = Modifier
            .padding(10.dp)
            .graphicsLayer {
              scaleX = zoomScale
              scaleY = zoomScale
              translationX = panOffset.x
              translationY = panOffset.y
            },
        ) {
          Image(
            painter = painter,
            contentDescription = "Original PDF page $pageNumber of $totalPages",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
      }
    } else if (renderError != null) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(24.dp),
      ) {
        Text(
          text = renderError,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.error,
        )
        if (onRelinkRequested != null) {
          OutlinedButton(onClick = onRelinkRequested) {
            Text(stringResource(R.string.action_reselect_pdf))
          }
        }
      }
    } else {
      CircularProgressIndicator(modifier = Modifier.size(36.dp))
    }
  }
}

@Composable
private fun OriginalVerticalPageItem(
  pageNumber: Int,
  totalPages: Int,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  manualInsets: CropInsets,
  renderError: String?,
  loadPage: suspend () -> RenderedPageEntry?,
) {
  val entry by produceState<RenderedPageEntry?>(initialValue = null, key1 = pageNumber) {
    value = loadPage()
  }

  val loaded = entry
  if (loaded != null && !loaded.bitmap.isRecycled) {
    val painter = rememberCroppedPainter(loaded, cropMode, autoCropLevel, manualInsets)
    if (painter != null) {
      val intrinsic = painter.intrinsicSize
      val aspect = (intrinsic.width / intrinsic.height.coerceAtLeast(1f)).coerceIn(0.45f, 2.5f)
      Surface(
        shadowElevation = 4.dp,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Image(
          painter = painter,
          contentDescription = "Original PDF page $pageNumber of $totalPages",
          contentScale = ContentScale.FillWidth,
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect),
        )
      }
    }
  } else if (renderError != null) {
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = MaterialTheme.colorScheme.errorContainer,
      modifier = Modifier
        .fillMaxWidth()
        .height(240.dp),
    ) {
      Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(16.dp)) {
        Text(text = renderError, style = MaterialTheme.typography.bodySmall)
      }
    }
  } else {
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = MaterialTheme.colorScheme.surfaceContainerLowest,
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(0.707f),
    ) {
      Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp))
      }
    }
  }
}

@Composable
private fun CropEditorView(
  pageNumber: Int,
  loadPage: suspend () -> RenderedPageEntry?,
  cropMode: OriginalCropMode,
  autoCropLevel: AutoCropLevel,
  draftInsets: CropInsets,
  onDraftChange: (CropInsets) -> Unit,
  onSelectMode: (OriginalCropMode) -> Unit,
  onSelectAutoCropLevel: (AutoCropLevel) -> Unit,
  onApplyCrop: () -> Unit,
  onResetManual: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val entry by produceState<RenderedPageEntry?>(initialValue = null, key1 = pageNumber) {
    value = loadPage()
  }
  val primaryColor = MaterialTheme.colorScheme.primary
  val previewInsets = when (cropMode) {
    OriginalCropMode.NONE -> CropInsets()
    OriginalCropMode.AUTO -> entry?.let { AutoMarginCropper.applyAutoCropLevel(it.rawAutoCrop, autoCropLevel) } ?: CropInsets()
    OriginalCropMode.MANUAL -> draftInsets
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilterChip(
        selected = cropMode == OriginalCropMode.NONE,
        onClick = { onSelectMode(OriginalCropMode.NONE) },
        label = { Text(stringResource(R.string.original_crop_off), maxLines = 1) },
        modifier = Modifier
          .weight(1f)
          .testTag("original_crop_mode_none"),
      )
      FilterChip(
        selected = cropMode == OriginalCropMode.AUTO,
        onClick = { onSelectMode(OriginalCropMode.AUTO) },
        label = { Text(stringResource(R.string.original_crop_auto), maxLines = 1) },
        modifier = Modifier
          .weight(1f)
          .testTag("original_crop_mode_auto"),
      )
      FilterChip(
        selected = cropMode == OriginalCropMode.MANUAL,
        onClick = { onSelectMode(OriginalCropMode.MANUAL) },
        label = { Text(stringResource(R.string.original_crop_manual), maxLines = 1) },
        modifier = Modifier
          .weight(1f)
          .testTag("original_crop_mode_manual"),
      )
    }

    BoxWithConstraints(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .background(Color.Black.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
        .padding(8.dp),
      contentAlignment = Alignment.Center,
    ) {
      val loaded = entry
      if (loaded != null && !loaded.bitmap.isRecycled) {
        val ratio = (loaded.bitmap.width.toFloat() / loaded.bitmap.height.toFloat().coerceAtLeast(1f))
          .coerceIn(0.45f, 2.2f)
        Box(
          modifier = Modifier
            .aspectRatio(ratio)
            .fillMaxSize()
            .pointerInput(draftInsets, cropMode) {
              var activeEdge = -1
              detectDragGestures(
                onDragStart = { start ->
                  if (cropMode != OriginalCropMode.MANUAL) {
                    onSelectMode(OriginalCropMode.MANUAL)
                  }
                  val w = size.width.toFloat().coerceAtLeast(1f)
                  val h = size.height.toFloat().coerceAtLeast(1f)
                  val nx = start.x / w
                  val ny = start.y / h
                  val distances = listOf(
                    abs(nx - draftInsets.left),
                    abs(ny - draftInsets.top),
                    abs((1f - nx) - draftInsets.right),
                    abs((1f - ny) - draftInsets.bottom),
                  )
                  activeEdge = distances.indices.minByOrNull { distances[it] } ?: 0
                },
                onDrag = { change, dragAmount ->
                  change.consume()
                  val w = size.width.toFloat().coerceAtLeast(1f)
                  val h = size.height.toFloat().coerceAtLeast(1f)
                  val dx = dragAmount.x / w
                  val dy = dragAmount.y / h
                  val updated = when (activeEdge) {
                    0 -> draftInsets.copy(left = draftInsets.left + dx)
                    1 -> draftInsets.copy(top = draftInsets.top + dy)
                    2 -> draftInsets.copy(right = draftInsets.right - dx)
                    else -> draftInsets.copy(bottom = draftInsets.bottom - dy)
                  }
                  onDraftChange(updated)
                },
              )
            },
        ) {
          Image(
            bitmap = loaded.bitmap.asImageBitmap(),
            contentDescription = "Crop preview page $pageNumber",
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
          )
          Canvas(modifier = Modifier.fillMaxSize()) {
            val l = size.width * previewInsets.left
            val t = size.height * previewInsets.top
            val r = size.width * (1f - previewInsets.right)
            val b = size.height * (1f - previewInsets.bottom)
            val scrim = Color.Black.copy(alpha = 0.48f)
            drawRect(scrim, topLeft = Offset.Zero, size = Size(size.width, t))
            drawRect(scrim, topLeft = Offset(0f, b), size = Size(size.width, size.height - b))
            drawRect(scrim, topLeft = Offset(0f, t), size = Size(l, (b - t).coerceAtLeast(0f)))
            drawRect(scrim, topLeft = Offset(r, t), size = Size((size.width - r).coerceAtLeast(0f), (b - t).coerceAtLeast(0f)))
            drawRect(
              color = primaryColor,
              topLeft = Offset(l, t),
              size = Size((r - l).coerceAtLeast(4f), (b - t).coerceAtLeast(4f)),
              style = Stroke(width = 3.dp.toPx()),
            )
          }
        }
      } else {
        CircularProgressIndicator(modifier = Modifier.size(32.dp))
      }
    }

    Surface(
      shape = RoundedCornerShape(14.dp),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 2.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (cropMode == OriginalCropMode.AUTO) {
          Text(
            text = stringResource(R.string.original_crop_auto_level),
            style = MaterialTheme.typography.titleSmall,
          )
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            AutoCropLevel.entries.forEachIndexed { index, level ->
              SegmentedButton(
                selected = autoCropLevel == level,
                onClick = { onSelectAutoCropLevel(level) },
                shape = SegmentedButtonDefaults.itemShape(index, AutoCropLevel.entries.size),
                modifier = Modifier.testTag("auto_crop_level_${level.name.lowercase()}"),
              ) {
                Text(level.label, maxLines = 1, softWrap = false)
              }
            }
          }
          Button(
            onClick = onApplyCrop,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("original_crop_done_button"),
          ) {
            Text(stringResource(R.string.original_crop_done))
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Left ${(draftInsets.left * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
              )
              Slider(
                value = draftInsets.left,
                onValueChange = {
                  if (cropMode != OriginalCropMode.MANUAL) onSelectMode(OriginalCropMode.MANUAL)
                  onDraftChange(draftInsets.copy(left = it))
                },
                valueRange = 0f..0.38f,
                modifier = Modifier.testTag("crop_left_slider"),
              )
            }
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Right ${(draftInsets.right * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
              )
              Slider(
                value = draftInsets.right,
                onValueChange = {
                  if (cropMode != OriginalCropMode.MANUAL) onSelectMode(OriginalCropMode.MANUAL)
                  onDraftChange(draftInsets.copy(right = it))
                },
                valueRange = 0f..0.38f,
                modifier = Modifier.testTag("crop_right_slider"),
              )
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Top ${(draftInsets.top * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
              )
              Slider(
                value = draftInsets.top,
                onValueChange = {
                  if (cropMode != OriginalCropMode.MANUAL) onSelectMode(OriginalCropMode.MANUAL)
                  onDraftChange(draftInsets.copy(top = it))
                },
                valueRange = 0f..0.38f,
                modifier = Modifier.testTag("crop_top_slider"),
              )
            }
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Bottom ${(draftInsets.bottom * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
              )
              Slider(
                value = draftInsets.bottom,
                onValueChange = {
                  if (cropMode != OriginalCropMode.MANUAL) onSelectMode(OriginalCropMode.MANUAL)
                  onDraftChange(draftInsets.copy(bottom = it))
                },
                valueRange = 0f..0.38f,
                modifier = Modifier.testTag("crop_bottom_slider"),
              )
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedButton(
              onClick = onResetManual,
              modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("original_crop_reset_button"),
            ) {
              Text(stringResource(R.string.original_crop_reset))
            }
            Button(
              onClick = onApplyCrop,
              modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .testTag("original_crop_done_button"),
            ) {
              Text(stringResource(R.string.original_crop_done))
            }
          }
        }
      }
    }
  }
}
