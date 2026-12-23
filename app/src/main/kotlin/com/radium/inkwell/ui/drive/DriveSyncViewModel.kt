package com.radium.inkwell.ui.drive

import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.webdav.DriveAuthException
import com.radium.inkwell.data.net.GoogleDriveAuth
import com.radium.inkwell.data.prefs.DrivePrefs
import com.radium.inkwell.data.repo.DriveSyncRepository
import com.radium.inkwell.data.repo.describeDriveError
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DriveSyncUiState(
    /** 配置读到了没有。没读到先空着，别先画一遍「未登录」再跳成已登录 */
    val loaded: Boolean = false,
    val email: String = "",
    val autoSync: Boolean = true,
    val syncing: Boolean = false,
    val signingIn: Boolean = false,
    val lastSyncAt: Long = 0,
    /** 最近一次失败（比 [lastSyncAt] 新才显示），见 DriveConfig.lastSyncError */
    val lastSyncError: String = "",
    val lastSyncErrorAt: Long = 0,
    /** 首次授权要用户在系统框里确认：意图攒在这里，页面 LaunchedEffect 拉起、拉完消费掉 */
    val consentIntent: PendingIntent? = null,
    val confirmSignOut: Boolean = false,
    /** 这台设备有没有可用的 Google Play 服务；没有时整个功能不可用，页面明说 */
    val playServicesAvailable: Boolean = true,
) {
    val connected: Boolean get() = email.isNotBlank()
    val busy: Boolean get() = syncing || signingIn
}

class DriveSyncViewModel(
    private val prefs: DrivePrefs,
    private val repo: DriveSyncRepository,
    private val auth: GoogleDriveAuth,
) : ViewModel() {

    private val _state = MutableStateFlow(DriveSyncUiState())
    val state: StateFlow<DriveSyncUiState> = _state.asStateFlow()

    val messages = MessageBus()

    init {
        viewModelScope.launch {
            val c = prefs.config.first()
            _state.value = DriveSyncUiState(
                loaded = true,
                email = c.email,
                autoSync = c.autoSync,
                lastSyncAt = c.lastSyncAt,
                lastSyncError = c.lastSyncError,
                lastSyncErrorAt = c.lastSyncErrorAt,
                playServicesAvailable = auth.isPlayServicesAvailable,
            )
        }
    }

    fun signIn() {
        if (_state.value.busy) return
        UsageLog.event("ui.click", "action" to "drive.sign_in")
        _state.update { it.copy(signingIn = true) }
        viewModelScope.launch {
            try {
                when (val start = auth.beginSignIn()) {
                    is GoogleDriveAuth.SignInStart.Authorized -> finishSignIn(start.accessToken)
                    is GoogleDriveAuth.SignInStart.NeedsConsent ->
                        // signingIn 保持 true：流程还没完，结果从 onConsentResult 回来
                        _state.update { it.copy(consentIntent = start.pendingIntent) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(signingIn = false) }
                messages.emit(describeDriveError(e))
            }
        }
    }

    /** 页面把确认框拉起来之后消费掉，避免重组时重复拉起 */
    fun consumeConsent() = _state.update { it.copy(consentIntent = null) }

    fun onConsentResult(data: Intent?) {
        if (data == null) {
            _state.update { it.copy(signingIn = false) }
            messages.emit("已取消登录")
            return
        }
        viewModelScope.launch {
            try {
                finishSignIn(auth.completeSignIn(data))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(signingIn = false) }
                messages.emit(describeDriveError(e))
            }
        }
    }

    /** 令牌到手：读出账号邮箱存下来，第一件事就是同步一次 —— 登录完还要再点一下同步没有道理 */
    private suspend fun finishSignIn(accessToken: String) {
        val email = repo.fetchAccountEmail(accessToken).getOrElse {
            _state.update { s -> s.copy(signingIn = false) }
            messages.emit("登录没完成：" + describeDriveError(it))
            return
        }
        prefs.saveAccount(email)
        _state.update { it.copy(signingIn = false, email = email) }
        messages.emit("已登录 Google 账号")
        syncNow()
    }

    fun askSignOut() = _state.update { it.copy(confirmSignOut = true) }
    fun dismissSignOut() = _state.update { it.copy(confirmSignOut = false) }

    fun confirmSignOut() {
        UsageLog.event("ui.click", "action" to "drive.sign_out")
        val email = _state.value.email
        _state.update { it.copy(confirmSignOut = false) }
        viewModelScope.launch {
            auth.signOut(email)
            prefs.clearAccount()
            _state.update {
                it.copy(email = "", lastSyncAt = 0, lastSyncError = "", lastSyncErrorAt = 0)
            }
            messages.emit("已退出 Google 账号")
        }
    }

    fun setAutoSync(on: Boolean) {
        _state.update { it.copy(autoSync = on) }
        viewModelScope.launch { prefs.setAutoSync(on) }
    }

    fun syncNow() {
        if (_state.value.busy) return
        UsageLog.event("ui.click", "action" to "drive.sync")
        viewModelScope.launch {
            _state.update { it.copy(syncing = true) }
            val result = repo.sync(auto = false)
            val c = prefs.config.first()
            _state.update {
                it.copy(
                    syncing = false,
                    lastSyncAt = c.lastSyncAt,
                    lastSyncError = c.lastSyncError,
                    lastSyncErrorAt = c.lastSyncErrorAt,
                )
            }
            val error = result.exceptionOrNull()
            when {
                error == null -> messages.emit(result.getOrDefault("同步完成"))
                error is DriveAuthException && error.needsInteraction ->
                    messages.emit("Google 登录已失效，请退出后重新登录")
                else -> messages.emit("同步失败：" + describeDriveError(error))
            }
        }
    }
}
