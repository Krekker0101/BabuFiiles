package com.example.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface RecentFileDao {
    @Query("SELECT * FROM recent_files ORDER BY isPinned DESC, lastOpenedMillis DESC")
    fun observeRecents(): Flow<List<RecentFileEntity>>

    @Query("SELECT * FROM recent_files WHERE displayName LIKE '%' || :query || '%' ORDER BY isPinned DESC, lastOpenedMillis DESC")
    fun searchRecents(query: String): Flow<List<RecentFileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecent(entity: RecentFileEntity)

    @Query("UPDATE recent_files SET lastPageIndex = :pageIndex WHERE uriString = :uriString")
    suspend fun updateLastPage(uriString: String, pageIndex: Int)

    @Query("UPDATE recent_files SET isPinned = :pinned WHERE uriString = :uriString")
    suspend fun setPinned(uriString: String, pinned: Boolean)

    @Query("DELETE FROM recent_files WHERE uriString = :uriString")
    suspend fun deleteRecent(uriString: String)
}

@Dao
interface PdfBookmarkDao {
    @Query("SELECT * FROM pdf_bookmarks WHERE uriString = :uriString ORDER BY pageIndex ASC")
    fun observeBookmarks(uriString: String): Flow<List<PdfBookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: PdfBookmarkEntity)

    @Query("DELETE FROM pdf_bookmarks WHERE uriString = :uriString AND pageIndex = :pageIndex")
    suspend fun deleteBookmark(uriString: String, pageIndex: Int)
}

@Dao
interface DraftCacheDao {
    @Query("SELECT * FROM draft_cache WHERE uriString = :uriString LIMIT 1")
    suspend fun getDraft(uriString: String): DraftCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDraft(draft: DraftCacheEntity)

    @Query("DELETE FROM draft_cache WHERE uriString = :uriString")
    suspend fun deleteDraft(uriString: String)
}

@Database(
    entities = [RecentFileEntity::class, PdfBookmarkEntity::class, DraftCacheEntity::class],
    version = 1,
    exportSchema = false
)
abstract class DocBoxDatabase : RoomDatabase() {
    abstract fun recentFileDao(): RecentFileDao
    abstract fun pdfBookmarkDao(): PdfBookmarkDao
    abstract fun draftCacheDao(): DraftCacheDao

    companion object {
        @Volatile
        private var INSTANCE: DocBoxDatabase? = null

        fun getInstance(context: Context): DocBoxDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DocBoxDatabase::class.java,
                    "docbox_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
