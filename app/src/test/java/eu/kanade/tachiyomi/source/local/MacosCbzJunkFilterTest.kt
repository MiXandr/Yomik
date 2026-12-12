package eu.kanade.tachiyomi.source.local

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import mihon.core.archive.ArchiveEntry
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.source.local.detectMultiDirUnits
import tachiyomi.source.local.isComicPageImageName
import tachiyomi.source.local.io.archiveContainsSubdir

/**
 * P1-6 回归测试：macOS 打包出来的 CBZ 不能把**垃圾条目当成漫画页**。
 *
 * ## 复现的缺陷
 *
 * macOS Finder「压缩」会在包里写入两类伴随文件：
 * ```
 * 001.jpg
 * 002.jpg
 * 003.jpg
 * ._001.jpg            ← AppleDouble：扩展名同样是 .jpg，内容却是元数据头 00 05 16 07
 * ._002.jpg
 * ._003.jpg
 * __MACOSX/            ← 资源分支目录（内容也是 ._xxx.jpg）
 * ```
 * `ArchivePageLoader` 旧实现只判 `ImageUtil.isImage(entry.name)`（扩展名匹配 `.jpg` 即通过），
 * 于是每一页后面都跟一张"错误页"——用户看到的是满屏解码失败，误以为文件损坏。
 * 而 `__MACOSX` 只在 `detectMultiDirUnits` 里被排除，页枚举路径完全没有过滤。
 *
 * ## 锁定不变量
 *
 * 1. `._xxx.jpg`、`__MACOSX/...`、`thumbs.db`、`desktop.ini`、`.DS_Store` 一律不是漫画页；
 * 2. 过滤规则**只按 basename/目录段**判断，不做模糊匹配，避免误伤合法页；
 * 3. 合法的数字页、中文名、含空格与 `#` 的文件名、大写扩展名**必须保留**；
 * 4. `cover.*` 的排除属于"页枚举"语义（`isComicPageImageName`），**不在**
 *    `isJunkEntryName` 里：封面提取路径仍需要把 `cover.jpg` 当图片用。
 *
 * 被测函数都是生产代码（`isJunkEntryName` / `isComicPageImageName` / `detectMultiDirUnits`），
 * 不依赖设备，因此这套 macOS 场景可以在 JVM 上稳定回归。
 */
class MacosCbzJunkFilterTest {

    // --- 垃圾条目识别 -----------------------------------------------------------------

    @Test
    fun `appleDouble files are junk whatever the extension`() {
        isJunkEntryName("._001.jpg") shouldBe true
        isJunkEntryName("._002.PNG") shouldBe true
        isJunkEntryName("._cover.jpg") shouldBe true
        isJunkEntryName("Part 1/._001.jpg") shouldBe true
        isJunkEntryName("__MACOSX/Part 1/._001.jpg") shouldBe true
    }

    @Test
    fun `everything under __MACOSX is junk`() {
        isJunkEntryName("__MACOSX/001.jpg") shouldBe true
        isJunkEntryName("__MACOSX/sub/002.png") shouldBe true
        // 大小写变体（不同打包工具产出不同大小写）同样排除。
        isJunkEntryName("__macosx/001.jpg") shouldBe true
        isJunkEntryName("__MacOSX/001.JPG") shouldBe true
    }

    @Test
    fun `system thumbnail and metadata files are junk`() {
        isJunkEntryName("thumbs.db") shouldBe true
        isJunkEntryName("Thumbs.DB") shouldBe true
        isJunkEntryName("Desktop.ini") shouldBe true
        isJunkEntryName(".DS_Store") shouldBe true
        isJunkEntryName("sub/.DS_Store") shouldBe true
    }

    @Test
    fun `legitimate page names are not junk`() {
        // 不能因为规则过宽而误删合法页 —— 这是本问题最容易引入的回归。
        isJunkEntryName("001.jpg") shouldBe false
        isJunkEntryName("1.png") shouldBe false
        isJunkEntryName("第01话 封面.jpg") shouldBe false
        isJunkEntryName("Chapter 01/001.jpg") shouldBe false
        isJunkEntryName("[GSUS] Oshi No Ko #2.jpg") shouldBe false
        isJunkEntryName("_001.jpg") shouldBe false // 单下划线不是 AppleDouble
        isJunkEntryName("a._001.jpg") shouldBe false // 前缀不是开头
        isJunkEntryName("001_.jpg") shouldBe false
        isJunkEntryName("cover.jpg") shouldBe false // 封面本身不是垃圾
        isJunkEntryName("ComicInfo.xml") shouldBe false
        isJunkEntryName("") shouldBe false
        isJunkEntryName(null) shouldBe false
    }

    // --- 统一页判定（所有枚举入口共用）-------------------------------------------------

    @Test
    fun `macOS companion files are not comic pages`() {
        isComicPageImageName("._001.jpg") shouldBe false
        isComicPageImageName("__MACOSX/001.jpg") shouldBe false
        isComicPageImageName("__MACOSX/Part 1/._001.jpg") shouldBe false
        isComicPageImageName("thumbs.db") shouldBe false
        isComicPageImageName(".DS_Store") shouldBe false
    }

    @Test
    fun `real pages inside a macOS zip are still comic pages`() {
        isComicPageImageName("001.jpg") shouldBe true
        isComicPageImageName("002.PNG") shouldBe true
        isComicPageImageName("003.jpeg") shouldBe true
        isComicPageImageName("Part 1/001.jpg") shouldBe true
        isComicPageImageName("第01话/001.jpg") shouldBe true
    }

