package eu.kanade.tachiyomi.data.novel.epub

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class NovelTocTreeTest {

    private fun node(title: String, href: String?, children: List<EpubTocNode> = emptyList()) =
        EpubTocNode(title, href, children)

    private fun leaves(vararg pairs: Pair<String, String?>): List<NovelTocLeaf> =
        pairs.map { NovelTocLeaf(it.first, it.second) }

    @Test
    fun `preserves hierarchy and maps nodes to leaves by href`() {
        val epubTree = listOf(
            node(
                "第一卷",
                "vol1.xhtml",
                listOf(node("第一章", "ch1.xhtml"), node("第二章", "ch2.xhtml")),
            ),
            node("第二卷", "vol2.xhtml", listOf(node("第三章", "ch3.xhtml"))),
        )
        val tree = buildNovelTocTree(epubTree, leaves("第一章" to "ch1.xhtml", "第二章" to "ch2.xhtml", "第三章" to "ch3.xhtml"))
        tree.size shouldBe 2
        val vol1 = tree[0]
        vol1.chapterIndex.shouldBeNull()
        vol1.path shouldBe "0"
        vol1.children.map { it.chapterIndex } shouldBe listOf(0, 1)
        vol1.children[0].path shouldBe "0.0"
        tree[1].children[0].chapterIndex shouldBe 2
    }

    @Test
    fun `matches by href without anchor so anchor entries map to their own leaves`() {
        val epubTree = listOf(
            node("第一章", "ch1.xhtml#p12"),
            node("第一章续", "ch1.xhtml#p24"),
        )
        val tree = buildNovelTocTree(epubTree, leaves("第一章" to "ch1.xhtml#p12", "第一章续" to "ch1.xhtml#p24"))
        tree.map { it.chapterIndex } shouldBe listOf(0, 1)
        tree.map { it.href } shouldBe listOf("ch1.xhtml#p12", "ch1.xhtml#p24")
    }

    @Test
    fun `keeps unmatched nodes as groups and appends missing leaves`() {
        val epubTree = listOf(
            node("卷一", null, listOf(node("第一章", "ch1.xhtml"))),
            node("孤儿节点", "orphan.xhtml"),
        )
        val tree = buildNovelTocTree(
            epubTree,
            leaves("第一章" to "ch1.xhtml", "未在目录的章" to "spine1.xhtml"),
        )
        // 卷一 -> 第一章(0)；孤儿节点无匹配 -> 纯分组；spine1 追加为 missing 叶子
        tree.size shouldBe 3
        tree[0].chapterIndex.shouldBeNull()
        tree[0].children[0].chapterIndex shouldBe 0
        tree[1].chapterIndex.shouldBeNull()
        tree[2].chapterIndex shouldBe 1
        tree[2].path shouldBe "missing_1"
    }

    @Test
    fun `null tree produces flat leaves without fake hierarchy`() {
        val tree = buildNovelTocTree(null, leaves("一" to "a.html", "二" to "b.html", "三" to "c.html"))
        tree.map { it.title } shouldBe listOf("一", "二", "三")
        tree.map { it.chapterIndex } shouldBe listOf(0, 1, 2)
        tree.all { it.children.isEmpty() } shouldBe true
    }

    @Test
    fun `expandable paths collects every node with children recursively`() {
        val epubTree = listOf(
            node("卷一", null, listOf(node("第一章", "ch1.xhtml"), node("第二章", "ch2.xhtml"))),
            node("卷二", null, listOf(node("第三章", "ch3.xhtml", listOf(node("3.1", "ch3a.xhtml"))))),
            node("孤章", "ch0.xhtml"),
        )
        val tree = buildNovelTocTree(
            epubTree,
            leaves(
                "第一章" to "ch1.xhtml",
                "第二章" to "ch2.xhtml",
                "第三章" to "ch3.xhtml",
                "3.1" to "ch3a.xhtml",
                "孤章" to "ch0.xhtml",
            ),
        )
        expandableTocPaths(tree) shouldBe setOf("0", "1", "1.0")
    }

    @Test
    fun `empty input stays empty`() {
        buildNovelTocTree(emptyList(), emptyList()) shouldBe emptyList()
        buildNovelTocTree(null, emptyList()) shouldBe emptyList()
    }
}
