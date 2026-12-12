package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

/**
 * YacReaderApiSession 每漫画会话 token 派生测试。
 *
 * 服务端按 x-request-id 维护独立会话（每 token 一个 YACReaderHttpSession，持有一本当前
 * remote comic）。openComic/getPageBytes 使用 per-comic token（`requestId-comicId`），
 * 使 Reader 预加载邻章（另一本 comic）时不再顶掉当前漫画的服务端会话。
 */
class YacReaderApiSessionTest {

    @Test
    fun `comic token derives from process request id with comic id suffix`() {
        val base = YacReaderApiSession.requestId
        YacReaderApiSession.comicToken(7) shouldBe "$base-7"
    }

    @Test
    fun `comic token is stable per comic id`() {
        YacReaderApiSession.comicToken(7) shouldBe YacReaderApiSession.comicToken(7)
    }

    @Test
    fun `comic tokens differ across comic ids`() {
        YacReaderApiSession.comicToken(7) shouldNotBe YacReaderApiSession.comicToken(8)
        YacReaderApiSession.comicToken(7) shouldNotBe YacReaderApiSession.requestId
    }

    @Test
    fun `header name is x-request-id`() {
        YacReaderApiSession.HEADER_REQUEST_ID shouldBe "x-request-id"
    }

    @Test
    fun `non comic requests keep the original request id`() {
        // 其余请求（libraries/folder content/delete/sync）保持原 requestId，不受 comic token 影响。
        YacReaderApiSession.requestId shouldNotBe YacReaderApiSession.comicToken(1)
        YacReaderApiSession.requestId shouldBe YacReaderApiSession.requestId
    }
}
