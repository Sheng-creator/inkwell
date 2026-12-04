package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.radium.inkwell.data.db.entity.BookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {

    /** 一本书未删除的书签，按在书里的位置排（同章按偏移，同位置按创建时间） */
    @Query(
        "SELECT * FROM bookmarks WHERE bookId = :bookId AND deletedAt IS NULL " +
            "ORDER BY chapterIndex ASC, charOffset ASC, createdAt ASC",
    )
    fun observeForBook(bookId: String): Flow<List<BookmarkEntity>>

    /** 含墓碑的全量（将来同步合并要用：只看活行的话，删掉的那条会被远端补回来） */
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY chapterIndex ASC, charOffset ASC, createdAt ASC")
    suspend fun getForBook(bookId: String): List<BookmarkEntity>

    @Upsert
    suspend fun upsert(bookmark: BookmarkEntity)

    /**
     * 软删除：写墓碑时间戳，并**同时更新 updatedAt** —— 将来同步合并靠它做 LWW 裁决，
     * 不更新的话远端那份旧副本会比墓碑还"新"，删除又被覆盖回来（同 replace_rule 的教训）。
     */
    @Query("UPDATE bookmarks SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}
