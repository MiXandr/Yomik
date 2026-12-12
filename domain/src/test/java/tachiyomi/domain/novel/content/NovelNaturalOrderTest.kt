package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class NovelNaturalOrderTest {

    @Test
    fun `sorts arabic numbers naturally`() {
        listOf("1", "10", "2").sortedWith { a, b -> NovelNaturalOrder.compare(a, b) } shouldBe
            listOf("1", "2", "10")
    }

    @Test
    fun `sorts arabic chapter titles`() {
        listOf("第10章", "第1章", "第2章").sortedWith { a, b -> NovelNaturalOrder.compare(a, b) } shouldBe
            listOf("第1章", "第2章", "第10章")
    }

    @Test
    fun `sorts chinese chapter titles`() {
        listOf("第二章", "第十章", "第一章").sortedWith { a, b -> NovelNaturalOrder.compare(a, b) } shouldBe
            listOf("第一章", "第二章", "第十章")
    }

    @Test
    fun `parses chinese numerals`() {
        NovelNaturalOrder.chineseToNumber("一百二十三") shouldBe 123L
        NovelNaturalOrder.chineseToNumber("十一") shouldBe 11L
        NovelNaturalOrder.chineseToNumber("十") shouldBe 10L
        NovelNaturalOrder.chineseToNumber("二十") shouldBe 20L
    }
}
