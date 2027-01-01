package eu.kanade.tachiyomi.data.remotemanga

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit

/**
 * 电脑漫画网络连接管理器 —— 多端点自动探测与切换。
 *
 * 探测顺序（[orderedEndpoints]）：
 * 1. 上次成功端点 [RemoteServerConfig.lastGoodEndpoint]（进程冷启动后优先尝试，避免先探测已失效端点）；
 * 2. LAN、Tailscale（保留 LAN 优先语义；Tailscale 活跃且 LAN 刚探测过时按冷却跳过避免抖动）；
 * 3. YACReader 文档默认端口 8080 兜底（仅当已配置端点全部失败时才会走到；单一已知默认端口，非端口扫描）。
 *
 * 规则：
 *  - 当前可用端点粘性复用（不每个请求重新探测）；
 *  - 探测超时短（连接 1.5s + 读取 2.5s），全部不可用快速进入 OFFLINE；
 *  - 端点失败原因记录到 [lastProbeFailures] 供 UI 诊断。
 */
class RemoteConnectionManager {

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(1_500, TimeUnit.MILLISECONDS)
        .readTimeout(2_500, TimeUnit.MILLISECONDS)
        .callTimeout(4_000, TimeUnit.MILLISECONDS)
        .build()

    /** 全端点探测互斥：防止多屏/重入触发并发全探测（探测中有 suspend，不能用 synchronized）。 */
    private val probeLock = Mutex()

    /** 当前活跃端点（`host:port`），进程内粘性保存。 */
    @Volatile
    var activeEndpoint: String? = null
        private set

    /** 当前连接状态。 */
    @Volatile
    var state: RemoteConnectionState = RemoteConnectionState.OFFLINE
        private set

    @Volatile
    private var lastLanProbeAt = 0L

    /**
     * 最近一次全端点探测失败的原因快照，供 UI 诊断展示
     * （区分"端口不对/服务器未启动"与"网络不通/防火墙"等）。连接成功后清空。
     */
    @Volatile
    var lastProbeFailures: List<ProbeFailure> = emptyList()
        private set

    /**
     * 确保可用端点。成功返回 [EndpointResult.Ok]（含选中端点与新发现端口，
     * 供调用方做身份校验后自动更新配置）；全部失败返回 [EndpointResult.Offline]。
     */
    suspend fun ensureEndpoint(server: RemoteServerConfig): EndpointResult {
        val lan = server.lan.takeIf { it.isNotBlank() }
        val ts = server.tailscale.takeIf { it.isNotBlank() }
        val lastGood = server.lastGoodEndpoint.takeIf { it.isNotBlank() }
        if (lan == null && ts == null && lastGood == null) {
            state = RemoteConnectionState.OFFLINE
            return EndpointResult.Offline
        }

        val now = System.currentTimeMillis()
        lastProbeFailures = emptyList()

        // 粘性快路径：当前活跃端点仍合法 → 直接复用（不 probe、不重排、不产生额外 HTTP 往返）。
        activeEndpoint?.let { current ->
            if (current == lan || current == ts || current == lastGood) {
                // 处于 Tailscale 时周期性（cooldown 之外）重探 LAN，成功即自动切回；失败保持 Tailscale 不抖动。
                if (state == RemoteConnectionState.TAILSCALE && lan != null &&
                    now - lastLanProbeAt >= LAN_RECHECK_COOLDOWN_MS
                ) {
                    lastLanProbeAt = now
                    if (probe(lan, server)) {
                        activeEndpoint = lan
                        state = RemoteConnectionState.LAN
                        return EndpointResult.Ok(baseUrl(lan, server), lan, null)
                    }
                }
                return EndpointResult.Ok(baseUrl(current, server), current, null)
            }
        }

        // 完整探测。冷却只在"仍持有可用端点"时生效：一旦端点已失效（activeEndpoint==null），
        // 立即重探 LAN，避免 Tailscale 死亡后长达 60s 无法回切。
        // 用 Mutex 串行化全探测：多屏/重入/自动重试并发时只有一个全探测在执行，
        // 避免对同一批端点（可能指向同一台电脑）产生并发轰炸。
        return probeLock.withLock {
            // 持锁后复查粘性快路径：若等待期间另一并发调用已成功选好端点，直接复用不再探测。
            activeEndpoint?.let { current ->
                if (current == lan || current == ts || current == lastGood) {
                    return@withLock EndpointResult.Ok(baseUrl(current, server), current, null)
                }
            }
            val lanInCooldown =
                activeEndpoint != null && state == RemoteConnectionState.TAILSCALE &&
                    now - lastLanProbeAt < LAN_RECHECK_COOLDOWN_MS
            state = RemoteConnectionState.CONNECTING
            for (endpoint in orderedEndpoints(server, defaultPort = YACR_DEFAULT_PORT)) {
                if (endpoint == lan && lanInCooldown) continue
                // 记录 LAN 探测时间点（无论成败）：LAN 宕机后 cooldown 依然生效，
                // 否则 lastLanProbeAt 永远停留在"上次成功"。
                if (endpoint == lan) lastLanProbeAt = now
                if (probe(endpoint, server)) {
                    activeEndpoint = endpoint
                    state = if (endpoint == lan) RemoteConnectionState.LAN else RemoteConnectionState.TAILSCALE
                    val discovered = if (isDefaultPortFallback(endpoint, server)) portOf(endpoint) else null
                    return@withLock EndpointResult.Ok(baseUrl(endpoint, server), endpoint, discovered)
                }
            }

            activeEndpoint = null
            state = RemoteConnectionState.OFFLINE
            EndpointResult.Offline
        }
    }

