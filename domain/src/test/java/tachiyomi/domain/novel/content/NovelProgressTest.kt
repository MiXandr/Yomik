package tachiyomi.domain.novel.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 整本进度模型（唯一进度口径）的单元测试。
 *
 * 这三个功能各自依赖它的不同侧面，所以测试按「功能契约」分组：
 *  - 正向换算（底部百分比 / 搜索结果显示）；
 *  - 反算（百分比跳转的落点）；
 *  - 输入解析（跳转对话框的校验）；
 *  - 往返一致性（跳转后显示的百分比必须回到用户输入的数值）。
 */
internal class NovelProgressTest {

    // --- 正向换算 ---------------------------------------------------------

    @Test
    fun `overall uses chapter index plus fraction over chapter count`() {
        // 10 章、第 3 章（0-based）章内 50% → (3 + 0.5) / 10 = 0.35
        assertEquals(0.35, NovelProgress.overall(3, 0.5f, 10), 1e-9)
    }

    @Test
    fun `overall is zero at the very first position`() {
        assertEquals(0.0, NovelProgress.overall(0, 0f, 200), 1e-9)
    }

    @Test
    fun `overall reaches one only at the last chapter end`() {
        assertEquals(1.0, NovelProgress.overall(9, 1f, 10), 1e-9)
        // 最后一章但还没读到章末 → 不是 100%
        assertTrue(NovelProgress.overall(9, 0.98f, 10) < 1.0)
    }

    @Test
    fun `overall clamps out of range inputs`() {
        assertEquals(0.0, NovelProgress.overall(-5, -1f, 10), 1e-9)
        assertEquals(1.0, NovelProgress.overall(99, 2f, 10), 1e-9)
        // 章节数为 0（损坏/未加载完的书籍）不能除零，返回 0。
        assertEquals(0.0, NovelProgress.overall(0, 0.5f, 0), 1e-9)
    }

    @Test
    fun `overall never goes backwards across a chapter boundary`() {
        // 章末 99% 翻到下一章章首：整体进度必须单调上升（用户要求「切章不能重置」）。
        val endOfChapter2 = NovelProgress.overall(2, 0.99f, 10)
        val startOfChapter3 = NovelProgress.overall(3, 0f, 10)
        assertTrue(startOfChapter3 > endOfChapter2)
    }

    // --- 按已读记录计算（与当前位置分开） -------------------------------

    @Test
    fun `read based progress counts completed chapters not the current index`() {
        // 100 章全部已读，当前停在第 1 章章首：整体进度仍必须是 100%。
        assertEquals(
            1.0,
            NovelProgress.overallFromReadState(
                readChapterCount = 100,
                chapterCount = 100,
                firstUnreadChapterIndex = null,
                currentChapterIndex = 0,
                currentFraction = 0f,
                currentChapterRead = true,
            ),
            1e-9,
        )
        // 只读完 50 章；当前回看第 20 章（已读）不会把进度带回 20%。
        assertEquals(
            0.5,
            NovelProgress.overallFromReadState(
                readChapterCount = 50,
                chapterCount = 100,
                firstUnreadChapterIndex = 50,
                currentChapterIndex = 19,
                currentFraction = 0.8f,
                currentChapterRead = true,
            ),
            1e-9,
        )
    }

    @Test
    fun `only the first unread frontier chapter contributes partial progress`() {
        // 已读完 50 章，正在读第 51 章的一半：50.5%，不是按章节序号算出的 50.5% 之外的值。
        assertEquals(
            0.505,
            NovelProgress.overallFromReadState(
                readChapterCount = 50,
                chapterCount = 100,
                firstUnreadChapterIndex = 50,
                currentChapterIndex = 50,
                currentFraction = 0.5f,
                currentChapterRead = false,
            ),
            1e-9,
        )
        // 跳到第 81 章中间（不是阅读前沿）：不按第 81 章的位置虚增进度。
        assertEquals(
            0.5,
            NovelProgress.overallFromReadState(
                readChapterCount = 50,
                chapterCount = 100,
                firstUnreadChapterIndex = 50,
                currentChapterIndex = 80,
                currentFraction = 0.5f,
                currentChapterRead = false,
            ),
            1e-9,
        )
    }

    @Test
    fun `out of order read records count completed chapters without trusting current index`() {
        // 只读完第 81 章，其余未读；打开第 81 章不应把进度变成 81%。
        assertEquals(
            0.01,
            NovelProgress.overallFromReadState(
                readChapterCount = 1,
                chapterCount = 100,
                firstUnreadChapterIndex = 0,
                currentChapterIndex = 80,
                currentFraction = 1f,
                currentChapterRead = true,
            ),
            1e-9,
        )
    }

