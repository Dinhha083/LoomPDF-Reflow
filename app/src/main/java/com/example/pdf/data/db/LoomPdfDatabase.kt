package com.example.pdf.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
  entities = [RecentDocumentEntity::class],
  version = 1,
  exportSchema = false,
)
abstract class LoomPdfDatabase : RoomDatabase() {
  abstract fun recentDocumentDao(): RecentDocumentDao

  companion object {
    @Volatile
    private var instance: LoomPdfDatabase? = null

    fun getInstance(context: Context): LoomPdfDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          LoomPdfDatabase::class.java,
          "loom_pdf_library.db",
        ).build().also { instance = it }
      }
    }
  }
}
