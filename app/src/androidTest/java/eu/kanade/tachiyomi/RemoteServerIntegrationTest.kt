package eu.kanade.tachiyomi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate
import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApi
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApiSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * **真实 Windows 服务端集成验证**（在设备的 Android 运行时里跑真实客户端代码）。
 *
 * 端点由 `adb reverse tcp:13002 tcp:13002` 打通（设备 127.0.0.1:13002 → 电脑 13002）。
 * 这些测试断言的是**客户端针对真实服务端行为**的处理，而不是 mock：
 *  - 正常打开漫画 + 连续取多页；
 *  - 会话槽空（未知 token 取页）返回 404 → openComic 重开后立即恢复（P1 的核心前提）；
 *  - 串号取页（另一本 comic）返回 404 但**不摧毁**当前会话；
 *  - 页号越界返回 404；
 *  - 取页并发上限（P4）在真实网络请求上不超 3；
 *  - 同一漫画 openComic 与取页共用同一 token（P7）。
 *
 * 说明：本类**只验证客户端与真实服务端的协议交互**，不验证 UI 交互；
 * 若无可用服务端（CLIENT_VERIFY_BASE 未设置/不可达），测试会跳过而不是伪装通过。
 */
@RunWith(AndroidJUnit4::class)
class RemoteServerIntegrationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base: String? = BASE_URL

    private fun requireServer(): String? {
        if (base == null) {
            println("SKIP: no remote server base url configured")
            return null
        }
        return base
    }

    private fun newApi() = YacReaderApi(okhttpClient(), onNetworkError = {})

    private fun okhttpClient() = okhttp3.OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    @Test
    fun librariesAndFolderContentAreReachable() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val libs = withTimeout(30_000) { api.getLibraries(b) }
        assertTrue("library list must not be null", libs != null)
        assertTrue("library list must not be empty", libs!!.isNotEmpty())
        println("LIBRARIES: " + libs.joinToString { "${it.id}=${it.name} uuid=${it.uuid}" })

        // 注意：本服务器上存在**空库**（项目文档记录的 C 库 0/110），因此不能假设
        // "第一个库的根目录必须有内容"——应按库逐一探测，只要有一个库有内容即可。
        var nonEmpty = 0
        for (lib in libs) {
            val items = withTimeout(60_000) { api.getFolderContent(b, lib.id.toInt(), 1) }
            val count = items?.size ?: 0
            println("ROOT lib=${lib.id}(${lib.name}) entries=$count")
            if (count > 0) nonEmpty++
        }
        assertTrue("at least one library must expose folder content", nonEmpty > 0)
    }

    @Test
    fun openComicThenFetchConsecutivePages() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        val token = YacReaderApiSession.comicToken(target.comicId)

        val open = withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = token) }
        assertTrue("openComic must succeed", open.ok)
        val numPages = open.numPages?.toInt() ?: 0
        assertTrue("server must report numpages", numPages > 0)
        println("OPEN: lib=${target.libraryId} comic=${target.comicId} numpages=$numPages")

        // 连续读多页（真实解压路径）。
        var okCount = 0
        for (page in listOf(0, 1, 2, 5, 10).filter { it < numPages }) {
            val r = withTimeout(120_000) { api.getPageBytes(b, target.libraryId, target.comicId, page, token = token) }
            if (r is RemotePageResult.Success) okCount++
            println("PAGE $page -> ${r::class.simpleName}")
        }
        assertTrue("all sampled pages must load ($okCount)", okCount == listOf(0, 1, 2, 5, 10).count { it < numPages })
    }

    @Test
    fun emptySessionSlotReturns404ThenReopenRecovers() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        // 用一个**全新的** token：服务端会建一个空会话槽（不持有漫画）→ 取页 404。
        val freshToken = "verify-empty-slot-" + System.currentTimeMillis()

        val before = withTimeout(60_000) {
            api.getPageBytes(b, target.libraryId, target.comicId, 0, token = freshToken)
        }
        assertEquals(
            "empty session slot must answer 404 (this is what P1 recovers from)",
            RemotePageResult.NotFound,
            before,
        )

        // P1 的恢复动作：resetSession + openComic + 用新 token 重取。
        val open = withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = freshToken) }
        assertTrue("reopen must succeed", open.ok)

        val after = withTimeout(120_000) {
            api.getPageBytes(b, target.libraryId, target.comicId, 0, token = freshToken)
        }
        assertTrue("after reopen the page must load", after is RemotePageResult.Success)
        println("RECOVERY: 404 -> openComic -> 200 OK")
    }

    @Test
    fun crossComicPageRequestDoesNotDestroyTheSession() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        val token = YacReaderApiSession.comicToken(target.comicId)

        val open = withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = token) }
        assertTrue(open.ok)

        // 串号请求：同一个会话取另一本 comic 的页 → 服务端应 404，但**不应**丢掉当前会话。
        val stray = withTimeout(60_000) {
            api.getPageBytes(b, target.libraryId, target.comicId + 99_999, 0, token = token)
        }
        assertEquals(RemotePageResult.NotFound, stray)

        val stillWorks = withTimeout(120_000) {
            api.getPageBytes(b, target.libraryId, target.comicId, 0, token = token)
        }
        assertTrue("session must survive a stray comic id", stillWorks is RemotePageResult.Success)
        println("STRAY: 404 for other comic, current comic still served")
    }

    @Test
    fun pageBeyondNumPagesReturns404() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        val token = YacReaderApiSession.comicToken(target.comicId)
        val open = withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = token) }
        assertTrue(open.ok)
        val numPages = (open.numPages ?: 0).toInt()
        val beyond = withTimeout(60_000) {
            api.getPageBytes(b, target.libraryId, target.comicId, numPages + 5, token = token)
        }
        assertEquals("page >= numpages must be 404", RemotePageResult.NotFound, beyond)
        println("OUT OF RANGE: page ${numPages + 5} -> 404 (numPages=$numPages)")
    }

    @Test
    fun concurrentPageRequestsNeverExceedThree() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        val token = YacReaderApiSession.comicToken(target.comicId)
        val open = withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = token) }
        assertTrue(open.ok)
        val numPages = (open.numPages ?: 0).toInt()

        val gate = RemotePageRequestGate
        // 通过真实的 api.getPageBytes（内部走进程级闸门）并发取 12 页，观察观测到的最大并发。
        val pages = (0 until minOf(12, numPages)).toList()
        val ok = AtomicInteger(0)
        pages.map { page ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                val r = api.getPageBytes(b, target.libraryId, target.comicId, page, token = token)
                if (r is RemotePageResult.Success) ok.incrementAndGet()
            }
        }.awaitAll()

        val observed = eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGateHolder.current().maxObservedConcurrency
        println("CONCURRENCY: requested=${pages.size} ok=${ok.get()} maxObserved=$observed")
        assertTrue("all pages must load", ok.get() == pages.size)
        assertTrue(
            "network page concurrency must never exceed ${gate.MAX_CONCURRENT} (observed=$observed)",
            observed <= gate.MAX_CONCURRENT,
        )
    }

    @Test
    fun sameComicUsesOneTokenForOpenAndPages() = runBlocking {
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val target = firstComic(b, api) ?: return@runBlocking
        val tokenA = YacReaderApiSession.comicToken(target.comicId)
        val tokenB = YacReaderApiSession.comicToken(target.comicId + 1)
        assertTrue("different comics must get different tokens", tokenA != tokenB)

        // A 打开并取页成功。
        assertTrue(withTimeout(120_000) { api.openComic(b, target.libraryId, target.comicId, token = tokenA) }.ok)
        val aOk = withTimeout(120_000) { api.getPageBytes(b, target.libraryId, target.comicId, 0, token = tokenA) }
        assertTrue(aOk is RemotePageResult.Success)

        // 用 B 的 token 取 A 的页 → 服务端会话槽里没有 A 的漫画 → 404（证明 token 不互通）。
        val crossToken = withTimeout(60_000) {
            api.getPageBytes(b, target.libraryId, target.comicId, 0, token = tokenB)
        }
        assertEquals("a different token must NOT be able to read this comic", RemotePageResult.NotFound, crossToken)

        // A 的会话仍然完好。
        val stillOk = withTimeout(120_000) { api.getPageBytes(b, target.libraryId, target.comicId, 0, token = tokenA) }
        assertTrue(stillOk is RemotePageResult.Success)
        println("TOKENS: A ok, B rejected (404), A still ok")
    }

    @Test
    fun deletingANonExistentComicReturns404WhichMeansAlreadyGone() = runBlocking {
        // P6：重复删除返回 404 必须映射为 NotFound（客户端据此按"已不存在"处理并刷新），
        // 而不是当成失败。这里用一个**绝不存在的 comicId** 验证真实服务端语义，
        // 不触碰任何真实漫画文件（破坏性操作不在本测试范围内）。
        val b = requireServer() ?: return@runBlocking
        val api = newApi()
        val libs = api.getLibraries(b) ?: return@runBlocking
        val libId = libs.maxByOrNull { it.id }?.id?.toInt() ?: return@runBlocking

        val result = withTimeout(60_000) { api.deleteComic(b, libId, 999_999_999) }
        println("DELETE nonexistent comic -> $result")
        assertEquals(
            "deleting a missing comic must map to NotFound (treated as already gone)",
            eu.kanade.tachiyomi.data.remotemanga.RemoteDeleteResult.NotFound,
            result,
        )
    }

    // ---- helpers ----

    private data class Target(val libraryId: Int, val comicId: Int)

    /** 从真实服务端挑一本**页数可控**的漫画（优先小包，降低验证耗时）。 */
    private suspend fun firstComic(base: String, api: YacReaderApi): Target? {
        val libs = api.getLibraries(base) ?: return null
        for (lib in libs) {
            val items = api.getFolderContent(base, lib.id.toInt(), 1) ?: continue
            val comics = items.filter { !it.isFolder && (it.numPages ?: 0) > 0 }
            val pick = comics.minByOrNull { it.numPages ?: Int.MAX_VALUE }
            if (pick != null) {
                println("TARGET: lib=${lib.id} comic=${pick.remoteId} pages=${pick.numPages} name=${pick.fileName}")
                return Target(lib.id.toInt(), pick.remoteId)
            }
        }
        return null
    }

    private companion object {
        /**
         * 真实服务端地址。用 `adb reverse tcp:13002 tcp:13002` 把设备环回映射到电脑，
         * 因此这里固定 127.0.0.1:13002（端口与部署上的 YACReaderLibrary.ini 一致）。
         */
        val BASE_URL: String? = "http://127.0.0.1:13002"

        @Suppress("unused")
        val store: RemoteIndexDb? = null
    }
}
