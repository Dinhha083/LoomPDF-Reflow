package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.PdfDocumentManager
import com.example.pdf.data.RecentDocumentRecord
import com.example.ui.theme.LoomIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryHomeScreen(
  recentDocuments: List<RecentDocumentRecord>,
  cacheStats: PdfDocumentManager.CacheStorageStats = PdfDocumentManager.CacheStorageStats(0L, 0L),
  onPickPdfClick: () -> Unit,
  onOpenRecentDocument: (RecentDocumentRecord) -> Unit,
  onRelinkRecentDocument: (RecentDocumentRecord) -> Unit = {},
  onDeleteRecentDocument: (RecentDocumentRecord) -> Unit = {},
  onClearCache: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var pendingDeleteRecord by remember { mutableStateOf<RecentDocumentRecord?>(null) }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      CenterAlignedTopAppBar(
        title = {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = stringResource(R.string.app_name),
              style = MaterialTheme.typography.headlineMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = stringResource(R.string.app_tagline),
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
          containerColor = MaterialTheme.colorScheme.surface,
        ),
      )
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 720.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item {
          HeroReaderCard(onPickPdfClick = onPickPdfClick)
        }

        item {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.recent_documents_title),
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onBackground,
            )
            if (cacheStats.totalCacheBytes > 0L) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Text(
                  text = "Cache ${PdfDocumentManager.formatByteSize(cacheStats.totalCacheBytes)}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                  onClick = onClearCache,
                  contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("clear_cache_button"),
                ) {
                  Text(
                    text = stringResource(R.string.action_clear_cache),
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
          }
        }

        if (recentDocuments.isEmpty()) {
          item {
            EmptyLibraryCard()
          }
        } else {
          items(recentDocuments, key = { it.documentId }) { doc ->
            RecentDocumentCard(
              record = doc,
              onClick = { onOpenRecentDocument(doc) },
              onRelinkClick = { onRelinkRecentDocument(doc) },
              onDeleteClick = { pendingDeleteRecord = doc },
            )
          }
        }
      }
    }
  }

  val deleteTarget = pendingDeleteRecord
  if (deleteTarget != null) {
    AlertDialog(
      onDismissRequest = { pendingDeleteRecord = null },
      modifier = Modifier.testTag("delete_recent_dialog"),
      title = { Text(stringResource(R.string.delete_recent_dialog_title)) },
      text = {
        Text(
          text = stringResource(R.string.delete_recent_dialog_body, deleteTarget.displayName),
          style = MaterialTheme.typography.bodyMedium,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            val target = deleteTarget
            pendingDeleteRecord = null
            onDeleteRecentDocument(target)
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
          ),
          modifier = Modifier.testTag("confirm_delete_recent_button"),
        ) {
          Text(stringResource(R.string.action_remove))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { pendingDeleteRecord = null },
          modifier = Modifier.testTag("cancel_delete_recent_button"),
        ) {
          Text(stringResource(R.string.action_cancel))
        }
      },
    )
  }
}

@Composable
private fun HeroReaderCard(onPickPdfClick: () -> Unit) {
  val gradient = Brush.linearGradient(
    colors = listOf(
      MaterialTheme.colorScheme.primaryContainer,
      MaterialTheme.colorScheme.surfaceContainerHigh,
    ),
  )
  Card(
    shape = RoundedCornerShape(20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .background(gradient)
        .padding(16.dp),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = LoomIcons.MenuBook,
                contentDescription = stringResource(R.string.app_name),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(24.dp),
              )
            }
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.empty_library_title),
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }

        Text(
          text = stringResource(R.string.empty_library_body),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Button(
          onClick = onPickPdfClick,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("open_pdf_button"),
          shape = RoundedCornerShape(12.dp),
          contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
        ) {
          Icon(
            imageVector = LoomIcons.FolderOpen,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
          )
          Spacer(Modifier.width(10.dp))
          Text(
            text = stringResource(R.string.action_open_pdf),
            style = MaterialTheme.typography.labelLarge,
          )
        }
      }
    }
  }
}

@Composable
private fun RecentDocumentCard(
  record: RecentDocumentRecord,
  onClick: () -> Unit,
  onRelinkClick: () -> Unit,
  onDeleteClick: () -> Unit,
) {
  val isAccessible = record.accessStatus == DocumentAccessStatus.ACCESSIBLE
  Card(
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(
      1.dp,
      if (isAccessible) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
      } else {
        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
      },
    ),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .testTag("recent_doc_${record.documentId}"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = if (isAccessible) {
            MaterialTheme.colorScheme.primaryContainer
          } else {
            MaterialTheme.colorScheme.errorContainer
          },
          modifier = Modifier.size(44.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isAccessible) LoomIcons.Description else LoomIcons.WarningAmber,
              contentDescription = null,
              tint = if (isAccessible) {
                MaterialTheme.colorScheme.onPrimaryContainer
              } else {
                MaterialTheme.colorScheme.onErrorContainer
              },
            )
          }
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = record.displayName,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(Modifier.height(2.dp))
          val sizeLabel = record.sizeBytes?.takeIf { it > 0L }
            ?.let { " • ${PdfDocumentManager.formatByteSize(it)}" }
            .orEmpty()
          Text(
            text = "Page ${record.lastPage} of ${record.pageCount}$sizeLabel",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        IconButton(
          onClick = onDeleteClick,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("delete_recent_${record.documentId}"),
        ) {
          Icon(
            imageVector = LoomIcons.DeleteOutline,
            contentDescription = "${stringResource(R.string.action_delete_recent)}: ${record.displayName}",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      if (!isAccessible) {
        Spacer(Modifier.height(6.dp))
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(end = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(
              if (record.accessStatus == DocumentAccessStatus.PERMISSION_REVOKED) {
                R.string.status_permission_revoked
              } else {
                R.string.status_file_missing
              },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = onRelinkClick,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("reselect_recent_${record.documentId}"),
          ) {
            Icon(
              imageVector = LoomIcons.Refresh,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
              text = stringResource(R.string.action_reselect_pdf),
              style = MaterialTheme.typography.labelSmall,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun EmptyLibraryCard() {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.padding(18.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = LoomIcons.Description,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = "No recently opened files yet. Pick a PDF file above to start reading.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
