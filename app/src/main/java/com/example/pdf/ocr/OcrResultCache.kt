package com.example.pdf.ocr

import com.example.pdf.model.OcrVerificationMetrics
import com.example.pdf.model.ReflowPage
import java.util.concurrent.ConcurrentHashMap

data class CachedPageOcrEntry(
  val pageNumber: Int,
  val observation: OcrPageObservation,
  val reflowPage: ReflowPage,
  val verificationMetrics: OcrVerificationMetrics?,
  val cachedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Thread-safe per-document LRU cache for verified Image-OCR results keyed by (documentId, pageNumber).
 * Prevents redundant PdfRenderer + ML Kit OCR work when paging back or switching between Reflow and OCR modes.
 */
object OcrResultCache {
  private const val MAX_CACHED_DOCUMENTS = 4

  private val docCaches = object : LinkedHashMap<String, ConcurrentHashMap<Int, CachedPageOcrEntry>>(8, 0.75f, true) {
    override fun removeEldestEntry(
      eldest: MutableMap.MutableEntry<String, ConcurrentHashMap<Int, CachedPageOcrEntry>>?,
    ): Boolean = size > MAX_CACHED_DOCUMENTS
  }

  @Synchronized
  fun get(documentId: String, pageNumber: Int): CachedPageOcrEntry? {
    return docCaches[documentId]?.get(pageNumber)
  }

  @Synchronized
  fun put(documentId: String, entry: CachedPageOcrEntry) {
    val map = docCaches.getOrPut(documentId) { ConcurrentHashMap() }
    map[entry.pageNumber] = entry
  }

  @Synchronized
  fun getAllForDocument(documentId: String): Map<Int, CachedPageOcrEntry> {
    return docCaches[documentId]?.toMap() ?: emptyMap()
  }

  @Synchronized
  fun invalidatePage(documentId: String, pageNumber: Int) {
    docCaches[documentId]?.remove(pageNumber)
  }

  @Synchronized
  fun invalidateDocument(documentId: String) {
    docCaches.remove(documentId)
  }

  @Synchronized
  fun clearAll() {
    docCaches.clear()
  }
}
