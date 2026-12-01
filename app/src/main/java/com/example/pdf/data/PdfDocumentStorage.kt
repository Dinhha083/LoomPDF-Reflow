package com.example.pdf.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.pdf.data.db.RecentDocumentsRepository
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowDocument
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ResolvedPdfSource(
  val documentId: String,
  val displayName: String,
  val uri: Uri? = null,
  val file: File? = null,
  val sizeBytes: Long? = null,
  val lastModifiedMs: Long? = null,
  val mimeType: String? = null,
  val accessStatus: DocumentAccessStatus = DocumentAccessStatus.ACCESSIBLE,
  val cacheFingerprint: String = PdfDocumentManager.computeCacheFingerprint(sizeBytes, lastModifiedMs),
) {
  class PfdHandle(
    val pfd: ParcelFileDescriptor,
    private val transientSpillFile: File? = null,
  ) : Closeable {
    override fun close() {
      runCatching { pfd.close() }
      runCatching { transientSpillFile?.delete() }
    }
  }

  fun openInputStream(context: Context): InputStream? {
    if (uri != null) {
      return context.contentResolver.openInputStream(uri)
    }
    if (file != null && file.exists()) {
      return file.inputStream()
    }
    return null
  }

  fun openReadOnlyPfd(context: Context?): ParcelFileDescriptor? {
    if (uri != null && context != null) {
      return context.contentResolver.openFileDescriptor(uri, "r")
    }
    if (file != null && file.exists()) {
      return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    return null
  }

  /**
   * Opens a ParcelFileDescriptor for PdfRenderer directly from the backing File or SAF Content URI
   * without storing any permanent PDF copy inside filesDir.
   */
  fun openSeekablePfd(context: Context?): PfdHandle? {
    val direct = openReadOnlyPfd(context)
    if (direct != null) {
      if (direct.statSize >= 0L || file != null) {
        return PfdHandle(direct)
      }
      // Pipe/virtual streams without seek support cannot be memory-mapped by PdfRenderer directly;
      // spill only transiently to cacheDir and delete immediately upon close().
      if (context != null) {
        val spillDir = File(context.cacheDir, "transient_pdfs").apply { mkdirs() }
        val spillFile = File.createTempFile("pipe_", ".pdf", spillDir)
        return try {
          ParcelFileDescriptor.AutoCloseInputStream(direct).use { input ->
            spillFile.outputStream().use { out -> input.copyTo(out) }
          }
          val seekable = ParcelFileDescriptor.open(spillFile, ParcelFileDescriptor.MODE_READ_ONLY)
          PfdHandle(seekable, spillFile)
        } catch (t: Throwable) {
          spillFile.delete()
          null
        }
      }
      runCatching { direct.close() }
    }
    return null
  }
}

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
        scannedPages = mergedPages.filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY }.map { it.pageNumber },
        noisyScanPages = mergedPages.filter { it.isScannedWithNoisyText }.map { it.pageNumber },
        detectedEncodings = (existing.metadata.detectedEncodings + newDoc.metadata.detectedEncodings).distinct(),
        multiColumnPages = (existing.metadata.multiColumnPages + newDoc.metadata.multiColumnPages).distinct().sorted(),
        tableCount = mergedPages.sumOf { p -> p.blocks.count { it.blockType == ReflowBlockType.Table } },
        layoutWarnings = mergedPages.flatMap { it.warnings },
        unsupportedElements = (existing.metadata.unsupportedElements + newDoc.metadata.unsupportedElements).distinct(),
        documentComposition = PdfBoxExtractor.classifyDocumentComposition(mergedPages),
      ),
    )
    documents[documentId] = merged
    return merged
  }
}

object PdfDocumentManager {

  data class CacheStorageStats(
    val textCacheBytes: Long,
    val imageCacheBytes: Long,
  ) {
    val totalCacheBytes: Long get() = textCacheBytes + imageCacheBytes
  }

  data class UriMetadata(
    val displayName: String,
    val sizeBytes: Long?,
    val lastModifiedMs: Long?,
    val mimeType: String?,
  )