    /** 当前端点请求失败（网络层/HTTP 错误）时标记失效，下次 [ensureEndpoint] 重新选端点。 */
    fun markFailed() {
        activeEndpoint = null
    }

    /** 手动测试单个端点（配置页「测试连接」用）：GET /v2/version，短超时。 */
    suspend fun testEndpoint(hostPort: String, server: RemoteServerConfig? = null): Boolean {
        if (hostPort.isBlank()) return false
        return probe(hostPort, server)
    }

    /**
     * P0-3: base URL for [endpoint], honouring the per-server TLS setting.
     *
     * The YACReader `/v2` API is HTTP-only by default, so this still defaults to cleartext — but the
     * scheme is now a property of the server configuration rather than hardcoded, which is what makes
     * a TLS-terminated deployment possible at all.
     */
    fun baseUrl(endpoint: String, server: RemoteServerConfig? = null): String {
        val scheme = if (server?.https == true) "https" else "http"
        return "$scheme://$endpoint"
    }

    private suspend fun probe(endpoint: String, server: RemoteServerConfig? = null): Boolean {
        val credential = server?.credential
        if (server != null && credential != null && credential.isConfigured && !RemoteAuthorizationGuard.canSendCredential(
                credential = credential,
                secureTransport = server.https,
                allowInsecureTransport = server.allowsPlaintextCredential,
            )
        ) {
            recordFailure(endpoint, "insecure-token")
            logcat(LogPriority.WARN) {
                "Remote: refusing probe with bearer token over cleartext HTTP (server=${server.id})"
            }
            return false
        }
        // URL 构造也可能抛异常（如用户输入被输入法转成全角字符的非法 host）：
        // 必须放进 try，否则测试连接/浏览会直接崩溃而不是给出失败原因。
        val request = try {
            val builder = Request.Builder().url("${baseUrl(endpoint, server)}/v2/version").get()
            // 令牌启用后 /v2/version 同样需要认证：探测与真实请求必须携带同一份凭据，
            // 否则会出现"配置了正确令牌却始终连接失败/测试连接失败"的假离线。
            credential?.let {
                RemoteAuthorizationGuard.authorizationHeader(
                    credential = it,
                    baseUrl = baseUrl(endpoint, server),
                    allowInsecureTransport = server?.allowsPlaintextCredential == true,
                )?.let { header -> builder.header(RemoteCredential.HEADER_AUTHORIZATION, header) }
            }
            builder.build()
        } catch (e: Exception) {
            recordFailure(endpoint, probeFailureReason(e))
            logcat(LogPriority.ERROR, e) { "Remote: probe ${SensitiveLog.endpoint(endpoint)} invalid url" }
            return false
        }
        // 探测可能被 Compose 主线程调用（LaunchedEffect）；网络读取必须在 IO 调度器执行，
        // 否则调试版触发 StrictMode NetworkOnMainThreadException（详见 YacReaderApi 同类修复）。
        return withContext(Dispatchers.IO) {
            try {
                probeClient.newCall(request).await().use { resp ->
                    val ok = resp.code in 200..299
                    if (!ok) {
                        recordFailure(endpoint, "http:${resp.code}")
                        logcat(LogPriority.WARN) { "Remote: probe ${SensitiveLog.endpoint(endpoint)} -> ${resp.code}" }
                    }
                    ok
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordFailure(endpoint, probeFailureReason(e))
                logcat(LogPriority.ERROR, e) { "Remote: probe ${SensitiveLog.endpoint(endpoint)} failed" }
                false
            }
        }
    }

    private fun recordFailure(endpoint: String, reason: String) {
        lastProbeFailures = lastProbeFailures + ProbeFailure(endpoint, reason)
    }

    /** 判断端点是否为"默认端口兜底"候选（不属于已配置端点且端口为默认端口）。 */
    private fun isDefaultPortFallback(endpoint: String, server: RemoteServerConfig): Boolean {
        val configured = setOfNotNull(
            server.lan.takeIf { it.isNotBlank() },
            server.tailscale.takeIf { it.isNotBlank() },
            server.lastGoodEndpoint.takeIf { it.isNotBlank() },
        )
        if (endpoint in configured) return false
        return portOf(endpoint) == YACR_DEFAULT_PORT.toString()
    }

    private companion object {
        /** Tailscale 活跃时重新探测 LAN 的最小间隔（避免频繁抖动）。 */
        const val LAN_RECHECK_COOLDOWN_MS = 60_000L
    }
}

/** 端点选择结果。 */
sealed interface EndpointResult {
    /** 连接成功。[discoveredPort] 非空表示这是通过默认端口兜底发现的新端口（调用方可据此自动更新配置）。 */
    data class Ok(val baseUrl: String, val endpoint: String, val discoveredPort: String?) : EndpointResult

