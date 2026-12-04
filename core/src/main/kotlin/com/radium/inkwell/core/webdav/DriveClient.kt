package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.util.awaitResponse
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Google 授权层面的失败：没登录、令牌失效，或需要用户在界面上重新确认授权。
 * 与网络/服务端错误分开，是因为处理方式不同 —— 前者要把人带回设置页重新登录，
 * 后者稍后重试即可。[needsInteraction] 为真表示后台静默路径无解，只能等用户去设置页。
 */
class DriveAuthException(message: String, val needsInteraction: Boolean = false) : IOException(message)

/**
 * Google Drive 传输：与 [WebDavClient] 同契约（见 [BackupTransport]），备份文件放 appDataFolder。
 *
 * appDataFolder 是应用专属空间：只有本应用能读写，用户在 Drive 网页端和其他应用里都看不到 ——
 * 备份是机器合并的产物不是用户文档，看不见正好防误删、防改名。drive.file 范围即可覆盖。
 *
 * 这里只认 [tokenProvider] 给的访问令牌，不碰 GMS：授权（Google Authorization API）在 app 侧
 * 的 GoogleDriveAuth 里。令牌可能被服务端提前作废（改密码、撤销授权），所以每次请求被 401
 * 都会以 forceRefresh = true 再要一次新令牌重试一遍；还要不到、或授权需要用户交互，
 * 抛 [DriveAuthException] 交给上层。
 *
 * 条件写对应：下载时取这一次响应自己的 ETag（拿不到再补一次元数据读），
 * 更新时带 If-Match，对面已抢先写入回 412 —— 抛 [WebDavClient.WebDavException]（412）
 * 是为了对上 [BackupSync] 现成的「重读 → 再合并 → 重试」，不是借用错了异常类型。
 */
