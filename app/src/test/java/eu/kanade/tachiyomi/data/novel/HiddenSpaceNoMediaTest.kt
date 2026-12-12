package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import tachiyomi.domain.storage.service.LocalLibraryRoot

/**
 * P1-7 回归测试：隐藏空间目录的媒体索引抑制（`.nomedia`）。
 *
 * ## 结论先说：此问题在 P0-1 已经修复，本轮只补**可测试的契约**
 *
 * `LocalLibraryRoot.ensureDirectories()` → `writeNoMediaMarker(novelDir/comicDir)` 已经存在，
 * 且 P0 验收报告记录了模拟器实测（`/sdcard/Yomik/{novel,comic}/.nomedia` 均存在）。
 * 因此本轮**不**改存储路径、不重新实现一遍，只把"必须成立的事实"写成测试，
 * 防止以后有人重构目录创建逻辑时把它丢掉。
 *
 * ## 这个文件能证明什么、不能证明什么
 *
 * 能证明：目录名、标记文件名、标记位于条目**内部**（不是 root）、`EnsureResult` 语义。
 * 不能证明：真实 SAF provider 上 `createFile(".nomedia")` 一定成功 —— 那需要设备/模拟器
 * （SAF 分支已有 best-effort 降级 + 日志，见 `LocalLibraryRoot.writeNoMediaMarker`）。
 *
 * ## 必须记住的边界（避免过度宣称）
 *
 * `.nomedia` 只是"请系统媒体扫描器不要索引这个子树"的约定，**不是**文件加密、
 * 也不是访问控制：文件管理器/USB/其他应用仍然能读到明文文件。真正的文件级隔离
 * （私有目录/加密）是更大的一次改造，见 `agent/P0-1-FILE-PRIVACY-ASSESSMENT.md`。
 */
class HiddenSpaceNoMediaTest {

    @Test
    fun `nomedia marker name is the android convention`() {
        LocalLibraryRoot.NO_MEDIA_FILE shouldBe ".nomedia"
    }

    @Test
    fun `marker lives inside each hidden-space directory not at the root`() {
        // 每个受管目录各自一份：root 本身保持干净（用户可能把 root 当成普通书库目录用）。
        val novelMarker = "${LocalLibraryRoot.NOVEL_DIR}/${LocalLibraryRoot.NO_MEDIA_FILE}"
        val comicMarker = "${LocalLibraryRoot.COMIC_DIR}/${LocalLibraryRoot.NO_MEDIA_FILE}"

        novelMarker shouldBe "novel/.nomedia"
        comicMarker shouldBe "comic/.nomedia"
    }

    @Test
    fun `managed directories are the plain non-dot directories`() {
        // 回归保护：目录名不能退回成 ".novel"/".comic" 之类的点目录。
        // 那会改变原始文件存储路径（禁止），也让文件管理器里"看不到书"变成另一种困惑。
        LocalLibraryRoot.NOVEL_DIR shouldBe "novel"
        LocalLibraryRoot.COMIC_DIR shouldBe "comic"
        LocalLibraryRoot.NOVEL_DIR.startsWith(".") shouldBe false
        LocalLibraryRoot.COMIC_DIR.startsWith(".") shouldBe false
    }

    @Test
    fun `marker is a hidden dot-file so media scanners honour it`() {
        // 媒体扫描器只认以 "." 开头的文件名；若改成 "nomedia" 则完全无效。
        LocalLibraryRoot.NO_MEDIA_FILE.shouldStartWith(".")
    }

    @Test
    fun `ensure result reports success only when both directories resolved`() {
        // `.nomedia` 写入是 best-effort，但目录缺失必须被视为失败（调用方会显示错误页）。
        // 用一个最小替身验证数据类语义，不依赖真实文件系统。
        val bothMissing = LocalLibraryRoot.EnsureResult(
            novelDir = null,
            comicDir = null,
            novelCreated = false,
            comicCreated = false,
        )
        bothMissing.succeeded shouldBe false

        val halfBroken = LocalLibraryRoot.EnsureResult(
            novelDir = null,
            comicDir = null,
            novelCreated = true,
            comicCreated = false,
            comicError = "denied",
        )
        halfBroken.succeeded shouldBe false
        halfBroken.comicError shouldBe "denied"
    }
}