  fun stableDocumentIdForUri(uri: Uri): String {
    val digest = MessageDigest.getInstance("SHA-256")
      .digest(uri.toString().toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
      .take(16)
    return "uri_$digest"
  }

  fun computeCacheFingerprint(sizeBytes: Long?, lastModifiedMs: Long?): String {
    return "${sizeBytes ?: -1L}:${lastModifiedMs ?: -1L}"
  }

  suspend fun openFromSafUri(
    context: Context,
    uri: Uri,
    overrideDocumentId: String? = null,
  ): ResolvedPdfSource = withContext(Dispatchers.IO) {
    tryTakePersistableReadPermission(context, uri)
    val meta = queryUriMetadata(context, uri)
    val status = probeUriAccess(context, uri)
    if (status == DocumentAccessStatus.PERMISSION_REVOKED) {
      throw SecurityException("Permission to access ${meta.displayName} was denied or revoked.")
    }
    if (status == DocumentAccessStatus.MISSING) {
      throw FileNotFoundException("Selected PDF file could not be found: ${meta.displayName}")
    }
    val docId = overrideDocumentId ?: stableDocumentIdForUri(uri)
    val fp = computeCacheFingerprint(meta.sizeBytes, meta.lastModifiedMs)
    val source = ResolvedPdfSource(
      documentId = docId,
      displayName = meta.displayName,
      uri = uri,
      file = null,
      sizeBytes = meta.sizeBytes,
      lastModifiedMs = meta.lastModifiedMs,
      mimeType = meta.mimeType,
      accessStatus = DocumentAccessStatus.ACCESSIBLE,
      cacheFingerprint = fp,
    )
    PdfDocumentCache.putSource(source)
    source
  }

  suspend fun resolveRecentSource(
    context: Context,
    record: RecentDocumentRecord,
  ): ResolvedPdfSource = withContext(Dispatchers.IO) {
    if (!record.contentUri.isNullOrBlank()) {
      val uri = Uri.parse(record.contentUri)
      val status = probeUriAccess(context, uri)
      if (status != DocumentAccessStatus.ACCESSIBLE) {
        return@withContext ResolvedPdfSource(
          documentId = record.documentId,
          displayName = record.displayName,
          uri = uri,
          file = null,
          sizeBytes = record.sizeBytes,
          lastModifiedMs = record.lastModifiedMs,
          mimeType = record.mimeType,
          accessStatus = status,
          cacheFingerprint = record.cacheFingerprint,
        )
      }
      val freshMeta = queryUriMetadata(context, uri)
      val freshFp = computeCacheFingerprint(
        freshMeta.sizeBytes ?: record.sizeBytes,
        freshMeta.lastModifiedMs ?: record.lastModifiedMs,
      )
      if (record.cacheFingerprint.isNotBlank() && freshFp != record.cacheFingerprint) {
        PdfDocumentCache.invalidateDocument(record.documentId)
        ReflowDiskCache.invalidateDocument(context, record.documentId)
      }
      val resolved = ResolvedPdfSource(
        documentId = record.documentId,
        displayName = freshMeta.displayName.ifBlank { record.displayName },
        uri = uri,
        file = null,
        sizeBytes = freshMeta.sizeBytes ?: record.sizeBytes,
        lastModifiedMs = freshMeta.lastModifiedMs ?: record.lastModifiedMs,
        mimeType = freshMeta.mimeType ?: record.mimeType,
        accessStatus = DocumentAccessStatus.ACCESSIBLE,
        cacheFingerprint = freshFp,
      )
      PdfDocumentCache.putSource(resolved)
      return@withContext resolved
    }

    val file = record.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
    if (file == null || !file.exists() || !file.canRead()) {
      return@withContext ResolvedPdfSource(
        documentId = record.documentId,
        displayName = record.displayName,
        uri = null,
        file = file,
        sizeBytes = record.sizeBytes,
        lastModifiedMs = record.lastModifiedMs,
        mimeType = record.mimeType ?: "application/pdf",
        accessStatus = DocumentAccessStatus.MISSING,
        cacheFingerprint = record.cacheFingerprint,
      )
    }

    val freshSize = file.length()
    val freshMod = file.lastModified()
    val freshFp = computeCacheFingerprint(freshSize, freshMod)
    if (record.cacheFingerprint.isNotBlank() && freshFp != record.cacheFingerprint) {
      PdfDocumentCache.invalidateDocument(record.documentId)
      ReflowDiskCache.invalidateDocument(context, record.documentId)
    }
    val resolved = ResolvedPdfSource(
      documentId = record.documentId,
      displayName = record.displayName,
      uri = null,
      file = file,
      sizeBytes = freshSize,
      lastModifiedMs = freshMod,
      mimeType = record.mimeType ?: "application/pdf",
      accessStatus = DocumentAccessStatus.ACCESSIBLE,
      cacheFingerprint = freshFp,
    )
    PdfDocumentCache.putSource(resolved)
    resolved
  }

  suspend fun probeUriAccess(context: Context, uri: Uri): DocumentAccessStatus = withContext(Dispatchers.IO) {
    try {
      val fd = context.contentResolver.openFileDescriptor(uri, "r")
      if (fd != null) {
        runCatching { fd.close() }
        return@withContext DocumentAccessStatus.ACCESSIBLE
      }
      val stream = context.contentResolver.openInputStream(uri)
      if (stream != null) {
        runCatching { stream.close() }
        return@withContext DocumentAccessStatus.ACCESSIBLE
      }
      DocumentAccessStatus.MISSING
    } catch (_: SecurityException) {
      DocumentAccessStatus.PERMISSION_REVOKED
    } catch (_: FileNotFoundException) {
      DocumentAccessStatus.MISSING
    } catch (_: IllegalArgumentException) {
      DocumentAccessStatus.MISSING
    } catch (_: Throwable) {
      DocumentAccessStatus.MISSING
    }
  }

  suspend fun probeRecordAccess(
    context: Context,
    record: RecentDocumentRecord,
  ): DocumentAccessStatus = withContext(Dispatchers.IO) {
    if (!record.contentUri.isNullOrBlank()) {
      probeUriAccess(context, Uri.parse(record.contentUri))
    } else {
      val file = record.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
      if (file != null && file.exists() && file.canRead()) {
        DocumentAccessStatus.ACCESSIBLE
      } else {
        DocumentAccessStatus.MISSING
      }
    }
  }

  suspend fun removeFromRecent(
    context: Context,
    repository: RecentDocumentsRepository,
    record: RecentDocumentRecord,
  ) = withContext(Dispatchers.IO) {
    PdfDocumentCache.invalidateDocument(record.documentId)
    ReflowDiskCache.invalidateDocument(context, record.documentId)
    repository.deleteById(record.documentId)
    if (!record.contentUri.isNullOrBlank()) {
      val stillReferenced = repository.countByContentUri(record.contentUri) > 0
      if (!stillReferenced) {
        runCatching {
          context.contentResolver.releasePersistableUriPermission(
            Uri.parse(record.contentUri),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
          )
        }
      }
    }
  }

  fun tryTakePersistableReadPermission(context: Context, uri: Uri): Boolean {
    return runCatching {
      context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
      true
    }.getOrDefault(false)
  }

  fun queryUriMetadata(context: Context, uri: Uri): UriMetadata {
    var displayName: String? = null
    var sizeBytes: Long? = null
    var lastModifiedMs: Long? = null
    if (uri.scheme == "content") {
      val projection = arrayOf(
        OpenableColumns.DISPLAY_NAME,
        OpenableColumns.SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
      )
      runCatching {
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
              displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
            }
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
              val s = cursor.getLong(sizeIdx)
              if (s > 0L) sizeBytes = s
            }
            val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            if (modIdx >= 0 && !cursor.isNull(modIdx)) {
              val m = cursor.getLong(modIdx)
              if (m > 0L) lastModifiedMs = m
            }
          }
        }
      }
      if (displayName == null) {
        runCatching {
          context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
              if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                  displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                  val s = cursor.getLong(sizeIdx)
                  if (s > 0L) sizeBytes = s
                }
              }
            }
        }
      }
    }
    val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Document.pdf"
    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "application/pdf"
    return UriMetadata(
      displayName = displayName ?: fallbackName,
      sizeBytes = sizeBytes,
      lastModifiedMs = lastModifiedMs,
      mimeType = mimeType,
    )
  }

  /** Removes any abandoned v1.0 copied PDFs directory inside filesDir/imported_pdfs. */
  fun cleanupLegacyImportedPdfs(context: Context) {
    runCatching {
      val legacyDir = File(context.filesDir, "imported_pdfs")
      if (legacyDir.exists()) {
        legacyDir.deleteRecursively()
      }
    }
  }

  fun pruneCaches(context: Context, keepDocumentId: String? = null) {
    runCatching {
      val imgRoot = File(context.cacheDir, "reflow_images")
      if (imgRoot.exists()) {
        val dirs = imgRoot.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
        var totalBytes = dirs.firstOrNull { it.name == keepDocumentId }
          ?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        var keptCount = if (keepDocumentId != null && dirs.any { it.name == keepDocumentId }) 1 else 0
        val maxBytes = 6L * 1024 * 1024
        for (dir in dirs) {
          if (dir.name == keepDocumentId) continue
          val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
          if (keptCount >= 2 || totalBytes + size > maxBytes) {
            dir.deleteRecursively()
          } else {
            totalBytes += size
            keptCount++
          }
        }
      }
      val transientDir = File(context.cacheDir, "transient_pdfs")
      if (transientDir.exists()) {
        val now = System.currentTimeMillis()
        transientDir.listFiles()?.forEach { f ->
          if (now - f.lastModified() > 60_000L) f.deleteRecursively()
        }
      }
      val scratchDir = File(context.cacheDir, "pdfbox_scratch")
      if (scratchDir.exists()) {
        val now = System.currentTimeMillis()
        scratchDir.listFiles()?.forEach { f ->
          if (now - f.lastModified() > 300_000L) f.deleteRecursively()
        }
      }
    }
    ReflowDiskCache.prune(context, keepDocumentId = keepDocumentId)
  }

  fun clearAllCaches(context: Context, keepDocumentId: String? = null) {
    ReflowDiskCache.clearAll(context, keepDocumentId = keepDocumentId)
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

  fun calculateCacheStats(context: Context): CacheStorageStats {
    val imgRoot = File(context.cacheDir, "reflow_images")
    val imgBytes = if (imgRoot.exists()) {
      imgRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } else 0L
    val textRoot = ReflowDiskCache.rootDir(context)
    val textBytes = if (textRoot.exists()) {
      textRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } else 0L
    return CacheStorageStats(
      textCacheBytes = textBytes,
      imageCacheBytes = imgBytes,
    )
  }

  fun formatByteSize(bytes: Long): String {
    return when {
      bytes < 1024L -> "$bytes B"
      bytes < 1024L * 1024L -> "${(bytes / 1024.0).let { if (it < 10) "%.1f".format(it) else "${it.toInt()}" }} KB"
      else -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    }
  }
}
