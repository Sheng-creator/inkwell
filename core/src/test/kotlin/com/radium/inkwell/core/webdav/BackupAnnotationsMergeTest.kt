package com.radium.inkwell.core.webdav

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 书签/笔记的合并：按 id 对齐、整条 updatedAt LWW、墓碑就是一次普通的更新。
 * 规则与书源一致（见 BackupMerger.mergeByUpdatedAt），这里逐条钉住，
 * 尤其是「删除必须留得住」—— 没有墓碑进载荷时，本地删掉的会被远端当新增补回来。
 */
class BackupAnnotationsMergeTest {

    private fun bookmark(
        id: String,
        updatedAt: Long,
        deletedAt: Long? = null,
        excerpt: String = "摘录$id",
    ) = BackupBookmark(
        id = id, bookId = "book1", chapterIndex = 3, charOffset = 120,
        chapterTitle = "第三章", excerpt = excerpt, createdAt = 10,
        updatedAt = updatedAt, deletedAt = deletedAt,
    )

    private fun note(
        id: String,
        updatedAt: Long,
        deletedAt: Long? = null,
        text: String = "想法$id",
    ) = BackupNote(
        id = id, bookId = "book1", chapterIndex = 3, charOffsetStart = 100, charOffsetEnd = 130,
        chapterTitle = "第三章", excerpt = "选中的原文", noteText = text, createdAt = 10,
        updatedAt = updatedAt, deletedAt = deletedAt,
    )

    private fun payload(
        bookmarks: List<BackupBookmark> = emptyList(),
        notes: List<BackupNote> = emptyList(),
    ) = BackupPayload(deviceId = "test", exportedAt = 0, bookmarks = bookmarks, notes = notes)

    // ---------- 书签 ----------

    /** 「本地无 + 远端有」是真·新增，必须进来并标记写回 —— 本地压根没见过这条 */
    @Test
    fun `远端新增的书签进合并结果并标记写回`() {
        val result = BackupMerger.merge(payload(), payload(bookmarks = listOf(bookmark("a", updatedAt = 100))))
        assertEquals(listOf("a"), result.bookmarks.map { it.id })
        assertEquals(listOf("a"), result.changedBookmarks.map { it.id })
    }

    /** 并集：两边各有一条，结果两条都在；本地独有的那条与本地一致，不必写回 */
    @Test
    fun `两边各有的书签取并集 本地独有的不写回`() {
        val local = payload(bookmarks = listOf(bookmark("a", updatedAt = 100), bookmark("b", updatedAt = 100)))
        val remote = payload(bookmarks = listOf(bookmark("b", updatedAt = 100), bookmark("c", updatedAt = 100)))
        val result = BackupMerger.merge(local, remote)
        assertEquals(setOf("a", "b", "c"), result.bookmarks.map { it.id }.toSet())
        assertEquals(listOf("c"), result.changedBookmarks.map { it.id })
    }

    /** 同一条两边都有：updatedAt 大的那份整条胜出，两个方向都成立 */
    @Test
    fun `书签更新按 updatedAt 取新者 两个方向都成立`() {
        val old = bookmark("a", updatedAt = 100, excerpt = "旧摘录")
        val new = bookmark("a", updatedAt = 200, excerpt = "新摘录")
        val fromRemote = BackupMerger.merge(payload(bookmarks = listOf(old)), payload(bookmarks = listOf(new)))
        assertEquals("新摘录", fromRemote.bookmarks.single().excerpt)
        assertEquals(1, fromRemote.changedBookmarks.size, "远端更新要写回本地")

        val fromLocal = BackupMerger.merge(payload(bookmarks = listOf(new)), payload(bookmarks = listOf(old)))
        assertEquals("新摘录", fromLocal.bookmarks.single().excerpt)
        assertTrue(fromLocal.changedBookmarks.isEmpty(), "本地已是最新，无需写回")
    }

    /** 另一台设备删的书签，同步过来本地也得删掉（墓碑随胜出行一起过来） */
    @Test
    fun `远端删除墓碑胜过本地旧副本并写回`() {
        val alive = bookmark("a", updatedAt = 100)
        val tomb = bookmark("a", updatedAt = 200, deletedAt = 200)
        val result = BackupMerger.merge(payload(bookmarks = listOf(alive)), payload(bookmarks = listOf(tomb)))
        assertEquals(200L, result.bookmarks.single().deletedAt)
        assertEquals(1, result.changedBookmarks.size, "远端的删除要写回本地")
    }

