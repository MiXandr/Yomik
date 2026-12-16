package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.model.NovelChapter

/**
 * C-03（数据丢失）：章节目录**中间插入/删除一章**后，其余章节的身份必须保持不变。
 *
 * ## 缺陷模型
 *
 * 旧实现用 `relativePath#sortIndex` 当章节身份。`sortIndex` 是**排序位置**，插入一章后
 * 后面所有章节的位置全部平移，于是它们的 key 都"不再存在"→ 旧行被删除 → 新行以
 * `read=false, position=0` 重建 → **已读状态与阅读进度归零**。
 *
 * ## 本测试锁定的契约
 *
 * 1. 中间插入一章 → 原有章节全部匹配到原 id（read/position 不动），只有新章是新增；
 * 2. 中间删除一章 → 只有被删的那一行进入"删除集合"，其余原样保留；
 * 3. 重命名一章（路径变化）→ 按同路径分组的位置兜底仍然匹配，进度不丢；
 * 4. 解析器改写全部标题 → 位置兜底仍然匹配（章节数不变即视为同一批章节）；
 * 5. 真实删除（章少了且对不上）→ 仍然进入删除集合（**不能**为了安全禁掉正常删除）；
 * 6. 完全相同 → 全部匹配、无新增、无删除。
 */
class ChapterIdentityResolverTest {

    private fun chapter(
        id: Long,
        path: String,
        title: String,
        sortIndex: Long,
        read: Boolean = false,
        position: Double = 0.0,
    ) = NovelChapter(
        id = id,
        novelId = 1L,
        title = title,
        volume = null,
        volumeIndex = null,
        relativePath = path,
        sortIndex = sortIndex,
        sizeBytes = 100,
        lastModified = 1_000,
        read = read,
        position = position,
    )

    // ---------------------------------------------------- 1. 目录型小说：中间插入

