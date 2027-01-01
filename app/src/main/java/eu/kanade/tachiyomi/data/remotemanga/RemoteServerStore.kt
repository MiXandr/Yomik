package eu.kanade.tachiyomi.data.remotemanga

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * 一台电脑（YACReader 服务器）的配置。
 *
 * - [lan] / [tailscale] 均为 `host:port`（不含协议与 /v2 前缀，由 App 自动拼接
 *   `http://<host>:<port>/v2`），用户无需理解 /v2。
 * - [credential]：F-01 的**真正认证凭据**（共享密钥）。`x-request-id` 只是会话标识，
 *   客户端可自行生成，不具备任何认证能力；只有这个密钥能证明"请求来自已授权设备"。
 */
@Serializable
data class RemoteServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val lan: String = "",
    val tailscale: String = "",
    /**
     * 最近一次连接成功的端点（`host:port`），进程重启后优先尝试，
     * 避免每次冷启动都先探测已失效的端点。
     */
    val lastGoodEndpoint: String = "",
    /**
     * 访问该服务器所需的凭据（F-01）。
     *
     * 默认未配置 —— 旧配置反序列化后自然为 [RemoteCredential.NONE]，
     * 因此升级不会打断已保存的服务器；但未配置凭据时客户端**不会**发起破坏性操作
     * （见 [RemoteAuthorizationGuard]）。
     */
    val credential: RemoteCredential = RemoteCredential.NONE,
    /**
     * P0-3: connect over TLS (`https://`) instead of cleartext (`http://`).
     *
     * The YACReader `/v2` API is HTTP-only by default, so this stays `false` for existing servers —
     * flipping the default would break every current user. It can be enabled once the server is put
     * behind a TLS terminator (reverse proxy, Caddy, stunnel, …); see
     * `agent/YOMIK-HIGH-RISK-FIX-REPORT.md` for the exact requirements.
     */
    val https: Boolean = false,
    /**
     * P0-3: the user explicitly accepted that the bearer token travels **unencrypted**.
     *
     * A hidden comic library is privacy-sensitive and the token also authorises deleting files on
     * the server, so destructive operations are refused over cleartext unless this is `true`. The
     * default is `false`, and old configs decode to `false`: the protection must be opted out of,
     * never inherited by accident.
     */
    val allowPlaintextDeletion: Boolean = false,
    /**
     * F05: explicit consent to send the access token over cleartext HTTP for reads, page loads
     * and progress sync as well as deletes. Old default configs decode to false; a previously
     * enabled [allowPlaintextDeletion] also counts as consent because its warning stated that
     * the access token travels unencrypted.
     */
    val allowPlaintextToken: Boolean = false,
) {
    /** 是否配置了至少一个可连接地址。 */
    fun hasEndpoint(): Boolean = lan.isNotBlank() || tailscale.isNotBlank()

    fun endpointList(): List<String> = listOfNotNull(
        lan.takeIf {
            it.isNotBlank()
        },
        tailscale.takeIf { it.isNotBlank() },
    )

    /** Whether this server may send its configured bearer token over cleartext HTTP. */
    val allowsPlaintextCredential: Boolean
        get() = allowPlaintextToken || allowPlaintextDeletion

    /** A saved token + HTTP config that needs an explicit choice before any token is sent. */
    val needsPlaintextCredentialConsent: Boolean
        get() = credential.isConfigured && !https && !allowsPlaintextCredential
}

/**
 * 电脑漫画服务器配置持久化（SharedPreferences + JSON 列表，支持多台服务器）。
 * 键使用 `__APP_STATE_` 前缀，与项目其他 App 内部状态一致（不参与用户偏好备份导出）。
 */
class RemoteServerStore(context: Context) {

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** 服务器列表版本号（进程级）：保存/删除后自增，UI 收集它刷新列表。 */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun getAll(): List<RemoteServerConfig> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<RemoteServerConfig>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun get(id: String): RemoteServerConfig? = getAll().firstOrNull { it.id == id }

    fun save(server: RemoteServerConfig) {
        val list = getAll().toMutableList()
        val idx = list.indexOfFirst { it.id == server.id }
        if (idx >= 0) list[idx] = server else list.add(server)
        prefs.edit().putString(KEY_SERVERS, json.encodeToString<List<RemoteServerConfig>>(list)).apply()
        _version.value += 1
    }

    fun delete(id: String) {
        val list = getAll().filterNot { it.id == id }
        prefs.edit().putString(KEY_SERVERS, json.encodeToString<List<RemoteServerConfig>>(list)).apply()
        _version.value += 1
    }

    /**
     * 记录一次成功的连接并（可选）自动更新端口：
     * - [endpoint] 记为 lastGoodEndpoint（下次冷启动优先尝试）；
     * - 当 [discoveredPort] 非空（例如通过默认端口兜底发现的新端口）时，
     *   把 lan/tailscale 中相同主机名的端点端口一并更新为该端口（保留主机，服务器对所有
     *   接口监听同一端口），实现"端口变化后手机端自动跟随"的边界内自动化。
     * 调用方必须先用书库 UUID 指纹确认目标服务器身份（防误连其他服务）。
     */
    fun markGood(serverId: String, endpoint: String, discoveredPort: String?) {
        val server = get(serverId) ?: return
        val updated = if (discoveredPort.isNullOrBlank()) {
            server.copy(lastGoodEndpoint = endpoint)
        } else {
            server.copy(
                lastGoodEndpoint = endpoint,
                lan = if (server.lan.isNotBlank()) replacePort(server.lan, discoveredPort) else server.lan,
                tailscale = if (server.tailscale.isNotBlank()) {
                    replacePort(
                        server.tailscale,
                        discoveredPort,
                    )
                } else {
                    server.tailscale
                },
            )
        }
        save(updated)
    }

    private companion object {
        const val FILE_NAME = "remote_manga_servers"
        const val KEY_SERVERS = "__APP_STATE_remote_servers"
    }
}

/** 把 `host:port` 的端口替换为新端口（保留主机部分；对 `host` 无端口形式直接拼端口）。 */
internal fun replacePort(endpoint: String, newPort: String): String {
    if (endpoint.isBlank() || newPort.isBlank()) return endpoint
    val idx = endpoint.lastIndexOf(':')
    val host = if (idx > 0) endpoint.substring(0, idx) else endpoint
    return "$host:$newPort"
}
