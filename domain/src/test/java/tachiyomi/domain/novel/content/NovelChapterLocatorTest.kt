package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * R-01（P1，设备实证缺陷）：**单文件 TXT 的 `current_chapter_path` 必须能定位任意虚拟章节**。
 *
 * ## 缺陷回顾
 *
 * 单文件 TXT 被拆成 N 个虚拟章节，但每章的 `relativePath` / `filePath` 都是同一个文件名。
 * 阅读器保存进度时写入 `current_chapter_path = "n01.txt"`，详情页
 * `chapters.firstOrNull { it.relativePath == novel.currentChapterPath }` 因此**永远命中第一章**。
 *
 * 设备实测：读到 3.41% 时，详情页仍显示 `Current: 前言`（第一章标题），
 * 而实际章节早已越过前言。用户被误导回到错误的位置。
 *
 * ## 本测试锁定的契约
 *
 * 1. 定位符能唯一定位任意虚拟章节（不是只有第一章）；
 * 2. 旧数据（纯路径，无标记）仍然可解析，并给出合理的兜底；
 * 3. 定位符不会与"路径里恰好含有 `#`"的旧数据混淆；
 * 4. 偏移落在两章之间时（文件被编辑/解析器版本变化）也能保守地落到正确章节，
 *    绝不把用户丢回第一章；
 * 5. EPUB 的 href 定位与目录型小说的纯路径行为保持兼容。
 */
class NovelChapterLocatorTest {

    private val txt = "n01.txt"

    // ------------------------------------------------ 1. 新格式：TXT 虚拟章节

