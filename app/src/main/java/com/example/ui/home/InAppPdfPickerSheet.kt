package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pdf.data.InAppPdfBrowser
import com.example.pdf.data.InAppPdfItem
import com.example.pdf.data.InAppPdfSourceKind
import com.example.pdf.data.PdfFileImporter
import com.example.ui.theme.LoomIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class PdfPickerFilter(val label: String) {
  ALL("All"),
  APP_LIBRARY("App Library"),
  DEVICE("Device"),
}

private enum class PdfPickerSort(val label: String) {
  NEWEST("Newest"),
  NAME("Name"),
  SIZE("Size"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppPdfPickerSheet(
  items: List<InAppPdfItem>,
  isScanning: Boolean,
  storageStats: PdfFileImporter.AppStorageStats,
  onSelectItem: (InAppPdfItem) -> Unit,
  onRefresh: () -> Unit,
  onClearCache: () -> Unit,
  onBrowseSystemFallback: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var query by remember { mutableStateOf("") }
  var filter by remember { mutableStateOf(PdfPickerFilter.ALL) }
  var sortBy by remember { mutableStateOf(PdfPickerSort.NEWEST) }

  val filteredItems = remember(items, query, filter, sortBy) {
    val q = query.trim()
    items.filter { item ->
      val matchesFilter = when (filter) {
        PdfPickerFilter.ALL -> true
        PdfPickerFilter.APP_LIBRARY -> item.sourceKind == InAppPdfSourceKind.APP_LIBRARY || item.sourceKind == InAppPdfSourceKind.RECENT
        PdfPickerFilter.DEVICE -> item.sourceKind == InAppPdfSourceKind.DEVICE_STORAGE
      }
      val matchesQuery = q.isEmpty() ||
        item.displayName.contains(q, ignoreCase = true) ||
        item.folderLabel.contains(q, ignoreCase = true)
      matchesFilter && matchesQuery
    }.let { list ->
      when (sortBy) {
        PdfPickerSort.NEWEST -> list.sortedByDescending { it.lastModifiedMs }
        PdfPickerSort.NAME -> list.sortedBy { it.displayName.lowercase(Locale.getDefault()) }
        PdfPickerSort.SIZE -> list.sortedByDescending { it.sizeBytes }
      }
    }
  }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    modifier = Modifier.testTag("in_app_pdf_picker"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .fillMaxHeight(0.88f)
        .padding(horizontal = 16.dp)
        .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.in_app_picker_title),
            style = MaterialTheme.typography.titleLarge,
          )
          Text(
            text = "${items.size} PDF file(s) available",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
            onClick = onRefresh,
            enabled = !isScanning,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("pdf_picker_refresh_button"),
          ) {
            Icon(imageVector = Icons.Filled.Refresh, contentDescription = "Refresh PDF list")
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("pdf_picker_close_button"),
          ) {
            Icon(imageVector = Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel))
          }
        }
      }

      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        singleLine = true,
        leadingIcon = { Icon(imageVector = Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(onClick = { query = "" }) {
              Icon(imageVector = Icons.Filled.Close, contentDescription = "Clear search")
            }
          }
        },
        placeholder = { Text(stringResource(R.string.in_app_picker_search_hint)) },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("pdf_picker_search_input"),
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        PdfPickerFilter.entries.forEach { f ->
          FilterChip(
            selected = filter == f,
            onClick = { filter = f },
            label = { Text(f.label) },
            modifier = Modifier.testTag("pdf_picker_filter_${f.name.lowercase()}"),
          )
        }
        Spacer(Modifier.width(4.dp))
        PdfPickerSort.entries.forEach { s ->
          FilterChip(
            selected = sortBy == s,
            onClick = { sortBy = s },
            label = { Text(s.label) },
            modifier = Modifier.testTag("pdf_picker_sort_${s.name.lowercase()}"),
          )
        }
      }

      if (storageStats.totalBytes > 0L) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = "Cache: ${InAppPdfBrowser.formatFileSize(storageStats.imageCacheBytes)} • Library: ${InAppPdfBrowser.formatFileSize(storageStats.importedPdfsBytes)}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (storageStats.imageCacheBytes > 0L) {
              TextButton(
                onClick = onClearCache,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("clear_cache_button"),
              ) {
                Text(stringResource(R.string.action_clear_cache), style = MaterialTheme.typography.labelSmall)
              }
            }
          }
        }
      }

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      ) {
        when {
          isScanning && items.isEmpty() -> {
            Column(
              modifier = Modifier.align(Alignment.Center),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(32.dp))
              Text("Scanning PDFs…", style = MaterialTheme.typography.bodySmall)
            }
          }

          filteredItems.isEmpty() -> {
            Surface(
              shape = RoundedCornerShape(16.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
              modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 12.dp),
            ) {
              Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = stringResource(R.string.in_app_picker_empty_title),
                  style = MaterialTheme.typography.titleSmall,
                )
                Text(
                  text = stringResource(R.string.in_app_picker_empty_body),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }

          else -> {
            LazyColumn(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("in_app_pdf_list"),
              verticalArrangement = Arrangement.spacedBy(8.dp),
              contentPadding = PaddingValues(vertical = 4.dp),
            ) {
              items(filteredItems, key = { it.id }) { item ->
                InAppPdfItemRow(
                  item = item,
                  onClick = { onSelectItem(item) },
                )
              }
            }
          }
        }
      }

      HorizontalDivider()

      OutlinedButton(
        onClick = onBrowseSystemFallback,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .padding(bottom = 8.dp)
          .testTag("pdf_picker_system_import_button"),
        shape = RoundedCornerShape(12.dp),
      ) {
        Icon(
          imageVector = LoomIcons.FolderOpen,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.in_app_picker_import_system))
      }
    }
  }
}

@Composable
private fun InAppPdfItemRow(
  item: InAppPdfItem,
  onClick: () -> Unit,
) {
  val dateStr = remember(item.lastModifiedMs) {
    if (item.lastModifiedMs > 0L) {
      SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(item.lastModifiedMs))
    } else ""
  }
  Card(
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .testTag("pdf_picker_item_${item.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(40.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = LoomIcons.Description,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(20.dp),
          )
        }
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = item.displayName,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        val meta = buildList {
          add(item.folderLabel)
          add(InAppPdfBrowser.formatFileSize(item.sizeBytes))
          if (dateStr.isNotEmpty()) add(dateStr)
        }.joinToString(" • ")
        Text(
          text = meta,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
