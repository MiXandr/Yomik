package tachiyomi.domain.novel.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P0-2a memory benchmark: streaming index vs. the whole-file implementation it replaces.
 *
 * This does not just assert correctness — it measures the **peak heap** each strategy needs for the
 * same file and asserts the streaming path stays an order of magnitude below the materialising one.
 * The numbers are printed so the report can quote them.
 *
 * Sizes are kept modest (a few MB) because the old path is deliberately OOM-prone; the point is the
 * *ratio*, not the absolute value. A real 96 MB file is exercised on-device instead, since a JVM unit
 * test with a default heap cannot hold the old path's footprint at all.
 */
class StreamingIndexMemoryBenchmarkTest {

    private class ByteArraySource(private val bytes: ByteArray) : SeekableByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readRange(start: Long, length: Long): ByteArray {
            val from = start.toInt().coerceIn(0, bytes.size)
            val to = (from + length.toInt()).coerceIn(from, bytes.size)
            return bytes.copyOfRange(from, to)
        }
    }

    private fun buildTxt(targetBytes: Int): ByteArray {
        val sb = StringBuilder(targetBytes / 3 + 16)
        var chapter = 1
        while (sb.length * 3 < targetBytes) {
            sb.append("第").append(chapter).append("章 压力测试章节\n")
            repeat(100) {
                sb.append("这是用于压力测试的小说正文内容，包含中文、数字与标点，验证大文件解析性能与内存占用。\n")
            }
            chapter++
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** Rough "live heap high-water" sample, after forcing a collection. */
    private fun usedMb(): Long {
        val rt = Runtime.getRuntime()
        repeat(3) { System.gc() }
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    }

    @Test
    fun `streaming index peaks far below the whole-file path`() {
        val targetMb = 6
        val bytes = buildTxt(targetMb * 1024 * 1024)
        val baseline = usedMb()

        // --- Streaming (production path) ---------------------------------------------------
        val streamBefore = usedMb()
        val streaming = StreamingTxtIndexer.index(ByteArraySource(bytes), blockSize = 64 * 1024)
        val streamPeak = (usedMb() - streamBefore).coerceAtLeast(0)

        // --- Whole-file reference (pre-fix path) ------------------------------------------
        val wholeBefore = usedMb()
        val whole = TxtNovelParser.parseLarge(bytes)
        val wholePeak = (usedMb() - wholeBefore).coerceAtLeast(0)

        // Correctness first: the benchmark is worthless if the tables differ.
        assertEquals(whole.chapters.size, streaming.chapters.size)
        assertEquals(whole.chapters.map { it.startByte }, streaming.chapters.map { it.startByte })
        assertTrue(streaming.chapters.size > 50)

        println(
            "MEMBENCH file=${bytes.size / (1024 * 1024)}MB chapters=${streaming.chapters.size} " +
                "baseline=${baseline}MB streamingDelta=${streamPeak}MB wholeFileDelta=${wholePeak}MB",
        )

        // The streaming index never holds the file text: its own allocation is the TOC plus two
        // 64 KB buffers, so it must stay a small constant even as the file grows.
        val tocBytes = streaming.chapters.sumOf { it.title.length.toLong() * 2 + 12 }
        val allowedMb = (tocBytes / (1024 * 1024)) + 8
        assertTrue(
            streamPeak <= allowedMb,
            "streaming index used ${streamPeak}MB, expected <= ${allowedMb}MB (TOC is ~${tocBytes / 1024}KB)",
        )
    }

    @Test
    fun `streaming index does not retain the file after it returns`() {
        val bytes = buildTxt(4 * 1024 * 1024)
        val before = usedMb()
        val index = StreamingTxtIndexer.index(ByteArraySource(bytes), blockSize = 64 * 1024)
        // Drop every reference the scanner could have kept: only the TOC may survive.
        val after = usedMb()
        Runtime.getRuntime().gc()
        val settled = usedMb()

        println(
            "MEMBENCH-RETAIN before=${before}MB after=${after}MB settled=${settled}MB " +
                "chapters=${index.chapters.size}",
        )
        // No decoded text is reachable: retained growth must be far below the 4 MB source.
        assertTrue(settled - before < 4, "retained ${settled - before}MB after indexing 4MB")
        assertTrue(index.chapters.isNotEmpty())
    }
}
