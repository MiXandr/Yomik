package eu.kanade.tachiyomi.data.remotemanga

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Collections

/**
 * F05: wire-level verification against a real local HTTP server that records every
 * `Authorization` header it actually receives.
 */
class YacReaderCleartextTokenTest {

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val receivedAuth = Collections.synchronizedList(mutableListOf<String?>())
    private val receivedPaths = Collections.synchronizedList(mutableListOf<String>())

    private val credential = RemoteCredential(token = "0123456789abcdef0123456789", version = 1)

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            receivedAuth += exchange.requestHeaders.getFirst("Authorization")
            val body = when {
                exchange.requestURI.path.endsWith("/libraries") -> "[]"
                exchange.requestURI.path.endsWith("/version") -> "2.2"
                else -> "ok"
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        port = server.address.port
    }

    @AfterEach
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `getLibraries with token over HTTP omits Authorization unless explicitly allowed`(): Unit = runBlocking {
        val api = YacReaderApi(OkHttpClient.Builder().build())
        val base = "http://127.0.0.1:$port"

        api.getLibraries(base, credential, allowInsecureCredential = false)
        receivedPaths.size shouldBe 1
        receivedAuth.single() shouldBe null

        api.getLibraries(base, credential, allowInsecureCredential = true)
        receivedAuth.last() shouldBe "Bearer ${credential.token}"
    }

    @Test
    fun `connection probe with token over HTTP is refused locally and sends zero requests`(): Unit = runBlocking {
        val manager = RemoteConnectionManager()
        val unconfirmed = RemoteServerConfig(
            id = "s1",
            name = "local",
            lan = "127.0.0.1:$port",
            credential = credential,
            https = false,
        )

        manager.testEndpoint("127.0.0.1:$port", unconfirmed) shouldBe false
        receivedPaths.size shouldBe 0 // request never left the client
        manager.lastProbeFailures.firstOrNull()?.reason shouldBe "insecure-token"

        val confirmed = unconfirmed.copy(allowPlaintextToken = true)
        manager.testEndpoint("127.0.0.1:$port", confirmed) shouldBe true
        receivedAuth.last() shouldBe "Bearer ${credential.token}"

        val anonymous = RemoteServerConfig(id = "s2", lan = "127.0.0.1:$port", https = false)
        manager.testEndpoint("127.0.0.1:$port", anonymous) shouldBe true
        receivedAuth.last() shouldBe null
    }
}
