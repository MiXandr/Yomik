package eu.kanade.tachiyomi.util.system

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 0.0.5-3「打开所在位置」：把本地条目所在目录映射到系统文件管理器
 * （ExternalStorageProvider）的 document id 的纯逻辑单测。
 *
 * 模拟器实测：DocumentsUI 只认得 ExternalStorageProvider 的 document URI 并直接定位到目录；
 * app 自己的 FileProvider content:// URI 会被它当成未知文档、退回默认的 Downloads 页。
 */
class BookLocationPathTest {

    private fun rel(base: String, target: String): String? =
        relativePathInside(File(base), File(target))

    @Test
    fun `relative path inside a volume is slash separated`() {
        rel("/storage/emulated/0", "/storage/emulated/0/Yomik/comic/CrossTypeLab") shouldBe
            "Yomik/comic/CrossTypeLab"
        rel("/storage/emulated/0", "/storage/emulated/0/Yomik/novel") shouldBe "Yomik/novel"
    }

    @Test
    fun `the volume root itself maps to an empty relative path`() {
        rel("/storage/emulated/0", "/storage/emulated/0") shouldBe ""
    }

    @Test
    fun `a sibling with a shared path prefix is not inside the volume`() {
        // 前缀字符串相等但目录不同：/storage/emulated/0 与 /storage/emulated/01。
        rel("/storage/emulated/0", "/storage/emulated/01/Yomik") shouldBe null
        // `..` 规范化后越出卷范围：不在卷内。
        rel("/storage/emulated/0", "/storage/emulated/0/../other") shouldBe null
        // `..` 规范化后仍在卷内：按规范化后的位置返回相对路径。
        rel("/storage/emulated/0", "/storage/emulated/0/Yomik/../other") shouldBe "other"
        rel("/storage/emulated/0", "/data/local/tmp/Yomik") shouldBe null
    }

    @Test
    fun `a file location uses its parent directory document id`() {
        parentDocumentId("primary:Yomik/novel/GapLab.txt") shouldBe "primary:Yomik/novel"
        parentDocumentId("primary:Yomik/comic/Book/01/01.png") shouldBe "primary:Yomik/comic/Book/01"
        parentDocumentId("1A2B-3C4D:Yomik/novel/a.txt") shouldBe "1A2B-3C4D:Yomik/novel"
    }

    @Test
    fun `a document at the volume root or malformed id has no parent directory`() {
        parentDocumentId("primary:GapLab.txt") shouldBe null
        parentDocumentId("primary:Yomik") shouldBe null
        parentDocumentId("no-colon") shouldBe null
    }
}
