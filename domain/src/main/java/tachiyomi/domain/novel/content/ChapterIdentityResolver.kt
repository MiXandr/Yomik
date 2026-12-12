package tachiyomi.domain.novel.content

import tachiyomi.domain.novel.model.NovelChapter

/**
 * 章节身份匹配（C-03，数据丢失）。
 *
 * ## 缺陷回顾
 *
 * `NovelRepositoryImpl.reconcileChapters` 曾用 `"relativePath#sortIndex"` 当章节身份。
 * 但 `sortIndex` 只是**排序位置**，不是身份：
 *
 * ```
 * 原目录: ch1 ch2 ch3 ch4
 * 用户插入一章: ch1 ch2 ch2b ch3 ch4
 * 新 sortIndex: 0   1   2    3   4
 * 旧 sortIndex: 0   1        2   3
 *               → ch3/ch4 的 key 从 "…#2/#3" 变成 "…#3/#4"
 *               → 旧行全部"键不存在"→ 删除 → 重建 read=false, position=0
 * ```
 *
 * 用户只是加了一章，后面所有章节的**已读状态与阅读进度全部归零**。
 *
 * ## 现在使用的身份（按优先级，逐级降级，**永不贸然删除**）
 *
 * 1. **稳定路径 + 标题**：目录型小说的 `relativePath` 唯一（文件就是身份）；
 *    单文件 TXT 的所有章节共享同一个路径，靠标题区分。规范化 = 去空白 + 忽略大小写。
 *    同一 (path, title) 出现多次时（如各卷都有"第1章"），按出现顺序逐一对齐。
 * 2. **位置对齐**：第 1 步没配上的，在同一路径分组内按 `sortIndex` 顺序一对一配对。
 *    这覆盖两类真实场景：
 *     - 重命名：文件路径变了（`ch5.txt` → `ch5-修订.txt`），内容与位置没变；
 *     - 解析器升级：整本书的章节标题全部改写，但章节数不变。
 *    两种情况下用户的进度都不该丢。
 * 3. **删除**：三步之后仍然没有配对的**旧行**，才判定为"章节确实被删除了"。
 *    这是保留正常删除能力的唯一出口 —— 它只在"新快照里确实没有对应章节"时触发。
 *
 * ## 为什么"位置对齐"放在最后而不是当主键
 *
 * 位置对齐是安全的**兜底**，但不能当主身份：一旦它成为主键，就退回到 C-03 的老问题
 * （插入一章导致后续全部错位）。先按内容身份配对，剩下的才按位置兜底，才能同时满足
 * "插入不丢进度"与"重命名/解析器升级也不丢进度"。
 */
object ChapterIdentityResolver {

    /** 匹配结果：每个新章节对应的旧行 id（`null` = 这是新增章节）。 */
    data class Result(
        /** 新章节下标 → 匹配到的旧章节 id（null 表示新增）。 */
        val existingIdByIncomingIndex: Map<Int, Long>,
        /** 匹配后仍未被任何新章节认领的旧行 id（= 确实被删除的章节）。 */
        val removedExistingIds: Set<Long>,
    )

