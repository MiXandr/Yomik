package eu.kanade.tachiyomi.source.local

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import mihon.core.archive.ArchiveEntry
import org.junit.jupiter.api.Test
import tachiyomi.source.local.detectMultiDirUnits
import tachiyomi.source.local.isComicPageImageName
import tachiyomi.source.local.io.archiveContainsSubdir

/**
 * Phase 3-C-1：单 ZIP 内多顶层目录识别（多目录 ZIP）的纯逻辑测试。
 *
 * 覆盖 Phase 3-B §1 定稿算法：
 *  - 0/1 个有效阅读单元 → 普通单 ZIP（保持单章节连续阅读）；
 *  - >= 2 个有效阅读单元 → 多目录 ZIP（每个单元一章）；
 *  - 根图片单元（""）与顶层目录单元；
 *  - 排除 __MACOSX / 隐藏目录 / 纯元数据目录 / cover.* / thumbs.db；
 *  - 中文与空格目录名原样保留（不做 URL 编码）；
 *  - subdir 过滤规则（Reader 只读对应单元，杜绝串章）。
 */
class MultiDirZipDetectionTest {

    private fun entries(vararg names: String): Sequence<ArchiveEntry> =
        names.asSequence().map { name -> ArchiveEntry(name, isFile = !name.endsWith('/')) }

    // ---------- 分类算法 ----------

    @Test
    fun `plain zip with images at root stays single chapter`() {
        detectMultiDirUnits(entries("001.jpg", "002.jpg", "003.jpg")).shouldBeNull()
    }

    @Test
    fun `zip with single top dir stays single chapter`() {
        detectMultiDirUnits(entries("Manga/001.jpg", "Manga/002.jpg", "Manga/003.jpg")).shouldBeNull()
    }

    @Test
    fun `zip with single top dir plus macosx junk stays single chapter`() {
        detectMultiDirUnits(entries("Manga/001.jpg", "Manga/002.jpg", "__MACOSX/001.jpg")).shouldBeNull()
    }

    @Test
    fun `zip with two top dirs becomes multi unit`() {
        detectMultiDirUnits(entries("Part 1/001.jpg", "Part 1/002.jpg", "Part 2/001.jpg", "Part 2/002.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `zip with three top dirs becomes three units`() {
        detectMultiDirUnits(entries("A/1.jpg", "B/1.jpg", "C/1.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("A", "B", "C")
    }

    @Test
    fun `root images plus subdirs produce root unit plus subdir units`() {
        detectMultiDirUnits(entries("001.jpg", "002.jpg", "Part 1/001.jpg", "Part 2/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("", "Part 1", "Part 2")
    }

    @Test
    fun `macosx dir is excluded even when it contains images`() {
        detectMultiDirUnits(entries("Part 1/001.jpg", "Part 2/001.jpg", "__MACOSX/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `hidden top dir is excluded`() {
        detectMultiDirUnits(entries("Part 1/001.jpg", "Part 2/001.jpg", ".hidden/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `metadata files at root do not form a unit`() {
        detectMultiDirUnits(
            entries("Part 1/001.jpg", "Part 2/001.jpg", "cover.jpg", "Thumbs.db", "ComicInfo.xml", "readme.txt"),
        ).shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `metadata-only top dir is excluded`() {
        detectMultiDirUnits(entries("Part 1/001.jpg", "Part 2/001.jpg", "META/cover.jpg", "META/ComicInfo.xml"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `chinese dir names are preserved verbatim`() {
        detectMultiDirUnits(entries("第一部分/001.jpg", "第一部分/002.jpg", "第二部分/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("第一部分", "第二部分")
    }

    @Test
    fun `dir names with spaces are preserved verbatim`() {
        detectMultiDirUnits(entries("Part 1/001.jpg", "Part 2/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    @Test
    fun `explicit directory entries are handled`() {
        detectMultiDirUnits(entries("Part 1/", "Part 1/001.jpg", "Part 2/", "Part 2/001.jpg"))
            .shouldNotBeNull()
            .shouldContainExactlyInAnyOrder("Part 1", "Part 2")
    }

    // ---------- 漫画页图片判定 ----------

    @Test
    fun `comic page image names are detected`() {
        isComicPageImageName("001.jpg") shouldBe true
        isComicPageImageName("Part 1/001.png") shouldBe true
        isComicPageImageName("002.webp") shouldBe true
        isComicPageImageName("002.avif") shouldBe true
    }

    @Test
    fun `extension list matches the authoritative ImageUtil list`() {
        // 审计 R18 · C-02 回归：大小写与 .jpeg 都必须被识别为漫画页。
        // 历史缺陷（两处同源）：扩展名表全小写、比较区分大小写：
        //   ① LocalSource.isComicPageImageName 把原始大小写 name 传给 isImageExtension；
        //   ② ComicLibraryScanner.isComicContentDir 同样传原始 name。
        // 后果：大写扩展名的纯图片目录漫画**根本不会被扫描器枚举**（total 里没有它）。
        // 现在大小写归一与 .jpeg 都在 isImageExtension 源头处理，本条钉死这一契约。
        isComicPageImageName("002.jpeg") shouldBe true
        isComicPageImageName("002.JPG") shouldBe true
        isComicPageImageName("002.JPEG") shouldBe true
        isComicPageImageName("002.PNG") shouldBe true
        isComicPageImageName("002.WebP") shouldBe true
        isComicPageImageName("002.AVIF") shouldBe true
        // 非图片仍然必须为 false。
        isComicPageImageName("002.zip") shouldBe false
        isComicPageImageName("ComicInfo.xml") shouldBe false
        // 大写封面/缩略图仍须排除（排除逻辑在 lowercase 之后）。
        isComicPageImageName("COVER.JPG") shouldBe false
        isComicPageImageName("Thumbs.DB") shouldBe false
    }

    @Test
    fun `cover and thumbs files are not comic pages`() {
        isComicPageImageName("cover.jpg") shouldBe false
        isComicPageImageName("Cover.PNG") shouldBe false
        isComicPageImageName("Thumbs.db") shouldBe false
        isComicPageImageName("ComicInfo.xml") shouldBe false
        isComicPageImageName("Part 1/cover.jpg") shouldBe false
    }

    // ---------- subdir 过滤（Reader 串章防护） ----------

    @Test
    fun `subdir filter keeps only matching entries`() {
        // 普通 archive：不过滤
        archiveContainsSubdir(null, "001.jpg") shouldBe true
        archiveContainsSubdir(null, "Part 1/001.jpg") shouldBe true
        // 根单元：只保留顶层文件
        archiveContainsSubdir("", "001.jpg") shouldBe true
        archiveContainsSubdir("", "Part 1/001.jpg") shouldBe false
        // Part 单元：只保留该顶层段前缀
        archiveContainsSubdir("Part 1", "Part 1/001.jpg") shouldBe true
        archiveContainsSubdir("Part 1", "Part 1/002.jpg") shouldBe true
        archiveContainsSubdir("Part 1", "Part 2/001.jpg") shouldBe false
        archiveContainsSubdir("Part 1", "Part 10/001.jpg") shouldBe false
        archiveContainsSubdir("Part 1", "001.jpg") shouldBe false
    }
}
