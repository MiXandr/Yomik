package eu.kanade.tachiyomi.data.remotemanga

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 电脑漫画远程接口的**真正身份认证**（F-01，安全）。
 *
 * ## 缺陷回顾
 *
 * 原来的"认证"只有 `x-request-id` —— 一个由**客户端自己生成**的 UUID。服务端把它当作会话
 * 标识，任何能发出 HTTP 请求的主机都可以随便编一个值并获得完整访问：
 *
 *  - `GET /v2/libraries`、`GET /v2/library/.../content` 读整个漫画库；
 *  - `POST /v2/sync` 覆写阅读进度；
 *  - `DELETE /v2/library/<lib>/comic/<id>` **删除桌面端原始漫画文件**（不可恢复）。
 *
 * 客户端可自行生成的标识**不是凭据**：它证明不了"请求来自已授权的设备"，因为攻击者
 * 生成一个同样格式的值就能通过。
 *
 * ## 现在的模型
 *
 * 真正的凭据是**用户配置的共享密钥**（[RemoteCredential.token]），在电脑端设置一次、
 * 在手机端填写一次，通过 `Authorization: Bearer <token>` 提交：
 *
 *  - 服务端校验密钥 → 401/403 拒绝未授权请求；
 *  - 客户端在**每一次** `/v2` 请求上带该头（不只是写操作，读操作同样是隐私数据）；
 *  - `x-request-id` 继续保留，但**只作为服务端会话标识**，不再被当作任何形式的认证。
 *
 * ## 凭据的生成、存储、传输
 *
 * - **生成**：手机端可代为生成高熵随机串（[RemoteCredential.generate]），用户把它粘贴到
 *   电脑端；熵来自 `SecureRandom`，32 字节 → base64url 43 字符。
 * - **存储**：与服务器配置一起持久化（`RemoteServerStore`，SharedPreferences 私有文件，
 *   键带 `__APP_STATE_` 前缀 → 不参与备份导出，见 F-02 的白名单）。
 * - **传输**：走 `Authorization` 头而不是 URL 查询参数（URL 会进日志/浏览器历史/Referer）；
 *   日志一律脱敏（[redacted]），绝不打印凭据本身。
 */
