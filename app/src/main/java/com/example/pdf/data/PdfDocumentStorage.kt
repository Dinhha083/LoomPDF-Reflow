package com.example.pdf.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.ReflowDocument
import com.example.pdf.model.TextLayerSelectionDecision
import com.example.pdf.ocr.OcrResultCache
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ResolvedPdfSource(
  val documentId: String,
  val displayName: String,
  val file: File,
  val isDebugTestAsset: Boolean = false,
)

object PdfDocumentCache {
  private const val MAX_CACHED_DOCUMENTS = 2
  private val documents = object : LinkedHashMap<String, ReflowDocument>(4, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReflowDocument>?): Boolean {
      return size > MAX_CACHED_DOCUMENTS
    }
  }
  private val sourceFiles = ConcurrentHashMap<String, ResolvedPdfSource>()

  @Synchronized
  fun getDocument(documentId: String): ReflowDocument? = documents[documentId]

  @Synchronized
  fun putDocument(document: ReflowDocument) {
    documents[document.documentId] = document
  }

  fun getSource(documentId: String): ResolvedPdfSource? = sourceFiles[documentId]

  fun putSource(source: ResolvedPdfSource) {
    sourceFiles[source.documentId] = source
  }

  @Synchronized
  fun invalidateDocument(documentId: String) {
    documents.remove(documentId)
    sourceFiles.remove(documentId)
    OcrResultCache.invalidateDocument(documentId)
  }

  @Synchronized
  fun mergePages(documentId: String, newDoc: ReflowDocument): ReflowDocument {
    val existing = documents[documentId]
    if (existing == null || existing.metadata.totalPages != newDoc.metadata.totalPages) {
      documents[documentId] = newDoc
      return newDoc
    }
    val byPage = linkedMapOf<Int, com.example.pdf.model.ReflowPage>()
    existing.pages.forEach { byPage[it.pageNumber] = it }
    newDoc.pages.forEach { byPage[it.pageNumber] = it }
    val mergedPages = byPage.values.sortedBy { it.pageNumber }
    val merged = newDoc.copy(
      pages = mergedPages,
      outlineEntries = newDoc.outlineEntries.ifEmpty { existing.outlineEntries },
      metadata = newDoc.metadata.copy(
        totalCharacters = mergedPages.sumOf { p -> p.blocks.sumOf { it.text.length } },
        totalBlocks = mergedPages.sumOf { it.blocks.size },
        scannedPages = mergedPages.filter { it.textSource == com.example.pdf.model.PageTextSource.SCANNED_IMAGE_ONLY }.map { it.pageNumber },
        noisyScanPages = mergedPages.filter { it.isScannedWithNoisyText }.map { it.pageNumber },
        ocrProcessedPages = mergedPages.filter { it.textSource == com.example.pdf.model.PageTextSource.OCR_GENERATED }.map { it.pageNumber },
        detectedEncodings = (existing.metadata.detectedEncodings + newDoc.metadata.detectedEncodings).distinct(),
        multiColumnPages = (existing.metadata.multiColumnPages + newDoc.metadata.multiColumnPages).distinct().sorted(),
        tableCount = mergedPages.sumOf { p -> p.blocks.count { it.blockType == com.example.pdf.model.ReflowBlockType.Table } },
        layoutWarnings = mergedPages.flatMap { it.warnings },
        unsupportedElements = (existing.metadata.unsupportedElements + newDoc.metadata.unsupportedElements).distinct(),
        documentComposition = PdfBoxExtractor.classifyDocumentComposition(mergedPages),
        verifiedEmbeddedOcrPages = mergedPages
          .filter { it.selectionDecision == TextLayerSelectionDecision.EMBEDDED_OCR_VERIFIED_KEPT }
          .map { it.pageNumber },
        imageOcrReplacedPages = mergedPages
          .filter { it.selectionDecision == TextLayerSelectionDecision.IMAGE_OCR_REPLACED_EMBEDDED }
          .map { it.pageNumber },
      ),
    )
    documents[documentId] = merged
    return merged
  }
}

object PdfFileImporter {

  suspend fun importFromUri(context: Context, uri: Uri): ResolvedPdfSource = withContext(Dispatchers.IO) {
    val name = resolveDisplayName(context, uri)
    val dir = File(context.filesDir, "imported_pdfs").apply { mkdirs() }
    val tempFile = File.createTempFile("import_", ".tmp", dir)
    val sha = try {
      val digest = MessageDigest.getInstance("SHA-256")
      val buffer = ByteArray(64 * 1024)
      context.contentResolver.openInputStream(uri)?.use { input ->
        tempFile.outputStream().use { output ->
          while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
          }
        }
      } ?: error("Unable to open selected PDF URI")
      digest.digest().joinToString("") { "%02x".format(it) }.take(16)
    } catch (t: Throwable) {
      tempFile.delete()
      throw t
    }

