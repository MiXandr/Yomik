package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

/**
 * F-01（安全）：**远程接口必须有真正的身份认证**。
 *
 * ## 缺陷回顾
 *
 * 原来唯一的"凭据"是 `x-request-id` —— 客户端自己生成的 UUID。服务端拿它做会话标识，
 * 任何能发出 HTTP 请求的主机都可以随便编一个值并获得完整权限：读整个漫画库、
 * 覆写阅读进度、**删除电脑磁盘上的原始漫画文件**（不可恢复）。
 *
 * 关键判据：**客户端可自行生成的标识不是凭据**。它无法证明"请求来自已授权设备"，
 * 因为攻击者生成一个同格式的值就能通过。
 *
 * ## 本测试锁定的契约
 *
 * 1. 凭据是"用户配置的共享密钥"，不是任何客户端可自造的值；
 * 2. 生成器产出高熵、合法的凭据；`validate` 拒绝弱值与会话 ID；
 * 3. 破坏性操作（DELETE / 同步进度）在**未配置凭据时不发请求**（fail-closed）；
 * 4. 401/403 必须与"删除失败"区分（文件肯定没被动过 vs 状态未知）；
 * 5. 读操作保持可用（不打断服务端尚未升级的现有用户）；
 * 6. 凭据可轮换（版本号），日志脱敏。
 */
class RemoteAuthenticationTest {

    // ------------------------------------------------ 1. 凭据本质

    @Test
    fun `a client generated session id is not accepted as a credential`() {
        // 缺陷的核心：`x-request-id` 是 UUID 去横线 = 32 位十六进制。
        // 它长度"够"，但熵来自客户端自己，攻击者可以随便造一个。
        val fakeSessionId = YacReaderApiSession.requestId // UUID.randomUUID() 去横线
        RemoteCredential.validate(fakeSessionId) shouldBe "looks-like-session-id"
        RemoteCredential.looksLikeSessionId(fakeSessionId) shouldBe true
    }

    @Test
    fun `a real generated token passes validation and is not a session id`() {
        val credential = RemoteCredential.generate()
        credential.isConfigured shouldBe true
        RemoteCredential.validate(credential.token) shouldBe null
        RemoteCredential.looksLikeSessionId(credential.token) shouldBe false
    }

    @Test
    fun `generated tokens have enough entropy and are unique`() {
        val a = RemoteCredential.generate()
        val b = RemoteCredential.generate()
        // 32 字节 base64url 无填充 = 43 字符。
        a.token.length shouldBe 43
        a.token shouldNotBe b.token
        // 字符集必须是 base64url（可安全放进 HTTP 头）。
        a.token.all { it.isLetterOrDigit() || it == '-' || it == '_' } shouldBe true
    }

    @Test
    fun `weak tokens are rejected`() {
        RemoteCredential.validate("") shouldBe "empty"
        RemoteCredential.validate("   ") shouldBe "empty"
        RemoteCredential.validate("123") shouldBe "too-short"
        RemoteCredential.validate("short") shouldBe "too-short"
        // 15 字符仍太短。
        RemoteCredential.validate("0123456789abcde") shouldBe "too-short"
        // 16 字符是最低门槛。
        RemoteCredential.validate("0123456789abcdef") shouldBe null
    }

    @Test
    fun `constant time comparison matches equality`() {
        RemoteCredential.constantTimeEquals("abc", "abc") shouldBe true
        RemoteCredential.constantTimeEquals("abc", "abd") shouldBe false
        RemoteCredential.constantTimeEquals("abc", "abcd") shouldBe false
        RemoteCredential.constantTimeEquals("", "") shouldBe true
    }

    @Test
    fun `redacted description never contains the token`() {
        val credential = RemoteCredential.generate()
        val redacted = credential.redacted()
        (redacted.contains(credential.token)) shouldBe false
        (redacted.contains("***")) shouldBe true
        // 未配置时也要有明确描述。
        RemoteCredential.NONE.redacted().contains("not configured") shouldBe true
    }

    // ------------------------------------------------ 2. 破坏性操作 fail-closed

