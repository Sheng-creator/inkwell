package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * 书签。位置存 (章, 章内字符偏移)，与阅读进度同一套坐标 —— 存页码会被改字号毁掉。
 * （beta.26 有过一版同名功能，撤了；这次重新落库。）
 *
 * [deletedAt] 是软删除墓碑（删除时刻，null = 未删）：删书签只打标记不删行，
 * 为将来的多端同步 LWW 预留 —— 合并时得有东西跟远端的旧副本比，光删行的话
 * 远端那份会被当成「别的设备新加的」补回来（同 [BookEntity.deleted] 的教训）。
 */
@Entity(
    tableName = "bookmarks",
    indices = [Index(value = ["bookId"], name = "idx_bookmarks_bookId")],
)
data class SyncBookmarkEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val chapterIndex: Int,
    val charOffset: Int,
    val chapterTitle: String,
    /** 书签位置前后的正文摘录，列表里认位置用；当时取不到正文（还没排版完等）就为空串 */
    val excerpt: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)