class DriveClient(
    http: OkHttpClient,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> String?,
) : BackupTransport {

    /** 与 WebDavClient 同一组超时：不设 callTimeout（整份备份慢网上传要时间），逐段读写必须有限 */
    private val http: OkHttpClient = http.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(15))
        .readTimeout(java.time.Duration.ofSeconds(30))
        .writeTimeout(java.time.Duration.ofSeconds(30))
        .build()

    override suspend fun getSnapshot(path: String, limit: Int?): WebDavClient.Snapshot? {
        val file = findFile(fileName(path)) ?: return null
        if (limit != null && file.size != null && file.size > limit) {
            throw IOException("远端文件超过允许的大小")
        }
        val url = "$FILES_URL/${file.id}?alt=media"
        return execute { token ->
            Request.Builder().url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept-Encoding", "identity")
                .get().build()
        }.use { response ->
            // 列出与下载之间文件被删掉：当作不存在，下一次条件写会按「新建」走
            if (response.code == 404) return null
            if (!response.isSuccessful) throw httpError(response)
            val bytes = withContext(Dispatchers.IO) {
                val body = response.body
                if (limit == null) {
                    body.bytes()
                } else {
                    body.source().let { source ->
                        if (body.contentLength() > limit || source.request(limit.toLong() + 1)) {
                            throw IOException("远端文件超过允许的大小")
                        }
                        source.readByteArray()
                    }
                }
            }
            // 版本标记优先取这一次下载响应自己的 ETag —— 与 WebDavClient 同一条规矩：
            // 版本必须和正文同一次读取，不能拿另一次读到的版本给这份正文作担保。
            // 下载响应没给才补一次元数据读；中间若有别的设备刚写完，拿到的就是新版本，
            // 随后的条件写会 412 并重读合并，不会盖掉对方。
            val etag = response.header(ETAG) ?: metadata(file.id)?.etag
            WebDavClient.Snapshot(bytes, etag)
        }
    }

    override suspend fun putConditional(path: String, bytes: ByteArray, etag: String?): String? {
        val name = fileName(path)
        if (etag == null) {
            // 与 WebDAV 的 If-None-Match: * 同语义：已存在同名文件就是冲突，交给 BackupSync 重读。
            // Drive 按名建文件没有原子「不存在才建」，先查一遍再建，缝隙里撞上也只是多一份同名文件，
            // 读的时候取最近改的那份（见 findFile 的排序），下一轮同步会收敛回一份语义。
            if (findFile(name) != null) {
                throw WebDavClient.WebDavException(412, "Google Drive 上已存在备份文件")
            }
            return create(name, bytes)
        }
        val file = findFile(name)
            ?: throw WebDavClient.WebDavException(412, "Google Drive 上的备份已被删除或替换")
        val url = "$UPLOAD_URL/${file.id}?uploadType=media"
        return execute { token ->
            Request.Builder().url(url)
                .header("Authorization", "Bearer $token")
                .header("If-Match", etag)
                .patch(bytes.toRequestBody(GZIP))
                .build()
        }.use { response ->
            if (response.code == 412) {
                throw WebDavClient.WebDavException(412, "Google Drive 上的备份已被其他设备更新")
            }
            if (!response.isSuccessful) throw httpError(response)
            response.header(ETAG)
        }
    }

    /**
     * 远端备份的版本标记；文件不存在或读不到就是 null，调用方当「动过」处理（与 WebDAV 的 version 同规矩）。
     * 用元数据读，不下正文。
     */
    suspend fun version(path: String): String? {
        val file = findFile(fileName(path)) ?: return null
        val etag = metadata(file.id)?.etag
        // 与 BackupSync 的 Result.remoteVersion、WebDavClient.version 同一口径：
        // 有 ETag 就 "etag:<etag>"，调用方直接比相等；没有才退回 version+modifiedTime 拼的标记
        return etag?.let { "etag:$it" } ?: file.version?.let { "v:$it:${file.modifiedTime.orEmpty()}" }
    }

    /** 当前令牌对应账号的邮箱（设置页展示与退出时定账号用）；读不到返回 null */
    suspend fun aboutEmail(): String? {
        val url = "$API_ROOT/about?fields=user(emailAddress,displayName)"
        return execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        }.use { response ->
            if (!response.isSuccessful) throw httpError(response)
            val text = withContext(Dispatchers.IO) { response.body.string() }
            json.decodeFromString<AboutResponse>(text).user?.emailAddress?.takeIf { it.isNotBlank() }
        }
    }

    private suspend fun create(name: String, bytes: ByteArray): String? {
        val metadataJson = """{"name":${json.encodeToString(name)},"parents":["appDataFolder"]}"""
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(
                MultipartBody.Part.create(
                    mapOf("Content-Type" to "application/json; charset=UTF-8").toHeaders(),
                    metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType()),
                )
            )
            .addPart(
                MultipartBody.Part.create(
                    mapOf("Content-Type" to "application/gzip").toHeaders(),
                    bytes.toRequestBody(GZIP),
                )
            )
            .build()
        val url = "$UPLOAD_URL?uploadType=multipart"
        return execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").post(body).build()
        }.use { response ->
            if (!response.isSuccessful) throw httpError(response)
            response.header(ETAG)
        }
    }

    private data class RemoteFile(
        val id: String,
        val version: String?,
        val modifiedTime: String?,
        val size: Long?,
        val etag: String? = null,
    )

    /** appDataFolder 里按名找文件；同名多份时取最近改的那份（见 [putConditional] 的说明） */
    private suspend fun findFile(name: String): RemoteFile? {
        val url = FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("spaces", "appDataFolder")
            .addQueryParameter("q", "name = '${name.replace("'", "\\'")}' and trashed = false")
            .addQueryParameter("fields", "files(id,name,version,modifiedTime,size)")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("pageSize", "10")
            .build()
        return execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        }.use { response ->
            if (!response.isSuccessful) throw httpError(response)
            val text = withContext(Dispatchers.IO) { response.body.string() }
            json.decodeFromString<FileListResponse>(text).files.firstOrNull()?.let {
                RemoteFile(it.id, it.version, it.modifiedTime, it.size?.toLongOrNull())
            }
        }
    }

    /** 单个文件的元数据 + 这次响应自己的 ETag（响应头，不在 v3 的资源字段里） */
    private suspend fun metadata(id: String): RemoteFile? {
        val url = "$FILES_URL/$id?fields=id,name,version,modifiedTime,size"
        return execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        }.use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw httpError(response)
            val text = withContext(Dispatchers.IO) { response.body.string() }
            val entry = json.decodeFromString<FileEntry>(text)
            RemoteFile(entry.id, entry.version, entry.modifiedTime, entry.size?.toLongOrNull(), response.header(ETAG))
        }
    }

    /**
     * 带令牌执行一次请求；401 时换新令牌重试一遍（令牌被提前作废是常态，不是错误）。
     * 调用方负责 use 掉返回的 Response。
     */
    private suspend fun execute(build: (String) -> Request): Response {
        var token = tokenProvider(false)
            ?: throw DriveAuthException("尚未登录 Google 账号", needsInteraction = true)
        var response = http.newCall(build(token)).awaitResponse()
        if (response.code != 401) return response
        response.close()
        token = tokenProvider(true)
            ?: throw DriveAuthException("Google 登录已失效，请重新登录", needsInteraction = true)
        response = http.newCall(build(token)).awaitResponse()
        if (response.code == 401) {
            response.close()
            throw DriveAuthException("Google 登录已失效，请重新登录", needsInteraction = true)
        }
        return response
    }

    /**
     * 把 Google 的拒绝原因原样带出来：只报状态码就是让用户猜 —— 同样是 403，
     * API 没启用、权限不足、配额超限、应用未获授权的处理方式完全不同。
     * 响应体读不到或不是标准错误体时退回不带细节的文案。
     */
    private fun httpError(response: Response): IOException {
        val code = response.code
        val detail = runCatching {
            val err = json.decodeFromString<GoogleErrorResponse>(response.body.string()).error
            val reason = err?.errors?.firstOrNull()?.reason?.takeIf { it.isNotBlank() }
            val message = err?.message?.takeIf { it.isNotBlank() }?.take(160)
            listOfNotNull(reason, message).joinToString("：").takeIf { it.isNotBlank() }
        }.getOrNull()
        val suffix = detail?.let { "（$it）" }.orEmpty()
        return when (code) {
            403 -> IOException("Google Drive 拒绝访问（HTTP 403）$suffix")
            404 -> IOException("在 Google Drive 里找不到备份文件（HTTP 404）$suffix")
            429, 503 -> IOException("Google 服务正忙（HTTP $code），稍后再试$suffix")
            in 500..599 -> IOException("Google 服务出错了（HTTP $code），稍后再试$suffix")
            else -> IOException("Google Drive 请求失败（HTTP $code）$suffix")
        }
    }

    /** path 在 WebDAV 那边是「目录/文件名」；Drive 这边只有文件名（appDataFolder 里没有子目录） */
    private fun fileName(path: String): String = path.substringAfterLast('/').ifEmpty { path }

    @Serializable
    private data class FileListResponse(val files: List<FileEntry> = emptyList())

    @Serializable
    private data class FileEntry(
        val id: String,
        val name: String = "",
        val version: String? = null,
        val modifiedTime: String? = null,
        /** Drive 的 int64 在 JSON 里是字符串 */
        val size: String? = null,
    )

    @Serializable
    private data class GoogleErrorResponse(val error: GoogleError? = null)

    @Serializable
    private data class GoogleError(
        val message: String? = null,
        val errors: List<GoogleErrorDetail> = emptyList(),
    )

    @Serializable
    private data class GoogleErrorDetail(val reason: String? = null, val message: String? = null)

    @Serializable
    private data class AboutResponse(val user: UserEntry? = null)

    @Serializable
    private data class UserEntry(val emailAddress: String? = null, val displayName: String? = null)

    private companion object {
        const val API_ROOT = "https://www.googleapis.com/drive/v3"
        const val FILES_URL = "$API_ROOT/files"
        const val UPLOAD_URL = "https://upload.googleapis.com/upload/drive/v3/files"
        const val ETAG = "ETag"
        val GZIP = "application/gzip".toMediaType()
        val json = Json { ignoreUnknownKeys = true }
    }
}
