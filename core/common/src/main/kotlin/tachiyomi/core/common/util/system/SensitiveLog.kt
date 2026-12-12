package tachiyomi.core.common.util.system

/**
 * P2-30：日志脱敏工具。
 *
 * ## 为什么需要
 *
 * 应用的诊断日志原本会把**服务器地址**（局域网 IP / Tailscale 主机名：端口）、
 * **本地文件绝对路径**（含 SAF 树 URI 与用户目录名）直接写进 logcat。
 * Release 构建的日志阈值是 `LogPriority.INFO`，也就是说 WARN/ERROR 级别的这些内容
 * 在正式包里**照样会打印**，任何能读 logcat 的进程（`adb logcat`、部分厂商诊断工具、
 * 崩溃上报附件）都能拿到用户的服务器地址与文件结构。
 *
 * ## 分级策略（凭据与位置分开处理）
 *
 * 凭据（access token / refresh token / client secret / 密码 / Cookie / Authorization）
 * **始终完全抹除，Debug 也不打印**；服务器地址与本地路径在 Debug 保留原样
 * （诊断"连不上服务器"必须有地址），在 Release 掩码或只留文件名。
 *
 * 凭据在 Debug 也不打印，是因为 Debug APK 常被用户主动分享给开发者做问题定位，
 * 明文 token 会随之外流。
 *
 * ## 开关
 *
 * [debugBuild] 由 `App.onCreate()` 在最早时机设置为 `BuildConfig.DEBUG`。
 * 默认值是 `false`（= 按 Release 规则脱敏），这样即使某个入口忘了初始化，
 * 也只会**多脱敏**而不会泄露。
 */
object SensitiveLog {

    /**
     * Debug 构建时为 true：允许输出完整的服务器地址与本地路径（凭据仍然脱敏）。
     * **默认 false**，必须由应用启动时显式开启。
     */
    @Volatile
    var debugBuild: Boolean = false

    // ------------------------------------------------------------------
    // 服务器地址
    // ------------------------------------------------------------------

    /**
     * 服务器端点脱敏：`192.168.1.50:8080` 变成 `192.168.*.*:8080`；
     * 主机名 `nas.tailnet.ts.net:8080` 变成 `n***.ts.net:8080`。
     *
     * 保留**端口**与地址"形状"（是 IPv4 还是主机名），因为这两项是排障时真正有用的信息，
     * 且单独不足以定位到具体机器。Debug 构建原样返回。
     */
    fun endpoint(endpoint: String): String {
        if (debugBuild) return endpoint
        if (endpoint.isBlank()) return endpoint

        val host: String
        val portSuffix: String
        val colon = endpoint.lastIndexOf(':')
        if (colon > 0 && endpoint.indexOf(':') == colon && endpoint.substring(colon + 1).all(Char::isDigit)) {
            host = endpoint.substring(0, colon)
            portSuffix = endpoint.substring(colon)
        } else {
            host = endpoint
            portSuffix = ""
        }

        val maskedHost = when {
            host.isBlank() -> host
            // IPv4：保留前两段，其余按段打码（保留段数，仍可看出是哪个网段）
            host.count { it == '.' } == 3 && host.all { it.isDigit() || it == '.' } -> {
                val parts = host.split('.')
                parts.take(2).joinToString(".") + "." + parts.drop(2).joinToString(".") { "*" }
            }
            // 含点的域名：只保留第一段首字符 + 顶级域。
            // 不保留二级域（如 tailnet.ts.net 里的 tailnet），否则等于公开用户的
            // Tailscale 网络名 / 内网域名。
            host.contains('.') -> {
                val parts = host.split('.')
                "${parts.first().take(1)}***.${parts.last()}"
            }
            else -> "${host.take(1)}***"
        }
        return maskedHost + portSuffix
    }

