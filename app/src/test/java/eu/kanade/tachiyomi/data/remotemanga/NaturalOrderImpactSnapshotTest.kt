package eu.kanade.tachiyomi.data.remotemanga

import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.content.NovelNaturalOrder

/**
 * S0（P1-14 迁移前置）：**排序影响快照** —— S3 统一文件排序时的回归闸门。
 *
 * ## 这个测试要回答的问题
 *
 * "把 A（java-nat-sort）和 C（NovelNaturalOrder）合并成一个实现"会不会改变用户已看到的顺序？
 *
 * 答案必须是**可执行的证据**，不是判断。做法：
 * 1. 用**确定性伪随机**（固定种子）生成三类真实规模的语料；
 * 2. 对每一类同时用 A 和 C 排序；
 * 3. 断言两者**逐项相同**（在不含中文数字的语料上）。
 *
 * S3 合并实现后，本测试必须**继续通过且不改断言** —— 否则就是用户可见的顺序回归。
 *
 * ## 语料为什么这样生成
 *
 * 三类语料分别对应三条真实排序路径，且**故意混入**这些在真实书库里会出现的形态：
 * 前导零（`001.jpg`）、位数跨越（`9` / `10` / `100`）、大小写混写、空格/连字符/下划线分隔、
 * 方括号组名（`[Group]`）、中文标题、以及**多位数与分隔符相邻**（最容易暴露比较器差异）。
 *
 * ## 重要的边界（本测试**不**覆盖，属 S3 的独立决策）
 *
 * - 中文数字（`第一章`）：A 按字面、C 按数值，**必然不同**，不能作为"必须相同"的断言；
 * - 远程排序 B（`RemoteIndexDb.naturalCompare`）：按决策 D4 **保持独立**，本快照不涉及；
 * - 书架标题排序（Collator）：按决策 D5 **本批不动**，本快照不涉及。
 */
class NaturalOrderImpactSnapshotTest {

    private fun a(x: String, y: String) = x.compareToCaseInsensitiveNaturalOrder(y)
    private fun c(x: String, y: String) = NovelNaturalOrder.compare(x, y)

