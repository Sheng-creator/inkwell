package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.radium.inkwell.data.db.entity.SyncBookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncBookmarkDao {

    /** 一本书未删除的书签，按在书里的位置排（同章按偏移，同位置按创建时间） */
    @Query(
        "SELECT * FROM bookmarks WHERE bookId = :bookId AND deletedAt IS NULL " +
            "ORDER BY chapterIndex ASC, charOffset ASC, createdAt ASC",
    )
    fun observeForBook(bookId: String): Flow<List<SyncBookmarkEntity>>

    /** 含墓碑的全量（将来同步合并要用：只看活行的话，删掉的那条会被远端补回来） */
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY chapterIndex ASC, charOffset ASC, createdAt ASC")
    suspend fun getForBook(bookId: String): List<SyncBookmarkEntity>

    /** 全库含墓碑（同步快照用：快照是全库而不是单本），排序稳定便于比对 */
    @Query("SELECT * FROM bookmarks ORDER BY bookId ASC, chapterIndex ASC, charOffset ASC, createdAt ASC")
    suspend fun getAll(): List<SyncBookmarkEntity>

    /** 按 id 取一行（含墓碑）；同步写回时要在事务里按最新行裁决，不能盲信合并快照 */
    @Query("SELECT * FROM bookmarks WHERE id = :id")
    suspend fun getById(id: String): SyncBookmarkEntity?

    /** 书签最近一次改动的时间（含墓碑）；空表为 0。同步「两边都没动就跳过」的本地一侧（见 WebDavRepository.syncLocked） */
    @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM bookmarks")
    suspend fun lastChangeAt(): Long

    @Upsert
    suspend fun upsert(bookmark: SyncBookmarkEntity)

    /**
     * 软删除：写墓碑时间戳，并**同时更新 updatedAt** —— 将来同步合并靠它做 LWW 裁决，
     * 不更新的话远端那份旧副本会比墓碑还"新"，删除又被覆盖回来（同 replace_rule 的教训）。
     */
    @Query("UPDATE bookmarks SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}