@Serializable
data class RemoteCredential(
    /** 共享密钥（Bearer token）。空串 = 未配置。 */
    val token: String = "",
    /**
     * 凭据版本。服务端可据此实现轮换：
     *  - 服务端只接受 `>= minimumVersion` 的凭据；
     *  - 客户端在轮换后递增该值，旧凭据随即失效。
     */
    val version: Int = 1,
) {
    /** 是否已配置可用凭据。 */
    val isConfigured: Boolean get() = token.isNotBlank()

    /** 用于日志/诊断的脱敏描述（**绝不包含** token 本身）。 */
    fun redacted(): String =
        if (!isConfigured) {
            "RemoteCredential(not configured)"
        } else {
            "RemoteCredential(version=$version, token=***)"
        }

    companion object {
        /** 认证头名称（RFC 7235）。 */
        const val HEADER_AUTHORIZATION = "Authorization"

        /** Bearer 方案前缀（含一个空格）。 */
        const val BEARER_PREFIX = "Bearer "

        /** 未配置凭据（旧配置文件升级后的默认值）。 */
        val NONE = RemoteCredential()

        /** token 的熵（字节数）。32 字节 = 256 bit，远超暴力破解可行范围。 */
        const val TOKEN_BYTES = 32

        /** 最短可接受长度（防止用户填 "123" 这类形同虚设的密钥）。 */
        const val MIN_TOKEN_LENGTH = 16

        /**
         * 生成一个新的高熵共享密钥（base64url，无填充）。
         *
         * 用 `SecureRandom` 而不是 `Random`/时间戳：可预测的 token 等于没有认证。
         */
        fun generate(version: Int = 1): RemoteCredential {
            val bytes = ByteArray(TOKEN_BYTES)
            SecureRandom().nextBytes(bytes)
            return RemoteCredential(token = base64Url(bytes), version = version)
        }

        /**
         * 校验用户输入的 token 是否可用。
         *
         * @return null = 可用；否则返回拒绝原因（供 UI 提示）。
         */
        fun validate(token: String): String? {
            val t = token.trim()
            return when {
                t.isEmpty() -> "empty"
                t.length < MIN_TOKEN_LENGTH -> "too-short"
                // 明确拒绝"把 requestId 当密码"的老习惯：UUID 去横线后是 32 位十六进制，
                // 长度够但熵不足，且**本来就是公开的会话标识**，不能当凭据。
                looksLikeSessionId(t) -> "looks-like-session-id"
                else -> null
            }
        }

        /** 是否像客户端会话 ID（32 位十六进制 UUID）——这种值绝不能当凭据。 */
        fun looksLikeSessionId(value: String): Boolean =
            value.length == 32 && value.all { it in "0123456789abcdefABCDEF" }

        /**
         * base64url 编码（无填充）。
         *
         * 不引入额外依赖（`android.util.Base64` 在 JVM 单测里不可用），用最小实现。
         */
        fun base64Url(bytes: ByteArray): String {
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            val sb = StringBuilder((bytes.size * 4 + 2) / 3)
            var i = 0
            while (i + 2 < bytes.size) {
                val n = ((bytes[i].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                    (bytes[i + 2].toInt() and 0xFF)
                sb.append(table[(n ushr 18) and 0x3F])
                sb.append(table[(n ushr 12) and 0x3F])
                sb.append(table[(n ushr 6) and 0x3F])
                sb.append(table[n and 0x3F])
                i += 3
            }
            when (bytes.size - i) {
                1 -> {
                    val n = (bytes[i].toInt() and 0xFF) shl 16
                    sb.append(table[(n ushr 18) and 0x3F])
                    sb.append(table[(n ushr 12) and 0x3F])
                }
                2 -> {
                    val n = ((bytes[i].toInt() and 0xFF) shl 16) or
                        ((bytes[i + 1].toInt() and 0xFF) shl 8)
                    sb.append(table[(n ushr 18) and 0x3F])
                    sb.append(table[(n ushr 12) and 0x3F])
                    sb.append(table[(n ushr 6) and 0x3F])
                }
            }
            return sb.toString()
        }

        /** 常量时间比较，避免通过响应时间逐字节猜测 token。 */
        fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

/**
 * 远程接口的授权失败（401/403）。
 *
 * 与"网络错误"必须区分：
 *  - 网络错误 → 端点可能失效，切端点重试有意义；
 *  - 授权失败 → 端点完全正常，是**凭据**不对，切端点没有意义，必须让用户重新配置。
 */
class RemoteUnauthorizedException(
    message: String,
    val httpStatus: Int = 401,
) : Exception(message)

/**
 * 破坏性操作的客户端侧保护。
 *
 * ## 授权由服务器决定，不要用"手机上没有令牌"推断"服务器拒绝"
 *
 * YACReader 服务器允许未配置 `[access] token` 的匿名模式。此时任何不带头部的
 * `DELETE` 都会由服务器按它自己的访问控制处理；旧客户端在本地把"未配置令牌"
 * 直接判成 [RemoteDeleteResult.Unauthorized] 并不发请求，于是匿名服务器上
 * 本来合法的删除被误报成权限不足。
 *
 * 现在的规则：
 *  - 未配置令牌：不带 `Authorization` 直接发请求，由服务器决定（匿名服务器允许，
 *    启用令牌的服务器返回 401/403，本地映射为 Unauthorized）；
 *  - 已配置令牌：令牌绝不能以明文 HTTP 发送，除非用户为该服务器显式接受风险；
 *    否则在本地以 [RemoteDeleteResult.InsecureTransport] 拒绝（请求不发出）。
 *
 * 这不是放开文件权限：服务器端的认证与文件系统权限检查完全保留，客户端只是
 * 不再抢在服务器前面做错误的拒绝。
 */
object RemoteAuthorizationGuard {

    /** 本次请求是否携带真实凭据（空白令牌不算凭据，等同匿名请求）。 */
    fun carriesCredential(credential: RemoteCredential): Boolean = credential.isConfigured

    /**
     * P0-3: transport-aware check for destructive operations.
     *
     * ## Why cleartext is not good enough for a delete
     *
     * The bearer token authorises `DELETE /v2/library/<lib>/comic/<id>`, which removes **real files
     * on the server's disk**. Sent over cleartext HTTP it can be captured by anything that can see
     * the LAN traffic (another device on the same Wi-Fi, a compromised router, a hotspot), and the
     * token is long-lived — so the attacker keeps the ability to delete after the user has stopped
     * using the app.
     *
     * Reading is different: losing a read request leaks what is being read, losing a delete request
     * destroys data. So reads are still allowed over cleartext (with a warning), while **deletes
     * require either an encrypted transport or an explicit per-server acknowledgement**.
     *
     * @param credential the configured shared secret.
     * @param secureTransport true when the request goes over `https://`.
     * @param allowInsecureTransport the user's per-server "I understand the risk" opt-in.
     */
    fun canPerformDestructiveOperation(
        credential: RemoteCredential,
        secureTransport: Boolean,
        allowInsecureTransport: Boolean,
    ): Boolean = !credential.isConfigured || secureTransport || allowInsecureTransport

    /**
     * F05: a bearer token is attached to a request only over TLS or after the user explicitly
     * acknowledged that this server's token may travel in cleartext. Anonymous requests are not
     * affected: without a configured token there is no credential to leak.
     */
    fun canSendCredential(
        credential: RemoteCredential,
        secureTransport: Boolean,
        allowInsecureTransport: Boolean,
    ): Boolean = !credential.isConfigured || secureTransport || allowInsecureTransport

    /** The only place that constructs a credential header; returns null when transport forbids it. */
    fun authorizationHeader(
        credential: RemoteCredential,
        baseUrl: String,
        allowInsecureTransport: Boolean,
    ): String? {
        if (!credential.isConfigured) return null
        if (!canSendCredential(credential, isSecureTransport(baseUrl), allowInsecureTransport)) {
            return null
        }
        return "${RemoteCredential.BEARER_PREFIX}${credential.token}"
    }

    /**
     * True when [baseUrl] uses an encrypted transport.
     *
     * Lives here rather than on the connection manager because it feeds the authorization decision,
     * and because both are pure string checks that the tests can exercise without a network.
     */
    fun isSecureTransport(baseUrl: String): Boolean =
        baseUrl.startsWith("https://", ignoreCase = true)

    fun canPerformRead(
        credential: RemoteCredential,
        secureTransport: Boolean = false,
        allowInsecureTransport: Boolean = false,
    ): Boolean = canSendCredential(credential, secureTransport, allowInsecureTransport)
}