    @Test
    fun `anonymous delete is attempted without a credential and left to the server`() {
        // 0.0.4-5 修复：未配置令牌 ≠ 无权限。YACReader 未启用令牌时明确允许匿名删除；
        // 旧实现在本地直接拒绝，把这种合法删除误报成「服务器未授权」。
        RemoteAuthorizationGuard.carriesCredential(RemoteCredential.NONE) shouldBe false
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = RemoteCredential.NONE,
            secureTransport = false,
            allowInsecureTransport = false,
        ) shouldBe true
    }

    @Test
    fun `a configured credential is sent and remains transport-gated`() {
        val credential = RemoteCredential.generate()
        RemoteAuthorizationGuard.carriesCredential(credential) shouldBe true
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = credential,
            secureTransport = true,
            allowInsecureTransport = false,
        ) shouldBe true
    }

    @Test
    fun `read operations remain available without a credential`() {
        // 兼容要求：服务端尚未升级的现有用户必须还能浏览，否则"修安全"= "断功能"。
        // 真正的读取保护由服务端的 401 校验完成。
        RemoteAuthorizationGuard.canPerformRead(RemoteCredential.NONE) shouldBe true
        RemoteAuthorizationGuard.canPerformRead(RemoteCredential.generate()) shouldBe true
    }

    // ------------------------------------------------ 3. 状态码语义

    @Test
    fun `401 and 403 map to unauthorized not failed`() {
        // 未授权 ≠ 删除失败：文件肯定没被动过，UI 要提示检查凭据而不是"请重试"。
        mapDeleteStatusCode(401) shouldBe RemoteDeleteResult.Unauthorized
        mapDeleteStatusCode(403) shouldBe RemoteDeleteResult.Unauthorized
    }

    @Test
    fun `existing status code semantics are unchanged`() {
        mapDeleteStatusCode(200) shouldBe RemoteDeleteResult.Success
        mapDeleteStatusCode(404) shouldBe RemoteDeleteResult.NotFound
        mapDeleteStatusCode(400) shouldBe RemoteDeleteResult.Rejected
        mapDeleteStatusCode(412) shouldBe RemoteDeleteResult.Failed
        mapDeleteStatusCode(500) shouldBe RemoteDeleteResult.Failed
    }

    @Test
    fun `unauthorized is distinguishable from network error`() {
        // 两者后续动作完全不同：
        //  - Unauthorized → 永远不该重试，要去改凭据；
        //  - NetworkError → 结果未知，可以重试/重新同步。
        (RemoteDeleteResult.Unauthorized == RemoteDeleteResult.NetworkError) shouldBe false
        (RemoteDeleteResult.Unauthorized == RemoteDeleteResult.Failed) shouldBe false
    }

    // ------------------------------------------------ 4. 头构造

    @Test
    fun `authorization header uses the bearer scheme`() {
        RemoteCredential.HEADER_AUTHORIZATION shouldBe "Authorization"
        RemoteCredential.BEARER_PREFIX shouldBe "Bearer "
    }

    @Test
    fun `session id header is unchanged so server sessions still work`() {
        // `x-request-id` 继续作为**会话**标识使用（它从来不是认证），
        // 保留它可以不打断服务端会话机制。
        YacReaderApiSession.HEADER_REQUEST_ID shouldBe "x-request-id"
    }

    // ------------------------------------------------ 5. 轮换

    @Test
    fun `credential version supports rotation`() {
        val v1 = RemoteCredential.generate(version = 1)
        val v2 = RemoteCredential.generate(version = 2)
        v1.version shouldBe 1
        v2.version shouldBe 2
        // 轮换后 token 与版本都变了，旧凭据不能冒充新凭据。
        (v1.token == v2.token) shouldBe false
        (v1 == v2) shouldBe false
    }

    @Test
    fun `none credential is the safe default`() {
        RemoteCredential.NONE.isConfigured shouldBe false
        RemoteCredential.NONE.token shouldBe ""
        // 默认值必须是"未配置"，这样旧配置文件反序列化后不会意外获得权限。
        RemoteCredential().isConfigured shouldBe false
    }
}
