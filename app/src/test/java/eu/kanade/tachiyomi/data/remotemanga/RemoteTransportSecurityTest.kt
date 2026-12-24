package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-3: the bearer token may only authorise destructive remote operations over an encrypted
 * transport, unless the user explicitly accepted the risk for that specific server.
 *
 * ## The exposure this closes
 *
 * `Authorization: Bearer <token>` used to be sent over cleartext `http://` on every `/v2` request,
 * and that same token authorises `DELETE /v2/library/<lib>/comic/<id>` — which removes **real files
 * from the server's disk**. Anyone able to observe the LAN could capture the token and keep deleting
 * files long after the user closed the app.
 *
 * Reading is a different risk: a lost read request leaks what is being read, a lost delete request
 * destroys data. So reads stay allowed over cleartext (with a visible warning) and **deletes require
 * TLS or an explicit opt-in**.
 */
class RemoteTransportSecurityTest {

    private val configured = RemoteCredential(token = "0123456789abcdefghij", version = 1)

    // --- transport detection --------------------------------------------------------------

    @Test
    fun `https base urls are recognised as secure`() {
        RemoteAuthorizationGuard.isSecureTransport("https://192.168.1.10:8443") shouldBe true
        RemoteAuthorizationGuard.isSecureTransport("HTTPS://example.test") shouldBe true
    }

    @Test
    fun `http base urls are not secure`() {
        RemoteAuthorizationGuard.isSecureTransport("http://192.168.1.10:8080") shouldBe false
        // A hostname that merely contains "https" must not fool the check.
        RemoteAuthorizationGuard.isSecureTransport("http://https.example.test") shouldBe false
        RemoteAuthorizationGuard.isSecureTransport("") shouldBe false
    }

    // --- destructive-operation gate -------------------------------------------------------

    @Test
    fun `delete over https with a token is allowed`() {
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = configured,
            secureTransport = true,
            allowInsecureTransport = false,
        ) shouldBe true
    }

    @Test
    fun `delete over cleartext is refused when the risk was not accepted`() {
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = configured,
            secureTransport = false,
            allowInsecureTransport = false,
        ) shouldBe false
    }

    @Test
    fun `delete over cleartext is allowed only after an explicit opt-in`() {
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = configured,
            secureTransport = false,
            allowInsecureTransport = true,
        ) shouldBe true
    }

    @Test
    fun `an anonymous server delete sends no credential and is decided by the server`() {
        // 没有配置令牌就没有可泄露的密钥：请求匿名发出，由服务器按其访问控制决定。
        // 启用认证的服务器仍会返回 401/403 → Unauthorized，权限没有放开。
        listOf(true, false).forEach { secure ->
            listOf(true, false).forEach { acknowledged ->
                RemoteAuthorizationGuard.canPerformDestructiveOperation(
                    credential = RemoteCredential.NONE,
                    secureTransport = secure,
                    allowInsecureTransport = acknowledged,
                ) shouldBe true
            }
        }
    }

    @Test
    fun `a blank token is not sent as a credential but does not block anonymous access`() {
        RemoteAuthorizationGuard.carriesCredential(RemoteCredential(token = "   ")) shouldBe false
        RemoteAuthorizationGuard.canPerformDestructiveOperation(
            credential = RemoteCredential(token = "   "),
            secureTransport = true,
            allowInsecureTransport = true,
        ) shouldBe true
    }

    // --- reads stay compatible ------------------------------------------------------------

    @Test
    fun `reading is still permitted without a token`() {
        // Deliberate: requiring a token to browse would disconnect every existing server that has
        // not enabled authentication. The server's own 401 is the guard for reads.
        RemoteAuthorizationGuard.canPerformRead(RemoteCredential.NONE) shouldBe true
    }

    // --- no silent downgrade of the persisted default -------------------------------------

    @Test
    fun `a server config defaults to cleartext and no deletion opt-in`() {
        // Old configs deserialize into this shape, so both protections are ON by default and the
        // user has to opt out deliberately.
        val config = RemoteServerConfig(id = "s", name = "n", lan = "192.168.1.10:8080")
        config.https shouldBe false
        config.allowPlaintextDeletion shouldBe false
    }

    // --- token hygiene --------------------------------------------------------------------

    @Test
    fun `credential redaction never leaks the token`() {
        val text = configured.redacted()
        text.contains(configured.token) shouldBe false
        text.contains("***") shouldBe true
    }

    @Test
    fun `generated tokens are long enough and not session ids`() {
        val generated = RemoteCredential.generate()
        (generated.token.length >= RemoteCredential.MIN_TOKEN_LENGTH) shouldBe true
        RemoteCredential.looksLikeSessionId(generated.token) shouldBe false
        RemoteCredential.validate(generated.token) shouldBe null
    }

    @Test
    fun `a session id is rejected as a credential`() {
        // A 32-char hex UUID is client-generated and therefore public; accepting it would restore
        // the very "authentication" hole F-01 closed.
        RemoteCredential.validate("0123456789abcdef0123456789abcdef") shouldBe "looks-like-session-id"
    }
}
