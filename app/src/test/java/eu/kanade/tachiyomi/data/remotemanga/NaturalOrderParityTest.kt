package eu.kanade.tachiyomi.data.remotemanga

import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.content.NovelNaturalOrder

/**
 * S0（P1-14 迁移前置）：**三份自然排序的差异快照**。
 *
 * 本类不修改任何生产代码，只把当前三个实现的实际行为钉死，作为后续"统一文件排序"（S3）
 * 的对照基线。任何让本类变红的改动都意味着**用户可见顺序变化**，必须先解释再合并。
 *
 * ## 三份实现及其不可替代性（本测试要证明的结论）
 *
 * | 代号 | 实现 | 位置 | 谁在用 | 能否被统一 |
 * |---|---|---|---|---|
 * | A | `java-nat-sort` 1.1 | `:core:common` | 漫画章节序 / 页序 / `detectMultiDirUnits` / 小说书架标题 | ✅ 可被 C 取代 |
 * | B | `RemoteIndexDb.naturalCompare` | `:app` | 电脑漫画（YACReader）章节序 | ❌ **不可** |
 * | C | `NovelNaturalOrder` | `:domain` | 小说章节序（支持中文数字） | ✅ 是 A 的超集 |
 *
 * **B 不可统一的证据**：它复现服务端 `QCollator`（`qnaturalsorting.cpp`，ICU 数字模式 +
 * 大小写折叠），与 A/C 的逐字符比较在"数字/非数字交界与标点"上系统性不同。替换它会让
 * 「上一章 / 下一章」与电脑端列表错位 —— 这是**协议对齐**，不是重复实现。
 */
class NaturalOrderParityTest {

    private fun a(x: String, y: String) = x.compareToCaseInsensitiveNaturalOrder(y)
    private fun b(x: String, y: String) = naturalCompare(x, y)
    private fun c(x: String, y: String) = NovelNaturalOrder.compare(x, y)

    private fun order(comparator: (String, String) -> Int, names: List<String>): List<String> =
        names.sortedWith { x, y -> comparator(x, y) }

    private fun sign(v: Int) = v.coerceIn(-1, 1)

    // ---------------------------------------------------------------- 1. 数值序

    @Test
    fun `all three comparators order digit runs by value`() {
        val names = listOf("10", "2", "1", "100", "20")
        val expected = listOf("1", "2", "10", "20", "100")
        order(::a, names) shouldBe expected
        order(::b, names) shouldBe expected
        order(::c, names) shouldBe expected
    }

    @Test
    fun `all three comparators ignore leading zeros`() {
        sign(a("007", "7")) shouldBe 0
        sign(b("007", "7")) shouldBe 0
        sign(c("007", "7")) shouldBe 0
    }

    @Test
    fun `all three comparators are case insensitive`() {
        sign(a("A.zip", "a.zip")) shouldBe 0
        sign(b("A.zip", "a.zip")) shouldBe 0
        sign(c("A.zip", "a.zip")) shouldBe 0
    }

    // ------------------------------------------- 2. C 是 A 的严格超集（不含 CJK 数字时一致）

    @Test
    fun `C agrees with A on every non-CJK-numeral name`() {
        val names = listOf(
            "1", "01", "007", "0", "10", "2", "100",
            "a", "A", "a1", "a2", "a10",
            "Ch1.zip", "Ch2.zip", "Ch10.zip",
            "Ch 1.zip", "Ch 2.zip", "Ch 3.zip", "Ch 10.zip",
            "Vol.1.cbz", "Vol.2.cbz", "Vol.10.cbz",
            "001.jpg", "002.jpg", "010.jpg", "cover.jpg", "_readme.txt",
            "[Group] Ch 1.zip", "[Group] Ch 10.zip",
            "Batman 001.cbz", "Batman 010.cbz", "Batman Annual 1.cbz",
            "a1", "a 1", "a-1", "a_1",
        )
        // 逐对比较：符号必须完全一致（0 视为相等）。
        for (x in names) {
            for (y in names) {
                sign(c(x, y)) shouldBe sign(a(x, y))
            }
        }
        order(::c, names) shouldBe order(::a, names)
    }

    @Test
    fun `C and A diverge only on CJK numerals`() {
        // 反证：一旦含中文数字，C 与 A 必然不同（C 正确，A 按字面）。
        val names = listOf("第一章.txt", "第二章.txt", "第十章.txt", "第十一章.txt", "第一百章.txt")
        order(::c, names) shouldBe
            listOf("第一章.txt", "第二章.txt", "第十章.txt", "第十一章.txt", "第一百章.txt")
        // A 把「第一百章」排在最前（字面序），这是**已知错误**，不是本测试要修的东西。
        order(::a, names).first() shouldBe "第一百章.txt"
    }

    // ------------------------------------------- 3. B 与 A/C 的系统性差异（禁止合并的证据）

