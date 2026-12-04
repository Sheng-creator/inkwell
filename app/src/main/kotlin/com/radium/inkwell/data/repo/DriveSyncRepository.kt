package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.BackupMerger
import com.radium.inkwell.core.webdav.BackupPayload
import com.radium.inkwell.core.webdav.BackupSync
import com.radium.inkwell.core.webdav.DriveAuthException
import com.radium.inkwell.core.webdav.DriveClient
import com.radium.inkwell.data.net.GoogleDriveAuth
import com.radium.inkwell.data.prefs.DrivePrefs
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import kotlin.time.TimeSource

/**
 * Google Drive 同步：与 WebDavRepository 的 Legacy 通道同构 —— 同一份载荷组装/写回
 * （[LegacyBackupStore]）、同一套合并（[BackupSync]），只换传输（[DriveClient]）与账号（[GoogleDriveAuth]）。
 *
 * 远端只有一个文件：appDataFolder 里的 inkwell-drive-backup.json.gz，用户看不见、删不掉。
 * Drive 通道没有 WebDAV 的「官方/自备」之分，也没有原生来源通道（Native 只在 WebDAV 那边）。
 */
class DriveSyncRepository(
    private val prefs: DrivePrefs,
    private val auth: GoogleDriveAuth,
    private val backupStore: LegacyBackupStore,
    /** 共用应用的 HTTP 客户端（DriveClient 在它上面派生自己的超时），与 WebDavRepository 同理 */
    private val http: OkHttpClient,
) {
    private companion object {
        const val FILE_NAME = "inkwell-drive-backup.json.gz"
        const val UP_TO_DATE = "已是最新"
    }

    /** 同一时刻只跑一次：入口有冷启动、退后台、设置页手点三个，理由同 WebDavRepository.syncMutex */
    private val syncMutex = Mutex()

    /**
     * 双向同步：读远端 → 字段级 LWW 合并 → 写回本地 → 条件写回 Drive。
     *
     * @param auto 自动同步（冷启动、退到后台）。两边都没动过就整次跳过；授权需要用户交互时
     *   静默失败（不记失败原因 —— 记了用户也处理不了，只会在设置页看到一句没头没脑的报错；
     *   真正的出口是设置页的重新登录）。手点的「立即同步」照常完整走一遍并如实报失败。
     */
    suspend fun sync(auto: Boolean = false): Result<String> {
        val started = TimeSource.Monotonic.markNow()
        var outcome = "cancelled"
        var errorCategory: String? = null
        try {
            val message = withContext(Dispatchers.IO) {
                syncMutex.withLock { syncLocked(auto) }
            }
            outcome = if (message == UP_TO_DATE) "up_to_date" else "ok"
            return Result.success(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome = "failed"
            errorCategory = syncErrorCategory(e)
            // 自动同步撞上「要用户去设置页点一下」：静默跳过，不落失败记录（见 sync 的注释）
            if (!(auto && e is DriveAuthException && e.needsInteraction)) {
                runCatching { prefs.markSyncFailed(describeDriveError(e), System.currentTimeMillis()) }
            }
            return Result.failure(e)
        } finally {
            UsageLog.event(
                "drive.sync.result", "trigger" to if (auto) "auto" else "manual", "outcome" to outcome,
                "duration_ms" to started.elapsedNow().inWholeMilliseconds, "error_category" to errorCategory,
            )
        }
    }

    private suspend fun syncLocked(auto: Boolean): String {
        val config = prefs.config.first()
        check(config.isConnected) { "尚未登录 Google 账号" }
        val client = DriveClient(http, auth::accessToken)
        // 版本标记连同账号一起记：换了账号，旧标记不能被当成「远端没变」（与 WebDAV 同规矩）
        val account = "drive\u0000" + config.email + "\u0000"

        // 两边都没动过就整次跳过（与 WebDAV 的自动同步同理）：本地变更标记没变，
        // 且远端版本（元数据读，不下正文）与上次同步记下的一致。任何一样拿不准都当动过。
        if (auto) {
            val mark = prefs.syncMark()
            if (mark.remote != null && backupStore.localChangeAt() == mark.localStamp) {
                val remoteNow = try {
                    client.version(FILE_NAME)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (remoteNow != null && account + remoteNow == mark.remote) {
                    prefs.markSynced(System.currentTimeMillis())
                    return UP_TO_DATE
                }
            }
        }

        var localStamp = 0L
        var applied = 0
        val local: suspend () -> BackupPayload = {
            // 每次冲突重试都重新拍快照；先记修改标记，期间落库的新修改留给下次同步
            localStamp = backupStore.localChangeAt()
            backupStore.buildLocalPayload()
        }
        val apply: suspend (BackupMerger.MergeResult) -> Unit = { merged -> applied += backupStore.applyToLocal(merged) }
        val result = BackupSync(client, backupStore::validateLegacyBackup).run(FILE_NAME, local, apply)
        prefs.markSynced(System.currentTimeMillis())
        prefs.saveSyncMark(localStamp, result.remoteVersion?.let { account + it })
        return if (applied > 0) "同步完成，合并了 $applied 项远端更新" else "同步完成"
    }

    /** 登录刚拿到令牌、还没存账号时，用它读账号邮箱（设置页登录流程专用） */
    suspend fun fetchAccountEmail(accessToken: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = DriveClient(http) { accessToken }
            client.aboutEmail()?.takeIf { it.isNotBlank() }
                ?: throw java.io.IOException("没能读到 Google 账号邮箱，请检查网络后重试")
        }
    }
}

/**
 * Drive 同步失败原因的用户话术。授权类错误（[DriveAuthException]）自带中文说明，先认它；
 * 其余（Drive 的 HTTP 错误、网络问题）回落到与 WebDAV 共用的 [describeSyncError]。
 */
internal fun describeDriveError(e: Throwable): String {
    var cur: Throwable? = e
    var depth = 0
    while (cur != null && depth < 5) {
        if (cur is DriveAuthException) return cur.message ?: "Google 登录已失效，请重新登录"
        cur = cur.cause?.takeIf { it !== cur }
        depth++
    }
    return describeSyncError(e)
}