    /**
     * URL 脱敏：抹掉 userinfo（`user:password@`）、query（可能含 token）、fragment，
     * 并对 host 走 [endpoint] 的掩码。
     *
     * `http://192.168.1.50:8080/v2/library/3` 变成 `http://192.168.x.x:8080/<path>`
     */
    fun url(url: String): String {
        if (debugBuild) return url
        if (url.isBlank()) return url

        return try {
            val schemeEnd = url.indexOf("://")
            if (schemeEnd <= 0) {
                // 不是标准 URL（可能是裸 host 或本地路径），按端点/路径处理
                return if (url.contains('/')) path(url) else endpoint(url)
            }
            val scheme = url.substring(0, schemeEnd)
            val rest = url.substring(schemeEnd + 3)
            val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#'))
            val authorityRaw = if (authorityEnd < 0) rest else rest.substring(0, authorityEnd)
            // userinfo 一律丢弃
            val authority = authorityRaw.substringAfterLast('@')
            "$scheme://${endpoint(authority)}/<path>"
        } catch (_: Exception) {
            "<url>"
        }
    }

    // ------------------------------------------------------------------
    // 本地路径 / SAF URI
    // ------------------------------------------------------------------

    /**
     * 本地路径脱敏：只保留**文件名**，丢弃全部目录层级
     * （目录名会暴露用户的存储结构与个人命名）。
     *
     * `/storage/emulated/0/Yomik/comic/[作者] 书.zip` 只保留 `书.zip` 并加上固定前缀。
     *
     * 对 `content://` URI 同样只保留最后一段并去掉编码，避免泄露 tree docId。
     */
    fun path(path: String): String {
        if (debugBuild) return path
        if (path.isBlank()) return path

        // SAF URI：先解码百分号编码，**再**取最后一段。
        // 顺序很重要：`primary%3AYomik%2Fcomic%2Fx.zip` 解码后是
        // `primary:Yomik/comic/x.zip`；若先按字面 '/' 切分，整串里只有 URI 自身的
        // 那几个 '/'，切出来的"最后一段"会把 `primary:Yomik/comic/x.zip` 原样带出，
        // 等于把 tree docId（含用户目录名）完整泄露。
        if (path.startsWith("content://") || path.startsWith("file://")) {
            val withoutQuery = path.substringBefore('?').substringBefore('#')
            val decoded = decodePercent(withoutQuery)
            // 解码后 '/' 与 ':' 都可能充当层级分隔（SAF docId 用 ':' 分隔卷与路径）
            val lastSegment = decoded.trimEnd('/', ':').split('/', ':').lastOrNull().orEmpty()
            return "$PATH_MASK$lastSegment"
        }

        val normalized = path.trimEnd('/')
        val lastSegment = normalized.substringAfterLast('/')
        if (lastSegment.isEmpty() || lastSegment == normalized) {
            // 没有分隔符：既可能是相对路径（一个名字），也可能是裸字符串。
            // 相对路径本身可能就含用户命名（如 "作者/书名" 已被压平成一段），因此整段打码。
            return "***"
        }
        return "$PATH_MASK$lastSegment"
    }

    // ------------------------------------------------------------------
    // 凭据（Debug 也抹除）
    // ------------------------------------------------------------------

    /** 凭据类值一律完全抹除，Debug 构建也不例外。 */
    fun credential(@Suppress("UNUSED_PARAMETER") value: String?): String = "<redacted>"

    /** 是否像凭据字段名（供静态检查/测试复用）。 */
    fun looksLikeCredential(name: String): Boolean {
        val lowered = name.lowercase()
        return CREDENTIAL_HINTS.any { lowered.contains(it) }
    }

    private val CREDENTIAL_HINTS = listOf(
        "token",
        "password",
        "passwd",
        "secret",
        "apikey",
        "api_key",
        "cookie",
        "authorization",
        "credential",
        "session_id",
    )

    /** 路径脱敏后的固定前缀（拆成常量是为了避免在注释里出现注释结束符）。 */
    private const val PATH_MASK = "***/"

    private fun decodePercent(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }
}
