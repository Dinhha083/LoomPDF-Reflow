package com.example.pdf.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RecentDocumentDao {

  @Query("SELECT * FROM recent_documents ORDER BY lastOpenedMs DESC")
  fun observeAll(): Flow<List<RecentDocumentEntity>>

  @Query("SELECT * FROM recent_documents ORDER BY lastOpenedMs DESC")
  suspend fun getAllSnapshot(): List<RecentDocumentEntity>

  @Query("SELECT * FROM recent_documents WHERE documentId = :documentId LIMIT 1")
  suspend fun getById(documentId: String): RecentDocumentEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: RecentDocumentEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAll(entities: List<RecentDocumentEntity>)

  @Query("UPDATE recent_documents SET accessStatus = :accessStatus WHERE documentId = :documentId")
  suspend fun updateAccessStatus(documentId: String, accessStatus: String)

  @Query("DELETE FROM recent_documents WHERE documentId = :documentId")
  suspend fun deleteById(documentId: String)

  @Query("SELECT COUNT(*) FROM recent_documents WHERE contentUri = :contentUri")
  suspend fun countByContentUri(contentUri: String): Int
}
