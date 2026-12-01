package com.example.pdf.data.db

import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.DocumentReadingPosition
import com.example.pdf.data.ReaderViewMode
import com.example.pdf.data.RecentDocumentRecord
import com.example.pdf.data.ReflowReadingPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RecentDocumentsRepository(private val dao: RecentDocumentDao) {

  val recentDocumentsFlow: Flow<List<RecentDocumentRecord>> = dao.observeAll().map { rows ->
    rows.map { it.toDomain() }
  }

  suspend fun getAllSnapshot(): List<RecentDocumentRecord> {
    return dao.getAllSnapshot().map { it.toDomain() }
  }

  suspend fun getById(documentId: String): RecentDocumentRecord? {
    return dao.getById(documentId)?.toDomain()
  }

  suspend fun upsert(record: RecentDocumentRecord) {
    val existing = dao.getById(record.documentId)
    val merged = if (existing != null) {
      record.copy(
        addedAtMs = if (existing.addedAtMs > 0L) existing.addedAtMs else record.addedAtMs,
        perDocPreferences = record.perDocPreferences
          ?: ReflowReadingPreferences.fromJsonString(existing.perDocSettingsJson),
      )
    } else {
      record.copy(
        addedAtMs = if (record.addedAtMs > 0L) record.addedAtMs else System.currentTimeMillis(),
      )
    }
    dao.upsert(merged.toEntity())
  }

  suspend fun saveReadingState(
    documentId: String,
    position: DocumentReadingPosition,
    perDocPreferences: ReflowReadingPreferences?,
  ) {
    val existing = dao.getById(documentId) ?: return
    dao.upsert(
      existing.copy(
        lastPage = position.pageNumber.coerceAtLeast(1),
        lastBlockId = position.blockId,
        lastCharOffset = position.charOffset,
        scrollItemIndex = position.scrollItemIndex,
        scrollItemOffsetPx = position.scrollItemOffsetPx,
        lastViewMode = position.viewMode.name,
        lastOpenedMs = position.updatedAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
        perDocSettingsJson = perDocPreferences?.toJsonString() ?: existing.perDocSettingsJson,
      ),
    )
  }

  suspend fun updateAccessStatus(documentId: String, status: DocumentAccessStatus) {
    dao.updateAccessStatus(documentId, status.name)
  }

  suspend fun relinkSafUri(
    oldDocumentId: String,
    newContentUri: String,
    newDisplayName: String,
    newSizeBytes: Long?,
    newLastModifiedMs: Long?,
    newMimeType: String?,
    newCacheFingerprint: String,
  ): RecentDocumentRecord? {
    val existing = dao.getById(oldDocumentId) ?: return null
    val updated = existing.copy(
      contentUri = newContentUri,
      filePath = "",
      displayName = newDisplayName,
      sizeBytes = newSizeBytes,
      lastModifiedMs = newLastModifiedMs,
      mimeType = newMimeType,
      accessStatus = DocumentAccessStatus.ACCESSIBLE.name,
      cacheFingerprint = newCacheFingerprint,
      lastOpenedMs = System.currentTimeMillis(),
    )
    dao.upsert(updated)
    return updated.toDomain()
  }

  suspend fun deleteById(documentId: String) {
    dao.deleteById(documentId)
  }

  suspend fun countByContentUri(contentUri: String): Int {
    return dao.countByContentUri(contentUri)
  }

  suspend fun migrateLegacyIfEmpty(legacyRecords: List<RecentDocumentRecord>) {
    if (legacyRecords.isEmpty()) return
    if (dao.getAllSnapshot().isEmpty()) {
      dao.upsertAll(legacyRecords.map { it.toEntity() })
    }
  }

  private fun RecentDocumentEntity.toDomain(): RecentDocumentRecord {
    val mode = runCatching { ReaderViewMode.valueOf(lastViewMode) }.getOrDefault(ReaderViewMode.REFLOW)
    val status = runCatching {
      DocumentAccessStatus.valueOf(accessStatus)
    }.getOrDefault(DocumentAccessStatus.ACCESSIBLE)
    return RecentDocumentRecord(
      documentId = documentId,
      displayName = displayName,
      contentUri = contentUri,
      filePath = filePath,
      sizeBytes = sizeBytes,
      lastModifiedMs = lastModifiedMs,
      mimeType = mimeType,
      addedAtMs = addedAtMs,
      pageCount = pageCount,
      lastPage = lastPage,
      lastBlockId = lastBlockId,
      lastCharOffset = lastCharOffset,
      scrollItemIndex = scrollItemIndex,
      scrollItemOffsetPx = scrollItemOffsetPx,
      lastViewMode = mode,
      lastOpenedMs = lastOpenedMs,
      accessStatus = status,
      cacheFingerprint = cacheFingerprint,
      perDocPreferences = ReflowReadingPreferences.fromJsonString(perDocSettingsJson),
    )
  }

  private fun RecentDocumentRecord.toEntity(): RecentDocumentEntity {
    return RecentDocumentEntity(
      documentId = documentId,
      contentUri = contentUri,
      filePath = filePath,
      displayName = displayName,
      sizeBytes = sizeBytes,
      lastModifiedMs = lastModifiedMs,
      mimeType = mimeType,
      addedAtMs = if (addedAtMs > 0L) addedAtMs else lastOpenedMs,
      lastOpenedMs = lastOpenedMs,
      pageCount = pageCount.coerceAtLeast(1),
      lastPage = lastPage.coerceAtLeast(1),
      lastBlockId = lastBlockId,
      lastCharOffset = lastCharOffset,
      scrollItemIndex = scrollItemIndex,
      scrollItemOffsetPx = scrollItemOffsetPx,
      lastViewMode = lastViewMode.name,
      perDocSettingsJson = perDocPreferences?.toJsonString(),
      accessStatus = accessStatus.name,
      cacheFingerprint = cacheFingerprint,
    )
  }
}
