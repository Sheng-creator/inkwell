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

    @Upsert
    suspend fun upsert(note: NoteEntity)

    /** 改笔记正文，并**同时更新 updatedAt** —— 将来同步合并靠它做 LWW 裁决，理由同 [BookmarkDao.softDelete] */
    @Query("UPDATE notes SET noteText = :noteText, updatedAt = :now WHERE id = :id")
    suspend fun updateText(id: String, noteText: String, now: Long)

    /** 软删除：写墓碑时间戳，并**同时更新 updatedAt**，理由同 [BookmarkDao.softDelete] */
    @Query("UPDATE notes SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}
