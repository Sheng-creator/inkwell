package com.radium.inkwell.data.repo

import com.radium.inkwell.data.db.dao.NoteDao
import com.radium.inkwell.data.db.entity.NoteEntity
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** 笔记：阅读页长按选字写下、笔记面板里跳转/改/删。删除是软删（墓碑），为将来的多端同步预留。 */
class NoteRepository(private val dao: NoteDao) {

    fun observeNotes(bookId: String): Flow<List<NoteEntity>> = dao.observeForBook(bookId)

    suspend fun addNote(
        bookId: String,
        chapterIndex: Int,
        charOffsetStart: Int,
        charOffsetEnd: Int,
        chapterTitle: String,
        excerpt: String,
        noteText: String,
    ): NoteEntity {
        val now = System.currentTimeMillis()
        val note = NoteEntity(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            chapterIndex = chapterIndex,
            charOffsetStart = charOffsetStart,
            charOffsetEnd = charOffsetEnd,
            chapterTitle = chapterTitle,
            excerpt = excerpt,
            noteText = noteText,
            createdAt = now,
            updatedAt = now,
        )
        dao.upsert(note)
        return note
    }

    suspend fun updateNoteText(id: String, noteText: String) =
        dao.updateText(id, noteText, System.currentTimeMillis())

    suspend fun deleteNote(id: String) = dao.softDelete(id, System.currentTimeMillis())
}
