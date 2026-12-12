package tachiyomi.domain.novel.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * [NovelContentCache] 的内存上限行为。
 *
 * 背景（审计 R18 · N-06）：该 cache 是 `Injekt` 单例，阅读器与全文搜索共用；每个值是整本
 * 解码后的文本（Java String = UTF-16，1 char ≈ 2 字节）。只按**条目数**淘汰时，最坏常驻
 * 量级 = 条目数 × 单本大小，对小内存设备是真实的 OOM 风险。这里把"字节预算"钉死。
 */
class NovelContentCacheTest {

    private fun parsed(chars: Int): ParsedNovel =
        ParsedNovel(text = "x".repeat(chars), chapters = emptyList(), encoding = "UTF-8")

    @Test
    fun `entries beyond the count limit evict the least recently used`() {
        val cache = NovelContentCache(maxEntries = 2, maxTotalChars = Long.MAX_VALUE)
        cache.put("a", 1, 1, 1, parsed(10))
        cache.put("b", 1, 1, 1, parsed(10))
        assertNotNull(cache.get("a", 1, 1, 1))
        // 访问 a 使其成为最近使用，随后插入 c 应淘汰 b。
        cache.put("c", 1, 1, 1, parsed(10))
        assertNotNull(cache.get("a", 1, 1, 1), "a 刚被访问过，应保留")
        assertNull(cache.get("b", 1, 1, 1), "b 是最久未使用，应被淘汰")
        assertNotNull(cache.get("c", 1, 1, 1))
    }

    @Test
    fun `total character budget evicts even when the entry count is fine`() {
        // 3 条 × 100 char，预算只有 250 char → 最多留下 2 条。
        val cache = NovelContentCache(maxEntries = 100, maxTotalChars = 250)
        cache.put("a", 1, 1, 1, parsed(100))
        cache.put("b", 1, 1, 1, parsed(100))
        cache.put("c", 1, 1, 1, parsed(100))
        val alive = listOf("a", "b", "c").count { cache.get(it, 1, 1, 1) != null }
        assertEquals(2, alive, "字符预算 250 只容得下 2 条 100 字符的条目")
        // 最新插入的必须还在（LRU 淘汰最旧，不能把刚放进去的踢掉）。
        assertNotNull(cache.get("c", 1, 1, 1))
    }

    @Test
    fun `a single oversized entry is still cached so a huge book can be read`() {
        // 关键边界：单本超过整体预算时**不能**把它淘汰掉，否则大文件永远命中不了缓存、
        // 每次打开都重新解析（比 OOM 更糟的体验）。放宽到 maxEntries 那一条即可。
        val cache = NovelContentCache(maxEntries = 10, maxTotalChars = 100)
        cache.put("huge", 1, 1, 1, parsed(100_000))
        assertNotNull(cache.get("huge", 1, 1, 1), "单条超预算的条目必须保留")
    }

    @Test
    fun `fingerprint changes never return a stale parse`() {
        val cache = NovelContentCache()
        cache.put("book", 100, 1000, 1, parsed(10))
        // 文件大小 / mtime / 解析版本任一变化都必须视为不同条目。
        assertNull(cache.get("book", 200, 1000, 1), "文件变大后不得命中旧解析")
        assertNull(cache.get("book", 100, 2000, 1), "文件被修改后不得命中旧解析")
        assertNull(cache.get("book", 100, 1000, 2), "解析版本升级后不得命中旧解析")
        assertNotNull(cache.get("book", 100, 1000, 1))
    }
}
