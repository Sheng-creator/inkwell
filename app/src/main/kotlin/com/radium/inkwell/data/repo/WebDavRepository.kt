package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.BackupBook
import com.radium.inkwell.core.webdav.BackupSync
import com.radium.inkwell.core.webdav.BackupMerger
import com.radium.inkwell.core.webdav.BackupPayload
import com.radium.inkwell.core.webdav.BackupSource
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.core.webdav.inspectWebDavCertificate
import com.radium.inkwell.core.webdav.WebDavQuota
import com.radium.inkwell.core.webdav.NativeBackup
import com.radium.inkwell.core.webdav.NativeBackupBook
import com.radium.inkwell.core.webdav.NativeBackupCodec
import com.radium.inkwell.core.webdav.NativeBackupConflict
import com.radium.inkwell.core.webdav.NativeBackupMerge
import com.radium.inkwell.core.webdav.NativeBackupMissing
import com.radium.inkwell.core.webdav.NativeBackupSync
import com.radium.inkwell.core.webdav.NativeReadingAnchor
import com.radium.inkwell.core.webdav.NativeResolution
import com.radium.inkwell.core.webdav.clearDeletedProgress
import com.radium.inkwell.core.webdav.nativeTextHash
import androidx.room3.withWriteTransaction
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.dao.BookSourceDao
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.net.OfficialWebDav
import com.radium.inkwell.data.prefs.WebDavConfig
import com.radium.inkwell.data.prefs.WebDavProvider
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.util.LocalNetworkAccess
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

