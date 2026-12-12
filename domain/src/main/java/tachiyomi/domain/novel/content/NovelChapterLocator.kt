package tachiyomi.domain.novel.content

/**
 * 章节定位符（R-01）：把"当前读到哪一章"编码成一个**能唯一定位虚拟章节**的字符串。
 *
 * ## 缺陷回顾
 *
 * 单文件 TXT 被拆成 N 个虚拟章节，但每章的 `relativePath` / `filePath` 都是**同一个文件名**。
 * 阅读器保存进度时写入 `current_chapter_path = "书名.txt"`，于是：
 *
 *  - 详情页 `chapters.firstOrNull { it.relativePath == currentChapterPath }` 永远命中**第一章**；
 *  - 用户读到 3.4%，界面仍显示 `Current: 前言`；
 *  - 续读决策只能靠"猜"（阅读器内部按字节偏移反算，详情页没有这个能力）。
 *
 * ## 定位符格式
 *
 * ```
 * <relativePath>#<marker><payload>
 * ```
 *
 * - `#@<byteOffset>`：单文件 TXT 的虚拟章节，payload 是**章节起始字节偏移**。
 *   选字节偏移而不是序号，是因为它同时具备"稳定"与"可从进度重算"两个性质：
 *   - 稳定：章节内容没变时偏移不变，即使解析器把前面某章合并/拆分也不影响后面章节的定位；
 *   - 可重算：`reading_progress` 是整文件比例，乘以总字节数就是偏移，二者可以互相校验。
 * - `#e/<href>`：EPUB 的章节内部路径（`internalHref`）。EPUB 的 href 本来唯一，
 *   这里只是把"路径就是 href"的既有行为显式化，避免与单文件 TXT 混淆。
 * - 没有 `#` 标记：**旧数据**。只有相对路径，可能是：
 *   - 目录型小说的某一章（路径唯一，直接可用）；
 *   - 单文件 TXT（路径不唯一 —— 由 [legacyFallbackIndex] 按进度反算）。
 *
 * ## 为什么不用数据库新列
 *
 * 新增 `current_chapter_sort_index` 需要 schema 迁移（用户数据风险），而本缺陷所需的信息
 * （章节起始字节偏移）**已经在阅读器里算出来了**，只是没被保存。把它编码进既有
 * `current_chapter_path` 列，既不需要迁移、也不改变任何既有语义：
 * 旧代码读到带标记的值只当成"找不到的路径"（本来也找不到），新代码则能精确解析。
 */
object NovelChapterLocator {

    /** 单文件 TXT 虚拟章节的标记。 */
    private const val BYTE_OFFSET_MARKER = "#@"

    /** EPUB 章节的标记。 */
    private const val HREF_MARKER = "#e/"

    /** 解析结果。 */
    sealed interface Target {
        /**
         * 单文件 TXT 的虚拟章节：按 [byteOffset] 在章节表里定位。
         *
         * @param chapterIndex 若调用方已经知道章节表，可直接用这个索引（见 [resolveIndex]）。
         */
        data class TxtOffset(val relativePath: String, val byteOffset: Long) : Target

        /** EPUB 章节：按 [href] 定位。 */
        data class EpubHref(val relativePath: String, val href: String) : Target

        /**
         * 旧数据/目录型小说：只有路径。[unique] 表示该路径在章节表里是否唯一
         * （true = 路径本身就是身份；false = 单文件 TXT 的旧记录，需要按进度反算）。
         */
        data class PathOnly(val relativePath: String) : Target
    }

    /** 单文件 TXT 的虚拟章节 → 定位符。 */
    fun forTxtOffset(relativePath: String, byteOffset: Long): String =
        "$relativePath$BYTE_OFFSET_MARKER${byteOffset.coerceAtLeast(0)}"

    /** EPUB 章节 → 定位符。 */
    fun forEpubHref(relativePath: String, href: String): String =
        "$relativePath$HREF_MARKER$href"

    /** 目录型小说 / 路径唯一的情况 → 直接是相对路径（与既有数据格式完全一致）。 */
    fun forPath(relativePath: String): String = relativePath

    /**
     * 解析定位符。
     *
     * 判定顺序很重要：先看标记，再退回纯路径 —— 保证带标记的新值不会被误当成
     * "路径里恰好有 #" 的旧值。
     */
    fun parse(value: String?): Target? {
        if (value.isNullOrBlank()) return null

        val offsetIdx = value.lastIndexOf(BYTE_OFFSET_MARKER)
        if (offsetIdx > 0) {
            val path = value.substring(0, offsetIdx)
            val offset = value.substring(offsetIdx + BYTE_OFFSET_MARKER.length).toLongOrNull()
            if (path.isNotBlank() && offset != null) {
                return Target.TxtOffset(path, offset)
            }
        }

        val hrefIdx = value.lastIndexOf(HREF_MARKER)
        if (hrefIdx > 0) {
            val path = value.substring(0, hrefIdx)
            val href = value.substring(hrefIdx + HREF_MARKER.length)
            if (path.isNotBlank() && href.isNotBlank()) {
                return Target.EpubHref(path, href)
            }
        }

        return Target.PathOnly(value)
    }

    /**
     * 把定位符解析成章节表里的下标；解析不出来返回 null（调用方自己决定回退策略）。
     *
     * @param starts 章节的起始偏移（与 [chapterCount] 同长，按阅读顺序）。
     *               单文件 TXT 用字节偏移；不知道偏移时传 null。
     */
    fun resolveIndex(
        value: String?,
        relativePath: String?,
        chapterPaths: List<String>,
        starts: List<Long>? = null,
    ): Int? {
        return when (val target = parse(value)) {
            null -> null
            is Target.EpubHref -> chapterPaths.indexOfFirst { it == target.href }.takeIf { it >= 0 }
            is Target.TxtOffset -> {
                if (starts == null || starts.isEmpty()) return null
                // 精确命中优先。
                starts.indexOfFirst { it == target.byteOffset }.takeIf { it >= 0 }
                    // 偏移落在两章之间（解析版本差异/文件被编辑）：取"包含该偏移的那一章"，
                    // 即最后一个 start <= offset 的章节。绝不返回 -1 把用户丢回第一章。
                    ?: starts.indexOfLast { it <= target.byteOffset }.takeIf { it >= 0 }
            }
            is Target.PathOnly -> {
                // 目录型小说：路径唯一 → 直接命中。
                val exact = chapterPaths.indexOfFirst { it == target.relativePath }
                if (exact >= 0) return exact
                // 单文件 TXT 的旧记录：所有章节共享同一路径，路径本身无法定位。
                // 返回第一个命中（= 第一章）与旧行为一致，**但**调用方应优先用
                // [legacyFallbackIndex] 按进度反算，避免继续显示错章节。
                chapterPaths.indexOfFirst { it == relativePath }.takeIf { it >= 0 }
            }
        }
    }

    /**
     * 旧记录（没有定位符）的兜底：按整本进度反算章节下标。
     *
     * 使用全应用统一的 [NovelProgress.resolve] 口径，与阅读器续读、
     * 底部百分比、搜索结果完全一致 —— 不会出现"详情页说第 3 章、阅读器打开第 5 章"。
     */
    fun legacyFallbackIndex(progress: Double, chapterCount: Int): Int? {
        if (chapterCount <= 0) return null
        // 进度为 0 且没有定位信息：确实就是"还没开始读"，第一章是正确答案。
        return NovelProgress.resolve(progress, chapterCount).chapterIndex
    }
}
