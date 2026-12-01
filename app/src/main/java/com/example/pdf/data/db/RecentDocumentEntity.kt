package com.example.pdf.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.pdf.data.DocumentAccessStatus
import com.example.pdf.data.ReaderViewMode

@Entity(tableName = "recent_documents")
data class RecentDocumentEntity(
  @PrimaryKey val documentId: String,
  val contentUri: String? = null,
  val filePath: String = "",
  val displayName: String,
  val sizeBytes: Long? = null,
  val lastModifiedMs: Long? = null,
  val mimeType: String? = null,
  val addedAtMs: Long,
  val lastOpenedMs: Long,
  val pageCount: Int,
  val lastPage: Int,
  val lastBlockId: String? = null,
  val lastCharOffset: Int = 0,
  val scrollItemIndex: Int = 0,
  val scrollItemOffsetPx: Int = 0,
  val lastViewMode: String = ReaderViewMode.REFLOW.name,
  val perDocSettingsJson: String? = null,
  val accessStatus: String = DocumentAccessStatus.ACCESSIBLE.name,
  val cacheFingerprint: String = "",
)
