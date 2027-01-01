package eu.kanade.tachiyomi.data.remotemanga

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import java.util.UUID

/**
 * YACReader HTTP REST API /v2 client (protocol 2.2, confirmed from server source).
 *
 * Conventions (from YACReaderLibrary/server source):
 * - All /v2 requests carry the `x-request-id` header (client session token; the server keeps a
 *   per-token session). /v2/libraries, /v2/version and /v2/sync do not require a session.
 * - GET /v2/library/<libId>/comic/<comicId>/remote opens a comic (text/plain, containing
 *   library/libraryId/previousComic/previousComicHash/nextComic/nextComicHash).
 * - GET /v2/library/<libId>/comic/<comicId>/page/<n>/remote returns page JPEG bytes
 *   (412 = still unpacking, retry later).
 * - GET /v2/library/<libId>/cover/<file> returns the cover JPEG.
 * - POST /v2/sync reports reading progress (lines `u\t<libraryUuid>\t<comicId>\t<hash>\t<page>...`).
 *
 * ## F-01：认证与"会话标识"是两件不同的事
 *
 * `x-request-id` 是**客户端自己生成的** UUID，服务端只把它当会话（"这次连接正在看哪本漫画"），
 * 它证明不了任何身份 —— 任何主机都能编一个。真正的凭据是用户配置的共享密钥，
 * 通过 `Authorization: Bearer <token>`（[RemoteCredential]）提交。
 *
 * 每个方法都接受一个 [RemoteCredential] 参数（默认 [RemoteCredential.NONE]），
 * 由调用方从 `RemoteServerConfig` 取来传入。这样：
 *  - 调用点无法"忘记"传凭据（编译器会要求，或显式取默认值 = 未配置）；
 *  - 未配置凭据时**读**仍然可用（不打断只浏览的旧用户），但**破坏性操作**被
 *    [RemoteAuthorizationGuard] 前置拒绝，请求根本不会发出。
 *
 * All calls use [eu.kanade.tachiyomi.network.await] (non-blocking, cancellable on coroutine
 * cancellation) instead of blocking `execute()`, so leaving a screen cancels in-flight requests.
 * Network-level (IO) failures trigger [onNetworkError], letting [RemoteConnectionManager]
 * mark the current endpoint failed and re-select on the next request.
 *
 * **401/403 不触发 [onNetworkError]**：端点本身是好的，是凭据不对；把端点标记失效会让
 * 应用去尝试其他端点（同样会被拒），把"凭据错误"误诊成"网络问题"。
 */
