package com.example.data.db

import kotlinx.coroutines.flow.Flow

class DocumentRepository(
    private val recentFileDao: RecentFileDao,
    private val pdfBookmarkDao: PdfBookmarkDao,
    private val draftCacheDao: DraftCacheDao
) {
    fun observeRecents(): Flow<List<RecentFileEntity>> = recentFileDao.observeRecents()

    fun searchRecents(query: String): Flow<List<RecentFileEntity>> = recentFileDao.searchRecents(query)

    suspend fun recordOpen(
        uriString: String,
        displayName: String,
        formatName: String,
        sizeBytes: Long
    ) {
        recentFileDao.upsertRecent(
            RecentFileEntity(
                uriString = uriString,
                displayName = displayName,
                formatName = formatName,
                sizeBytes = sizeBytes,
                lastOpenedMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateLastPage(uriString: String, pageIndex: Int) {
        recentFileDao.updateLastPage(uriString, pageIndex)
    }

    suspend fun togglePin(uriString: String, currentlyPinned: Boolean) {
        recentFileDao.setPinned(uriString, !currentlyPinned)
    }

    suspend fun removeRecent(uriString: String) {
        recentFileDao.deleteRecent(uriString)
    }

    fun observeBookmarks(uriString: String): Flow<List<PdfBookmarkEntity>> =
        pdfBookmarkDao.observeBookmarks(uriString)

    suspend fun toggleBookmark(uriString: String, pageIndex: Int, currentlyBookmarked: Boolean) {
        if (currentlyBookmarked) {
            pdfBookmarkDao.deleteBookmark(uriString, pageIndex)
        } else {
            pdfBookmarkDao.insertBookmark(
                PdfBookmarkEntity(
                    uriString = uriString,
                    pageIndex = pageIndex,
                    label = "Page ${pageIndex + 1}"
                )
            )
        }
    }

    suspend fun getDraft(uriString: String): DraftCacheEntity? = draftCacheDao.getDraft(uriString)

    suspend fun saveDraft(uriString: String, content: String) {
        draftCacheDao.saveDraft(
            DraftCacheEntity(
                uriString = uriString,
                draftContent = content,
                updatedMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun clearDraft(uriString: String) {
        draftCacheDao.deleteDraft(uriString)
    }
}