    /** 全部候选端点均不可用。 */
    data object Offline : EndpointResult
}

/**
 * 候选端点排序（纯函数，可单测）：上次成功端点 → LAN → Tailscale → 各主机的默认端口 8080 兜底。
 * 已配置端点全部失败时，兜底候选才会被探测（循环内前面的成功即返回）。
 */
internal fun orderedEndpoints(server: RemoteServerConfig, defaultPort: Int): List<String> {
    val result = mutableListOf<String>()
    fun addUnique(e: String) {
        if (e.isNotBlank() && e !in result) result.add(e)
    }
    addUnique(server.lastGoodEndpoint)
    addUnique(server.lan)
    addUnique(server.tailscale)
    // 默认端口兜底：单一文档化默认端口（8080），非端口扫描。
    // 注意：此处不能用名为 add 的局部函数（会遮蔽 buildSet 的 MutableSet.add）。
    val hosts = buildSet<String> {
        listOf(server.lastGoodEndpoint, server.lan, server.tailscale).forEach { e ->
            if (e.isNotBlank()) add(hostOf(e))
        }
    }
    hosts.forEach { h -> addUnique("$h:$defaultPort") }
    return result
}

/** 提取 `host:port` 的主机部分（对无端口形式原样返回）。 */
internal fun hostOf(endpoint: String): String = endpoint.substringBeforeLast(':').ifBlank { endpoint }

/** 提取 `host:port` 的端口部分。 */
internal fun portOf(endpoint: String): String = endpoint.substringAfterLast(':').ifBlank { endpoint }

/** 单个端点的探测失败记录（供 UI 诊断）。[reason] 取值见 [probeFailureReason]。 */
data class ProbeFailure(val endpoint: String, val reason: String)

/** 将探测异常归类为稳定的原因标记，供 UI 展示与日志区分。 */
internal fun probeFailureReason(e: Exception): String {
    // OkHttp 常把底层异常包装成 IOException("Failed to connect to ...")，必须解开 cause 链判断，
    // 否则"端口无监听被拒绝"会被误报成笼统的"网络错误"（离线诊断把服务问题引向网络排查）。
    val cause = e.cause
    return when {
        e is java.net.ConnectException ||
            (e is java.io.IOException && cause is java.net.ConnectException) -> {
            // ConnectException 可能是"端口无监听被拒绝"也可能是"网络不可达/被防火墙丢弃"
            // （Android 报 Network is unreachable / No route to host）——两者成因完全不同，
            // 必须分开呈现，否则离线诊断会把网络隔离误报成端口问题。
            val msg = "${e.message.orEmpty()} ${cause?.message.orEmpty()}"
            when {
                msg.contains("unreachable", ignoreCase = true) ||
                    msg.contains("route to host", ignoreCase = true) -> "unreachable"
                else -> "refused"
            }
        }
        e is java.net.SocketTimeoutException -> "timeout"
        e is java.net.UnknownHostException ||
            (e is java.io.IOException && cause is java.net.UnknownHostException) -> "dns"
        // 非法 host（输入法转全角/格式错误等）在 OkHttp URL 构造阶段即抛 IllegalArgumentException。
        e is IllegalArgumentException -> "invalid"
        else -> "io"
    }
}

/** YACReader 文档默认端口（listener 未配置/被占用回退到随机端口之外的标准端口）。 */
internal const val YACR_DEFAULT_PORT = 8080

/**
 * 自动重试间隔（毫秒）：网络类瞬时失败（拒绝/超时/不可达/DNS）快速退避；
 * 配置/协议类（地址格式 invalid、服务端明确返回 HTTP 错误）放慢，避免对同一无效请求高频轰炸。
 * [attempt] 从 0 开始（第一次失败后的等待间隔）。
 */
internal fun retryIntervalMs(attempt: Int, failures: List<ProbeFailure>): Long {
    val configLike = failures.any { it.reason == "invalid" || it.reason.startsWith("http:") }
    val base = if (configLike) 15_000L else 1_000L
    // 1s,2s,4s,8s,16s → 上限 20s / 15s,30s,60s → 上限 60s
    val capped = base shl minOf(attempt, 5)
    return minOf(capped, if (configLike) 60_000L else 20_000L)
}

enum class RemoteConnectionState {
    /** 正在探测端点（首个或重试中的全端点探测进行中）。 */
    CONNECTING,
    LAN,
    TAILSCALE,
    OFFLINE,
}
