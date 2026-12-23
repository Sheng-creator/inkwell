package com.radium.inkwell.data.net

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.radium.inkwell.core.webdav.DriveAuthException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Google 授权（Authorization API）：申请 drive.file + drive.appdata 两个范围，拿访问令牌给 DriveClient 用。
 * appDataFolder 只认 drive.appdata（或完整 drive）：只给 drive.file 时查这个空间会回
 * 403 insufficientScopes —— 2026-12-04 真机实测的教训，两个范围缺一不可。
 *
 * 令牌只在内存里缓存（约一小时有效，缓存取得早 10 分钟作废），不落盘：
 * 进程重启后第一次同步重新 authorize，已同意过的账号静默返回新令牌，用户无感。
 * 首次同意（或授权被撤销后）authorize 只返回一个待确认的 [PendingIntent]，没有令牌 ——
 * 那只能由设置页拉起系统确认框（见 [beginSignIn]）；后台自动同步撞上这种情况抛
 * [DriveAuthException]（needsInteraction），调用方静默跳过，等用户去设置页重新登录。
 */
class GoogleDriveAuth(private val context: Context) {

    /** 设置页登录的起点：已同意过就直接拿到令牌；需要用户确认就把确认框交出去 */
    sealed interface SignInStart {
        data class Authorized(val accessToken: String) : SignInStart
        data class NeedsConsent(val pendingIntent: PendingIntent) : SignInStart
    }

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedTokenAt: Long = 0

    val isPlayServicesAvailable: Boolean
        get() = GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    private fun client() = Identity.getAuthorizationClient(context)

    private fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(SCOPES).build()

    /**
     * DriveClient 的令牌来源。[forceRefresh] = 上一份令牌被服务端拒了（401）：
     * 先让 GMS 把旧令牌清掉，再重新授权 —— 不清的话 authorize 可能把同一份坏令牌又递回来。
     */
    suspend fun accessToken(forceRefresh: Boolean): String? {
        if (!forceRefresh) {
            val token = cachedToken
            if (token != null && System.currentTimeMillis() - cachedTokenAt < TOKEN_TTL_MS) return token
        } else {
            cachedToken?.let { stale ->
                runCatching {
                    withContext(Dispatchers.IO) {
                        Tasks.await(client().clearToken(ClearTokenRequest.builder().setToken(stale).build()))
                    }
                }
            }
            cachedToken = null
        }
        val result = authorize()
        if (result.hasResolution()) {
            throw DriveAuthException("Google 登录已失效，请重新登录", needsInteraction = true)
        }
        val token = result.accessToken
            ?: throw DriveAuthException("Google 授权没有返回访问令牌，请重新登录", needsInteraction = true)
        cache(token)
        return token
    }

    /** 设置页点「登录」：能静默授权就直接完成，否则把待确认的意图交回页面拉起 */
    suspend fun beginSignIn(): SignInStart {
        val result = authorize()
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) return SignInStart.NeedsConsent(pending)
        val token = result.accessToken
            ?: throw DriveAuthException("Google 授权没有返回访问令牌，请重试")
        cache(token)
        return SignInStart.Authorized(token)
    }

    /** 用户在系统确认框里点了同意（或取消）之后，把结果 intent 换回令牌 */
    suspend fun completeSignIn(data: Intent): String {
        val result = try {
            client().getAuthorizationResultFromIntent(data)
        } catch (e: ApiException) {
            throw describeApiError(e)
        }
        val token = result.accessToken
            ?: throw DriveAuthException("Google 授权没有返回访问令牌，请重试")
        cache(token)
        return token
    }

    /**
     * 退出登录：撤销本应用对该账号的授权（下次登录要重新同意），并清本机令牌缓存。
     * 撤销失败不拦退出 —— 本机记录由 DrivePrefs.clearAccount 清，授权用户也能在 Google 账号页里撤。
     */
    suspend fun signOut(email: String) {
        cachedToken = null
        if (email.isBlank() || !isPlayServicesAvailable) return
        runCatching {
            withContext(Dispatchers.IO) {
                Tasks.await(
                    client().revokeAccess(
                        RevokeAccessRequest.builder()
                            .setAccount(Account(email, "com.google"))
                            .setScopes(SCOPES)
                            .build()
                    )
                )
            }
        }
    }

    private fun cache(token: String) {
        cachedToken = token
        cachedTokenAt = System.currentTimeMillis()
    }

    private suspend fun authorize(): AuthorizationResult {
        if (!isPlayServicesAvailable) {
            throw DriveAuthException("这台设备上没有可用的 Google Play 服务，无法使用 Google Drive 同步")
        }
        return try {
            // Tasks.await 是阻塞等待：放 IO 线程，别占着调用方的线程（同步在后台、登录在主线程发起）
            withContext(Dispatchers.IO) { Tasks.await(client().authorize(request())) }
        } catch (e: ExecutionException) {
            throw describeApiError(e.cause ?: e)
        }
    }

    private fun describeApiError(e: Throwable): DriveAuthException = when {
        e is ApiException && e.statusCode == CommonStatusCodes.CANCELED ->
            DriveAuthException("已取消登录")
        e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR ->
            DriveAuthException("网络不通，没能连上 Google，请检查网络后重试")
        e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR ->
            DriveAuthException("Google 登录配置有误（开发者错误），暂时无法登录")
        e is ApiException ->
            DriveAuthException("Google 登录失败（错误码 ${e.statusCode}），请稍后重试")
        else -> DriveAuthException(e.message?.takeIf { it.isNotBlank() } ?: "Google 登录失败，请稍后重试")
    }

    private companion object {
        /** drive.file 管本应用创建的文件，drive.appdata 是 appDataFolder 的门票；都碰不到用户的其他文件 */
        val SCOPES = listOf(
            Scope("https://www.googleapis.com/auth/drive.file"),
            Scope("https://www.googleapis.com/auth/drive.appdata"),
        )
        /** 令牌名义有效约一小时，缓存只用到 50 分钟，剩下的量留给慢网与时钟偏差 */
        const val TOKEN_TTL_MS = 50 * 60 * 1000L
    }
}
