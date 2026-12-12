package eu.kanade.tachiyomi.data.comic

import com.hippo.unifile.UniFile
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.LocalChaptersUnavailableException
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.MangaEntryResolution
import java.io.File

/**
 * C-30（P0，数据不可逆丢失）：**本地漫画目录读取失败 ≠ 目录为空**。
 *
 * ## 缺陷回顾
 *
 * `LocalSource.getChapterList()` 用 `?: emptyList()` 与 `listFiles().orEmpty()` 表达"读不到"，
 * 而 `SyncChaptersWithSource` 又把"源返回空列表"当成权威快照（原实现把本地源排除在
 * 空列表保护之外），于是：
 *
 *   一次 SAF 抖动 → 章节列表空 → `removeChaptersWithIds` 删掉全部章节行
 *   → `history` 通过 `ON DELETE CASCADE` 一起消失（阅读进度与历史不可恢复）。
 *
 * ## 本测试锁定的契约
 *
 * 1. 库根不可用 → `Unavailable`（**不是** `Missing`）；
 * 2. 定位过程中抛异常（SAF 权限撤销等） → `Unavailable`；
 * 3. `Missing` 只表示"库可用、但确实没有这个条目"；
 * 4. 条目确实存在 → `Found`；
 * 5. 空目录枚举 → **空列表**（真实空目录，允许清理），不是失败；
 * 6. `listFiles()` 返回 null → **null**（读失败），不是空列表；
 * 7. "读不到"的信号是异常（[LocalChaptersUnavailableException]），不是空列表 ——
 *    只有异常能让同步逻辑整体放弃，空列表做不到。
 *
 * ## 测试环境边界（实测约束）
 *
 * - `UniFile.findFile()` 在 JVM 单测里不可用（内部依赖 `android.text.TextUtils`），
 *   见 `UniFileTestFeasibilityTest`。因此这里注入 `childLookup` 替身驱动各分支。
 * - `StorageManager` 是 final 类、构造即碰 Android `Context`，用 mockk 造空实例，
 *   并通过 `baseDirectoryProvider` 注入库根。
 */
class LocalChaptersFailureIsolationTest {

    private val noopStorage: StorageManager = mockk(relaxed = true)

    private fun fileSystem(
        root: UniFile?,
        lookup: (UniFile, String) -> UniFile? = { d, s -> d.findFile(s) },
        rootThrows: Boolean = false,
    ) = LocalSourceFileSystem(
        storageManager = noopStorage,
        baseDirectoryProvider = {
            if (rootThrows) throw SecurityException("SAF permission revoked")
            root
        },
        childLookup = lookup,
    )

    // ---------------------------------------------------- 1. 库根不可用

    @Test
    fun `no base directory is unavailability never missing`() {
        // 关键区分：SAF 权限被撤销时库根为 null。
        // 旧代码把它变成 `emptyList()` = "这本书没有章节" → 删章节 + 删历史。
        fileSystem(root = null).resolveMangaEntry("Some Manga")
            .shouldBeInstanceOf<MangaEntryResolution.Unavailable>()
    }

    @Test
    fun `storage access throwing is unavailability`() {
        fileSystem(root = null, rootThrows = true).resolveMangaEntry("Some Manga")
            .shouldBeInstanceOf<MangaEntryResolution.Unavailable>()
    }

    // ---------------------------------------------------- 2. 条目确实存在

    @Test
    fun `existing entry resolves to found`(@TempDir dir: File) {
        File(dir, "My Manga").mkdirs()
        val root = checkNotNull(UniFile.fromFile(dir))
        val manga = checkNotNull(UniFile.fromFile(File(dir, "My Manga")))
        // 注入替身而不是真实 findFile（后者在 JVM 单测不可用，见类注释）。
        val resolution = fileSystem(root, lookup = { _, segment -> if (segment == "My Manga") manga else null })
            .resolveMangaEntry("My Manga")
        resolution.shouldBeInstanceOf<MangaEntryResolution.Found>()
        (resolution as MangaEntryResolution.Found).entry.isDirectory shouldBe true
    }

    // ---------------------------------------------------- 3. 确实不存在

    @Test
    fun `absent entry is missing when the library root is readable`(@TempDir dir: File) {
        val root = checkNotNull(UniFile.fromFile(dir))
        // 库根可读、findFile 正常返回 null → 这本书真的不在磁盘上（允许删除）。
        fileSystem(root, lookup = { _, _ -> null })
            .resolveMangaEntry("Gone") shouldBe MangaEntryResolution.Missing
    }

    // ---------------------------------------------------- 4. SAF 抖动

    @Test
    fun `saf throwing during lookup is unavailability`(@TempDir dir: File) {
        val root = checkNotNull(UniFile.fromFile(dir))
        // 最关键的一条：旧实现里 SAF 抛异常会冒泡到上层 `getOrElse{emptyList()}`
        // → 空章节列表 → 删章节 + 删历史。现在必须是 Unavailable。
        fileSystem(root, lookup = { _, _ -> throw SecurityException("permission revoked") })
            .resolveMangaEntry("My Manga")
            .shouldBeInstanceOf<MangaEntryResolution.Unavailable>()
    }

    @Test
    fun `mid path failure is unavailability not missing`(@TempDir dir: File) {
        val root = checkNotNull(UniFile.fromFile(dir))
        File(dir, "Author").mkdirs()
        // 第一段解析成功、第二段抛异常：仍然必须是 Unavailable（不能当成"书没了"）。
        val author = checkNotNull(UniFile.fromFile(File(dir, "Author")))
        fileSystem(
            root,
            lookup = { _, segment ->
                if (segment == "Author") author else throw java.io.IOException("I/O error")
            },
        ).resolveMangaEntry("Author/Vol 1")
            .shouldBeInstanceOf<MangaEntryResolution.Unavailable>()
    }

    // ---------------------------------------------------- 5. 空目录 vs 失败

    @Test
    fun `empty directory enumerates to an empty list not a failure`(@TempDir dir: File) {
        val empty = File(dir, "Empty").apply { mkdirs() }
        val emptyUni = checkNotNull(UniFile.fromFile(empty))
        // 真实空目录 = 空列表（允许下游按"确实没有章节"处理）。
        LocalSourceFileSystem.listChildrenOrNull(emptyUni) shouldBe emptyList()
    }

    @Test
    fun `unreadable directory enumerates to null not an empty list`(@TempDir dir: File) {
        // 指向**不存在路径**的 UniFile：listFiles() 返回 null（既不抛异常，也不是空数组）。
        val missingUni = checkNotNull(UniFile.fromFile(File(dir, "Vanished")))
        LocalSourceFileSystem.listChildrenOrNull(missingUni) shouldBe null
    }

    // ---------------------------------------------------- 6. 异常语义

    @Test
    fun `chapters unavailable exception carries the offending manga`() {
        val e = LocalChaptersUnavailableException("cannot access local manga 'X/y'")
        e.message!!.contains("X/y") shouldBe true
    }

    @Test
    fun `chapters unavailable is distinct from no chapters`() {
        // 语义不同、不可互相替代：
        //  - NoChaptersException：拿到了空快照（可清理、UI 提示"没有章节"）；
        //  - LocalChaptersUnavailableException：没拿到快照（绝不清理、UI 提示"读取失败"）。
        val unavailable = LocalChaptersUnavailableException("x")
        val noChapters = tachiyomi.domain.chapter.model.NoChaptersException()
        // 两个异常是**互不继承**的独立类型，上层才能用 catch 分支区分。
        (unavailable::class == noChapters::class) shouldBe false
        (unavailable is Exception) shouldBe true
    }
}
