package eu.kanade.tachiyomi.ui.reader.loader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * 远程页响应的**内容校验**测试（纯 JVM，无 Android 依赖）。
 *
 * 这组测试锁定"部分文件夹图片打不开"的核心修复：HTTP 200 不等于拿到了图片。
 * 认证页、错误页、空响应都可能以 200 返回，必须在交给解码器之前识别出来，
 * 否则只会得到无法归因的解码失败（界面表现为笼统的"加载失败"或空白页）。
 */
class RemotePagePayloadTest {

    private val jpegBytes: ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(128) { 0x22 }

    @Test
    fun `valid jpeg passes through unchanged`() {
        val result = requireImagePayload(jpegBytes)
        result.size shouldBe jpegBytes.size
    }

    @Test
    fun `png page passes through`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(32) { 0x33 }
        requireImagePayload(png).size shouldBe png.size
    }

    @Test
    fun `empty body raises EmptyPage`() {
        val thrown = runCatching { requireImagePayload(ByteArray(0)) }.exceptionOrNull()
        thrown.shouldBeInstanceOf<RemotePageException.EmptyPage>()
        thrown.failureKind() shouldBe RemotePageFailureKind.EMPTY_PAGE
    }

    @Test
    fun `html login page raises NotAnImage instead of reaching the decoder`() {
        // 真实场景：反向代理/共享目录把请求重定向到登录页，返回 200 + HTML。
        val html = "<html><head><title>Login</title></head><body>Please sign in</body></html>".toByteArray()
        val thrown = runCatching { requireImagePayload(html) }.exceptionOrNull()

        thrown.shouldBeInstanceOf<RemotePageException.NotAnImage>()
        (thrown as RemotePageException.NotAnImage).hint shouldBe "html-or-text-payload"
        thrown.failureKind() shouldBe RemotePageFailureKind.NOT_AN_IMAGE
        thrown.message.orEmpty().contains("html-or-text-payload") shouldBe true
    }

    @Test
    fun `server plain text 404 body raises NotAnImage`() {
        // YACReader 服务端 404 的响应体就是纯文本 "404 not found"；若它以 200 透出，
        // 必须归类成"内容不是图片"而不是"图片解码失败"。
        val thrown = runCatching { requireImagePayload("404 not found".toByteArray()) }.exceptionOrNull()
        thrown.shouldBeInstanceOf<RemotePageException.NotAnImage>()
    }

    @Test
    fun `unknown binary payload is reported with its byte count`() {
        val weird = ByteArray(512) { 0x00 }
        val thrown = runCatching { requireImagePayload(weird) }.exceptionOrNull()
        thrown.shouldBeInstanceOf<RemotePageException.NotAnImage>()
        (thrown as RemotePageException.NotAnImage).byteCount shouldBe 512
        thrown.hint shouldBe "unknown-binary-payload"
    }

    @Test
    fun `failure kinds map to distinct i18n keys`() {
        // 每一类失败都必须有独立文案键，否则界面又会退化成"一句笼统提示"。
        val keys = RemotePageFailureKind.entries.map { it.i18nKey() }
        keys.distinct().size shouldBe keys.size
    }
}
