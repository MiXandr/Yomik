package eu.kanade.tachiyomi.data.comic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class LocalComicOpenGuardTest {

    private fun chapter(
        id: Long,
        url: String,
        name: String = url,
        sourceOrder: Long = 0,
    ) = Chapter.create().copy(
        id = id,
        url = url,
        name = name,
        sourceOrder = sourceOrder,
    )

    /** 同名/同路径：url 完全一致时精确命中（文件未换名，内容替换后章节行无需变更）。 */
    @Test
    fun `matches by exact url`() {
        val fresh = listOf(
            chapter(10, "MultiPart.zip/Part 1"),
            chapter(11, "MultiPart.zip/Part 2"),
        )
        val clicked = chapter(99, "MultiPart.zip/Part 1")
        assertEquals(10, matchChapter(fresh, clicked)!!.id)
    }

    /** 移动/改名：扫描器移动匹配保留 _id、只更新 url 前缀，末段（Part 名）应兜底命中。 */
    @Test
    fun `matches by url suffix after rename`() {
        val fresh = listOf(
            chapter(10, "Renamed.zip/Part 1"),
            chapter(11, "Renamed.zip/Part 2"),
        )
        val clicked = chapter(99, "OldName.zip/Part 1")
        assertEquals(10, matchChapter(fresh, clicked)!!.id)
    }

    /** 根单元（尾斜杠）改名后按末段匹配。 */
    @Test
    fun `matches root unit after rename`() {
        val fresh = listOf(
            chapter(20, "Renamed.zip/Part 1"),
            chapter(21, "Renamed.zip/"),
        )
        val clicked = chapter(99, "OldName.zip/")
        assertEquals(21, matchChapter(fresh, clicked)!!.id)
    }

    /** 末段同名但存在多个候选（如两个 Part 1 冲突）时不应误命中，落到 sourceOrder。 */
    @Test
    fun `ambiguous suffix falls back to source order`() {
        val fresh = listOf(
            chapter(10, "A.zip/Part 1", sourceOrder = 0),
            chapter(11, "B.zip/Part 1", sourceOrder = 1),
        )
        val clicked = chapter(99, "Old.zip/Part 1", sourceOrder = 1)
        assertEquals(11, matchChapter(fresh, clicked)!!.id)
    }

    /** url 与末段、sourceOrder 都匹配不上时按章节名兜底。 */
    @Test
    fun `falls back to name`() {
        val fresh = listOf(
            chapter(30, "New1.zip", name = "第一卷", sourceOrder = 0),
            chapter(31, "New2.zip", name = "第二卷", sourceOrder = 1),
        )
        val clicked = chapter(99, "Old.zip", name = "第二卷", sourceOrder = 7)
        assertEquals(31, matchChapter(fresh, clicked)!!.id)
    }

    /** 章节完全不存在（漫画文件已删且无新文件）→ null，调用方提示并退出。 */
    @Test
    fun `returns null when nothing matches`() {
        val fresh = listOf(
            chapter(30, "New1.zip/Part 1"),
            chapter(31, "New1.zip/Part 2"),
        )
        val clicked = chapter(99, "Gone.zip/Part 9", name = "不存在的卷", sourceOrder = 42)
        assertNull(matchChapter(fresh, clicked))
    }

    /** 空章节列表（文件删除后扫描已清行）→ null。 */
    @Test
    fun `returns null on empty fresh list`() {
        assertNull(matchChapter(emptyList(), chapter(1, "X.zip/Part 1")))
    }
}

class LocalComicOpenDecisionTest {

    private fun chapter(
        id: Long,
        url: String,
        name: String = url,
        sourceOrder: Long = 0,
    ) = Chapter.create().copy(
        id = id,
        url = url,
        name = name,
        sourceOrder = sourceOrder,
    )

    // ---------- 统一章节数量判定（0 / 1 / >=2 → 分流） ----------

    /** 0 个有效章节 → 选择页（空内容展示），不得进入阅读器。 */
    @Test
    fun `zero valid chapters opens selector`() {
        val decision = decideOpenTarget(emptyList(), emptyList())
        assertEquals(OpenDecision.SelectChapter, decision)
    }

    /** 多章节 zip / 文件夹多有效章节 → 选择页。 */
    @Test
    fun `multiple valid chapters open selector`() {
        val decision = decideOpenTarget(
            listOf("MangaB.zip/Part 1", "MangaB.zip/Part 2", "MangaB.zip/Part 3"),
            listOf(
                chapter(1, "MangaB.zip/Part 1"),
                chapter(2, "MangaB.zip/Part 2"),
                chapter(3, "MangaB.zip/Part 3"),
            ),
        )
        assertEquals(OpenDecision.SelectChapter, decision)
    }

    /** 单章节单 zip：DB 已有同 url 章节行 → 直接读该行（身份/进度保留）。 */
    @Test
    fun `single valid chapter matches db row by url`() {
        val db = listOf(chapter(7, "MangaA.zip", "MangaA.zip"))
        val decision = decideOpenTarget(listOf("MangaA.zip"), db)
        assertEquals(
            OpenDecision.ReadChapter(chapter(7, "MangaA.zip")),
            decision,
        )
    }

    /** 文件夹内唯一有效章节（情况 C 只剩一个有效 zip）→ 直接读该章节，不再是选择页。 */
    @Test
    fun `folder with single valid chapter reads that chapter`() {
        val db = listOf(chapter(9, "MangaC/Part1.zip"))
        val decision = decideOpenTarget(listOf("MangaC/Part1.zip"), db)
        assertEquals(OpenDecision.ReadChapter(chapter(9, "MangaC/Part1.zip")), decision)
    }

    /** 多目录 ZIP 的单单元情形（含无效目录/辅助文件，规则判定只有 1 个有效单元）→ 直接读文件本身。 */
    @Test
    fun `single unit multi-dir zip with junk reads file itself`() {
        val db = listOf(chapter(11, "MangaD.zip"))
        val decision = decideOpenTarget(listOf("MangaD.zip"), db)
        assertEquals(OpenDecision.ReadChapter(chapter(11, "MangaD.zip")), decision)
    }

    /** 有效章节存在但 DB 行缺失（新文件未扫描/扫描竞态）→ 先同步再读（SyncThenRead）。 */
    @Test
    fun `valid chapter missing in db requests sync then read`() {
        val decision = decideOpenTarget(listOf("MangaE.zip"), emptyList())
        assertEquals(OpenDecision.SyncThenRead("MangaE.zip"), decision)
    }

    /** 0 章但 DB 有陈旧行 → 以有效章节判定为准：选择页（陈旧行不误触直达）。 */
    @Test
    fun `stale db rows with zero valid chapters open selector`() {
        val decision = decideOpenTarget(
            emptyList(),
            listOf(chapter(1, "MangaF.zip/Part 1"), chapter(2, "MangaF.zip/Part 2")),
        )
        assertEquals(OpenDecision.SelectChapter, decision)
    }

    /** 多章但 DB 只有一行（扫描竞态中间态）→ 以有效章节判定为准：选择页。 */
    @Test
    fun `db with partial rows while fs has multiple chapters opens selector`() {
        val decision = decideOpenTarget(
            listOf("MangaG.zip/Part 1", "MangaG.zip/Part 2"),
            listOf(chapter(1, "MangaG.zip/Part 1")),
        )
        assertEquals(OpenDecision.SelectChapter, decision)
    }
}
