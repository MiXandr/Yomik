package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.storage.service.LocalLibraryRoot

/**
 * 统一「本地阅读库」根目录与扫描删除保护的相关纯逻辑测试。
 *
 * 覆盖：
 *  - `novel` / `comic` 目录命名（默认使用 Mihon 存储目录，App 自动建目录，用户无需手动建）；
 *  - 旧数据迁移源目录命名（novel / local）；
 *  - 可见条目计数（隐藏条目不计入迁移/统计）；
 *  - root 切换保护（切换 root 后首次扫描禁止删除旧记录，保护阅读进度）。
 */
class LocalLibraryRootTest {

    @Test
    fun `novel and comic dirs are the app-managed plain dirs`() {
        LocalLibraryRoot.NOVEL_DIR shouldBe "novel"
        LocalLibraryRoot.COMIC_DIR shouldBe "comic"
    }

    @Test
    fun `legacy dir names are the historical novel and local`() {
        LocalLibraryRoot.LEGACY_NOVEL_DIR shouldBe "novel"
        LocalLibraryRoot.LEGACY_COMIC_DIR shouldBe "local"
    }

    @Test
    fun `count visible entries ignores hidden entries`() {
        LocalLibraryRoot.countVisibleEntries(emptyList()) shouldBe 0
        LocalLibraryRoot.countVisibleEntries(listOf("a.txt", "b.epub")) shouldBe 2
        LocalLibraryRoot.countVisibleEntries(listOf(".noxml", "a.txt", ".thumb")) shouldBe 1
        LocalLibraryRoot.countVisibleEntries(listOf(".novel", ".comic", "一.min")) shouldBe 1
    }

    @Test
    fun `deletion is allowed when root is stable and snapshot has data`() {
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 3, paused = false) shouldBe true
    }

    @Test
    fun `deletion is suppressed right after a root switch`() {
        // 切换 root 后的第一次扫描绝不删除旧记录：旧书/进度等待迁移配对，绝不静默丢失。
        NovelLibraryScanner.deletionAllowed(rootChanged = true, snapshotSize = 3, paused = false) shouldBe false
        NovelLibraryScanner.deletionAllowed(rootChanged = true, snapshotSize = 0, paused = false) shouldBe false
    }

    @Test
    fun `deletion is suppressed while deletion is paused`() {
        // root 切换后删除暂停（未导入旧书库/未显式清库）期间，即使快照有数据也绝不删除旧记录。
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 3, paused = true) shouldBe false
    }

    @Test
    fun `deletion is suppressed when the scan finds nothing`() {
        // 空快照（目录暂时没书 / 尚未迁移）绝不清库——删除语义只在确有数据时启用。
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 0, paused = false) shouldBe false
    }
}
