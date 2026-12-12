package eu.kanade.tachiyomi.data.comic

import com.hippo.unifile.UniFile
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * S0 可行性探针：**真实 [UniFile] 在 JVM 单元测试里哪些能力可用、哪些不可用**。
 *
 * 结论（实测，不是推测）直接决定后续 S1–S6 的测试写法，避免重复踩坑：
 *
 * | `UniFile` 成员 | JVM 单测可用 | 原因 |
 * |---|---|---|
 * | `fromFile(File)` | ✅ | 只构造 `RawFile`，不碰 Android |
 * | `listFiles()` / `isDirectory` / `isFile` | ✅ | 纯 `java.io.File` 委托 |
 * | `length()` / `lastModified()` / `name` | ✅ | 纯 `java.io.File` 委托 |
 * | `findFile(name)` | ❌ | 内部调用 `android.text.TextUtils.isEmpty` → `RuntimeException: not mocked` |
 * | `getUri()` | ❌ | 构造 `android.net.Uri` |
 *
 * 因此：**扫描器相关的 JVM 测试必须从 `listFiles()` 的返回值里按名字挑子项**，
 * 不能调用 `findFile`。这不是缺陷，只是测试环境的边界。
 */
class UniFileTestFeasibilityTest {

    /** 从父目录的 `listFiles()` 里按名字取子项（`findFile` 在 JVM 测试不可用）。 */
    private fun childOf(parent: UniFile, name: String): UniFile =
        parent.listFiles()!!.first { it.name == name }

    @Test
    fun `real UniFile wraps a real directory and lists children`(@TempDir dir: File) {
        File(dir, "Manga A").mkdirs()
        File(dir, "Manga A/001.jpg").writeText("x")
        File(dir, "Manga A/002.jpg").writeText("x")
        File(dir, "cover.zip").writeText("x")

        val root = checkNotNull(UniFile.fromFile(dir))

        root.isDirectory shouldBe true
        root.listFiles()!!.map { it.name }.sortedBy { it } shouldBe
            listOf("Manga A", "cover.zip")

        val manga = childOf(root, "Manga A")
        manga.isDirectory shouldBe true
        manga.listFiles()!!.map { it.name }.sortedBy { it } shouldBe listOf("001.jpg", "002.jpg")

        // 扫描器增量判定（P1-5）依赖的原始属性，在 JVM 里同样可用。
        manga.lastModified() shouldBe File(dir, "Manga A").lastModified()
        childOf(root, "cover.zip").length() shouldBe File(dir, "cover.zip").length()
        childOf(root, "cover.zip").isFile shouldBe true
    }

    @Test
    fun `directory length delegates to java File length, not minus one`(@TempDir dir: File) {
        File(dir, "Manga A").mkdirs()
        // 扫描器用 `if (isDirectory) -1L else length()` 自行规范目录 size（见 cheapStat）；
        // UniFile 本身**不**返回 -1，而是透传 java.io.File.length()。记录实测，避免误以为
        // "目录 length() 恒为 -1" 而写出错误测试。
        val manga = childOf(checkNotNull(UniFile.fromFile(dir)), "Manga A")
        manga.isDirectory shouldBe true
        manga.length() shouldBe File(dir, "Manga A").length()
    }

    @Test
    fun `UniFile reports extension-less and hidden names verbatim`(@TempDir dir: File) {
        File(dir, ".nomedia").writeText("")
        File(dir, "noext").writeText("x")
        val root = checkNotNull(UniFile.fromFile(dir))
        root.listFiles()!!.map { it.name }.sortedBy { it } shouldBe listOf(".nomedia", "noext")
    }

    @Test
    fun `findFile is not usable in JVM unit tests because it needs android TextUtils`(@TempDir dir: File) {
        File(dir, "child.txt").writeText("x")
        val root = checkNotNull(UniFile.fromFile(dir))

        // 这条断言把"不可用"钉成契约：若将来 unifile 换了实现让它可用，
        // 本测试会失败并提示可以放宽测试写法（这是**好事**，不是回归）。
        val thrown = runCatching { root.findFile("child.txt") }.exceptionOrNull()
        (thrown is RuntimeException) shouldBe true
        (thrown?.message?.contains("TextUtils") == true) shouldBe true
    }
}