    /** 本地删得更晚：远端的旧活副本不能把书签补活，否则用户删一次它回来一次 */
    @Test
    fun `本地删除胜过远端旧副本 不会被补活`() {
        val tomb = bookmark("a", updatedAt = 200, deletedAt = 200)
        val alive = bookmark("a", updatedAt = 100)
        val result = BackupMerger.merge(payload(bookmarks = listOf(tomb)), payload(bookmarks = listOf(alive)))
        assertEquals(200L, result.bookmarks.single().deletedAt)
        assertTrue(result.changedBookmarks.isEmpty())
    }

    /** 删完又在另一台上改过（updatedAt 更新）：复活自然成立，不用特例 */
    @Test
    fun `删除之后更新的编辑能让书签复活`() {
        val tomb = bookmark("a", updatedAt = 200, deletedAt = 200)
        val edited = bookmark("a", updatedAt = 300, excerpt = "改过的摘录")
        val merged = BackupMerger.merge(payload(bookmarks = listOf(tomb)), payload(bookmarks = listOf(edited)))
        assertNull(merged.bookmarks.single().deletedAt)
        assertEquals("改过的摘录", merged.bookmarks.single().excerpt)
    }

    // ---------- 笔记 ----------

    @Test
    fun `远端新增的笔记进合并结果并标记写回`() {
        val result = BackupMerger.merge(payload(), payload(notes = listOf(note("n1", updatedAt = 100))))
        assertEquals(listOf("n1"), result.notes.map { it.id })
        assertEquals(listOf("n1"), result.changedNotes.map { it.id })
    }

    @Test
    fun `两边各有的笔记取并集 本地独有的不写回`() {
        val local = payload(notes = listOf(note("n1", updatedAt = 100), note("n2", updatedAt = 100)))
        val remote = payload(notes = listOf(note("n2", updatedAt = 100), note("n3", updatedAt = 100)))
        val result = BackupMerger.merge(local, remote)
        assertEquals(setOf("n1", "n2", "n3"), result.notes.map { it.id }.toSet())
        assertEquals(listOf("n3"), result.changedNotes.map { it.id })
    }

    /** 笔记正文是同一次编辑的产物：整条取新者，不能把一边的正文拼到另一边的位置上 */
    @Test
    fun `笔记正文更新按 updatedAt 取新者`() {
        val old = note("n1", updatedAt = 100, text = "旧想法")
        val new = note("n1", updatedAt = 200, text = "新想法")
        val result = BackupMerger.merge(payload(notes = listOf(old)), payload(notes = listOf(new)))
        assertEquals("新想法", result.notes.single().noteText)
        assertEquals(1, result.changedNotes.size)

        val reversed = BackupMerger.merge(payload(notes = listOf(new)), payload(notes = listOf(old)))
        assertEquals("新想法", reversed.notes.single().noteText)
        assertTrue(reversed.changedNotes.isEmpty())
    }

    @Test
    fun `笔记远端删除墓碑胜过本地旧副本并写回`() {
        val alive = note("n1", updatedAt = 100)
        val tomb = note("n1", updatedAt = 200, deletedAt = 200)
        val result = BackupMerger.merge(payload(notes = listOf(alive)), payload(notes = listOf(tomb)))
        assertEquals(200L, result.notes.single().deletedAt)
        assertEquals(1, result.changedNotes.size)
    }

    @Test
    fun `笔记本地删除胜过远端旧副本 不会被补活`() {
        val tomb = note("n1", updatedAt = 200, deletedAt = 200)
        val alive = note("n1", updatedAt = 100)
        val result = BackupMerger.merge(payload(notes = listOf(tomb)), payload(notes = listOf(alive)))
        assertEquals(200L, result.notes.single().deletedAt)
        assertTrue(result.changedNotes.isEmpty())
    }

    // ---------- 编解码兼容 ----------

    /** 老备份里没有 bookmarks/notes 这两个键：读出来是空列表，不许报错（新旧共用同一个备份文件） */
    @Test
    fun `老备份没有书签笔记键时读出为空`() {
        val raw = """{"version":2,"deviceId":"old","exportedAt":0}""".toByteArray()
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        val decoded = BackupCodec.decode(out.toByteArray())
        assertTrue(decoded.bookmarks.isEmpty())
        assertTrue(decoded.notes.isEmpty())
    }

    @Test
    fun `带书签笔记的载荷编解码往返不变`() {
        val p = payload(
            bookmarks = listOf(bookmark("a", updatedAt = 100), bookmark("b", updatedAt = 200, deletedAt = 200)),
            notes = listOf(note("n1", updatedAt = 100)),
        )
        assertEquals(p, BackupCodec.decode(BackupCodec.encode(p)))
    }
}