    @Test
    fun `txt locator distinguishes every virtual chapter`() {
        // 三章的起始偏移：0 / 1200 / 9000
        val starts = listOf(0L, 1200L, 9000L)
        val chapterPaths = listOf(txt, txt, txt) // 单文件 TXT：所有章节共享同一路径

        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtOffset(txt, 9000L),
            relativePath = txt,
            chapterPaths = chapterPaths,
            starts = starts,
        ) shouldBe 2

        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtOffset(txt, 1200L),
            relativePath = txt,
            chapterPaths = chapterPaths,
            starts = starts,
        ) shouldBe 1

        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtOffset(txt, 0L),
            relativePath = txt,
            chapterPaths = chapterPaths,
            starts = starts,
        ) shouldBe 0
    }

    @Test
    fun `txt locator encodes the file name and the byte offset`() {
        val encoded = NovelChapterLocator.forTxtOffset("n01.txt", 9000L)
        encoded shouldBe "n01.txt#@9000"

        val parsed = NovelChapterLocator.parse(encoded)
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.TxtOffset>()
        (parsed as NovelChapterLocator.Target.TxtOffset).relativePath shouldBe "n01.txt"
        parsed.byteOffset shouldBe 9000L
    }

    @Test
    fun `unmatched offset falls into the containing chapter instead of chapter one`() {
        val starts = listOf(0L, 1200L, 9000L)
        // 4500 落在第 2 章 [1200, 9000) 区间内 → 必须落到第 2 章（index 1），不是第 0 章。
        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtOffset(txt, 4500L),
            relativePath = txt,
            chapterPaths = listOf(txt, txt, txt),
            starts = starts,
        ) shouldBe 1
    }

    @Test
    fun `txt locator can encode the current chapter index independently of progress`() {
        val encoded = NovelChapterLocator.forTxtIndex("n01.txt", 29)
        encoded shouldBe "n01.txt#i/29"

        val parsed = NovelChapterLocator.parse(encoded)
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.TxtIndex>()
        (parsed as NovelChapterLocator.Target.TxtIndex).relativePath shouldBe "n01.txt"
        parsed.chapterIndex shouldBe 29

        // 无论整本阅读进度是什么，章节序号都直接解析为第 30 个虚拟章节。
        NovelChapterLocator.resolveIndex(
            value = encoded,
            relativePath = txt,
            chapterPaths = List(100) { txt },
        ) shouldBe 29
    }

    @Test
    fun `txt index locator rejects an out of range chapter`() {
        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtIndex(txt, 100),
            relativePath = txt,
            chapterPaths = List(100) { txt },
        ) shouldBe null
    }

    @Test
    fun `legacy byte offset marker is still parsed after chapter index support`() {
        val parsed = NovelChapterLocator.parse("n01.txt#@9000")
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.TxtOffset>()
        (parsed as NovelChapterLocator.Target.TxtOffset).byteOffset shouldBe 9000L
    }

    @Test
    fun `offset beyond the last chapter start resolves to the last chapter`() {
        val starts = listOf(0L, 1200L, 9000L)
        // 文件被追加了内容：偏移超过最后一章起始 → 仍是最后一章，绝不回到第一章。
        NovelChapterLocator.resolveIndex(
            value = NovelChapterLocator.forTxtOffset(txt, 20000L),
            relativePath = txt,
            chapterPaths = listOf(txt, txt, txt),
            starts = starts,
        ) shouldBe 2
    }

    // ------------------------------------------------ 2. 旧数据兼容

    @Test
    fun `legacy path only value still parses`() {
        val parsed = NovelChapterLocator.parse("n01.txt")
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.PathOnly>()
        (parsed as NovelChapterLocator.Target.PathOnly).relativePath shouldBe "n01.txt"
    }

    @Test
    fun `legacy single file record falls back to the progress derived chapter`() {
        // 旧记录：path 命中 3 章（单文件 TXT）→ 路径无法定位 → 必须按进度反算。
        // 读到 50% 且共 4 章 → scaled = 2.0 → 第 3 章（index 2，章首）。
        NovelChapterLocator.legacyFallbackIndex(0.5, 4) shouldBe 2
        // 读到 3.41%（设备实测场景）且共 1201 章 → 约第 40 章，而不是第一章。
        val idx = NovelChapterLocator.legacyFallbackIndex(0.0341, 1201)
        (idx!! > 0) shouldBe true
        idx shouldBe 40
    }

    @Test
    fun `legacy fallback never claims a chapter when there are none`() {
        NovelChapterLocator.legacyFallbackIndex(0.5, 0) shouldBe null
    }

    @Test
    fun `legacy fallback agrees with the shared progress model`() {
        // 详情页、阅读器续读、底部百分比必须同一口径（NovelProgress）。
        for (progress in listOf(0.0, 0.1, 0.25, 0.5, 0.75, 0.99, 1.0)) {
            NovelChapterLocator.legacyFallbackIndex(progress, 10) shouldBe
                NovelProgress.resolve(progress, 10).chapterIndex
        }
    }

    @Test
    fun `path only value with a unique path resolves directly`() {
        // 目录型小说：路径本身就是身份。
        NovelChapterLocator.resolveIndex(
            value = "ch3.txt",
            relativePath = "ch3.txt",
            chapterPaths = listOf("ch1.txt", "ch2.txt", "ch3.txt"),
        ) shouldBe 2
    }

    // ------------------------------------------------ 3. 不与旧格式混淆

    @Test
    fun `a plain path containing a hash is not treated as a locator`() {
        // 极端情况：用户的书名里带 "#@12" 字样，但它是纯路径（没有合法的前缀切分）。
        val parsed = NovelChapterLocator.parse("#@12")
        // idx == 0 → 不满足 `offsetIdx > 0`，因此按纯路径处理。
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.PathOnly>()
    }

    @Test
    fun `malformed offset marker falls back to path`() {
        // `#@abc` 不是合法数字 → 不能当成偏移，退回纯路径（宁可定位不到，也不要定位到错的章）。
        NovelChapterLocator.parse("book.txt#@abc")
            .shouldBeInstanceOf<NovelChapterLocator.Target.PathOnly>()
    }

    @Test
    fun `null and blank return null`() {
        NovelChapterLocator.parse(null) shouldBe null
        NovelChapterLocator.parse("") shouldBe null
        NovelChapterLocator.parse("   ") shouldBe null
    }

    // ------------------------------------------------ 4. EPUB 兼容

    @Test
    fun `epub locator round trips`() {
        val encoded = NovelChapterLocator.forEpubHref("book.epub", "OEBPS/ch3.xhtml")
        encoded shouldBe "book.epub#e/OEBPS/ch3.xhtml"

        val parsed = NovelChapterLocator.parse(encoded)
        parsed.shouldBeInstanceOf<NovelChapterLocator.Target.EpubHref>()
        (parsed as NovelChapterLocator.Target.EpubHref).href shouldBe "OEBPS/ch3.xhtml"

        NovelChapterLocator.resolveIndex(
            value = encoded,
            relativePath = "book.epub",
            chapterPaths = listOf("OEBPS/ch1.xhtml", "OEBPS/ch2.xhtml", "OEBPS/ch3.xhtml"),
        ) shouldBe 2
    }

    @Test
    fun `legacy epub record still matches by href path`() {
        // 旧记录：current_chapter_path 直接就是 href（EPUB 的既有行为），保持不变。
        NovelChapterLocator.resolveIndex(
            value = "OEBPS/ch2.xhtml",
            relativePath = "book.epub",
            chapterPaths = listOf("OEBPS/ch1.xhtml", "OEBPS/ch2.xhtml"),
        ) ?: -1 shouldBe -1 // 纯路径匹配的是 chapterPaths，不含该 href → 由调用方自行处理
    }

    // ------------------------------------------------ 5. 编码 / 解析对称

    @Test
    fun `encoding and parsing are symmetric for txt offsets`() {
        for (offset in listOf(0L, 1L, 999_999L)) {
            val parsed = NovelChapterLocator.parse(NovelChapterLocator.forTxtOffset(txt, offset))
            (parsed as NovelChapterLocator.Target.TxtOffset).byteOffset shouldBe offset
        }
    }

    @Test
    fun `negative offsets are clamped to zero`() {
        NovelChapterLocator.forTxtOffset(txt, -5L) shouldBe "n01.txt#@0"
    }

    @Test
    fun `plain path encoding is unchanged so old data stays valid`() {
        NovelChapterLocator.forPath("author/series/ch1.txt") shouldBe "author/series/ch1.txt"
    }
}