    @Test
    fun `inserting a chapter in the middle keeps every existing chapter identity`() {
        // 用户原本有 ch1..ch4，读到 ch3。
        val existing = listOf(
            chapter(1, "ch1.txt", "第一章", 0, read = true),
            chapter(2, "ch2.txt", "第二章", 1, read = true),
            chapter(3, "ch3.txt", "第三章", 2, position = 0.42),
            chapter(4, "ch4.txt", "第四章", 3),
        )
        // 在第二章后面插入一章：ch3/ch4 的 sortIndex 变成 3/4。
        val incoming = listOf(
            chapter(0, "ch1.txt", "第一章", 0),
            chapter(0, "ch2.txt", "第二章", 1),
            chapter(0, "ch2b.txt", "第二章外传", 2),
            chapter(0, "ch3.txt", "第三章", 3),
            chapter(0, "ch4.txt", "第四章", 4),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        // 原四章全部按路径命中（不是按 sortIndex！）。
        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.existingIdByIncomingIndex[3] shouldBe 3L // ch3：位置从 2 变成 3，身份不变
        result.existingIdByIncomingIndex[4] shouldBe 4L // ch4：位置从 3 变成 4，身份不变
        // 新章没有旧行。
        result.existingIdByIncomingIndex[2] shouldBe null
        // 没有任何章节被删除 → 进度不可能丢。
        result.removedExistingIds shouldBe emptySet()
    }

    // ---------------------------------------------------- 2. 中间删除一章

    @Test
    fun `deleting one chapter only removes that row`() {
        val existing = listOf(
            chapter(1, "ch1.txt", "第一章", 0),
            chapter(2, "ch2.txt", "第二章", 1, position = 0.5),
            chapter(3, "ch3.txt", "第三章", 2),
        )
        val incoming = listOf(
            chapter(0, "ch1.txt", "第一章", 0),
            chapter(0, "ch3.txt", "第三章", 1), // ch2 被删，ch3 位置从 2 变成 1
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 3L // ch3 保住身份
        // 只有 ch2 被删。
        result.removedExistingIds shouldBe setOf(2L)
    }

    // ---------------------------------------------------- 3. 重命名（路径变化）

    @Test
    fun `renaming a chapter keeps its identity`() {
        val existing = listOf(
            chapter(1, "ch1.txt", "第一章", 0),
            chapter(2, "ch2.txt", "第二章", 1, read = true, position = 0.8),
            chapter(3, "ch3.txt", "第三章", 2),
        )
        // 第二章改名为 ch2-修订.txt（标题没变）
        val incoming = listOf(
            chapter(0, "ch1.txt", "第一章", 0),
            chapter(0, "ch2-修订.txt", "第二章", 1),
            chapter(0, "ch3.txt", "第三章", 2),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        // 路径变了但标题唯一且未变 → 第 2 步按标题配对，**进度保住**。
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.existingIdByIncomingIndex[2] shouldBe 3L
        result.removedExistingIds shouldBe emptySet()
    }

    @Test
    fun `rename plus retitle still keeps neighbours intact`() {
        // 路径与标题**同时**变化的单章：无法可靠判定是"改名"还是"删旧加新"，
        // 采取保守策略（该章计为新增 + 旧行删除），但**其它章节绝不受牵连**。
        val existing = listOf(
            chapter(1, "ch1.txt", "第一章", 0),
            chapter(2, "ch2.txt", "第二章", 1, read = true),
            chapter(3, "ch3.txt", "第三章", 2),
        )
        val incoming = listOf(
            chapter(0, "ch1.txt", "第一章", 0),
            chapter(0, "ch2-修订.txt", "第二版", 1),
            chapter(0, "ch3.txt", "第三章", 2),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[2] shouldBe 3L
        // ch3（第三章）完好无损 —— C-03 的核心：改一章不连累后面所有章节。
        result.removedExistingIds.contains(3L) shouldBe false
    }

    // ---------------------------------------------------- 4. 解析器改写全部标题

    @Test
    fun `parser renaming every title keeps identities via positional fallback`() {
        // 单文件 TXT：所有章节共享同一路径，靠标题区分。
        val path = "book.txt"
        val existing = listOf(
            chapter(1, path, "前言", 0, read = true),
            chapter(2, path, "第一章 开始", 1, position = 0.5),
            chapter(3, path, "第二章 继续", 2),
        )
        // 解析器升级后标题全部改写（加了书名前缀），章节数与顺序不变。
        val incoming = listOf(
            chapter(0, path, "《书》前言", 0),
            chapter(0, path, "《书》第一章 开始", 1),
            chapter(0, path, "《书》第二章 继续", 2),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        // 第 1 步（path+title）全部失配 → 第 2 步按位置一一配对，身份全部保住。
        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.existingIdByIncomingIndex[2] shouldBe 3L
        result.removedExistingIds shouldBe emptySet()
    }

    @Test
    fun `duplicate titles are paired in order without stealing rows`() {
        // 各卷都叫"第1章"：同名章节必须按出现顺序逐个消费，不能全落到同一行。
        val existing = listOf(
            chapter(1, "vol1/ch1.txt", "第1章", 0, read = true),
            chapter(2, "vol2/ch1.txt", "第1章", 1, position = 0.3),
        )
        val incoming = listOf(
            chapter(0, "vol1/ch1.txt", "第1章", 0),
            chapter(0, "vol2/ch1.txt", "第1章", 1),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.removedExistingIds shouldBe emptySet()
    }

    // ---------------------------------------------------- 5. 真实删除仍然生效

    @Test
    fun `a genuinely removed chapter is still deleted`() {
        // 反向保护：不能"为了安全"把删除永久禁掉。
        val existing = listOf(
            chapter(1, "ch1.txt", "第一章", 0),
            chapter(2, "ch2.txt", "第二章", 1),
        )
        val incoming = listOf(chapter(0, "ch1.txt", "第一章", 0))

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.removedExistingIds shouldBe setOf(2L)
    }

    @Test
    fun `shrinking a single-file txt removes only the missing tail chapters`() {
        val path = "book.txt"
        val existing = listOf(
            chapter(1, path, "第一章", 0),
            chapter(2, path, "第二章", 1),
            chapter(3, path, "第三章", 2),
        )
        // 文件被截断，只剩前两章。
        val incoming = listOf(
            chapter(0, path, "第一章", 0),
            chapter(0, path, "第二章", 1),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = false)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.removedExistingIds shouldBe setOf(3L)
    }

    // ---------------------------------------------------- 6. 完全一致

    @Test
    fun `identical chapter sets match completely with no changes`() {
        val chapters = listOf(
            chapter(1, "ch1.txt", "第一章", 0),
            chapter(2, "ch2.txt", "第二章", 1),
        )
        val result = ChapterIdentityResolver.match(chapters, chapters, byContent = false)

        result.existingIdByIncomingIndex shouldBe mapOf(0 to 1L, 1 to 2L)
        result.removedExistingIds shouldBe emptySet()
    }

    // ---------------------------------------------------- 7. 移动整本书（byContent）

    @Test
    fun `moving the whole novel matches by basename`() {
        // 整本书移进子目录：目录前缀变了，basename 未变。
        val existing = listOf(
            chapter(1, "novel/ch1.txt", "第一章", 0, read = true),
            chapter(2, "novel/ch2.txt", "第二章", 1, position = 0.6),
        )
        val incoming = listOf(
            chapter(0, "author/series/ch1.txt", "第一章", 0),
            chapter(0, "author/series/ch2.txt", "第二章", 1),
        )

        val result = ChapterIdentityResolver.match(existing, incoming, byContent = true)

        result.existingIdByIncomingIndex[0] shouldBe 1L
        result.existingIdByIncomingIndex[1] shouldBe 2L
        result.removedExistingIds shouldBe emptySet()
    }

    // ---------------------------------------------------- 8. 边界

    @Test
    fun `empty incoming marks all existing as removed`() {
        val existing = listOf(chapter(1, "ch1.txt", "第一章", 0))
        val result = ChapterIdentityResolver.match(existing, emptyList(), byContent = false)
        result.existingIdByIncomingIndex shouldBe emptyMap()
        result.removedExistingIds shouldBe setOf(1L)
    }

    @Test
    fun `title normalization ignores case and collapsing whitespace`() {
        ChapterIdentityResolver.normalizeTitle("  Chapter   One  ") shouldBe "chapter one"
        ChapterIdentityResolver.normalizeTitle("第一章") shouldBe "第一章"
        // 不同标题不能被合并。
        (
            ChapterIdentityResolver.normalizeTitle("第一章 开始") ==
                ChapterIdentityResolver.normalizeTitle("第一章 结束")
            ) shouldBe false
    }

    @Test
    fun `title normalization keeps chapter number prefixes distinct`() {
        // 不能为了"去噪"把"第1章"与"第1章 番外"当成同一章 —— 那会造成误配对。
        val a = ChapterIdentityResolver.normalizeTitle("第1章")
        val b = ChapterIdentityResolver.normalizeTitle("第1章 番外")
        (a == b) shouldBe false
    }
}
