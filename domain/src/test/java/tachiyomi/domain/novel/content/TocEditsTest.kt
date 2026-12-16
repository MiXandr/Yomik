package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TocEditsTest {

    private fun toc(vararg titles: String): List<NovelChapterIndex> =
        titles.mapIndexed { i, t ->
            NovelChapterIndex(title = t, order = i, startByte = i * 10L, endByte = i * 10L + 10L)
        }

    private fun titles(result: TocEditResult): List<String> = result.chapters.map { it.title }

    @Test
    fun `no edits returns input unchanged`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(input, emptyList())
        titles(result) shouldBe listOf("第一章", "第二章", "第三章")
        result.merged shouldBe emptyMap()
    }

    @Test
    fun `rename chapter`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(input, listOf(ChapterEdit(order = 1, newTitle = "改名章")))
        titles(result) shouldBe listOf("第一章", "改名章", "第三章")
    }

    @Test
    fun `delete chapter`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(input, listOf(ChapterEdit(order = 1, deleted = true)))
        titles(result) shouldBe listOf("第一章", "第三章")
    }

    @Test
    fun `reorder chapters`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(
            input,
            listOf(ChapterEdit(order = 0, newOrder = 2), ChapterEdit(order = 2, newOrder = 0)),
        )
        titles(result) shouldBe listOf("第三章", "第二章", "第一章")
    }

    @Test
    fun `merge chapters keeps target and records merged orders`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(
            input,
            listOf(ChapterEdit(order = 1, mergeIntoOrder = 0)),
        )
        // 第二章并入第一章：列表中只剩两章，第一章标记合并了 order 1。
        titles(result) shouldBe listOf("第一章", "第三章")
        result.merged shouldBe mapOf(0 to listOf(1))
    }

    @Test
    fun `splitAfter is recorded without changing the list`() {
        val input = toc("第一章", "第二章", "第三章")
        val result = TocEdits.apply(input, listOf(ChapterEdit(order = 1, splitAfter = true)))
        titles(result) shouldBe listOf("第一章", "第二章", "第三章")
        result.splitAfter shouldBe listOf(1)
    }

    @Test
    fun `combined edits apply in one pass`() {
        val input = toc("前言", "第一章", "第二章", "第三章", "尾声")
        val result = TocEdits.apply(
            input,
            listOf(
                ChapterEdit(order = 0, deleted = true),
                ChapterEdit(order = 1, mergeIntoOrder = 2),
                ChapterEdit(order = 4, newTitle = "后记"),
                ChapterEdit(order = 3, newOrder = 0),
            ),
        )
        // 前言删除；第一章并入第二章；尾声改名后记；第三章调到最前。
        titles(result) shouldBe listOf("第三章", "第二章", "后记")
        result.merged shouldBe mapOf(2 to listOf(1))
    }
}