    /**
     * @param existing 数据库里现有的章节行。
     * @param incoming 本轮扫描/解析得到的新章节列表（顺序即阅读顺序）。
     * @param byContent true = 整本书被移动/重命名过，路径前缀不可信，改用**basename** 比对。
     */
    fun match(
        existing: List<NovelChapter>,
        incoming: List<NovelChapter>,
        byContent: Boolean,
    ): Result {
        if (existing.isEmpty() || incoming.isEmpty()) {
            return Result(
                existingIdByIncomingIndex = emptyMap(),
                removedExistingIds = existing.mapTo(mutableSetOf()) { it.id },
            )
        }

        val matched = HashMap<Int, Long>(incoming.size)
        val claimedExisting = HashSet<Long>(existing.size)

        // ---- 第 1 步：稳定路径 + 规范化标题 ----
        // 同一 key 可能有多个（单文件 TXT 里重复标题、各卷都有"第1章"）：
        // 按 sortIndex 排队，逐个消费，保证"第几个同名"稳定。
        val existingByKey = existing
            .sortedBy { it.sortIndex }
            .groupByTo(LinkedHashMap()) { identityKey(it.relativePath, it.title, byContent) }

        incoming.forEachIndexed { index, chapter ->
            val key = identityKey(chapter.relativePath, chapter.title, byContent)
            val candidates = existingByKey[key]
            if (candidates != null) {
                val hit = candidates.firstOrNull { it.id !in claimedExisting }
                if (hit != null) {
                    matched[index] = hit.id
                    claimedExisting += hit.id
                }
            }
        }

        // ---- 第 2 步：仅按标题配对（覆盖"章节文件被重命名"）----
        // 用户把 `ch2.txt` 改名成 `ch2-修订.txt` 时路径变了、标题往往不变。
        // 只有当该标题在**剩余旧行**与**剩余新章节**里都唯一时才配对 ——
        // 否则"各卷都有第1章"这类重复标题会被随意合并，反而制造错配。
        val remainingExistingAfterStep1 = existing.filter { it.id !in claimedExisting }
        val remainingIncomingAfterStep1 = incoming.indices.filter { it !in matched }
        if (remainingExistingAfterStep1.isNotEmpty() && remainingIncomingAfterStep1.isNotEmpty()) {
            val existingByTitle = remainingExistingAfterStep1.groupBy { normalizeTitle(it.title) }
            val incomingByTitle = remainingIncomingAfterStep1.groupBy { normalizeTitle(incoming[it].title) }
            for ((title, indices) in incomingByTitle) {
                val candidates = existingByTitle[title] ?: continue
                if (candidates.size != 1 || indices.size != 1) continue
                val hit = candidates.single()
                matched[indices.single()] = hit.id
                claimedExisting += hit.id
            }
        }

        // ---- 第 3 步：同一路径分组内按位置兜底 ----
        // 覆盖两类场景：
        //  - 解析器升级把整本书的标题全部改写（路径不变、章节数与顺序不变）；
        //  - 同一目录内章节文件被改名且标题也变了。
        // 只在"两边都还有剩余"的分组里按顺序一对一配对，绝不抢走已配对的行。
        val remainingExistingByPath = existing
            .filter { it.id !in claimedExisting }
            .sortedBy { it.sortIndex }
            .groupBy { pathKey(it.relativePath, byContent) }
            .mapValues { it.value.toMutableList() }

        val remainingIncoming = incoming.indices
            .filter { it !in matched }
            .groupBy { pathKey(incoming[it].relativePath, byContent) }

        for ((path, indices) in remainingIncoming) {
            val pool = remainingExistingByPath[path] ?: continue
            for (index in indices) {
                val hit = pool.removeFirstOrNull() ?: break
                matched[index] = hit.id
                claimedExisting += hit.id
            }
        }

        return Result(
            existingIdByIncomingIndex = matched,
            removedExistingIds = existing
                .filterNot { it.id in claimedExisting }
                .mapTo(mutableSetOf()) { it.id },
        )
    }

    /** 路径部分：`byContent` 时忽略目录前缀（整本书移动/改名后前缀已变）。 */
    private fun pathKey(relativePath: String, byContent: Boolean): String =
        if (byContent) relativePath.substringAfterLast('/') else relativePath

    /** 身份键 = 路径 + 规范化标题。 */
    private fun identityKey(relativePath: String, title: String, byContent: Boolean): String =
        pathKey(relativePath, byContent) + '\u0000' + normalizeTitle(title)

    /**
     * 标题规范化：去首尾空白 + 折叠内部空白 + 忽略大小写。
     *
     * 只做这些 —— 不做"去掉第X章前缀"之类的激进去噪，否则"第1章 开始"与"第1章 结束"
     * 会被合并成同一个身份，反而制造误配对。
     */
    fun normalizeTitle(title: String): String =
        title.trim().replace(WHITESPACE, " ").lowercase()

    private val WHITESPACE = Regex("\\s+")
}
