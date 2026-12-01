package com.example.pdf.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class InAppPdfSourceKind(val label: String) {
  APP_LIBRARY("App Library"),
  DEVICE_STORAGE("Device / Downloads"),
  RECENT("Recent"),
}

data class InAppPdfItem(
  val id: String,
  val displayName: String,
  val folderLabel: String,
  val sizeBytes: Long,
  val lastModifiedMs: Long,
  val sourceKind: InAppPdfSourceKind,
  val file: File? = null,
  val contentUri: Uri? = null,
  val existingDocumentId: String? = null,
)

object InAppPdfBrowser {

  suspend fun scanAvailablePdfs(
    context: Context,
    recentDocuments: List<RecentDocumentRecord> = emptyList(),
    additionalSearchDirs: List<File> = emptyList(),
  ): List<InAppPdfItem> = withContext(Dispatchers.IO) {
    val resultsByPathOrUri = linkedMapOf<String, InAppPdfItem>()
    val seenFileCanonicalPaths = hashSetOf<String>()

    fun addLocalFile(
      file: File,
      folderLabel: String,
      sourceKind: InAppPdfSourceKind,
      displayName: String = file.name,
      existingDocId: String? = null,
    ) {
      if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) return
      if (!displayName.endsWith(".pdf", ignoreCase = true) && !file.name.endsWith(".pdf", ignoreCase = true)) return
      val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
      if (!seenFileCanonicalPaths.add(canonical)) return
      val itemId = existingDocId ?: "file_${canonical.hashCode().toUInt().toString(16)}"
      resultsByPathOrUri["file:$canonical"] = InAppPdfItem(
        id = itemId,
        displayName = displayName,
        folderLabel = folderLabel,
        sizeBytes = file.length(),
        lastModifiedMs = file.lastModified(),
        sourceKind = sourceKind,
        file = file,
        contentUri = null,
        existingDocumentId = existingDocId,
      )
    }

    // 1. Recent Documents whose backing file still exists on disk
    for (rec in recentDocuments) {
      val f = File(rec.filePath)
      val folder = if (PdfFileImporter.isAppManagedPdfFile(context, rec.filePath)) {
        "App Library"
      } else {
        f.parentFile?.name?.ifBlank { "Device" } ?: "Device"
      }
      addLocalFile(
        file = f,
        folderLabel = folder,
        sourceKind = InAppPdfSourceKind.RECENT,
        displayName = rec.displayName,
        existingDocId = rec.documentId,
      )
    }

    // 2. App-private imported PDFs & app external files/documents
    val importedDir = PdfFileImporter.importedPdfsDir(context)
    scanDirectoryShallow(importedDir, maxDepth = 1) { file ->
      val docId = file.nameWithoutExtension
      val matchedRecent = recentDocuments.firstOrNull { it.documentId == docId }
      addLocalFile(
        file = file,
        folderLabel = "App Library",
        sourceKind = InAppPdfSourceKind.APP_LIBRARY,
        displayName = matchedRecent?.displayName ?: file.name,
        existingDocId = docId,
      )
    }