    @Test
    fun `progress never decreases across a sequence of reopens`() {
        var stored = 0.0
        // 顺序读完前 50 章，每章末尾进度增长。
        for (read in 1..50) {
            stored = NovelProgress.nextOverall(
                storedProgress = stored,
                readChapterCount = read,
                chapterCount = 100,
                firstUnreadChapterIndex = read.takeIf { it < 100 },
                currentChapterIndex = read - 1,
                currentFraction = 1f,
                currentChapterRead = true,
            )
        }
        assertEquals(0.5, stored, 1e-9)

        val beforeReopen = stored
        for (current in listOf(0, 19, 49)) {
            stored = NovelProgress.nextOverall(
                storedProgress = stored,
                readChapterCount = 50,
                chapterCount = 100,
                firstUnreadChapterIndex = 50,
                currentChapterIndex = current,
                currentFraction = 0f,
                currentChapterRead = true,
            )
            assertEquals(beforeReopen, stored, 1e-9)
        }

        // 继续第一次读到第 51 章：整体进度在 50% 基础上随章内位置正常增长。
        stored = NovelProgress.nextOverall(
            storedProgress = stored,
            readChapterCount = 50,
            chapterCount = 100,
            firstUnreadChapterIndex = 50,
            currentChapterIndex = 50,
            currentFraction = 0.5f,
            currentChapterRead = false,
        )
        assertEquals(0.505, stored, 1e-9)
        assertTrue(stored > beforeReopen)
    }

    @Test
    fun `nextOverall keeps the historical high water mark even when read records are lower`() {
        // 旧数据可能只有整体进度、没有完整的章节 read 标记；在显式重置之前不得把进度降低。
        assertEquals(
            0.8,
            NovelProgress.nextOverall(
                storedProgress = 0.8,
                readChapterCount = 0,
                chapterCount = 100,
                firstUnreadChapterIndex = 0,
                currentChapterIndex = 0,
                currentFraction = 0.2f,
                currentChapterRead = false,
            ),
            1e-9,
        )
    }

    @Test
    fun `all read with a zero stored value still reports complete`() {
        assertEquals(
            1.0,
            NovelProgress.nextOverall(
                storedProgress = 0.0,
                readChapterCount = 100,
                chapterCount = 100,
                firstUnreadChapterIndex = null,
                currentChapterIndex = 0,
                currentFraction = 0f,
                currentChapterRead = true,
            ),
            1e-9,
        )
    }

    @Test
    fun `read based progress handles degenerate inputs`() {
        assertEquals(
            0.0,
            NovelProgress.overallFromReadState(0, 0, null, 0, 0.5f, false),
            1e-9,
        )
        assertEquals(
            0.0,
            NovelProgress.nextOverall(Double.NaN, 0, 0, null, 0, 0f, false),
            1e-9,
        )
    }

    // --- 反算（跳转落点） --------------------------------------------------

    @Test
    fun `resolve zero percent lands on the first chapter start`() {
        val t = NovelProgress.resolve(0.0, 10)
        assertEquals(0, t.chapterIndex)
        assertEquals(0f, t.fraction)
    }

    @Test
    fun `resolve one hundred percent lands on the last chapter end`() {
        val t = NovelProgress.resolve(1.0, 10)
        assertEquals(9, t.chapterIndex)
        assertEquals(1f, t.fraction)
    }

    @Test
    fun `resolve one hundred percent is idempotent even with large counts`() {
        val t = NovelProgress.resolve(1.0, 1)
        assertEquals(0, t.chapterIndex)
        assertEquals(1f, t.fraction)
    }

    @Test
    fun `resolve middle values maps into the expected chapter`() {
        // 25% of 10 chapters → chapter 2 (0-based), fraction 0.5
        val t = NovelProgress.resolve(0.25, 10)
        assertEquals(2, t.chapterIndex)
        assertEquals(0.5f, t.fraction, 1e-6f)
    }

    @Test
    fun `resolve handles a single chapter book`() {
        // 只有一个章节的 TXT：任何百分比都落在同一章内，0%→章首，100%→章末。
        assertEquals(0, NovelProgress.resolve(0.0, 1).chapterIndex)
        assertEquals(0f, NovelProgress.resolve(0.0, 1).fraction)
        assertEquals(0, NovelProgress.resolve(0.5, 1).chapterIndex)
        assertEquals(0.5f, NovelProgress.resolve(0.5, 1).fraction, 1e-6f)
        assertEquals(0, NovelProgress.resolve(1.0, 1).chapterIndex)
        assertEquals(1f, NovelProgress.resolve(1.0, 1).fraction)
    }