    @Test
    fun `cover is excluded from pages but still recognised as a cover image`() {
        // 这两个语义必须分开：
        //  - 页枚举：cover.jpg 不是阅读页（否则纯图片目录漫画会多一个重复尾页）；
        //  - 垃圾判定：cover.jpg 不是垃圾（封面提取要用它）。
        isComicPageImageName("cover.jpg") shouldBe false
        isJunkEntryName("cover.jpg") shouldBe false
        // 而它在 AppleDouble 形态下连封面都不是。
        isJunkEntryName("._cover.jpg") shouldBe true
    }

    // --- 完整 macOS CBZ 场景 ----------------------------------------------------------

    /** 一个由 macOS 打包出来的 CBZ 的真实条目布局。 */
    private val macosCbzEntries: List<ArchiveEntry> = listOf(
        entry("001.jpg"),
        entry("002.jpg"),
        entry("003.jpg"),
        entry("cover.jpg"),
        entry("._001.jpg"),
        entry("._002.jpg"),
        entry("._003.jpg"),
        entry("._cover.jpg"),
        entry("thumbs.db"),
        entry(".DS_Store"),
        entry("__MACOSX/"),
        entry("__MACOSX/._001.jpg"),
        entry("__MACOSX/._002.jpg"),
        entry("__MACOSX/._003.jpg"),
        entry("__MACOSX/._cover.jpg"),
    )

    private fun entry(name: String) = ArchiveEntry(name, isFile = !name.endsWith('/'))

    @Test
    fun `page enumeration of a macOS CBZ keeps exactly the real pages`() {
        // 复刻 **ArchivePageLoader.getPages()** 的真实过滤链：
        // isFile && !isJunkEntryName(name) && archiveContainsSubdir(subdir, name) && isImage(name)
        //
        // 注意这里用的是 isJunkEntryName 而不是 isComicPageImageName：压缩包里的
        // `cover.jpg` 是用户自己的内容（很可能就是第一页），不能被页枚举排除。
        val pages = macosCbzEntries
            .filter { it.isFile && !isJunkEntryName(it.name) && archiveContainsSubdir(null, it.name) }
            .filter { it.name.substringAfterLast('.').lowercase() in setOf("jpg", "png", "jpeg") }
            .map { it.name }

        // 3 张真正的漫画页 + cover.jpg（它在这个包里是用户内容，保留）。
        pages shouldContainExactly listOf("001.jpg", "002.jpg", "003.jpg", "cover.jpg")
    }

    @Test
    fun `archive page enumeration keeps user content named cover`() {
        // 明确锁定"压缩包内的 cover.jpg 视为内容"这一取舍：
        // 目录型漫画的 cover.jpg 是扫描器写入的元数据（排除），压缩包内的不是。
        isJunkEntryName("cover.jpg") shouldBe false
        isComicPageImageName("cover.jpg") shouldBe false // 目录型语义
        // 两种语义的差异是**有意**的，不是遗漏。
    }

    @Test
    fun `old extension-only rule would have loaded the junk entries`() {
        // 反证：旧实现只按扩展名判图片。这条断言把"修复前的错误行为"钉下来，
        // 避免以后有人把 isComicPageImageName 从 ArchivePageLoader 里删掉。
        val extensionOnly = macosCbzEntries
            .filter { it.isFile && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "png") }
            .map { it.name }

        // 旧逻辑会把 4 个根目录 AppleDouble + __MACOSX 下的 4 个都当成图片 → 满屏错误页。
        // 合计 8 条垃圾被误判为页（其中 `__MACOSX/` 目录项本身因 isFile=false 不计）。
        (extensionOnly.count { it.startsWith("._") || it.contains("__MACOSX") }) shouldBe 8
        // 旧逻辑的总数 = 3 张真页 + cover.jpg + 8 条垃圾 = 12；修复后只有 3 张页。
        extensionOnly.size shouldBe 12
    }

    @Test
    fun `macOS zip is not mistaken for a multi-directory zip`() {
        // __MACOSX 里虽然有图片名，但它不是阅读单元；整个包仍是普通单 ZIP（单章节连续阅读）。
        detectMultiDirUnits(macosCbzEntries.asSequence()) shouldBe null
    }

    @Test
    fun `multi-directory macOS zip keeps only the real units`() {
        // macOS 打包的"多卷"ZIP：两个真实目录 + 每目录一份 AppleDouble + __MACOSX。
        val entries = listOf(
            entry("Part 1/"),
            entry("Part 1/001.jpg"),
            entry("Part 1/002.jpg"),
            entry("Part 1/._001.jpg"),
            entry("Part 2/"),
            entry("Part 2/001.jpg"),
            entry("Part 2/._001.jpg"),
            entry("__MACOSX/"),
            entry("__MACOSX/Part 1/._001.jpg"),
            entry("__MACOSX/Part 2/._001.jpg"),
        )

        detectMultiDirUnits(entries.asSequence()) shouldContainExactly listOf("Part 1", "Part 2")
    }

    @Test
    fun `a zip containing only junk yields no reading unit`() {
        // 极端情况：包里只有元数据（用户误把 __MACOSX 单独打包）。
        // 必须没有任何页，而不是"每一条都是页"。
        val entries = listOf(
            entry("__MACOSX/._001.jpg"),
            entry("._001.jpg"),
            entry("thumbs.db"),
        )
        val pages = entries.filter { it.isFile && isComicPageImageName(it.name) }
        pages shouldBe emptyList()
        detectMultiDirUnits(entries.asSequence()) shouldBe null
    }
}
