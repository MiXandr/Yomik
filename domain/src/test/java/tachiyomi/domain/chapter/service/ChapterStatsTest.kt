package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 0.0.5-3 统一章节统计：小说与漫画共用 [ChapterStats] / [chapterStatsOf]。
 */
class ChapterStatsTest {

    @Test
    fun `stats combine total read and missing from the displayed list`() {
        val stats = chapterStatsOf(
            numbers = listOf(1.0, 2.0, 4.0, -1.0, 4.5),
            readFlags = listOf(true, false, true, false, true),
        )
        stats.totalChapters shouldBe 5
        stats.readChapters shouldBe 3
        // 1,2,4 去重 → 缺口只有 3 这一章；-1（未知）忽略；4.5 按整数 4 归类。
        stats.missingChapters shouldBe 1
    }

    @Test
    fun `no missing chapters when numbering is contiguous or unknown`() {
        chapterStatsOf(listOf(1.0, 2.0, 3.0), listOf(false, false, false)).missingChapters shouldBe 0
        chapterStatsOf(listOf(-1.0, -1.0), listOf(false, true)).missingChapters shouldBe 0
        chapterStatsOf(emptyList(), emptyList()).missingChapters shouldBe 0
    }

    @Test
    fun `missing chapters are detected without any read chapter`() {
        val stats = chapterStatsOf(listOf(2.0, 5.0), listOf(false, false))
        // 只列出第 2、5 章：缺第 1 章（1 章）+ 第 3、4 章（2 章）= 3 章。
        stats.missingChapters shouldBe 3
    }

    @Test
    fun `progress fraction is read over total and safe for empty lists`() {
        chapterStatsOf(listOf(1.0, 2.0, 4.0, 5.0), listOf(true, true, false, false)).progress shouldBe 0.5f
        chapterStatsOf(emptyList(), emptyList()).progress shouldBe 0f
        // 已读数超出总数时夹取（防御性，不产生 >1 的进度）。
        ChapterStats(totalChapters = 2, readChapters = 5, missingChapters = 0).progress shouldBe 1f
    }
}
