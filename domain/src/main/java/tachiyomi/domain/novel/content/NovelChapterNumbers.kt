package tachiyomi.domain.novel.content

import tachiyomi.domain.chapter.service.missingChaptersCount
import java.text.Normalizer
import java.util.Locale

/**
 * 小说章节编号识别（统一章节管理用）。
 *
 * 漫画的章节编号由来源直接给出（`Chapter.chapterNumber`），小说没有这一列，只能从章节标题
 * 解析。这里沿用阅读器/TXT 解析器实际会生成的标题形态：
 *  - `第X章` / `第X回` / `第X节` / `第X话`（阿拉伯数字、全角数字或中文数字：`第一百零一章`）；
 *  - `Chapter 12` / `Ch. 12` / `Part 0609`（英文 EPUB 常见）。
 *
 * 只把「章节」级标记当作缺章依据：`第X卷` / `第X部` / `第X篇` 是卷/部级结构，`序章`、
 * `楔子`、`前言`、`番外` 没有可比较的编号，一律视为「未知」（不参与缺章计算），与漫画里
 * `chapterNumber = -1` 的特别篇同等待遇。
 *
 * 结果交给与漫画相同的 [missingChaptersCount]：未知忽略、按整数部分归类、去重后统计间隙。
 */
object NovelChapterNumbers {

    /** 章节编号的合理上限；超出视为误匹配（例如标题里引用了一个巨大数字）。 */
    private const val MAX_CHAPTER_NUMBER = 1_000_000L

    private val CJK_NUMBERED = Regex(
        """^第\s*([0-9零〇一二三四五六七八九十百千万两]+)\s*[章回节话]""",
    )

    private val LATIN_NUMBERED = Regex(
        """^(?:chapter|chap\.?|ch\.?|part)\s*([0-9]+(?:\.[0-9]+)?)""",
        RegexOption.IGNORE_CASE,
    )

    private val CHINESE_DIGITS = mapOf(
        '零' to 0L, '〇' to 0L, '一' to 1L, '二' to 2L, '三' to 3L, '四' to 4L,
        '五' to 5L, '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L, '两' to 2L,
    )

    /**
     * 从章节标题解析章节编号；无法识别（或不是章节级标记）返回 `null`。
     *
     * 全角数字/空格先做 NFKC 归一化，因此 `第１２章` 与 `第12章` 等价。
     */
    fun fromTitle(rawTitle: String): Double? {
        val title = normalizeTitle(rawTitle)
        if (title.isEmpty()) return null

        CJK_NUMBERED.find(title)?.let { match ->
            val token = match.groupValues[1]
            val value = parseNumeral(token) ?: return null
            if (value !in 0..MAX_CHAPTER_NUMBER) return null
            return value.toDouble()
        }

        LATIN_NUMBERED.find(title)?.let { match ->
            val value = match.groupValues[1].toDoubleOrNull() ?: return null
            if (!value.isFinite() || value < 0.0 || value > MAX_CHAPTER_NUMBER) return null
            return value
        }

        return null
    }

    /** 一组章节标题的缺章数（沿用漫画同一套 `missingChaptersCount` 算法）。 */
    fun missingChaptersCount(titles: List<String>): Int {
        return titles
            .map { fromTitle(it) ?: UNKNOWN }
            .missingChaptersCount()
    }

    /** 把标题归一化为 ASCII 数字 + 折叠空白；不改变中文文字本身。 */
    fun normalizeTitle(rawTitle: String): String {
        val nfkc = Normalizer.normalize(rawTitle, Normalizer.Form.NFKC)
        return nfkc
            .replace('\u00A0', ' ')
            .trim()
            .replace(Regex("""\s+"""), " ")
            .lowercase(Locale.ROOT)
    }

    private fun parseNumeral(token: String): Long? {
        if (token.isEmpty()) return null
        // 纯数字位（如「一〇一」）按十进制位权展开；带单位的交给通用中文数字解析。
        if (token.all { it in CHINESE_DIGITS }) {
            var value = 0L
            for (c in token) {
                value = value * 10 + CHINESE_DIGITS.getValue(c)
                if (value > MAX_CHAPTER_NUMBER) return null
            }
            return value
        }
        if (token.all { it in '0'..'9' }) {
            return token.toLongOrNull()
        }
        return NovelNaturalOrder.chineseToNumber(token)
    }

    private const val UNKNOWN = -1.0
}
