package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 0.0.5-3 小说章节编号识别：统一章节管理不能破坏小说自身基于标题的编号规则。
 */
class NovelChapterNumbersTest {

    @Test
    fun `recognizes chinese numbered chapter titles in arabic and chinese numerals`() {
        NovelChapterNumbers.fromTitle("第1章 月下") shouldBe 1.0
        NovelChapterNumbers.fromTitle("第一章 元老") shouldBe 1.0
        NovelChapterNumbers.fromTitle("第一百零一章 归来") shouldBe 101.0
        NovelChapterNumbers.fromTitle("第 12 回 大战") shouldBe 12.0
        NovelChapterNumbers.fromTitle("第二十节 尾声之前") shouldBe 20.0
        NovelChapterNumbers.fromTitle("第三话 相遇") shouldBe 3.0
        // 纯数字位（一〇一）也应按 101 解析，而不是被当成 1+0+1。
        NovelChapterNumbers.fromTitle("第一〇一章") shouldBe 101.0
        // 全角数字等价。
        NovelChapterNumbers.fromTitle("第１２章 测试") shouldBe 12.0
    }

    @Test
    fun `recognizes english chapter and part markers used by EPUB TOC titles`() {
        NovelChapterNumbers.fromTitle("Chapter 3 The Road") shouldBe 3.0
        NovelChapterNumbers.fromTitle("CHAPTER 12") shouldBe 12.0
        NovelChapterNumbers.fromTitle("Ch. 7 - Interlude") shouldBe 7.0
        NovelChapterNumbers.fromTitle("Part 0609") shouldBe 609.0
        // 小数按原值返回，缺章计算时由 missingChaptersCount 取整数部分（与漫画一致）。
        NovelChapterNumbers.fromTitle("Chapter 12.5") shouldBe 12.5
    }

    @Test
    fun `unnumbered markers volumes and unrelated titles are unknown`() {
        // 与阅读器/TXT 解析器一致的“无编号”章节：不参与缺章计算（等价漫画的 -1）。
        NovelChapterNumbers.fromTitle("前言") shouldBe null
        NovelChapterNumbers.fromTitle("序章 开始") shouldBe null
        NovelChapterNumbers.fromTitle("番外 后日谈") shouldBe null
        // 卷/部/篇是结构级标记，不当作章节编号。
        NovelChapterNumbers.fromTitle("第一卷 风云") shouldBe null
        NovelChapterNumbers.fromTitle("第二部 归途") shouldBe null
        NovelChapterNumbers.fromTitle("正文") shouldBe null
        NovelChapterNumbers.fromTitle("") shouldBe null
        // 标题中间出现“第3章”不算（必须从标题开头识别，避免引用章节被误当成本章编号）。
        NovelChapterNumbers.fromTitle("回顾第3章的内容") shouldBe null
    }

    @Test
    fun `absurdly large numbers are rejected instead of producing bogus gaps`() {
        NovelChapterNumbers.fromTitle("第99999999章") shouldBe null
        NovelChapterNumbers.fromTitle("Chapter 99999999") shouldBe null
    }

    @Test
    fun `missing chapters count reuses the shared manga gap algorithm on parsed titles`() {
        val titles = listOf(
            "前言",
            "第一章 开始",
            "第二章 继续",
            "第四章 归来",
            "番外",
        )
        // 解析出 1、2、4 → 缺第 3 章（1 章）；前言/番外未知，被忽略。
        NovelChapterNumbers.missingChaptersCount(titles) shouldBe 1

        val complete = listOf("Part 0001", "Part 0002", "Part 0003")
        NovelChapterNumbers.missingChaptersCount(complete) shouldBe 0

        // 没有任何可识别编号的小说：缺章数恒为 0（不误报）。
        NovelChapterNumbers.missingChaptersCount(listOf("序", "正文", "后记")) shouldBe 0
    }

    @Test
    fun `duplicate chapter numbers across volumes are not counted as missing`() {
        val titles = listOf("第一章 第一卷", "第二章", "第一章 第二卷", "第二章", "第三章")
        // 编号为 1,2,1,2,3 → 去重后 1,2,3，无缺章（各卷重复的编号不会被当成缺章）。
        NovelChapterNumbers.missingChaptersCount(titles) shouldBe 0
    }
}
