package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.radium.inkwell.data.db.entity.NoteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {

    /** 一本书未删除的笔记，按在书里的位置排（同章按选区起点，同位置按创建时间） */
    @Query(
        "SELECT * FROM notes WHERE bookId = :bookId AND deletedAt IS NULL " +
            "ORDER BY chapterIndex ASC, charOffsetStart ASC, createdAt ASC",
    )
    fun observeForBook(bookId: String): Flow<List<NoteEntity>>

    /** 含墓碑的全量（将来同步合并要用：只看活行的话，删掉的那条会被远端补回来） */
    @Query("SELECT * FROM notes WHERE bookId = :bookId ORDER BY chapterIndex ASC, charOffsetStart ASC, createdAt ASC")
    suspend fun getForBook(bookId: String): List<NoteEntity>

    /** 全库含墓碑（同步快照用：快照是全库而不是单本），排序稳定便于比对 */
    @Query("SELECT * FROM notes ORDER BY bookId ASC, chapterIndex ASC, charOffsetStart ASC, createdAt ASC")
    suspend fun getAll(): List<NoteEntity>

    /** 按 id 取一行（含墓碑）；同步写回时要在事务里按最新行裁决，不能盲信合并快照 */
    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getById(id: String): NoteEntity?

    /** 笔记最近一次改动的时间（含墓碑）；空表为 0。同步「两边都没动就跳过」的本地一侧（见 WebDavRepository.syncLocked） */
    @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM notes")
    suspend fun lastChangeAt(): Long

    @Upsert
    suspend fun upsert(note: NoteEntity)

    /** 改笔记正文，并**同时更新 updatedAt** —— 将来同步合并靠它做 LWW 裁决，理由同 [SyncBookmarkDao.softDelete] */
    @Query("UPDATE notes SET noteText = :noteText, updatedAt = :now WHERE id = :id")
    suspend fun updateText(id: String, noteText: String, now: Long)

    /** 软删除：写墓碑时间戳，并**同时更新 updatedAt**，理由同 [SyncBookmarkDao.softDelete] */
    @Query("UPDATE notes SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}