    @Test
    fun `resolve never yields an out of range chapter`() {
        for (count in 1..40) {
            for (pct in 0..1000) {
                val t = NovelProgress.resolve(pct / 1000.0, count)
                assertTrue(t.chapterIndex in 0 until count, "count=$count pct=$pct -> $t")
                assertTrue(t.fraction in 0f..1f, "count=$count pct=$pct -> $t")
            }
        }
    }

    @Test
    fun `resolve clamps out of range progress`() {
        assertEquals(0, NovelProgress.resolve(-3.0, 10).chapterIndex)
        assertEquals(0f, NovelProgress.resolve(-3.0, 10).fraction)
        assertEquals(9, NovelProgress.resolve(42.0, 10).chapterIndex)
        assertEquals(1f, NovelProgress.resolve(42.0, 10).fraction)
    }

    // --- 往返一致性（三个功能共用同一口径的直接证据） ----------------------

    @Test
    fun `resolve then overall round trips for every percent`() {
        // 跳到 x% 之后，底部百分比显示的必须仍是 x%（误差不超过一位小数的舍入）。
        for (count in intArrayOf(1, 2, 3, 10, 87, 412)) {
            for (tenth in 0..1000) {
                val percent = tenth / 10.0
                val target = NovelProgress.resolve(percent / 100.0, count)
                val back = NovelProgress.toPercent(
                    NovelProgress.overall(target.chapterIndex, target.fraction, count),
                )
                assertEquals(percent, back, 0.051, "count=$count percent=$percent")
            }
        }
    }

    @Test
    fun `decimal percentages survive display rounding`() {
        // 本轮起统一保留三位小数（NovelProgress.DECIMALS = 3）。
        assertEquals("53.200", NovelProgress.format(0.532))
        assertEquals("0.000", NovelProgress.format(0.0))
        assertEquals("100.000", NovelProgress.format(1.0))
        assertEquals("99.900", NovelProgress.format(0.999))
        // 边界舍入：0.99995 * 100 = 99.995，三位小数四舍五入是 99.995（不是 100.000）。
        assertEquals("99.995", NovelProgress.format(0.99995))
        // 三位小数的真实用例（用户给出的示例形态）。
        assertEquals("12.345", NovelProgress.format(0.12345))
        assertEquals("56.789", NovelProgress.format(0.56789))
        assertEquals("99.123", NovelProgress.format(0.99123))
    }

    /**
     * **未完成时绝不显示 100.000**。
     *
     * 旧实现（一位小数）会把 0.99995 舍入成 100.0，用户明明还剩一点没读却看到「已读完」。
     * 现在只有真正的 1.0 才能显示 100.000，其余任何 < 1.0 的位置最多显示 99.999。
     */
    @Test
    fun `incomplete progress never rounds up to one hundred`() {
        // 三位小数下最接近 100% 的一档。
        assertEquals("99.999", NovelProgress.format(0.9999994))
        assertEquals("99.999", NovelProgress.format(0.99999949))
        // 0.9999995 * 100 = 99.99995 → 常规四舍五入会进位到 100.000，这里必须被压回 99.999。
        assertEquals("99.999", NovelProgress.format(0.9999995))
        assertEquals("99.999", NovelProgress.format(0.99999999))
        // 真正的 100% 仍然是 100.000（最后一章读到章末）。
        assertEquals("100.000", NovelProgress.format(1.0))
    }

    /**
     * 精度提升后，短章节/长篇幅场景下相邻位置不再显示成同一个数字。
     *
     * 400 章的小说里，紧邻的两章章首差异是 1/400 = 0.25%，一位小数会勉强能分辨；
     * 但 800 章时是 0.125%，一位小数会把两章压成同一个数字（旧缺陷）。
     */
    @Test
    fun `three decimals distinguish adjacent chapters in long books`() {
        val n = 800
        val a = NovelProgress.format(NovelProgress.overall(399, 0f, n))
        val b = NovelProgress.format(NovelProgress.overall(400, 0f, n))
        assertTrue(a != b, "adjacent chapters must not collapse to the same text: $a vs $b")
        assertEquals("49.875", a)
        assertEquals("50.000", b)
    }