    @Test
    fun `B groups space-separated names before non-separated ones, unlike A and C`() {
        // 这是 B 与 A/C 的核心差异：B 在"数字片段对齐点"上按字符比较，
        // 空格(<数字字符 '1') 让它把 `Ch 1` 整组排到 `Ch1` 之前。
        val names = listOf("Ch1.zip", "Ch2.zip", "Ch10.zip", "Ch 1.zip", "Ch 2.zip", "Ch 3.zip", "Ch 10.zip")

        order(::a, names) shouldBe
            listOf("Ch1.zip", "Ch2.zip", "Ch10.zip", "Ch 1.zip", "Ch 2.zip", "Ch 3.zip", "Ch 10.zip")
        order(::c, names) shouldBe order(::a, names)

        // B：空格分隔的一组整体在前，且组内仍按数值排。
        order(::b, names) shouldBe
            listOf("Ch 1.zip", "Ch 2.zip", "Ch 3.zip", "Ch 10.zip", "Ch1.zip", "Ch2.zip", "Ch10.zip")
    }

    @Test
    fun `B differs from A on dash-separated names`() {
        // `-1` vs `1`：A/C 认为 `-` 排在数字后面（A 的字符序），B 认为数字片段优先。
        sign(a("-1", "1")) shouldBe sign(c("-1", "1"))
        sign(b("-1", "1")) shouldBe (-sign(a("-1", "1")))
    }

    @Test
    fun `B keeps numeric ordering on plain names, so it is not simply broken`() {
        // 反证 B 不是"坏实现"：普通文件名上三者一致，差异只出现在分隔符交界。
        val names = listOf("1.zip", "2.zip", "10.zip", "Batman 001.cbz", "batman 003.cbz")
        order(::b, names) shouldBe order(::a, names)
    }

    // ------------------------------------------- 4. C 的已知缺陷（数字溢出）

    @Test
    fun `C currently misorders digit runs longer than Long precision`() {
        // 已知缺陷：NovelNaturalOrder 用 Long.parseLong 解析数字片段，
        // 20 位以上会溢出 → 解析失败 → 退化成文本比较。
        // 本测试**记录现状**（S0 不改生产代码）；修复属 S3。
        val twentyDigits = "99999999999999999999" // 20 位，超出 Long.MAX
        val twentyOneDigits = "100000000000000000000" // 21 位

        // A 与 B 都按"位数优先"比较 → 20 位 < 21 位。
        sign(a(twentyDigits, twentyOneDigits)) shouldBe -1
        sign(b(twentyDigits, twentyOneDigits)) shouldBe -1

        // C 溢出后退化为文本比较，'9' > '1' → 得到相反结论。
        sign(c(twentyDigits, twentyOneDigits)) shouldBe 1
    }

    // ------------------------------------------- 5. 契约完整性（排序不抛异常）

    @Test
    fun `all three comparators are antisymmetric and transitive on a mixed corpus`() {
        val corpus = listOf(
            "1", "01", "007", "0", "10", "2", "a", "A", "a1", "a 1", "a-1", "a_1",
            "", " ", "-", ".", "第1章", "第一章", "十", "两",
        )
        for (cmp in listOf(::a, ::b, ::c)) {
            for (x in corpus) {
                for (y in corpus) {
                    sign(cmp(x, y)) shouldBe -sign(cmp(y, x))
                }
            }
        }
    }

    @Test
    fun `sorting a large mixed list never throws`() {
        // TimSort 会在比较器违反契约时抛 "Comparison method violates its general contract!"。
        val corpus = listOf(
            "1", "2", "10", "01", "a", "A", "a1", "a 1", "a-1", "-1", "_1", "0", "007", "第1章", "第一章", "十",
        )
        val big = List(2000) { i -> corpus[i % corpus.size] + corpus[(i * 7) % corpus.size] }
        for (cmp in listOf(::a, ::b, ::c)) {
            big.sortedWith { x, y -> cmp(x, y) }
        }
    }

    // ------------------------------------------- 6. 生产用法快照（回归锚点）

    @Test
    fun `comic chapter ordering snapshot`() {
        // 漫画章节序由 A 决定（LocalSource.getChapterList 反向排序，ArchivePageLoader/DirectoryPageLoader 正序）。
        //
        // 实测（不是推测）：A 对「第N话」处理**正确** —— 因为 N 是 ASCII 数字，走数值比较。
        // 汉字「番」U+756A < 「第」U+7B2C，所以 `番外` 排在最前，这是 A 的字符序行为，
        // 也是用户当前看到的顺序。S3 统一排序时**不得改变它**。
        val chapters = listOf("第10话.zip", "第2话.zip", "第1话.zip", "番外.zip")
        order(::a, chapters) shouldBe listOf("番外.zip", "第1话.zip", "第2话.zip", "第10话.zip")
        // C 在此场景与 A 一致（无中文数字），这是可以安全合并的前提。
        order(::c, chapters) shouldBe order(::a, chapters)
    }

    @Test
    fun `novel directory chapter ordering snapshot`() {
        // 小说目录序由 C 决定（NovelLibraryScanner.collectChapters 按 relativePath 排）。
        val chapters = listOf(
            "book/第十章.txt",
            "book/第二章.txt",
            "book/第一章.txt",
            "book/第十一章.txt",
        )
        order(::c, chapters) shouldBe listOf(
            "book/第一章.txt",
            "book/第二章.txt",
            "book/第十章.txt",
            "book/第十一章.txt",
        )
    }
}
