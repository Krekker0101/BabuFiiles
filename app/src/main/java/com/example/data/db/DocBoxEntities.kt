package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recent_files")
data class RecentFileEntity(
    @PrimaryKey val uriString: String,
    val displayName: String,
    val formatName: String,
    val sizeBytes: Long,
    val lastOpenedMillis: Long,
    val lastPageIndex: Int = 0,
    val isPinned: Boolean = false
)

@Entity(tableName = "pdf_bookmarks", primaryKeys = ["uriString", "pageIndex"])
data class PdfBookmarkEntity(
    val uriString: String,
    val pageIndex: Int,
    val label: String,
    val createdMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "draft_cache")
data class DraftCacheEntity(
    @PrimaryKey val uriString: String,
    val draftContent: String,
    val updatedMillis: Long
)
