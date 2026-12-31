package tachiyomi.domain.library.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 0.0.5-3 同名小说 / 漫画关联匹配：宁可不显示切换按钮，也不能错误匹配不同作品。
 */
class SameNameBookMatcherTest {

    @Test
    fun `same base name with different extensions matches across types`() {
        SameNameBookMatcher.sameName("作品A.txt", "作品A.cbz") shouldBe true
        SameNameBookMatcher.sameName("作品A.epub", "作品A.cbr") shouldBe true
        SameNameBookMatcher.sameName("作品A/第一部/正传.txt", "作品B/另一册/正传.zip") shouldBe true
        // 目录型小说 / 文件夹漫画没有扩展名，也按名称匹配。
        SameNameBookMatcher.sameName("作品A", "作品A") shouldBe true
        SameNameBookMatcher.sameName("作品A.txt", "作品A") shouldBe true
    }

    @Test
    fun `case whitespace and full-width differences are ignored`() {
        SameNameBookMatcher.sameName("My Hero.txt", "MY   HERO.cbz") shouldBe true
        SameNameBookMatcher.sameName("作品 A.txt", "作品A.cbz") shouldBe true
        SameNameBookMatcher.sameName("作品Ａ.txt", "作品A.cbz") shouldBe true // 全角 Ａ → A
        SameNameBookMatcher.sameName("  Spaced Name .txt", "spacedname.cbz") shouldBe true
    }

    @Test
    fun `different names never match`() {
        SameNameBookMatcher.sameName("作品A.txt", "作品B.cbz") shouldBe false
        SameNameBookMatcher.sameName("作品A.txt", "作品AB.cbz") shouldBe false
        SameNameBookMatcher.sameName("作品A (1).txt", "作品A.cbz") shouldBe false
        SameNameBookMatcher.sameName("作品A 第二部.txt", "作品A 第一部.cbz") shouldBe false
    }

    @Test
    fun `unknown extensions are kept and empty names never match`() {
        // 不认识的扩展名不剥离（往往是作品名的一部分，如 "Vol.1" 目录）。
        SameNameBookMatcher.sameName("Foo.1", "Foo.2") shouldBe false
        SameNameBookMatcher.sameName("Vol.1", "Vol.1") shouldBe true
        SameNameBookMatcher.keyOf("") shouldBe null
        SameNameBookMatcher.keyOf("   ") shouldBe null
        SameNameBookMatcher.keyOf(".txt") shouldBe null
        SameNameBookMatcher.keyOf("作品A.txt") shouldBe "作品a"
        SameNameBookMatcher.sameName("", "") shouldBe false
    }

    @Test
    fun `findMatch picks the exact raw-name candidate first and skips non-matches`() {
        data class Book(val id: Long, val path: String)
        val candidates = listOf(
            Book(1, "Other.txt"),
            Book(2, "作品 A.TXT"),
            Book(3, "作品A.cbz"),
        )
        SameNameBookMatcher.findMatch("作品A.txt", candidates) { it.path }?.id shouldBe 3
        // 搜索范围只有不相关作品时，返回 null（不会退而求其次随便关联一个）。
        SameNameBookMatcher.findMatch("不存在.txt", candidates) { it.path } shouldBe null
        SameNameBookMatcher.findMatch("作品B.txt", candidates) { it.path } shouldBe null
    }
}