    val docId = "pdf_$sha"
    val targetFile = File(dir, "$docId.pdf")
    if (targetFile.exists() && targetFile.length() == tempFile.length() && targetFile.length() > 0L) {
      tempFile.delete()
    } else {
      if (targetFile.exists()) targetFile.delete()
      if (!tempFile.renameTo(targetFile)) {
        tempFile.copyTo(targetFile, overwrite = true)
        tempFile.delete()
      }
    }
    val source = ResolvedPdfSource(
      documentId = docId,
      displayName = name,
      file = targetFile,
      isDebugTestAsset = false,
    )
    PdfDocumentCache.putSource(source)
    source
  }

  suspend fun resolveExistingFile(
    filePath: String,
    documentId: String,
    displayName: String,
    isDebugAsset: Boolean = false,
  ): ResolvedPdfSource? = withContext(Dispatchers.IO) {
    val file = File(filePath)
    if (!file.exists() || file.length() == 0L) return@withContext null
    val source = ResolvedPdfSource(
      documentId = documentId,
      displayName = displayName,
      file = file,
      isDebugTestAsset = isDebugAsset,
    )
    PdfDocumentCache.putSource(source)
    source
  }

  data class AppStorageStats(
    val imageCacheBytes: Long,
    val importedPdfsBytes: Long,
    val importedPdfCount: Int,
  ) {
    val totalBytes: Long get() = imageCacheBytes + importedPdfsBytes
  }

  fun importedPdfsDir(context: Context): File = File(context.filesDir, "imported_pdfs")

  fun isAppManagedPdfFile(context: Context, filePath: String?): Boolean {
    if (filePath.isNullOrBlank()) return false
    val file = runCatching { File(filePath).canonicalFile }.getOrNull() ?: return false
    val importedDir = runCatching { importedPdfsDir(context).canonicalFile }.getOrNull()
    val cacheDir = runCatching { context.cacheDir.canonicalFile }.getOrNull()
    return (importedDir != null && file.path.startsWith(importedDir.path + File.separator)) ||
      (cacheDir != null && file.path.startsWith(cacheDir.path + File.separator))
  }

  fun pruneImageCaches(context: Context, keepDocumentId: String? = null) {
    runCatching {
      val imgRoot = File(context.cacheDir, "reflow_images")
      if (imgRoot.exists()) {
        val dirs = imgRoot.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
        var totalBytes = 0L
        var keptOthers = 0
        val maxBytes = 6L * 1024 * 1024
        for (dir in dirs) {
          if (dir.name == keepDocumentId) {
            totalBytes += dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            continue
          }
          val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
          if (keptOthers >= 1 || totalBytes + size > maxBytes) {
            dir.deleteRecursively()
          } else {
            totalBytes += size
            keptOthers++
          }
        }
      }
      // Remove abandoned import_*.tmp files left from interrupted imports
      val impDir = importedPdfsDir(context)
      if (impDir.exists()) {
        val now = System.currentTimeMillis()
        impDir.listFiles { f -> f.isFile && f.name.endsWith(".tmp") }?.forEach { tmp ->
          if (now - tmp.lastModified() > 60_000L) tmp.delete()
        }
      }
    }
  }

  fun pruneOrphanedImportedPdfs(
    context: Context,
    activeRecentDocumentIds: Set<String>,
    maxOrphanBytes: Long = 24L * 1024 * 1024,
  ) {
    runCatching {
      val impDir = importedPdfsDir(context)
      if (!impDir.exists()) return
      val pdfFiles = impDir.listFiles { f -> f.isFile && f.extension.equals("pdf", ignoreCase = true) }
        ?.sortedByDescending { it.lastModified() }
        ?: return
      var orphanBytes = 0L
      for (file in pdfFiles) {
        val docId = file.nameWithoutExtension
        if (docId in activeRecentDocumentIds) continue
        val len = file.length()
        if (orphanBytes + len > maxOrphanBytes) {
          file.delete()
        } else {
          orphanBytes += len
        }
      }
    }
  }

  fun deleteDocumentStorage(
    context: Context,
    documentId: String,
    filePath: String?,
    deleteLocalFile: Boolean = false,
    stillReferencedPaths: Set<String> = emptySet(),
  ) {
    PdfDocumentCache.invalidateDocument(documentId)
    runCatching {
      File(context.cacheDir, "reflow_images/$documentId").deleteRecursively()
    }
    if (!filePath.isNullOrBlank() && filePath !in stillReferencedPaths) {
      val shouldDeleteFile = deleteLocalFile || isAppManagedPdfFile(context, filePath)
      if (shouldDeleteFile) {
        runCatching {
          val target = File(filePath)
          if (target.exists() && target.isFile) {
            target.delete()
          }
        }
      }
    }
  }

  fun calculateStorageStats(context: Context): AppStorageStats {
    val imgRoot = File(context.cacheDir, "reflow_images")
    val imgBytes = if (imgRoot.exists()) {
      imgRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } else 0L
    val impDir = importedPdfsDir(context)
    val importedFiles = if (impDir.exists()) {
      impDir.listFiles { f -> f.isFile && f.extension.equals("pdf", ignoreCase = true) }.orEmpty()
    } else emptyArray()
    val impBytes = importedFiles.sumOf { it.length() }
    return AppStorageStats(
      imageCacheBytes = imgBytes,
      importedPdfsBytes = impBytes,
      importedPdfCount = importedFiles.size,
    )
  }

  fun clearAllImageCaches(context: Context, keepDocumentId: String? = null) {
    OcrResultCache.clearAll()
    runCatching {
      val imgRoot = File(context.cacheDir, "reflow_images")
      if (imgRoot.exists()) {
        imgRoot.listFiles()?.forEach { child ->
          if (keepDocumentId == null || child.name != keepDocumentId) {
            child.deleteRecursively()
          }
        }
      }
    }
  }

  private fun resolveDisplayName(context: Context, uri: Uri): String {
    if (uri.scheme == "content") {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) {
            val v = cursor.getString(idx)
            if (!v.isNullOrBlank()) return v
          }
        }
      }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Document.pdf"
  }
}
