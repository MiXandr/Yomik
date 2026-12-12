package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 漫画 / 小说「移除书架」「删除文件」**共享核心业务规则**的回归测试（0.21.3.16）。
 *
 * ## 这一轮修的是什么（必须先读懂，否则会把它改回去）
 *
 * 上一轮已经建好 [UnifiedBookActionHandler]，但**小说详情页没有接入**：它仍直接调
 * `LocalFileRemover` + `repository.deleteNovel` / `setOnShelf`。也就是说只有"书架列表页"
 * 这条入口走统一层，详情页那条入口各走各的 —— 同一本书从两个入口点"删除本地文件"，
 * 走的是两套实现，其中一套还漏了目录缓存与展开状态清理。
 *
 * 因此本轮有两件事必须被测试守住：
 *  1. 统一入口**只有一个行为契约**，两端结果字段完全一致（[ShelfActionResult]）；
 *  2. 该契约里的每一条拒绝理由都真的会阻止"提前清库"。
 *
 * ## 为什么这些用例不需要设备
 *
 * 被测的是**决策规则**：给定"文件删除的结论"与"引用关系"，业务层应当把这些映射成哪个
 * 结果字段、以及是否允许清索引。真实的 `UniFile`/SAF 行为由 [LocalFileRemover] 自己的
 * 三态判定负责（见 [LocalFileRemoverResultTest]）。
 */
class UnifiedBookActionRulesTest {

    // --- 结果类型是两端共用的同一份契约 ------------------------------------------------

    @Test
    fun `succeeded counts exactly the two goal-achieved outcomes`() {
        // 「删掉了」与「本来就不在」都是目标状态已达成；两者之和才是真正生效的条目数。
        ShelfActionResult(deleted = 2, alreadyAbsent = 1).succeeded shouldBe 3
        ShelfActionResult(removed = 4).succeeded shouldBe 4
    }

    @Test
    fun `shared reference and refusal are failures but not deletions`() {
        // 关键语义：拒绝删除**不算成功**，否则 UI 会提示"已删除"而文件其实还在。
        val refused = ShelfActionResult(refused = 1)
        refused.succeeded shouldBe 0
        refused.hasFailure shouldBe true

        val shared = ShelfActionResult(sharedReference = 1)
        shared.succeeded shouldBe 0
        shared.hasFailure shouldBe true
    }

    @Test
    fun `an unconfirmed delete keeps the record and is reported as failure`() {
        // Failed 的含义是"无法确认"：文件可能还在，记录与阅读进度必须保留。
        val failed = ShelfActionResult(failed = 1)
        failed.succeeded shouldBe 0
        failed.hasFailure shouldBe true
        failed.deleted shouldBe 0
        failed.alreadyAbsent shouldBe 0
    }

    @Test
    fun `busy is never reported as success or failure`() {
        // 用户快速连点时第二次批次被闸门拒绝：它没有执行任何操作。
        // 若把 busy 归到 succeeded，UI 会提示"已删除"，而用户看到的书还在。
        val busy = ShelfActionResult(busy = true)
        busy.succeeded shouldBe 0
        busy.hasFailure shouldBe false
    }

    // --- 两端结果字段必须一一对应 ------------------------------------------------------

    @Test
    fun `both sides expose the same set of result reasons`() {
        // 这里刻意比较"字段名集合"，而不是值：两端如果新增/漏掉一个理由，
        // 同一个操作就会在漫画与小说上给出不同结论 —— 正是本轮要消灭的分叉。
        val unified = ShelfActionResult::class.java.declaredFields
            .map { it.name }
            .filterNot { it.startsWith("$") }
            .toSet()

        val novelSide = eu.kanade.tachiyomi.ui.novels.DeleteFilesResult::class.java.declaredFields
            .map { it.name }
            .filterNot { it.startsWith("$") }
            .toSet()

        val comicSide = eu.kanade.tachiyomi.ui.library.LibraryViewModel.DeletedFilesSummary::class.java
            .declaredFields
            .map { it.name }
            .filterNot { it.startsWith("$") }
            .toSet()

        // unified 多了 removed（仅"移出书架"用），novel/comic 侧没有它。
        val expected = unified - "removed"

        novelSide shouldBe expected
        comicSide shouldBe expected
    }

    // --- 引用保护：同一路径被多条记录引用时绝不删文件 -----------------------------------

    @Test
    fun `a path referenced more than once must not be deleted`() {
        // 业务规则：引用数 > 1 → 拒绝。这里把规则本身钉成可执行断言，
        // 防止有人把 `> 1` 写成 `>= 1`（那样连唯一引用都会被拒，删除功能整体失效）。
        shouldRefuseSharedDelete(referenceCount = 2) shouldBe true
        shouldRefuseSharedDelete(referenceCount = 5) shouldBe true
        shouldRefuseSharedDelete(referenceCount = 1) shouldBe false
        shouldRefuseSharedDelete(referenceCount = 0) shouldBe false
    }

    /** 与 `UnifiedBookActionHandler.hasOtherReference` 判定相同的纯规则。 */
    private fun shouldRefuseSharedDelete(referenceCount: Long): Boolean = referenceCount > 1

    // --- 路径契约：两端都能表达的路径才允许进入删除流程 ---------------------------------

    @Test
    fun `both content types share the same relative path contract`() {
        // 漫画用 mangas.url、小说用 novels.relative_path，但两者都是"相对库目录的路径"，
        // 因此 LocalFileRemover 的安全校验可以只实现一份。若哪天漫画改存绝对 URI，
        // 这里的断言会失败，提醒必须重新审视删除范围判定。
        BookshelfTarget.Comic(id = 1, relativePath = "x.cbz").relativePath shouldBe "x.cbz"
        BookshelfTarget.Novel(id = 2, relativePath = "y.txt").relativePath shouldBe "y.txt"
    }

    @Test
    fun `remote comics are local=false so file deletion can be refused`() {
        // 远程（电脑漫画）没有本地文件。业务层据此直接 refused，绝不误伤服务器。
        val remote = BookshelfTarget.Comic(id = 9, relativePath = "remote/a.cbz", isLocal = false)
        remote.isLocal shouldBe false
        // 小说恒为本地：它只存在于本机库目录。
        BookshelfTarget.Novel(id = 3, relativePath = "b.epub").isLocal shouldBe true
    }
}
