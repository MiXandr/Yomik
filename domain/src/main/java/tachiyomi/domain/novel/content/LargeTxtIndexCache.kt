package tachiyomi.domain.novel.content

/**
 * In-memory LRU cache of large-TXT byte indexes, keyed by the source file fingerprint
 * (path + size + last-modified) plus [TxtNovelParser.PARSE_VERSION]. Unlike [NovelContentCache],
 * this holds only the small byte-offset chapter table — never the decoded text — so many large
 * files can be indexed without exhausting the heap.
 */
class LargeTxtIndexCache(
    private val maxEntries: Int = 64,
) {

    private data class Key(val path: String, val size: Long, val lastModified: Long, val version: Int)

    private val map = object : LinkedHashMap<Key, LargeTxtIndex>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, LargeTxtIndex>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(path: String, size: Long, lastModified: Long, version: Int): LargeTxtIndex? {
        return map[Key(path, size, lastModified, version)]
    }

    @Synchronized
    fun put(path: String, size: Long, lastModified: Long, version: Int, index: LargeTxtIndex) {
        map[Key(path, size, lastModified, version)] = index
    }
}