class WebDavRepository(
    private val db: InkwellDb,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val sourceDao: BookSourceDao,
    private val cache: ChapterContentCache,
    private val prefs: WebDavPrefs,
    private val replaceRules: ReplaceRuleRepository,
    private val localNetwork: LocalNetworkAccess,
    private val bookRepo: BookRepository,
    /**
     * 共用应用的 HTTP 客户端（WebDavClient 在它上面派生自己的超时）。从前每次同步都 new 一个
     * OkHttpClient：连接池、线程池、TLS 会话全是新的，退到后台一次就重新握一次手。
     */
    private val http: okhttp3.OkHttpClient,
    /** Legacy 载荷的组装/写回/变更标记：与 Google Drive 通道共用同一件（见 [LegacyBackupStore]） */
    private val backupStore: LegacyBackupStore,
) {
    private companion object {
        const val DIR = "inkwell"
        const val BACKUP = "inkwell/backup.json.gz"
        const val MANUAL_NATIVE_BASE = "\u0000manual"
        const val UP_TO_DATE = "已是最新"
    }

    /**
     * 同一时刻只跑一次同步。入口有三个（冷启动、退到后台、设置页手点），彼此不知情：
     * 启动即进设置页点「立即同步」就是两次 merge 加两次 PUT 并行 —— 后 PUT 的那份
     * 基于更旧的本地快照，会把前一份刚合并进来的远端更新又盖回去。
     */
    private val syncMutex = Mutex()

    suspend fun inspectCertificate(url: String): WebDavCertificatePin = inspectWebDavCertificate(url, http)

    suspend fun testConnection(
        url: String,
        username: String,
        password: String,
        certificate: WebDavCertificatePin? = null,
    ): Result<Unit> = WebDavClient(url, username, password, http, certificate).check()

    /**
     * 双向同步：GET 远端 → 字段级 LWW 合并 → 写回本地 → PUT 合并结果。
     *
     * @param auto 自动同步（冷启动、退到后台）。两边都没动过就整次跳过，见 [syncLocked]；
     *   设置页手点的「立即同步」照常完整走一遍 —— 那是用户明说要同步。
     */
    suspend fun sync(
        auto: Boolean = false,
        resolution: NativeResolution? = null,
        recreateMissing: Boolean = false,
    ): Result<String> = sync(auto, config = null, resolution, recreateMissing)

    private suspend fun sync(
        auto: Boolean,
        config: WebDavConfig?,
        resolution: NativeResolution? = null,
        recreateMissing: Boolean = false,
    ): Result<String> {
        val started = TimeSource.Monotonic.markNow()
        var outcome = "cancelled"
        var errorCategory: String? = null
        try {
            // 编解码、解析书源和双向合并都在 IO 执行，手动同步由主线程发起。
            val message = withContext(Dispatchers.IO) {
                syncMutex.withLock {
                    val target = config ?: prefs.config.first()
                    val legacy = try {
                        syncLocked(auto, target)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (config != null) throw e
                        // A broken old file must not prevent recovery of the independent native file.
                        try {
                            syncNative(target, resolution, recreateMissing)
                        } catch (native: Exception) {
                            if (native is CancellationException) throw native
                            if (native is NativeBackupConflict || native is NativeBackupMissing) throw native
                            e.addSuppressed(native)
                        }
                        throw e
                    }
                    if (config != null || !syncNative(target, resolution, recreateMissing)) legacy
                    else "$legacy · 原生来源已同步"
                }
            }
            outcome = if (message == UP_TO_DATE) "up_to_date" else "ok"
            return Result.success(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome = "failed"
            errorCategory = syncErrorCategory(e)
            // 记录失败本身出错时，仍把原来的失败交还给设置页。
            runCatching { prefs.markSyncFailed(describeSyncError(e), System.currentTimeMillis()) }
            return Result.failure(e)
        } finally {
            val trigger = when {
                auto -> "auto"
                config != null -> "before_book_backup"
                else -> "manual"
            }
            UsageLog.event(
                "webdav.sync.result", "trigger" to trigger, "outcome" to outcome,
                "duration_ms" to started.elapsedNow().inWholeMilliseconds, "error_category" to errorCategory,
            )
        }
    }

    private suspend fun syncLocked(auto: Boolean, config: WebDavConfig): String {
        val url = if (OfficialWebDav.isLegacyDav(config.url)) OfficialWebDav.DAV else config.url
        val client = clientFor(config, url)
        val official = OfficialWebDav.resolveDavUrl(url) == OfficialWebDav.DAV
        // 版本标记连同是哪个地址、哪个账号一起记：换了账号，旧标记不能被当成「远端没变」
        // 升级后的第一次同步要为已有简体规则创建独立备份，即使主文件没有变化。
        val account = "rules-v1\u0000" + url + "\u0000" + config.username + "\u0000"

        // 两边都没动过就整次跳过。自动同步的常态是「切出 App 时什么都没改」：从前每次都整份下载、
        // 合并、再整份上传 —— 几千个书源的备份就是每切一次后台几 MB 的上下行。
        // 本地：「最新修改时间」与上次拍快照时记下的**相等**（见 [LegacyBackupStore.localChangeAt]）；
        // 远端：版本标记（ETag / Last-Modified）与上次同步后记下的一致。任何一样拿不准都当动过，照常完整同步。
        if (auto && official) {
            val mark = prefs.syncMark()
            if (mark.remote != null && backupStore.localChangeAt() == mark.localStamp) {
                val remoteNow = remoteVersion(client)?.let { account + it }
                if (remoteNow == mark.remote) {
                    prefs.markSynced(System.currentTimeMillis())
                    return UP_TO_DATE
                }
            }
        }

        // 先建目录再读：首次同步时 inkwell/ 还不存在，直接 GET 备份文件，
        // 坚果云对「父目录不存在」回的是 409 而不是 404 —— 同步就一次都成不了。
        // MKCOL 是幂等的（已存在返回 405，客户端当成功）。
        client.mkcol(DIR)

        var localStamp = 0L
        var applied = 0
        val local: suspend () -> BackupPayload = {
            // 每次冲突重试都重新拍快照；先记修改标记，期间落库的新修改留给下次同步。
            localStamp = backupStore.localChangeAt()
            backupStore.buildLocalPayload()
        }
        val apply: suspend (BackupMerger.MergeResult) -> Unit = { merged -> applied += backupStore.applyToLocal(merged) }
        val sync = BackupSync(client, backupStore::validateLegacyBackup)
        val result = if (official) sync.run(BACKUP, local, apply)
        else sync.runDevices(BACKUP, "android:" + prefs.deviceId(), local, apply)
        prefs.markSynced(System.currentTimeMillis())
        prefs.saveSyncMark(localStamp, result.remoteVersion?.let { account + it })
        return if (applied > 0) "同步完成，合并了 $applied 项远端更新" else "同步完成"
    }

    internal suspend fun bookFilesClient(syncShelf: Boolean = false): WebDavClient {
        val config = prefs.config.first()
        val url = if (OfficialWebDav.isLegacyDav(config.url)) OfficialWebDav.DAV else config.url
        if (syncShelf) sync(auto = false, config).getOrThrow()
        return clientFor(config, url)
    }

    private fun davAccount(config: WebDavConfig): String =
        OfficialWebDav.resolveDavUrl(config.url).trimEnd('/') + "\u0000" + config.username

    private suspend fun syncNative(config: WebDavConfig, resolution: NativeResolution?, recreateMissing: Boolean): Boolean {
        if (!config.nativeSync) return false
        val url = OfficialWebDav.resolveDavUrl(config.url)
        val client = clientFor(config, url)
        val account = davAccount(config)
        val base = prefs.readNativeBase(account)
        client.mkcol(DIR)
        val sync = NativeBackupSync(client)
        if (url != OfficialWebDav.DAV) {
            return sync.runDevices(
                device = "android:" + prefs.deviceId(),
                initialBase = base?.snapshot,
                resolution = resolution,
                recreateMissing = recreateMissing,
                local = { buildNativeBackup(localAnchorBase()) },
                apply = ::applyNativeBackup,
                saveBase = { prefs.saveNativeBase(account, it, false) },
            )
        }
        return sync.run(
            initialBase = base?.snapshot,
            verified = base?.verified == true,
            resolution = resolution,
            recreateMissing = recreateMissing,
            local = { buildNativeBackup(localAnchorBase()) },
            apply = ::applyNativeBackup,
            saveBase = { snapshot, verified -> prefs.saveNativeBase(account, snapshot, verified) },
        )
    }

    suspend fun exportNativeBackup(): ByteArray = withContext(Dispatchers.IO) {
        syncMutex.withLock { NativeBackupCodec.encode(buildNativeBackup(localAnchorBase())) }
    }

    suspend fun importNativeBackup(bytes: ByteArray, resolution: NativeResolution? = null) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val remote = NativeBackupCodec.decode(bytes)
            val local = buildNativeBackup(localAnchorBase())
            val merged = NativeBackupMerge.merge(local, remote, resolution = resolution)
            check(applyNativeBackup(local, merged)) { "本机数据刚发生变化，请重试导入" }
            prefs.saveNativeBase(MANUAL_NATIVE_BASE, merged, false)
        }
    }

    internal suspend fun nativeAnchor(book: BookEntity): NativeReadingAnchor? = withContext(Dispatchers.IO) {
        if (book.pendingChapterTitle != null || book.readAt <= 0 ||
            book.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) != true
        ) return@withContext null
        book.nativeChapterUrl?.let { return@withContext NativeReadingAnchor(it, book.nativeTextHash) }
        val synced = try {
            localAnchorBase()?.books?.firstOrNull {
                it.book.id == book.id && it.book.readAt == book.readAt && it.book.sourceId == book.sourceId &&
                    it.book.bookUrl == book.bookUrl && it.book.readCharOffset == book.readCharOffset
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // 基线也包含本机刚迁入、从未取过目录的书，缺少 URL 时仍由迁入章名定位。
        // 真正接收的无 URL 进度由 applyNativeBackup 在书行中显式记录空串。
        synced?.anchor
    }

    private suspend fun localAnchorBase(): NativeBackup? {
        val config = prefs.config.first()
        val synced = if (config.isConfigured) prefs.readNativeBase(davAccount(config))?.snapshot else null
        val restored = prefs.readNativeBase(MANUAL_NATIVE_BASE)?.snapshot
        if (restored == null) return synced
        if (synced == null) return restored
        val books = (synced.books + restored.books).groupBy { it.book.id }.values
            .map { records -> records.maxBy { it.book.readAt } }
        return synced.copy(books = books)
    }

    private suspend fun buildNativeBackup(base: NativeBackup?, includeAnchors: Boolean = true): NativeBackup {
        val sources = sourceDao.getAllIdsIncludingDeleted().asSequence().filter { it.startsWith(NATIVE_SOURCE_ID_PREFIX) }
            .toList().mapNotNull { sourceDao.getById(it)?.toBackupSource() }.sortedBy { it.id }
        val oldBooks = base?.books?.associateBy { it.book.id }.orEmpty()
        val books = bookDao.getAll().filter {
            it.type == BookType.NET && it.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true &&
                (it.inShelf || it.deleted || it.removedFromShelf)
        }.map { entry ->
            val book = entry.toBackupBook()
            if (!includeAnchors || book.deleted || book.pendingChapterTitle != null) return@map NativeBackupBook(book)
            val old = oldBooks[book.id]?.takeIf { it.book.readAt == book.readAt && it.book.sourceId == book.sourceId &&
                it.book.bookUrl == book.bookUrl && it.book.readCharOffset == book.readCharOffset }
            val chapter = chapterDao.get(book.id, book.readChapterIndex)
            val anchor = when {
                book.readAt <= 0 -> null
                entry.nativeChapterUrl != null -> entry.nativeChapterUrl.takeIf { it.isNotEmpty() }
                    ?.let { NativeReadingAnchor(it, entry.nativeTextHash) }
                old?.anchor != null -> old.anchor
                else -> chapter?.url?.let {
                    val hash = if (replaceRules.purifyForBook(book.id).isEmpty()) {
                        cache.readEntry(book.id, it)?.takeIf { cached -> cached.lossless }?.content?.elements
                            ?.let { elements -> nativeTextHash(chapter.title, elements) }
                    } else null
                    NativeReadingAnchor(it, hash)
                }
            }
            NativeBackupBook(book, anchor)
        }.sortedBy { it.book.id }
        return NativeBackup(sources = sources, books = books)
    }

    internal suspend fun applyNativeBackup(before: NativeBackup, merged: NativeBackup): Boolean {
        if (before == merged) return true
        val sources = before.sources.associateBy { it.id }
        val books = before.books.associateBy { it.book.id }
        val changedBooks = merged.books.filter { books[it.book.id] != it }
        val changedRules = merged.sources.mapNotNullTo(hashSetOf()) { source ->
            source.id.takeIf { sources[it]?.let { old -> old.json != source.json } == true }
        }
        val invalidate = linkedSetOf<String>()
        val deletedCovers = mutableListOf<String>()
        val applied = db.withWriteTransaction {
            val now = buildNativeBackup(null, includeAnchors = false)
            if (now.sources != before.sources || now.books.map { it.book } != before.books.map { it.book }) {
                return@withWriteTransaction false
            }
            if (changedRules.isNotEmpty()) {
                bookDao.getAll().filter { it.sourceId in changedRules }.forEach { invalidate += it.id }
            }
            for (source in merged.sources) {
                if (source == sources[source.id]) continue
                val entity = sourceDao.getById(source.id)
                sourceDao.upsert(
                    (entity?.takeIf { it.json == source.json }
                        ?: BookSourceEntity(id = source.id, name = source.name, json = source.json, updatedAt = source.updatedAt))
                        .copy(name = source.name, enabled = source.enabled, sortOrder = source.sortOrder,
                            json = source.json,
                            updatedAt = if (entity != null && entity.json != source.json) {
                                maxOf(entity.updatedAt + 1, source.updatedAt)
                            } else source.updatedAt, groupName = source.groupName,
                            deleted = source.deleted),
                )
            }
            for (record in changedBooks) {
                val book = record.book
                val existing = bookDao.getById(book.id)
                check(existing == null || existing.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true) {
                    "原生备份与旧书架有重复的书籍 ID"
                }
                val sameBinding = existing != null && existing.sourceId == book.sourceId && existing.bookUrl == book.bookUrl
                val beforeRecord = books[book.id]
                val keepAnchor = sameBinding && !existing.deleted && beforeRecord?.anchor == record.anchor &&
                    existing.readAt == book.readAt && existing.readChapterIndex == book.readChapterIndex &&
                    existing.readCharOffset == book.readCharOffset && existing.pendingChapterTitle == book.pendingChapterTitle
                if (existing != null && (!sameBinding || book.deleted)) invalidate += book.id
                if (book.deleted) {
                    existing?.customCoverPath?.let(deletedCovers::add)
                    if (existing?.deleted == false) db.bookmarkDao().deleteByBook(book.id)
                }
                // The directory address is derived locally for an existing binding. A later sync must not
                // restore an obsolete remote address while refresh is pending or after it has succeeded.
                val tocUrl = if (sameBinding) existing.tocUrl else book.tocUrl
                val updated = (existing?.clearDeletedProgress() ?: BookEntity(id = book.id, type = BookType.NET, title = book.title,
                    addedAt = book.addedAt, updatedAt = book.updatedAt)).copy(
                    title = book.title, author = book.author, intro = book.intro, coverPath = book.coverUrl,
                    customCoverPath = existing?.customCoverPath.takeUnless { book.deleted },
                    customTitle = existing?.customTitle.takeUnless { book.deleted },
                    sourceId = book.sourceId, bookUrl = book.bookUrl, tocUrl = tocUrl,
                    totalChapters = book.totalChapters, readChapterIndex = book.readChapterIndex,
                    readCharOffset = book.readCharOffset, readAt = book.readAt, addedAt = book.addedAt,
                    pendingChapterTitle = book.pendingChapterTitle.takeIf { record.anchor == null },
                    // 迁入的章名等待首刷目录对齐。此时写入空 URL 会绕过按章名匹配。
                    nativeChapterUrl = when {
                        record.anchor == null && book.pendingChapterTitle != null -> null
                        keepAnchor -> existing.nativeChapterUrl
                        else -> record.anchor?.chapterUrl.orEmpty().takeIf { book.readAt > 0 }
                    },
                    nativeTextHash = if (keepAnchor) existing.nativeTextHash
                        else record.anchor?.textHash?.takeIf { book.readAt > 0 },
                    updatedAt = book.updatedAt, groupName = book.groupName, hidden = book.hidden,
                    deleted = book.deleted, removedFromShelf = book.removedFromShelf,
                    inShelf = !book.deleted && !book.removedFromShelf,
                ).clearDeletedProgress()
                if (updated != existing) bookDao.upsert(updated)
            }
            changedRules.forEach { bookDao.invalidateTocForSource(it) }
            invalidate.forEach { chapterDao.deleteByBook(it) }
            true
        }
        if (applied) {
            invalidate.forEach { cache.clear(it) }
            deletedCovers.forEach { bookRepo.deleteCustomCover(it) }
        }
        return applied
    }

    suspend fun officialQuota(): Result<WebDavQuota?> = try {
        val config = prefs.config.first()
        check(config.isOfficialConnected) { "请先连接官方同步" }
        Result.success(clientFor(config, OfficialWebDav.resolveDavUrl(config.url)).quota())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun clientFor(config: WebDavConfig, url: String): WebDavClient {
        check(config.isConfigured) { "尚未配置 WebDAV" }
        if (localNetwork.isBlocked(url)) throw LocalNetworkPermissionMissing()
        val certificate = config.trustedCertificate.takeIf { config.provider == WebDavProvider.CUSTOM }
        return WebDavClient(url, config.username, config.password, http, certificate)
    }

    /** 远端备份的版本标记；读不到（服务器不支持 HEAD、网络抖一下）就是 null，调用方当「动过」处理 */
    private suspend fun remoteVersion(client: WebDavClient): String? =
        try {
            client.version(BACKUP)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

}

private fun BookSourceEntity.toBackupSource() = BackupSource(
    id = id, name = name, enabled = enabled, json = json, updatedAt = updatedAt,
    sortOrder = sortOrder, groupName = groupName, deleted = deleted,
)

internal fun BookEntity.toBackupBook() = BackupBook(
    id = id, type = type, title = title, author = author, intro = intro,
    coverUrl = coverPath?.takeIf { type == BookType.NET },
    localFileHash = localFileHash?.takeIf { type != BookType.NET },
    sourceId = sourceId, bookUrl = bookUrl, tocUrl = tocUrl, totalChapters = totalChapters,
    readChapterIndex = readChapterIndex, readCharOffset = readCharOffset, readAt = readAt,
    pendingChapterTitle = pendingChapterTitle.takeIf { type == BookType.NET },
    addedAt = addedAt, updatedAt = updatedAt, groupName = groupName, hidden = hidden,
    deleted = deleted, removedFromShelf = removedFromShelf,
)
