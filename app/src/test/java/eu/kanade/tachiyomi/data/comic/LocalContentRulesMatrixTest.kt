package eu.kanade.tachiyomi.data.comic

import com.hippo.unifile.UniFile
import io.kotest.matchers.shouldBe
import mihon.core.archive.ArchiveEntry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.isImageExtension
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.source.local.detectMultiDirUnits
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.isArchiveComicPageImageName
import tachiyomi.source.local.isComicPageImageName
import tachiyomi.source.local.isCoverArtImageName
import tachiyomi.source.local.isDirectoryComicPageName
import java.io.File

/**
 * S0（P1-14 迁移前置）：**本地库"目录里有没有可读内容"的判定矩阵**。
 *
 * ## 为什么测这些、而不是直接测两个 private 函数
 *
 * 生产代码里有两个**回答不同问题**的目录判定：
 *
 * | 函数 | 位置 | 回答的问题 | 可见性 |
 * |---|---|---|---|
 * | `ComicLibraryScanner.isComicContentDir` | `:app` | 这个目录**能否作为一个漫画入书架** | `private` |
 * | `LocalSource.isImageOnlyDirectory` | `:source-local` | 这本书**是不是"单章=目录自身"** | `private` |
 *
 * 两者都不可直接调用。而它们**最终都归结到同一组公开原子谓词**：
 * `Archive.isSupported` / `isImageExtension` / `isJunkEntryName` / `isComicPageImageName`。
 *
 * 因此本测试锁定**原子层**的行为矩阵 —— 这正是将来 `LocalContentRules`（S4）必须保持不变的契约。
 * 业务层（"能否入书架" vs "是否单章"）在 S4 之后仍各自独立，**不合并**。
 *
 * ## 覆盖的边界
 *
 * 空目录 / 只有元数据 / AppleDouble / 大写扩展名 / `.jpeg` / 压缩包各格式 / epub /
 * 子目录层级 / 隐藏项 / 多目录 ZIP 单元识别。
 */
class LocalContentRulesMatrixTest {

    // ---------------------------------------------------------------- 工具

    private fun childrenOf(root: UniFile): List<UniFile> = root.listFiles()?.toList().orEmpty()

    /** 模拟 `isComicContentDir` 的"原子判定"部分（不含递归与 private 逻辑）。 */
    private fun hasReadableContent(children: List<UniFile>): Boolean =
        children.any { child ->
            val name = child.name.orEmpty()
            when {
                name.startsWith('.') -> false
                isJunkEntryName(name) -> false
                child.isDirectory -> false // 递归在业务层，本矩阵只看单层
                Archive.isSupported(child) -> true
                name.substringAfterLast('.', "").equals("epub", true) -> true
                else -> isImageExtension(name)
            }
        }

    /** 模拟 `isImageOnlyDirectory` 的原子判定（无子目录 + 无归档 + 有图）。 */
    private fun isImageOnlyAtoms(children: List<UniFile>): Boolean {
        if (children.any { it.isDirectory }) return false
        if (children.any { Archive.isSupported(it) || it.extension.equals("epub", true) }) return false
        return children.any { !isJunkEntryName(it.name) && isImageExtension(it.name.orEmpty()) }
    }

    private fun tree(root: File, vararg paths: String) {
        for (p in paths) {
            File(root, p).apply {
                parentFile?.mkdirs()
                if (p.endsWith("/")) mkdirs() else writeText("x")
            }
        }
    }

    // ------------------------------------------------- 1. 空 / 纯元数据目录

    @Test
    fun `empty directory has no readable content and is not image-only`(@TempDir dir: File) {
        val root = checkNotNull(UniFile.fromFile(dir))
        hasReadableContent(childrenOf(root)) shouldBe false
        isImageOnlyAtoms(childrenOf(root)) shouldBe false
    }

    @Test
    fun `metadata-only directory is not a comic`(@TempDir dir: File) {
        tree(dir, "ComicInfo.xml", "readme.txt", ".noxml", "notes.json")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe false
        isImageOnlyAtoms(children) shouldBe false
    }

    // ------------------------------------------------- 2. 纯图片目录

