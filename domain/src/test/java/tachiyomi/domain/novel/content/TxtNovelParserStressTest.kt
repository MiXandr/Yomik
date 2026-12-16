package tachiyomi.domain.novel.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.measureTimedValue

/**
 * 大文件（多 MB TXT）压力测试：章节索引时间、峰值内存（粗略）、按需跳章解码。
 *
 * 生成目标大小的中文文本（UTF-8），走 `parseLarge`（字节索引，不保留全文）+ 按需解码单章，
 * 验证「打开快 / 索引快 / 跳章快 / 不 OOM」。计时只做报告（println），断言只验证正确性。
 */
class TxtNovelParserStressTest {

    private fun buildLargeTxt(targetBytes: Int): ByteArray {
        val sb = StringBuilder(targetBytes / 3)
        var chapter = 1
        while (sb.length * 3 < targetBytes) { // UTF-8 中文 ≈3 字节/字符的粗略估算
            sb.append("第${chapter}章 压力测试章节\n")
            repeat(100) {
                sb.append("这是用于压力测试的小说正文内容，包含中文、数字与标点，验证大文件解析性能与内存占用。\n")
            }
            chapter++
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun usedMemoryMb(): Long =
        (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)

    private fun exercise(targetBytes: Int) {
        val beforeMem = usedMemoryMb()
        val bytes = buildLargeTxt(targetBytes)
        val builtAt = usedMemoryMb()

        val (index, indexTime) = measureTimedValue { TxtNovelParser.parseLarge(bytes) }
        val afterIndexMem = usedMemoryMb()

        assertTrue(index.chapters.size > 50, "expected many chapters, got ${index.chapters.size}")
        assertTrue(index.totalBytes == bytes.size)

        // 按需跳章：读中间章节（不读整个文件）。
        val mid = index.chapters[index.chapters.size / 2]
        val (decoded, readTime) = measureTimedValue {
            TextEncodingDetector.decode(bytes.copyOfRange(mid.startByte, mid.endByte), index.charset)
        }
        assertEquals(mid.title, decoded.lineSequence().firstOrNull()?.trim())

        // 首尾章节边界解码正确性。
        val first = TextEncodingDetector.decode(
            bytes.copyOfRange(index.chapters.first().startByte, index.chapters.first().endByte),
            index.charset,
        )
        assertTrue(first.isNotBlank())

        println(
            "STRESS target=${targetBytes / (1024 * 1024)}MB bytes=${bytes.size / (1024 * 1024)}MB " +
                "chapters=${index.chapters.size} " +
                "indexTime=${indexTime.inWholeMilliseconds}ms readMid=${readTime.inWholeMilliseconds}ms " +
                "mem: before=${beforeMem}MB built=${builtAt}MB afterIndex=${afterIndexMem}MB",
        )
    }

    @Test
    fun `10mb txt - index and on-demand reads`() = exercise(10 * 1024 * 1024)

    @Test
    fun `50mb txt - index and on-demand reads`() = exercise(50 * 1024 * 1024)

    @Test
    fun `chapter offsets never split a multibyte char`() {
        // 章节边界落在多字节字符中间会导致解码乱码——验证每个边界解码都不含 U+FFFD / \uFFFD。
        val bytes = buildLargeTxt(4 * 1024 * 1024)
        val index = TxtNovelParser.parseLarge(bytes)
        for (i in index.chapters.indices) {
            val start = if (i == 0) index.chapters[i].startByte else index.chapters[i].startByte
            val end = index.chapters[i].endByte
            val decoded = TextEncodingDetector.decode(bytes.copyOfRange(start, end), index.charset)
            assertTrue('\uFFFD' !in decoded, "chapter $i decodes a replacement char")
        }
    }
}