class YacReaderApi(
    private val client: OkHttpClient,
    private val onNetworkError: () -> Unit = {},
) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 给请求加上 [`Authorization`]（配置了凭据时）与 `x-request-id`（会话标识）。
     *
     * 只此一处构造认证头，避免某个新端点漏掉认证。
     */
    private fun Request.Builder.authorized(
        baseUrl: String,
        credential: RemoteCredential,
        sessionToken: String?,
        allowInsecureCredential: Boolean,
    ): Request.Builder {
        if (sessionToken != null) {
            header(YacReaderApiSession.HEADER_REQUEST_ID, sessionToken)
        }
        RemoteAuthorizationGuard.authorizationHeader(
            credential = credential,
            baseUrl = baseUrl,
            allowInsecureTransport = allowInsecureCredential,
        )?.let { header(RemoteCredential.HEADER_AUTHORIZATION, it) }
        return this
    }

    /**
     * Queries the server's libraries. Returns `null` on failure (HTTP error / IO / decode failure)
     * to distinguish "could not reach the server" from "the server has no libraries" (empty list).
     */
    suspend fun getLibraries(
        baseUrl: String,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ): List<RemoteLibrary>? {
        val request = Request.Builder()
            .url("$baseUrl/v2/libraries")
            .authorized(baseUrl, credential, null, allowInsecureCredential)
            .get()
            .build()
        // 网络 I/O 必须在 IO 调度器执行：本方法可能被 Compose LaunchedEffect（主线程）直接调用，
        // 若在主线程做阻塞 socket 读取，调试版会抛 NetworkOnMainThreadException（文件夹页曾因此
        // 显示"该文件夹为空"），发布版则阻塞主线程导致卡顿/ANR。
        return withContext(Dispatchers.IO) {
            val body = try {
                client.newCall(request).await().use { resp ->
                    if (!resp.isSuccessful) {
                        logcat(LogPriority.WARN) { "Remote: GET /v2/libraries ${resp.code}" }
                        // F-01：401/403 = 凭据问题，**不能**标记端点失效（端点完全正常，
                        // 换端点只会同样被拒，还会把"配置错了密钥"误诊成"网络不通"）。
                        if (resp.code == 401 || resp.code == 403) {
                            logcat(LogPriority.ERROR) {
                                "Remote: server rejected the credential (${resp.code}); " +
                                    "reconfigure the access token for this server"
                            }
                            return@use null
                        }
                        // HTTP 错误同样标记端点失效：探测可能被一个"错误但能应答的服务"蒙混过
                        // （例如旧端口上恰好有别的 HTTP 服务返回 200），不能让端点被永久粘住。
                        onNetworkError()
                        return@use null
                    }
                    resp.body?.string()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Remote: GET /v2/libraries failed" }
                onNetworkError()
                return@withContext null
            }
            body?.let { runCatching { json.decodeFromString<List<RemoteLibrary>>(it) }.getOrNull() }
        }
    }

    /**
     * 查询服务器当前是否正在扫描/更新书库（GET /v2/libraries/update/status → {"running":bool}）。
     *
     * 服务端扫描中间态下，folder content 会因为 `comic INNER JOIN comic_info` 丢项而返回**部分或空**结果，
     * 且对合法库**永不返回 4xx**——客户端无法从 200 [] 区分"真空"与"扫描中"。
     * 调用方应在得到该信号后：扫描中只 upsert 不删除（保留本地漫画行与阅读进度），
     * 避免把瞬态部分结果当最终态而清空缓存（"概率性没有漫画"+进度清零的协议层根因）。
     */
    suspend fun isLibraryUpdating(
        baseUrl: String,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ): Boolean {
        val request = Request.Builder()
            .url("$baseUrl/v2/libraries/update/status")
            .authorized(baseUrl, credential, null, allowInsecureCredential)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(request).await().use { resp ->
                    if (!resp.isSuccessful) {
                        false
                    } else {
                        runCatching {
                            json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                                .get("running")?.jsonPrimitive?.booleanOrNull ?: false
                        }.getOrDefault(false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 探测失败（服务器不支持/网络抖动）：按"不限制删除"的安全默认处理（false）。
                logcat(LogPriority.WARN) { "Remote: update/status query failed" }
                false
            }
        }
    }

    /**
     * 拉取文件夹内容（子文件夹 + 漫画）。**失败（非 200 / 解码失败）返回 null**，
     * 与"文件夹真空"（返回空列表）严格区分——调用方必须区分两者：
     * 把失败当成空列表会触发 `NOT IN` 增量删除，瞬态网络失败就会清空本地文件夹索引
     * （阅读进度/已读角标全丢）。
     */
    suspend fun getFolderContent(
        baseUrl: String,
        libraryId: Int,
        folderId: Int,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ): List<RemoteItem>? {
        val request = Request.Builder()
            .url("$baseUrl/v2/library/$libraryId/folder/$folderId/content")
            .authorized(baseUrl, credential, null, allowInsecureCredential)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            val body = try {
                client.newCall(request).await().use { resp ->
                    if (!resp.isSuccessful) {
                        logcat(LogPriority.WARN) { "Remote: folder content ${resp.code}" }
                        // F-01：凭据问题不标记端点失效（同 getLibraries）。
                        if (resp.code == 401 || resp.code == 403) {
                            logcat(LogPriority.ERROR) {
                                "Remote: folder content rejected the credential (${resp.code})"
                            }
                            return@use null
                        }
                        // 同 getLibraries：HTTP 错误也标记端点失效，避免错误端点被粘住。
                        onNetworkError()
                        return@use null
                    }
                    resp.body?.string()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Remote: folder content failed" }
                onNetworkError()
                return@withContext null
            }
            body?.let { runCatching { json.decodeFromString<List<RemoteItem>>(it) }.getOrNull() }
        }
    }

    /**
     * Opens a comic for remote reading (needs the session header).
     * Returns [OpenComicResult] with the neighboring comic ids when the server responds 200.
     *
     * [token] 会话 token：默认使用进程级 [YacReaderApiSession.requestId]（兼容旧调用方）；
     * 阅读器按漫画传入 [YacReaderApiSession.comicToken]，使每本漫画拥有独立服务端会话，
     * 避免 Reader 预加载相邻章节（另一本 comic）时顶掉当前漫画的会话。
     */
    suspend fun openComic(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        token: String = YacReaderApiSession.requestId,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ): OpenComicResult {
        val request = Request.Builder()
            .url("$baseUrl/v2/library/$libraryId/comic/$comicId/remote")
            .authorized(baseUrl, credential, token, allowInsecureCredential)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            try {
                client.newCall(request).await().use { resp ->
                    if (resp.code != 200) {
                        // 诊断：openComic 是"特定文件夹打不开"的第一分叉点。
                        // 404 表示漫画/目录在电脑端不可打开（路径、权限、库 id 漂移都可能落在这一档），
                        // 与连接层失败必须能区分，否则一律被当成"服务器离线"。
                        logcat(LogPriority.WARN) {
                            RemoteLoadDiagnostic(
                                stage = RemoteLoadStage.OPEN_COMIC,
                                endpoint = baseUrl,
                                libraryId = libraryId,
                                comicId = comicId,
                                httpStatus = resp.code,
                                elapsedMs = System.currentTimeMillis() - startedAt,
                                detail = classifyHttpStatus(resp.code),
                            ).toLogLine()
                        }
                        return@use OpenComicResult(ok = false, httpStatus = resp.code)
                    }
                    val text = resp.body?.string().orEmpty()
                    OpenComicResult(
                        ok = true,
                        libraryId = parseField(text, "libraryId")?.toLongOrNull(),
                        numPages = parseField(text, "numpages")?.toLongOrNull(),
                        previousComic = parseField(text, "previousComic")?.toLongOrNull(),
                        nextComic = parseField(text, "nextComic")?.toLongOrNull(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) {
                    RemoteLoadDiagnostic(
                        stage = RemoteLoadStage.OPEN_COMIC,
                        endpoint = baseUrl,
                        libraryId = libraryId,
                        comicId = comicId,
                        elapsedMs = System.currentTimeMillis() - startedAt,
                        detail = "io:${e::class.simpleName}",
                    ).toLogLine()
                }
                onNetworkError()
                OpenComicResult(ok = false)
            }
        }
    }

    /**
     * Fetches raw page bytes (remote reading) with **可区分结果语义**：
     * 200 → [RemotePageResult.Success]；412 → [RemotePageResult.Loading]（服务端解压中，稍后重试）；
     * 424 → [RemotePageResult.NoSession]（token 会话不存在，需重新 openComic）；
     * 404 → [RemotePageResult.NotFound]（漫画/页在服务器已失效）；其它非 200/连接层失败 → [RemotePageResult.Failed]。
     * 调用方（RemotePageLoader）按语义分流，不再把 412/404/424 一律当作可重试的 null。
     *
     * **所有取页请求都会先经过 [RemotePageRequestGate]**（进程级并发闸门，上限 3）：
     * 电脑端单页解压有 IO 锁，并发过高只会让服务端排队、客户端变慢。
     * 闸门放在这一层（而不是某个预取入口）才能保证可见页、预取、邻章预载、
     * 手动重试共用同一组配额，并顺带做同页去重。
     *
     * @param priority 当前可见页用 [RemotePageRequestGate.Priority.VISIBLE]，预取用 `PREFETCH`。
     */
    suspend fun getPageBytes(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        page: Int,
        token: String = YacReaderApiSession.requestId,
        priority: RemotePageRequestGate.Priority = RemotePageRequestGate.Priority.VISIBLE,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ): RemotePageResult {
        val request = Request.Builder()
            .url("$baseUrl/v2/library/$libraryId/comic/$comicId/page/$page/remote")
            .authorized(baseUrl, credential, token, allowInsecureCredential)
            .get()
            .build()
        // 去重键必须包含服务端会话身份：同一 comicId 在不同库/不同会话下是不同资源。
        val comicKey = "$libraryId/$comicId"
        return RemotePageRequestGateHolder.current().fetch(comicKey, page, priority) {
            executeGetPageBytes(baseUrl, libraryId, comicId, page, request)
        }
    }

    /** 真正的取页网络调用（由 [getPageBytes] 在并发配额内调用）。 */
    private suspend fun executeGetPageBytes(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        page: Int,
        request: Request,
    ): RemotePageResult {
        return withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            fun diag(status: Int?, bytes: Int, format: RemoteImageFormat, detail: String?): String =
                RemoteLoadDiagnostic(
                    stage = RemoteLoadStage.FETCH_PAGE,
                    endpoint = baseUrl,
                    libraryId = libraryId,
                    comicId = comicId,
                    page = page,
                    httpStatus = status,
                    byteCount = bytes,
                    format = format,
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    detail = detail,
                ).toLogLine()

            try {
                client.newCall(request).await().use { resp ->
                    when (resp.code) {
                        200 -> {
                            val bytes = resp.body?.bytes() ?: ByteArray(0)
                            // 诊断：状态码 + 实际字节数 + 嗅探到的格式 + 非图片归类。
                            // 这是把"200 但不是图片"与"正常图片"区分开的唯一可靠依据。
                            val format = sniffImageFormat(bytes)
                            logcat(LogPriority.DEBUG) {
                                diag(200, bytes.size, format, classifyNonImagePayload(bytes))
                            }
                            RemotePageResult.Success(bytes)
                        }
                        412 -> {
                            logcat(LogPriority.DEBUG) {
                                diag(412, 0, RemoteImageFormat.UNKNOWN, classifyHttpStatus(412))
                            }
                            RemotePageResult.Loading
                        }
                        424 -> {
                            logcat(LogPriority.WARN) {
                                diag(424, 0, RemoteImageFormat.UNKNOWN, classifyHttpStatus(424))
                            }
                            RemotePageResult.NoSession
                        }
                        404 -> {
                            logcat(LogPriority.WARN) {
                                diag(404, 0, RemoteImageFormat.UNKNOWN, classifyHttpStatus(404))
                            }
                            RemotePageResult.NotFound
                        }
                        else -> {
                            logcat(LogPriority.WARN) {
                                diag(resp.code, 0, RemoteImageFormat.UNKNOWN, classifyHttpStatus(resp.code))
                            }
                            RemotePageResult.Failed
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 连接层异常：只记录脱敏端点与异常类型，不记录 message（可能含完整 URL/路径/账户）。
                logcat(LogPriority.ERROR) { diag(null, 0, RemoteImageFormat.UNKNOWN, "io:${e::class.simpleName}") }
                onNetworkError()
                RemotePageResult.Failed
            }
        }
    }

    /**
     * 删除单个漫画文件（电脑磁盘真实文件，移入回收站/删除）+ 移除服务端索引行。
     * 返回按 HTTP 状态码分类的结果；**400/404/412 属服务端明确语义，不触发端点失效
     *（不调用 [onNetworkError]）**——只有连接层异常才标记端点失效。
     *
     * ## 授权由服务器决定；本地只负责不泄露凭据
     *
     * - 未配置令牌：请求不带 `Authorization` 发出，由服务器决定是否允许匿名删除。
     *   YACReader 未配置 `[access] token` 时明确允许；启用认证的服务器会返回 401/403，
     *   客户端映射为 [RemoteDeleteResult.Unauthorized]。旧实现在本地直接拒绝，会把匿名
     *   服务器上本来允许的删除误报成"未授权"。
     * - 已配置令牌：令牌不能经明文 HTTP 传输，除非用户为该服务器显式接受风险，
     *   否则本地返回 [RemoteDeleteResult.InsecureTransport] 且不发送请求。
     */
    suspend fun deleteComic(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureTransport: Boolean = false,
    ): RemoteDeleteResult {
        // P0-3: 只有真的会携带令牌时才需要传输层授权；匿名请求没有可泄露的密钥，
        // 直接交给服务器按其访问控制判定。
        if (!RemoteAuthorizationGuard.canPerformDestructiveOperation(
                credential = credential,
                secureTransport = RemoteAuthorizationGuard.isSecureTransport(baseUrl),
                allowInsecureTransport = allowInsecureTransport,
            )
        ) {
            logcat(LogPriority.WARN) {
                "Remote: refusing DELETE comic/$comicId — cleartext transport not acknowledged (P0-3)"
            }
            return RemoteDeleteResult.InsecureTransport
        }
        val request = Request.Builder()
            .url("$baseUrl/v2/library/$libraryId/comic/$comicId")
            .authorized(baseUrl, credential, YacReaderApiSession.requestId, allowInsecureTransport)
            .delete()
            .build()
        return executeDelete(request)
    }

    /**
     * 递归删除整个文件夹及其全部内容（电脑磁盘真实文件）+ FK 级联移除索引子树。
     * 授权语义同 [deleteComic]：匿名请求由服务器判定，携带令牌时不允许明文泄露。
     */
    suspend fun deleteFolder(
        baseUrl: String,
        libraryId: Int,
        folderId: Int,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureTransport: Boolean = false,
    ): RemoteDeleteResult {
        if (!RemoteAuthorizationGuard.canPerformDestructiveOperation(
                credential = credential,
                secureTransport = RemoteAuthorizationGuard.isSecureTransport(baseUrl),
                allowInsecureTransport = allowInsecureTransport,
            )
        ) {
            logcat(LogPriority.WARN) {
                "Remote: refusing DELETE folder/$folderId — cleartext transport not acknowledged (P0-3)"
            }
            return RemoteDeleteResult.InsecureTransport
        }
        val request = Request.Builder()
            .url("$baseUrl/v2/library/$libraryId/folder/$folderId")
            .authorized(baseUrl, credential, YacReaderApiSession.requestId, allowInsecureTransport)
            .delete()
            .build()
        return executeDelete(request)
    }

    private suspend fun executeDelete(request: Request): RemoteDeleteResult = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).await().use { resp ->
                val result = mapDeleteStatusCode(resp.code)
                if (result == RemoteDeleteResult.Failed) {
                    logcat(LogPriority.WARN) {
                        "Remote: DELETE ${SensitiveLog.url(request.url.toString())} -> ${resp.code}"
                    }
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Remote: DELETE failed" }
            onNetworkError()
            RemoteDeleteResult.NetworkError
        }
    }

    /**
     * Writes this device's reading progress to the server (Android sync line format).
     *
     * The protocol name is `sync`, but this call does not read or return server progress.
     */
    suspend fun postSync(
        baseUrl: String,
        lines: List<String>,
        credential: RemoteCredential = RemoteCredential.NONE,
        allowInsecureCredential: Boolean = false,
    ) {
        if (lines.isEmpty()) return
        // 匿名服务器（服务器端未配置令牌）允许同步进度；配置了令牌的服务器由它自己
        // 返回 401/403。客户端不再仅因本地没有令牌就拒绝写操作。
        val body = lines.joinToString("\n").toRequestBody("text/plain; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("$baseUrl/v2/sync")
            .authorized(baseUrl, credential, YacReaderApiSession.requestId, allowInsecureCredential)
            .post(body)
            .build()
        withContext(Dispatchers.IO) {
            try {
                client.newCall(request).await().use { resp ->
                    if (!resp.isSuccessful) {
                        logcat(LogPriority.WARN) { "Remote: sync ${resp.code}" }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Remote: sync failed" }
                onNetworkError()
            }
        }
    }

    private fun parseField(text: String, key: String): String? {
        return text.lineSequence().firstOrNull { it.startsWith("$key:") }?.substringAfter(':')
    }
}

/** Session header name and the process-level session token for YACReader. */
object YacReaderApiSession {
    const val HEADER_REQUEST_ID = "x-request-id"
    val requestId: String by lazy { UUID.randomUUID().toString().replace("-", "") }

    /**
     * 每漫画会话 token（`requestId-comicId`）：服务端按 token 维护独立会话，
     * 各漫画的 openComic/getPageBytes 用各自的 token，互不顶替。
     * 其余请求（libraries/folder content/delete/sync）继续使用原 [requestId]。
     */
    fun comicToken(comicId: Int): String = "$requestId-$comicId"
}

@Serializable
data class RemoteLibrary(
    val id: Long = 0,
    val name: String = "",
    val uuid: String = "",
)

/** folder/content item: type = "folder" | "comic". */
@Serializable
data class RemoteItem(
    val type: String = "",
    val id: String = "",
    @SerialName("parent_id") val parentId: String = "",
    @SerialName("library_id") val libraryId: String = "",
    // folder
    @SerialName("folder_name") val folderName: String? = null,
    @SerialName("num_children") val numChildren: Int? = null,
    @SerialName("first_comic_hash") val firstComicHash: String? = null,
    // comic
    @SerialName("file_name") val fileName: String? = null,
    val hash: String? = null,
    @SerialName("current_page") val currentPage: Int? = null,
    @SerialName("num_pages") val numPages: Int? = null,
    val read: Boolean? = null,
    val title: String? = null,
) {
    val isFolder: Boolean get() = type == "folder"
    val remoteId: Int get() = id.toIntOrNull() ?: 0
}

/** Open-comic (remote) response parsed from the text/plain body. */
data class OpenComicResult(
    val ok: Boolean,
    val libraryId: Long? = null,
    val numPages: Long? = null,
    val previousComic: Long? = null,
    val nextComic: Long? = null,
    /**
     * HTTP 状态码（连接层失败为 null）。
     *
     * 用来区分三种"打不开"：`424` = 会话未知（服务端重启/过期，**应重开会话**）、
     * `404` = 漫画/目录在电脑端确实不存在、`null` = 根本连不上。
     * 之前三者都只表现为 `ok=false`，调用方只能一律报错。
     */
    val httpStatus: Int? = null,
)

/**
 * 远程取页的可区分结果（服务端状态码语义见 ANDROID_API_CONTRACT §2.4/§6）：
 * - [Success]：200，页字节（可能为空，调用方自行判空）；
 * - [Loading]：412，服务端仍在解压/加载该页，稍后重试；
 * - [NoSession]：424，token 会话不存在（服务端重启/会话超时被清），需重新 openComic；
 * - [NotFound]：404，漫画/页在服务器已失效（漫画被删、库 id 漂移、目录打开失败被 dismiss）；
 * - [Failed]：其它非 200 或连接层失败。
 */
sealed interface RemotePageResult {
    data class Success(val bytes: ByteArray) : RemotePageResult
    data object Loading : RemotePageResult
    data object NoSession : RemotePageResult
    data object NotFound : RemotePageResult
    data object Failed : RemotePageResult
}

/** 删除漫画/文件夹的结果（与服务端删除端点契约一一对应，见 agent/SPEC-REMOTE-DELETE）。 */
sealed interface RemoteDeleteResult {
    /** 200：删除成功（文件移入回收站/删除 + 索引行移除）。 */
    data object Success : RemoteDeleteResult

    /** 404：目标不存在（comic/folder 不在库内，或文件在磁盘上已不存在）。应以服务器状态刷新索引。 */
    data object NotFound : RemoteDeleteResult

    /** 400：服务器拒绝（库根删除/目标越出库范围）。 */
    data object Rejected : RemoteDeleteResult

    /** 412 及其它非 2xx：删除失败（文件占用/权限等）。 */
    data object Failed : RemoteDeleteResult

    /** 连接层异常：结果不确定，不得假定成功或失败；保持本地状态，重试/重新同步以服务器为准。 */
    data object NetworkError : RemoteDeleteResult

    /**
     * 401/403，或客户端未配置凭据（F-01）。
     *
     * 与 [Failed] 分开：这不是"删除失败"，而是"这次请求根本没有被授权"。
     * 服务端文件**肯定没有被动过**，UI 必须提示用户检查凭据，而不是提示"删除出错"。
     */
    data object Unauthorized : RemoteDeleteResult

    /**
     * P0-3: the delete was refused locally because the transport is **unencrypted**.
     *
     * Distinct from [Unauthorized] on purpose: the credential is fine, the problem is that sending it
     * over `http://` would hand an attacker a token that can delete server files. **No request was
     * sent**, so the server is untouched and the UI must offer the two real fixes — enable TLS, or
     * explicitly accept the risk for this server.
     */
    data object InsecureTransport : RemoteDeleteResult
}

/** 删除状态码 → 结果映射（纯函数，可单测）。 */
internal fun mapDeleteStatusCode(code: Int): RemoteDeleteResult = when (code) {
    200 -> RemoteDeleteResult.Success
    404 -> RemoteDeleteResult.NotFound
    400 -> RemoteDeleteResult.Rejected
    // F-01：401/403 明确区分成"未授权"，不能混进"失败"（用户提示与后续动作完全不同：
    // 前者要去检查凭据，后者只需重试）。
    401, 403 -> RemoteDeleteResult.Unauthorized
    else -> RemoteDeleteResult.Failed
}
