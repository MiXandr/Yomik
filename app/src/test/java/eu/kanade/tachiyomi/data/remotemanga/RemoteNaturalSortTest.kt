package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * naturalCompare（自然排序）纯函数测试 —— 与服务端 `naturalSortLessThanCI`（qnaturalsorting.h）
 * 的数字语义一致：数字片段按**数值**比较（"2" < "10"，修复 "1,10,2"），其余大小写不敏感。
 */
class RemoteNaturalSortTest {

    private fun sorted(vararg names: String): List<String> =
        names.toList().sortedWith { a, b -> naturalCompare(a, b) }

    @Test
    fun `numeric segments compare by value not byte order`() {
        sorted("1.zip", "2.zip", "10.zip") shouldBe listOf("1.zip", "2.zip", "10.zip")
        sorted("10.zip", "2.zip", "1.zip") shouldBe listOf("1.zip", "2.zip", "10.zip")
        sorted("ch10", "ch2", "ch1") shouldBe listOf("ch1", "ch2", "ch10")
        naturalCompare("9.zip", "10.zip") shouldBe -1
        naturalCompare("10.zip", "9.zip") shouldBe 1
    }

    @Test
    fun `leading zeros are ignored within digit runs`() {
        naturalCompare("007", "7") shouldBe 0
        sorted("08", "7", "10") shouldBe listOf("7", "08", "10")
    }

    @Test
    fun `case insensitive comparison`() {
        naturalCompare("A.zip", "a.zip") shouldBe 0
        sorted("b.zip", "A.zip") shouldBe listOf("A.zip", "b.zip")
    }

    @Test
    fun `prefix sorts before longer string`() {
        naturalCompare("ab", "abc") shouldBe -1
        naturalCompare("abc", "ab") shouldBe 1
        naturalCompare("", "a") shouldBe -1
        naturalCompare("a", "") shouldBe 1
    }

    @Test
    fun `equal strings compare equal`() {
        naturalCompare("same.zip", "same.zip") shouldBe 0
    }

    @Test
    fun `mixed letters and numbers order matches server natural sort`() {
        sorted("Vol 10", "Vol 2", "Vol 1") shouldBe listOf("Vol 1", "Vol 2", "Vol 10")
        sorted("part3", "part1", "part20") shouldBe listOf("part1", "part3", "part20")
    }
}
