package tachiyomi.domain.novel.content

/**
 * In-memory LRU cache of parsed novel content, keyed by the source file fingerprint
 * (path + size + last-modified) plus [TxtNovelParser.PARSE_VERSION]. A file that has not changed
 * reuses its previous parse result instead of re-parsing a potentially huge TXT.
 *
 * ## 为什么除了条目数还要有字节预算
 *
 * 每条的值是 `ParsedNovel`，其中 `text` 是**整本解码后的文本**（Java `String` 为 UTF-16，
 * 1 char ≈ 2 字节）。只按条目数（[maxEntries]）淘汰时，最坏情况常驻量级 = 条目数 × 单本大小，
 * 对小内存设备是实打实的 OOM 风险。因此同时限制"条数"与"字符总量"
 * （[maxTotalChars]，按 Java char 计，与堆占用同量级）。
 *
 * 该 cache 是 `Injekt` 单例，阅读器与全文搜索**共用**，所以两个上限都必须全局生效。
 */
class NovelContentCache(
    private val maxEntries: Int = 64,
    /**
     * 全部缓存条目累计的字符上限。默认 1200 万 char ≈ 24MB UTF-16 文本
     * （不含章节列表等结构开销），对 4MB 级 TXT 而言约等于 3 本。
     */
    private val maxTotalChars: Long = 12_000_000L,
) {

    private data class Key(val path: String, val size: Long, val lastModified: Long, val version: Int)

    /** 当前累计字符数（与 [map] 同步维护，避免每次淘汰都遍历求和）。 */
    private var totalChars: Long = 0

    private val map = object : LinkedHashMap<Key, ParsedNovel>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ParsedNovel>?): Boolean {
            if (eldest == null) return false
            val overEntries = size > maxEntries
            val overChars = totalChars > maxTotalChars
            if ((overEntries || overChars) && size > 1) {
                totalChars -= eldest.value.text.length.toLong()
                return true
            }
            return false
        }
    }

    @Synchronized
    fun get(path: String, size: Long, lastModified: Long, version: Int): ParsedNovel? {
        return map[Key(path, size, lastModified, version)]
    }

    @Synchronized
    fun put(path: String, size: Long, lastModified: Long, version: Int, parsed: ParsedNovel) {
        val key = Key(path, size, lastModified, version)
        map.remove(key)?.let { totalChars -= it.text.length.toLong() }
        totalChars += parsed.text.length.toLong()
        map[key] = parsed
    }
}