    @Test
    fun `plain image directory is readable and image-only`(@TempDir dir: File) {
        tree(dir, "001.jpg", "002.png", "003.webp")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe true
        isImageOnlyAtoms(children) shouldBe true
    }

    @Test
    fun `uppercase and jpeg extensions are recognized`(@TempDir dir: File) {
        tree(dir, "001.JPG", "002.JPEG", "003.PNG", "004.WebP", "005.AVIF")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        // 审计 R18 · C-02：大小写归一与 .jpeg 已在 isImageExtension 源头处理。
        hasReadableContent(children) shouldBe true
        isImageOnlyAtoms(children) shouldBe true
    }

    @Test
    fun `junk-only directory is neither readable nor image-only`(@TempDir dir: File) {
        // 只有 AppleDouble / 缩略图：扩展名像图片、内容不是。入架即为"打开就报错"的坏书。
        tree(dir, "._001.jpg", "._002.jpg", "thumbs.db", ".DS_Store", "desktop.ini")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe false
        isImageOnlyAtoms(children) shouldBe false
    }

    @Test
    fun `cover-only directory counts as readable but cover is not a comic page`(@TempDir dir: File) {
        // cover.jpg 是扫描器自己写的元数据：能证明"目录里有图"（可入架），
        // 但**不是漫画页**（阅读时排除）。这两条必须同时成立。
        tree(dir, "cover.jpg")
        childrenOf(checkNotNull(UniFile.fromFile(dir))).let { children ->
            hasReadableContent(children) shouldBe true
            // isImageOnlyAtoms 用的是 isImageExtension（不看 cover 语义）→ true；
            // 真正的页枚举用 isComicPageImageName → cover 被排除。
            isImageOnlyAtoms(children) shouldBe true
        }
        isComicPageImageName("cover.jpg") shouldBe false
        isComicPageImageName("Cover.PNG") shouldBe false
        // 反证：封面提取路径必须仍能把 cover.jpg 当图片用（所以排除规则不能放进 isJunkEntryName）。
        isJunkEntryName("cover.jpg") shouldBe false
        isImageExtension("cover.jpg") shouldBe true
    }

    // ------------------------------------------------- 2b. P2-22 封面 vs 正文（目录上下文）

    private fun namesOf(vararg paths: String): List<String> = paths.toList()

    @Test
    fun `cover-only directory is a readable one-page comic`() {
        // P2-22 的核心取舍：目录里**只有** cover.jpg 时，它就是用户唯一能看到的图片。
        // 旧实现（一律排除 cover.*）→ 扫描器可入架、阅读器 0 页 → "打开即报页面列表为空"。
        val only = namesOf("cover.jpg")
        isDirectoryComicPageName("cover.jpg", only) shouldBe true
        isDirectoryComicPageName("Cover.PNG", namesOf("Cover.PNG")) shouldBe true
        isDirectoryComicPageName("cover.webp", namesOf("cover.webp")) shouldBe true
        isDirectoryComicPageName("cover.jpeg", namesOf("cover.jpeg")) shouldBe true
    }

    @Test
    fun `cover next to real pages stays a metadata file`() {
        // 有正文图时 cover.jpg 是扫描器写入的封面缓存 → 必须排除，否则多一个重复尾页。
        val names = namesOf("001.jpg", "002.jpg", "cover.jpg")
        isDirectoryComicPageName("cover.jpg", names) shouldBe false
        isDirectoryComicPageName("001.jpg", names) shouldBe true
        isDirectoryComicPageName("002.jpg", names) shouldBe true

        // 大写扩展名同样算"存在正文图"（旧实现用大小写敏感的 ImageUtil.isImage 会漏判）。
        val upper = namesOf("001.JPG", "cover.jpg")
        isDirectoryComicPageName("cover.jpg", upper) shouldBe false
        isDirectoryComicPageName("001.JPG", upper) shouldBe true
    }

    @Test
    fun `junk siblings do not promote cover to a page`() {
        // 只有垃圾伴随文件 + cover.jpg：垃圾不算正文图，cover 仍是唯一内容 → 是页。
        val names = namesOf("cover.jpg", "._001.jpg", "thumbs.db", ".DS_Store")
        isDirectoryComicPageName("cover.jpg", names) shouldBe true
        // 而垃圾自身永远不是页。
        isDirectoryComicPageName("._001.jpg", names) shouldBe false
        isDirectoryComicPageName("thumbs.db", names) shouldBe false
    }

