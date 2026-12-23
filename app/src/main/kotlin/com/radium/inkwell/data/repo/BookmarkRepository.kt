package com.radium.inkwell.data.repo

import com.radium.inkwell.data.db.dao.SyncBookmarkDao
import com.radium.inkwell.data.db.entity.SyncBookmarkEntity
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** 书签：阅读页在当前位置加、书签面板里跳转/删除。删除是软删（墓碑），为将来的多端同步预留。 */
class BookmarkRepository(private val dao: SyncBookmarkDao) {

    fun observeBookmarks(bookId: String): Flow<List<SyncBookmarkEntity>> = dao.observeForBook(bookId)

    suspend fun addBookmark(
        bookId: String,
        chapterIndex: Int,
        charOffset: Int,
        chapterTitle: String,
        excerpt: String,
    ): SyncBookmarkEntity {
        val now = System.currentTimeMillis()
        val bookmark = SyncBookmarkEntity(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            chapterIndex = chapterIndex,
            charOffset = charOffset,
            chapterTitle = chapterTitle,
            excerpt = excerpt,
            createdAt = now,
            updatedAt = now,
        )
        dao.upsert(bookmark)
        return bookmark
    }

    suspend fun deleteBookmark(id: String) = dao.softDelete(id, System.currentTimeMillis())
}
