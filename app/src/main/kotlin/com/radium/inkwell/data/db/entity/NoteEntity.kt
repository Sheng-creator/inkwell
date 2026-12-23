package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * 笔记：长按选字后写下的一段话，锚在选区上。位置存 (章, 章内字符偏移起止)，与阅读进度、
 * 书签同一套**原文**坐标 —— 存页码 / 排版偏移会被改字号、繁简转换毁掉（见 ChapterTextOffsets）。
 *
 * [excerpt] 是落库那一刻选中的原文：正文日后被净化规则、换源改动时，列表里仍认得出这条笔记
 * 挂在哪句话上（锚点偏移对不上了也不至于两眼一抹黑）。
 *
 * [deletedAt] 是软删除墓碑（删除时刻，null = 未删），理由同 [SyncBookmarkEntity.deletedAt]：
 * 为将来的多端同步 LWW 预留。
 */
@Entity(
    tableName = "notes",
    indices = [Index(value = ["bookId"], name = "idx_notes_bookId")],
)
data class NoteEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val chapterIndex: Int,
    /** 选区起点（原文坐标，含） */
    val charOffsetStart: Int,
    /** 选区终点（原文坐标，不含） */
    val charOffsetEnd: Int,
    val chapterTitle: String,
    /** 选中的原文 */
    val excerpt: String,
    /** 用户写下的话 */
    val noteText: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)