    @Test
    fun `format never prints a locale dependent separator`() {
        // 中文/德语等 Locale 下也必须是点号，否则 UI 与输入解析会不一致。
        assertEquals("75.500", NovelProgress.format(0.755))
        assertEquals("75.500", NovelProgress.formatPercent(75.5))
    }

    @Test
    fun `format handles degenerate inputs without throwing`() {
        // 章节数为 0 / 未初始化进度：NaN、Infinity 一律按 0 显示，不崩、不显示 "NaN.000"。
        assertEquals("0.000", NovelProgress.format(Double.NaN))
        assertEquals("0.000", NovelProgress.format(Double.POSITIVE_INFINITY))
        assertEquals("0.000", NovelProgress.formatFraction(Float.NaN))
        // 越界值夹到 0..100。
        assertEquals("0.000", NovelProgress.format(-1.0))
        assertEquals("100.000", NovelProgress.format(2.0))
        // 章内比例走同一条格式化路径。
        assertEquals("45.678", NovelProgress.formatFraction(0.45678f))
    }

    @Test
    fun `formatPercent does not double round`() {
        // format() 必须从**原始 progress** 直接取整一次，不能再经过 toPercent()。
        // 反例：toPercent 先取整到 99.995，再格式化就还是 99.995（这次恰好没错），
        // 但 0.1234565 会因两次取整产生 0.001 的偏差。
        assertEquals("12.346", NovelProgress.format(0.1234565))
        assertEquals("12.346", NovelProgress.formatPercent(0.1234565 * 100.0))
        // toPercent 本身仍是一致的三位小数口径。
        assertEquals(12.346, NovelProgress.toPercent(0.1234565), 1e-9)
    }

    // --- 输入解析（跳转对话框校验） ---------------------------------------

    @Test
    fun `parsePercent accepts valid inputs`() {
        assertEquals(0.0, NovelProgress.parsePercent("0")!!, 1e-9)
        assertEquals(25.0, NovelProgress.parsePercent("25")!!, 1e-9)
        assertEquals(53.2, NovelProgress.parsePercent("53.2")!!, 1e-9)
        assertEquals(75.5, NovelProgress.parsePercent("75.5")!!, 1e-9)
        assertEquals(100.0, NovelProgress.parsePercent("100")!!, 1e-9)
        // 用户常带空格粘贴
        assertEquals(53.2, NovelProgress.parsePercent("  53.2  ")!!, 1e-9)
        assertEquals(0.5, NovelProgress.parsePercent(".5")!!, 1e-9)
        assertEquals(100.0, NovelProgress.parsePercent("100.0")!!, 1e-9)
    }

    @Test
    fun `parsePercent rejects invalid inputs`() {
        // 空 / 空白
        assertNull(NovelProgress.parsePercent(""))
        assertNull(NovelProgress.parsePercent("   "))
        // 负数
        assertNull(NovelProgress.parsePercent("-1"))
        assertNull(NovelProgress.parsePercent("-0.5"))
        // 超过 100
        assertNull(NovelProgress.parsePercent("100.1"))
        assertNull(NovelProgress.parsePercent("101"))
        assertNull(NovelProgress.parsePercent("9999"))
        // 非法字符
        assertNull(NovelProgress.parsePercent("abc"))
        assertNull(NovelProgress.parsePercent("%"))
        assertNull(NovelProgress.parsePercent("5%"))
        assertNull(NovelProgress.parsePercent("53,2"))
        assertNull(NovelProgress.parsePercent("1e2"))
        assertNull(NovelProgress.parsePercent("+5"))
        assertNull(NovelProgress.parsePercent("5 5"))
        // 多个小数点 / 只有小数点
        assertNull(NovelProgress.parsePercent("5.3.2"))
        assertNull(NovelProgress.parsePercent("."))
        assertNull(NovelProgress.parsePercent(".."))
        assertNull(NovelProgress.parsePercent("NaN"))
        assertNull(NovelProgress.parsePercent("Infinity"))
    }

    @Test
    fun `parsePercent rejects absurdly long input`() {
        assertNull(NovelProgress.parsePercent("0".repeat(40)))
    }

    @Test
    fun `parsePercent result is always usable by resolve`() {
        for (raw in listOf("0", "0.1", "25", "53.2", "75.5", "99.9", "100")) {
            val v = NovelProgress.parsePercent(raw)
            assertNotNull(v, raw)
            val t = NovelProgress.resolve(v!! / 100.0, 37)
            assertTrue(t.chapterIndex in 0 until 37)
        }
    }
}