    @Test
    fun `junk-only directory without cover has no pages`() {
        val names = namesOf("._001.jpg", "._002.jpg", "thumbs.db", ".DS_Store", "desktop.ini")
        names.none { isDirectoryComicPageName(it, names) } shouldBe true
    }

    @Test
    fun `cover-like names that are not the cover file remain ordinary pages`() {
        // 只有文件名主干**恰好是** cover 才算封面候选：cover_001.jpg / covers/001.jpg 都是正文。
        val names = namesOf("cover_001.jpg", "cover 002.png", "chapter-cover.jpg", "001.jpg", "cover.jpg")
        isDirectoryComicPageName("cover_001.jpg", names) shouldBe true
        isDirectoryComicPageName("cover 002.png", names) shouldBe true
        isDirectoryComicPageName("chapter-cover.jpg", names) shouldBe true
        isCoverArtImageName("cover.jpg") shouldBe true
        isCoverArtImageName("cover_001.jpg") shouldBe false
        isCoverArtImageName("chapter-cover.jpg") shouldBe false
        isCoverArtImageName("cover.jpg.txt") shouldBe false
        isCoverArtImageName("covered.png") shouldBe false
        // 非图片扩展名的 cover 也不是封面候选（不会把 cover.txt 当成唯一内容）。
        isCoverArtImageName("cover.txt") shouldBe false
        // AppleDouble 形态的 cover 是垃圾，不是封面候选。
        isCoverArtImageName("._cover.jpg") shouldBe false
    }

    @Test
    fun `archive rule keeps cover as user content`() {
        // P2-22：压缩包内 cover.jpg 是用户内容（很多单行本第一页就叫 cover.jpg），
        // 与 DirectoryPageLoader 的目录语义**有意不同**。
        isArchiveComicPageImageName("cover.jpg") shouldBe true
        isArchiveComicPageImageName("Cover.JPG") shouldBe true
        isComicPageImageName("cover.jpg") shouldBe false // 无上下文的旧规则仍然排除
        // 垃圾仍然排除。
        isArchiveComicPageImageName("._001.jpg") shouldBe false
        isArchiveComicPageImageName("__MACOSX/001.jpg") shouldBe false
        isArchiveComicPageImageName("thumbs.db") shouldBe false
        isArchiveComicPageImageName("ComicInfo.xml") shouldBe false
        isArchiveComicPageImageName(null) shouldBe false
    }

    @Test
    fun `cover-only cbz is a valid single-page chapter`() {
        // 回归：archiveContainsComicPages 旧实现用 isComicPageImageName → 只有 cover.jpg 的 CBZ
        // 被判为"无效章节"从文件夹漫画里消失，而 ArchivePageLoader 打开同一文件却有 1 页。
        val entries = listOf("cover.jpg")
        entries.any { isArchiveComicPageImageName(it) } shouldBe true
        // 对照：旧规则会得到 false（这正是被修掉的缺陷）。
        entries.any { isComicPageImageName(it) } shouldBe false
    }

    // ------------------------------------------------- 3. 归档 / 电子书

    @Test
    fun `every supported archive extension is recognized`(@TempDir dir: File) {
        val archives = listOf("a.zip", "b.cbz", "c.rar", "d.cbr", "e.7z", "f.cb7", "g.tar", "h.cbt")
        for (name in archives) {
            tree(dir, name)
            val child = childrenOf(checkNotNull(UniFile.fromFile(dir))).first { it.name == name }
            Archive.isSupported(child) shouldBe true
        }
    }

    @Test
    fun `archive extension matching is case insensitive`(@TempDir dir: File) {
        tree(dir, "A.ZIP", "B.CbZ")
        for (name in listOf("A.ZIP", "B.CbZ")) {
            val child = childrenOf(checkNotNull(UniFile.fromFile(dir))).first { it.name == name }
            Archive.isSupported(child) shouldBe true
        }
    }