    val appDirs = listOfNotNull(
      context.getExternalFilesDir(null),
      context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS),
      context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
    )
    appDirs.forEach { dir ->
      scanDirectoryShallow(dir, maxDepth = 2) { file ->
        addLocalFile(
          file = file,
          folderLabel = dir.name.ifBlank { "App Files" },
          sourceKind = InAppPdfSourceKind.APP_LIBRARY,
        )
      }
    }

    // 3. Shared Download & Documents directories when readable without broad storage permissions
    val publicDirs = buildList {
      @Suppress("DEPRECATION")
      add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
      @Suppress("DEPRECATION")
      add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS))
      addAll(additionalSearchDirs)
    }
    publicDirs.forEach { dir ->
      scanDirectoryShallow(dir, maxDepth = 2) { file ->
        val relFolder = file.parentFile?.name?.ifBlank { "Downloads" } ?: "Downloads"
        addLocalFile(
          file = file,
          folderLabel = relFolder,
          sourceKind = InAppPdfSourceKind.DEVICE_STORAGE,
        )
      }
    }

    // 4. Scoped MediaStore PDFs (zero-permission on Android 10+ for app-accessible / downloaded PDFs)
    queryMediaStorePdfs(context).forEach { mediaItem ->
      val matchingFile = mediaItem.file
      if (matchingFile != null && matchingFile.exists() && matchingFile.canRead()) {
        addLocalFile(
          file = matchingFile,
          folderLabel = mediaItem.folderLabel,
          sourceKind = mediaItem.sourceKind,
          displayName = mediaItem.displayName,
        )
      } else {
        val uriKey = "uri:${mediaItem.contentUri}"
        if (!resultsByPathOrUri.containsKey(uriKey)) {
          resultsByPathOrUri[uriKey] = mediaItem
        }
      }
    }

    resultsByPathOrUri.values.sortedByDescending { it.lastModifiedMs }
  }

  private fun scanDirectoryShallow(
    root: File?,
    maxDepth: Int,
    onPdfFound: (File) -> Unit,
  ) {
    if (root == null) return
    runCatching {
      if (!root.exists() || !root.isDirectory || !root.canRead()) return
      fun walk(dir: File, depth: Int) {
        val children = dir.listFiles() ?: return
        for (child in children) {
          if (child.isFile) {
            if (child.name.endsWith(".pdf", ignoreCase = true) && child.length() > 0L) {
              onPdfFound(child)
            }
          } else if (child.isDirectory && depth < maxDepth && !child.name.startsWith(".")) {
            walk(child, depth + 1)
          }
        }
      }
      walk(root, 0)
    }
  }

  private fun queryMediaStorePdfs(context: Context): List<InAppPdfItem> {
    val found = mutableListOf<InAppPdfItem>()
    val urisToQuery = buildList {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
      }
      add(MediaStore.Files.getContentUri("external"))
    }
    val projection = arrayOf(
      MediaStore.MediaColumns._ID,
      MediaStore.MediaColumns.DISPLAY_NAME,
      MediaStore.MediaColumns.SIZE,
      MediaStore.MediaColumns.DATE_MODIFIED,
      MediaStore.MediaColumns.RELATIVE_PATH,
    )
    val selection = "${MediaStore.MediaColumns.MIME_TYPE} = ? OR LOWER(${MediaStore.MediaColumns.DISPLAY_NAME}) LIKE ?"
    val selectionArgs = arrayOf("application/pdf", "%.pdf")

    for (collectionUri in urisToQuery) {
      runCatching {
        context.contentResolver.query(
          collectionUri,
          projection,
          selection,
          selectionArgs,
          "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        )?.use { cursor ->
          val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
          val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
          val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
          val modCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
          val relCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
          while (cursor.moveToNext()) {
            if (idCol < 0) continue
            val rowId = cursor.getLong(idCol)
            val name = if (nameCol >= 0) cursor.getString(nameCol) else null
            if (name.isNullOrBlank()) continue
            val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
            val modSec = if (modCol >= 0) cursor.getLong(modCol).coerceAtLeast(0L) else 0L
            val relPath = if (relCol >= 0) cursor.getString(relCol)?.trimEnd('/') else null
            val contentUri = ContentUris.withAppendedId(collectionUri, rowId)
            found.add(
              InAppPdfItem(
                id = "ms_$rowId",
                displayName = name,
                folderLabel = relPath?.ifBlank { null } ?: "Downloads",
                sizeBytes = size,
                lastModifiedMs = modSec * 1000L,
                sourceKind = InAppPdfSourceKind.DEVICE_STORAGE,
                file = null,
                contentUri = contentUri,
              ),
            )
          }
        }
      }
    }
    return found
  }

  fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.toInt().coerceAtLeast(1)} KB"
    val mb = kb / 1024.0
    return if (mb >= 10.0) "${mb.toInt()} MB" else String.format("%.1f MB", mb)
  }
}