    /** 确定性伪随机（不用 Random，避免 JDK 实现差异）。 */
    private class Deterministic(seed: Long) {
        private var s = seed
        fun next(bound: Int): Int {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 33).toInt() and Int.MAX_VALUE) % bound
        }
    }

    /**
     * 漫画章节名：真实扫描器会遇到的形态。
     * 含前导零、多段数字、分隔符、方括号组名、中文、大写扩展名。
     */
    private fun comicChapterCorpus(count: Int): List<String> {
        val r = Deterministic(20261118L)
        val prefixes =
            listOf("", "Ch", "Ch ", "ch", "第", "Vol", "Vol ", "v", "[Group] ", "Extra ", "番外", "第", "SP", "0")
        val suffixes = listOf(".zip", ".cbz", ".rar", ".cbr", ".7z", ".epub", ".tar", "")
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < count && guard < count * 40) {
            guard++
            val p = prefixes[r.next(prefixes.size)]
            val n = when (r.next(6)) {
                0 -> (r.next(9) + 1).toString()
                1 -> (r.next(9) + 1).toString().padStart(3, '0')
                2 -> (r.next(120) + 1).toString()
                3 -> "${r.next(6) + 1}-${r.next(30) + 1}"
                4 -> "${r.next(5) + 1} ${r.next(5) + 1}"
                else -> (r.next(20) + 1).toString()
            }
            // 数字与后缀之间偶尔插分隔符：这是 A/C 最容易被"顺手改坏"的位置。
            val joiner = when (r.next(5)) {
                0 -> " "
                1 -> "-"
                2 -> "_"
                else -> ""
            }
            out += "$p$n$joiner${suffixes[r.next(suffixes.size)]}".trim().ifEmpty { "untitled${out.size}" }
        }
        return out.toList()
    }

    /**
     * 小说目录内的章节文件路径：`书名/卷/文件.txt`。
     * 目录型小说按 relativePath 排序，卷与文件两层都必须正确。
     */
    private fun novelChapterCorpus(count: Int): List<String> {
        val r = Deterministic(424242L)
        val books = listOf("Book", "My Book", "小说甲", "Novel_B")
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < count && guard < count * 40) {
            guard++
            val book = books[r.next(books.size)]
            val vol = if (r.next(2) == 0) "Vol ${r.next(9) + 1}/" else ""
            val file = when (r.next(4)) {
                0 -> "Chapter ${r.next(60) + 1}.txt"
                1 -> "${(r.next(60) + 1).toString().padStart(3, '0')}.txt"
                2 -> "第${r.next(60) + 1}章.txt"
                else -> "ch${r.next(60) + 1}_v${r.next(3) + 1}.txt"
            }
            out += "$book/$vol$file"
        }
        return out.toList()
    }

    /**
     * 远程漫画文件名（电脑端 YACReader 库）。
     * 注意：**这些语料只用 A 与 C 比较**，B 的协议行为由 `RemoteNaturalSortTest` 独立锁定（决策 D4）。
     */
    private fun remoteComicCorpus(count: Int): List<String> {
        val r = Deterministic(777001L)
        val series = listOf("Batman", "batman", "Saga", "The Boys", "Spider-Man", "X-Men", "Invincible")
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < count && guard < count * 40) {
            guard++
            val name = series[r.next(series.size)]
            val kind = when (r.next(5)) {
                0 -> " Annual ${r.next(5) + 1}"
                1 -> " v${r.next(4) + 1}"
                else -> ""
            }
            val issue = when (r.next(3)) {
                0 -> "${r.next(60) + 1}"
                1 -> "${r.next(60) + 1}".padStart(3, '0')
                else -> "${r.next(12) + 1} (of 12)"
            }
            out += "$name$kind $issue.cbz"
        }
        return out.toList()
    }

    // --------------------------------------------------------------- 断言

    private fun assertSameOrder(label: String, corpus: List<String>) {
        val byA = corpus.sortedWith { x, y -> a(x, y) }
        val byC = corpus.sortedWith { x, y -> c(x, y) }

        // 先给出可读的差异报告，再断言——失败时能直接看到是哪两项换了位置。
        if (byA != byC) {
            val firstDiff = byA.indices.first { byA[it] != byC[it] }
            throw AssertionError(
                "[$label] order differs at index $firstDiff:\n" +
                    "  A: ...${byA.drop(maxOf(0, firstDiff - 2)).take(5)}\n" +
                    "  C: ...${byC.drop(maxOf(0, firstDiff - 2)).take(5)}",
            )
        }
        byA shouldBe byC
    }

    @Test
    fun `comic chapter names sort identically under A and C`() {
        val corpus = comicChapterCorpus(400)
        corpus.size shouldBe 400
        assertSameOrder("comic-chapters", corpus)
    }

    @Test
    fun `novel chapter paths sort identically under A and C`() {
        val corpus = novelChapterCorpus(400)
        corpus.size shouldBe 400
        assertSameOrder("novel-chapters", corpus)
    }

    @Test
    fun `remote comic file names sort identically under A and C`() {
        val corpus = remoteComicCorpus(300)
        corpus.size shouldBe 300
        assertSameOrder("remote-comics", corpus)
    }

    @Test
    fun `combined corpus of all three stacks stays identical`() {
        // 合并排序：真实场景里不会混排，但混合语料能把"只在特定前缀下才出现的差异"逼出来。
        val corpus = comicChapterCorpus(150) + novelChapterCorpus(150) + remoteComicCorpus(150)
        assertSameOrder("combined", corpus)
    }

    // --------------------------------------------------------------- 排序稳定性

    @Test
    fun `repeated sorting is stable and idempotent for both comparators`() {
        val corpus = comicChapterCorpus(200)
        val onceA = corpus.sortedWith { x, y -> a(x, y) }
        val twiceA = onceA.sortedWith { x, y -> a(x, y) }
        onceA shouldBe twiceA

        val onceC = corpus.sortedWith { x, y -> c(x, y) }
        val twiceC = onceC.sortedWith { x, y -> c(x, y) }
        onceC shouldBe twiceC
    }

    // --------------------------------------------------------------- 中文数字：明确记录"必须不同"

    @Test
    fun `CJK numerals are the only place where A and C must differ`() {
        // 这是**设计差异**，不是缺陷：C 支持中文数字，A 不支持。
        // 统一实现（S3）时必须以 C 的行为为准，且要保证 A 的原调用点不会因此倒退。
        val corpus = listOf(
            "第一章.txt",
            "第二章.txt",
            "第三章.txt",
            "第十章.txt",
            "第十一章.txt",
            "第二十章.txt",
            "第一百章.txt",
        )
        val byC = corpus.sortedWith { x, y -> c(x, y) }
        byC shouldBe listOf(
            "第一章.txt",
            "第二章.txt",
            "第三章.txt",
            "第十章.txt",
            "第十一章.txt",
            "第二十章.txt",
            "第一百章.txt",
        )
        // A 的结果与 C 不同（A 把「第一百章」「第二十章」按字面插在中间）。
        (corpus.sortedWith { x, y -> a(x, y) } == byC) shouldBe false
    }
}