    @Test
    fun `epub counts as readable content but is not an archive`(@TempDir dir: File) {
        tree(dir, "book.epub")
        val child = childrenOf(checkNotNull(UniFile.fromFile(dir))).first { it.name == "book.epub" }
        Archive.isSupported(child) shouldBe false
        child.name!!.substringAfterLast('.', "").equals("epub", true) shouldBe true
    }

    // ------------------------------------------------- 4. 有子目录时的分歧（核心）

    @Test
    fun `directory with a subdirectory is readable but never image-only`(@TempDir dir: File) {
        // 这是两个判定的**本质分歧点**，也是问题单称为"语义相反"的地方。
        // 正确理解：能入书架（true）但打开方式是多章节（false）—— 两者都对。
        tree(dir, "Vol 1/001.jpg", "Vol 2/001.jpg")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe false // 单层原子判定看不到子目录内容
        isImageOnlyAtoms(children) shouldBe false // 有子目录 → 不是纯图片目录

        // 递归后（业务层 isComicContentDir 的 depth=2）才为 true：
        val vol1 = children.first { it.name == "Vol 1" }
        hasReadableContent(childrenOf(vol1)) shouldBe true
    }

    @Test
    fun `directory containing both images and an archive is readable but not image-only`(@TempDir dir: File) {
        // 关键回归：扫描器预提取写入的 cover.jpg 不能让「含 zip 的文件夹」被误判为纯图片目录，
        // 否则 zip 章节全部消失、只剩目录内图片（多 ZIP 无法阅读的老 Bug）。
        tree(dir, "001.jpg", "chapters.zip", "cover.jpg")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe true
        isImageOnlyAtoms(children) shouldBe false
    }

    @Test
    fun `hidden entries are ignored for content detection`(@TempDir dir: File) {
        tree(dir, ".hidden.jpg", ".nomedia")
        val children = childrenOf(checkNotNull(UniFile.fromFile(dir)))
        hasReadableContent(children) shouldBe false
        // isImageOnlyAtoms 不单独过滤隐藏项（生产实现依赖上游已过滤），这里记录原子层的差异：
        isImageOnlyAtoms(children) shouldBe true
    }

    // ------------------------------------------------- 5. 多目录 ZIP 单元识别

    private fun entries(vararg names: String): Sequence<ArchiveEntry> =
        names.asSequence().map { ArchiveEntry(it, isFile = !it.endsWith('/')) }

    @Test
    fun `multi-dir zip unit detection excludes junk and hidden tops`() {
        detectMultiDirUnits(
            entries(
                "Part 1/001.jpg",
                "Part 1/002.jpg",
                "Part 2/001.jpg",
                "__MACOSX/Part 1/001.jpg",
                ".hidden/001.jpg",
                "Info/readme.txt",
            ),
        ) shouldBe listOf("Part 1", "Part 2")
    }

    @Test
    fun `single unit zip stays single chapter`() {
        detectMultiDirUnits(entries("Manga/001.jpg", "Manga/002.jpg")) shouldBe null
        detectMultiDirUnits(entries("001.jpg", "002.jpg")) shouldBe null
        detectMultiDirUnits(entries()) shouldBe null
    }

    @Test
    fun `root images plus one dir produces two units`() {
        detectMultiDirUnits(entries("001.jpg", "Part 1/001.jpg")) shouldBe listOf("", "Part 1")
    }

    // ------------------------------------------------- 6. 页名判定

    @Test
    fun `comic page name rules`() {
        // 正例
        isComicPageImageName("001.jpg") shouldBe true
        isComicPageImageName("001.JPG") shouldBe true
        isComicPageImageName("001.jpeg") shouldBe true
        isComicPageImageName("Part 1/001.png") shouldBe true
        isComicPageImageName("第1话 001.webp") shouldBe true
        // 反例：元数据 / 封面 / 垃圾 / 非图片
        isComicPageImageName("cover.jpg") shouldBe false
        isComicPageImageName("COVER.JPG") shouldBe false
        isComicPageImageName("thumbs.db") shouldBe false
        isComicPageImageName("Thumbs.DB") shouldBe false
        isComicPageImageName("._001.jpg") shouldBe false
        isComicPageImageName("__MACOSX/001.jpg") shouldBe false
        isComicPageImageName("ComicInfo.xml") shouldBe false
        isComicPageImageName("chapter.zip") shouldBe false
    }
}
