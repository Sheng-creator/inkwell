package com.radium.inkwell.data.prefs

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.driveDataStore by preferencesDataStore(
    name = "google_drive",
    // 与 webdav 同理：设置流是启动就收集的，文件损坏时退回默认值，别让应用每次启动都崩
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class DriveConfig(
    /** 已登录的 Google 账号邮箱；空 = 未登录。登录的凭据（令牌）不落盘，见 GoogleDriveAuth */
    val email: String = "",
    val lastSyncAt: Long = 0,
    /** 最近一次同步失败的原因与时间（自动同步也记）。比 [lastSyncAt] 新才算「现在是坏的」 */
    val lastSyncError: String = "",
    val lastSyncErrorAt: Long = 0,
    /** 自动同步：冷启动 + 退到后台时静默同步 */
    val autoSync: Boolean = true,
) {
    val isConnected: Boolean get() = email.isNotBlank()
}

/**
 * Google Drive 同步的本机记录。只存账号邮箱与同步状态 —— 访问令牌不落盘：
 * 每次同步前用 Authorization API 现取（已同意过的账号静默返回），失效就重新授权，
 * 没有「长期令牌躺在磁盘上」这回事，也就不用加密与迁移。
 */
class DrivePrefs(private val context: Context) {

    private object Keys {
        val EMAIL = stringPreferencesKey("email")
        val LAST_SYNC = longPreferencesKey("last_sync")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
        val LAST_SYNC_ERROR_AT = longPreferencesKey("last_sync_error_at")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync")
        val SYNC_LOCAL_STAMP = longPreferencesKey("sync_local_stamp")
        val REMOTE_VERSION = stringPreferencesKey("remote_version")
    }

    val config: Flow<DriveConfig> = context.driveDataStore.data.map { p ->
        DriveConfig(
            email = p[Keys.EMAIL] ?: "",
            lastSyncAt = p[Keys.LAST_SYNC] ?: 0,
            lastSyncError = p[Keys.LAST_SYNC_ERROR] ?: "",
            lastSyncErrorAt = p[Keys.LAST_SYNC_ERROR_AT] ?: 0,
            autoSync = p[Keys.AUTO_SYNC] ?: true,
        )
    }

    suspend fun saveAccount(email: String) {
        context.driveDataStore.edit { it[Keys.EMAIL] = email.trim() }
    }

    /** 退出登录：账号、上次同步与同步标记一起清 —— 换个账号登录时旧标记不能被当成「远端没变」 */
    suspend fun clearAccount() {
        context.driveDataStore.edit { p ->
            p.remove(Keys.EMAIL)
            p.remove(Keys.LAST_SYNC)
            p.remove(Keys.LAST_SYNC_ERROR)
            p.remove(Keys.LAST_SYNC_ERROR_AT)
            p.remove(Keys.SYNC_LOCAL_STAMP)
            p.remove(Keys.REMOTE_VERSION)
        }
    }

    suspend fun setAutoSync(on: Boolean) {
        context.driveDataStore.edit { it[Keys.AUTO_SYNC] = on }
    }

    suspend fun markSynced(at: Long) {
        context.driveDataStore.edit {
            it[Keys.LAST_SYNC] = at
            it.remove(Keys.LAST_SYNC_ERROR)
            it.remove(Keys.LAST_SYNC_ERROR_AT)
        }
    }

    suspend fun markSyncFailed(reason: String, at: Long) {
        context.driveDataStore.edit {
            it[Keys.LAST_SYNC_ERROR] = reason
            it[Keys.LAST_SYNC_ERROR_AT] = at
        }
    }

    /**
     * 上次完整同步之后两边各自停在哪（与 WebDavPrefs.SyncMark 同构）：
     * 拍本地快照时本地的「最新修改时间」与远端备份当时的版本（连同账号一起记）。
     * 自动同步据此判断两边都没动过、整次跳过，见 DriveSyncRepository。
     */
    data class SyncMark(val localStamp: Long, val remote: String?)

    suspend fun syncMark(): SyncMark {
        val p = context.driveDataStore.data.first()
        return SyncMark(p[Keys.SYNC_LOCAL_STAMP] ?: -1L, p[Keys.REMOTE_VERSION])
    }

    /** [remote] 为 null（Drive 不给版本标记）就清掉旧的：下次照常完整同步 */
    suspend fun saveSyncMark(localStamp: Long, remote: String?) {
        context.driveDataStore.edit {
            it[Keys.SYNC_LOCAL_STAMP] = localStamp
            if (remote != null) it[Keys.REMOTE_VERSION] = remote else it.remove(Keys.REMOTE_VERSION)
        }
    }
}
