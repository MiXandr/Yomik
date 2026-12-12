package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P1-17 回归测试：隐藏空间解锁态**必须真的会被收回**。
 *
 * ## 复现的缺陷
 *
 * `HiddenSpaceSession.lockAll()` 全仓 grep 只匹配到定义本身 —— 设计了一个从未接线的兜底。
 * 解锁态只由各书架自己的返回键（`lockComic` / `lockNovel`）收回，于是：
 *  - 在**小说隐藏空间**里切到漫画书架 → 小说侧仍是解锁态（其 ViewModel 还活着，
 *    页面重组后又显示隐藏内容）；
 *  - 在隐藏空间里按 Home 回桌面、再切回来 → 仍是解锁态。
 *
 * ## 现在的规则（按侧判定，不是一刀切）
 *
 * > 某个隐藏空间一旦**不再位于它自己的书架**上，就收回它自己的解锁态。
 *
 * 这样既覆盖了"两个隐藏空间互不联动"，又不会误伤"停留在书架里"的正常使用
 * （打开详情页/阅读器是同 Tab 内导航，`tabNavigator.current` 根本没变）。
 */
class HiddenSpaceLockingTest {

    // --- 会话状态的原子性 -------------------------------------------------------------

    @Test
    fun `lockAll clears both hidden spaces`() {
        val session = HiddenSpaceSession()
        session.unlockComic()
        session.unlockNovel()
        session.anyUnlocked shouldBe true

        session.lockAll()

        session.comicUnlocked.value shouldBe false
        session.novelUnlocked.value shouldBe false
        session.anyUnlocked shouldBe false
    }

    @Test
    fun `lockAll is idempotent on an already locked session`() {
        val session = HiddenSpaceSession()
        session.lockAll()
        session.lockAll()
        session.anyUnlocked shouldBe false
    }

    @Test
    fun `novel and comic unlock independently`() {
        // 既定语义：用户可能只想临时看其中一个隐藏空间。
        val session = HiddenSpaceSession()
        session.unlockNovel()
        session.novelUnlocked.value shouldBe true
        session.comicUnlocked.value shouldBe false
    }

    @Test
    fun `locking one side leaves the other untouched`() {
        val session = HiddenSpaceSession()
        session.unlockComic()
        session.unlockNovel()

        session.lockComic()

        session.comicUnlocked.value shouldBe false
        session.novelUnlocked.value shouldBe true
    }

    // --- Tab 切换：按侧判定 -----------------------------------------------------------

    @Test
    fun `staying on the novel shelf keeps the novel hidden space unlocked`() {
        // 不打断正常使用：停留在小说书架（含打开详情页/阅读器后返回，Tab 不变）。
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = true,
            onComicShelf = false,
            novelUnlocked = true,
            comicUnlocked = false,
        )
        targets shouldBe HiddenSpacePrivacyPolicy.LockTargets(lockNovel = false, lockComic = false)
        targets.any shouldBe false
    }

    @Test
    fun `staying on the comic shelf keeps the comic hidden space unlocked`() {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = true,
            novelUnlocked = false,
            comicUnlocked = true,
        )
        targets.any shouldBe false
    }

    @Test
    fun `switching from the novel shelf to the comic shelf locks the novel side`() {
        // 缺陷的直接复现路径。
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = true,
            novelUnlocked = true,
            comicUnlocked = false,
        )
        targets.lockNovel shouldBe true
        targets.lockComic shouldBe false
    }

    @Test
    fun `switching from the comic shelf to the novel shelf locks the comic side`() {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = true,
            onComicShelf = false,
            novelUnlocked = false,
            comicUnlocked = true,
        )
        targets.lockNovel shouldBe false
        targets.lockComic shouldBe true
    }

    @Test
    fun `switching to a non-shelf tab locks both sides`() {
        // 仪表盘 / 更多 / 电脑漫画 / 浏览等：都不是书架，两侧都收回。
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = false,
            novelUnlocked = true,
            comicUnlocked = true,
        )
        targets.lockNovel shouldBe true
        targets.lockComic shouldBe true
    }

    @Test
    fun `nothing is locked when nothing was unlocked`() {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = false,
            novelUnlocked = false,
            comicUnlocked = false,
        )
        targets.any shouldBe false
    }

    @Test
    fun `policy is symmetric for both hidden space owners`() {
        // 两个方向的切换都必须能收回，不能只处理其中一侧（旧缺陷正是"互不联动"）。
        val novelToComic = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = true,
            novelUnlocked = true,
            comicUnlocked = false,
        )
        val comicToNovel = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = true,
            onComicShelf = false,
            novelUnlocked = false,
            comicUnlocked = true,
        )
        novelToComic.lockNovel shouldBe true
        comicToNovel.lockComic shouldBe true
    }

    // --- 后台策略 ---------------------------------------------------------------------

    @Test
    fun `process background locks every unlocked side`() {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForBackground(
            novelUnlocked = true,
            comicUnlocked = true,
        )
        targets.lockNovel shouldBe true
        targets.lockComic shouldBe true
    }

    @Test
    fun `process background on a locked session targets nothing`() {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForBackground(
            novelUnlocked = false,
            comicUnlocked = false,
        )
        targets.any shouldBe false
    }

    @Test
    fun `background lock clears an unlocked session`() {
        val session = HiddenSpaceSession()
        session.unlockNovel()

        // 复刻 HiddenSpaceLifecycleObserver.onStop 的决策与动作。
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForBackground(
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        if (targets.any) session.lockAll()

        session.novelUnlocked.value shouldBe false
        session.anyUnlocked shouldBe false
    }

    @Test
    fun `background lock on a locked session changes nothing`() {
        val session = HiddenSpaceSession()
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForBackground(
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        if (targets.any) session.lockAll()
        session.anyUnlocked shouldBe false
    }

    // --- 完整生命周期序列 -------------------------------------------------------------

    @Test
    fun `novel hidden space does not survive a tab switch to comics`() {
        val session = HiddenSpaceSession()
        session.unlockNovel()

        // 用户切到漫画书架（LibraryTab）。
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = false,
            onComicShelf = true,
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        if (targets.lockNovel) session.lockNovel()
        if (targets.lockComic) session.lockComic()

        session.novelUnlocked.value shouldBe false
    }

    @Test
    fun `comic hidden space does not survive a tab switch to novels`() {
        val session = HiddenSpaceSession()
        session.unlockComic()

        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = true,
            onComicShelf = false,
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        if (targets.lockNovel) session.lockNovel()
        if (targets.lockComic) session.lockComic()

        session.comicUnlocked.value shouldBe false
    }

    @Test
    fun `entering the hidden space again requires a fresh unlock`() {
        // 锁定后重新进入：必须重新走六连击解锁（不允许"回到隐藏空间自动恢复解锁"）。
        val session = HiddenSpaceSession()
        session.unlockNovel()
        session.lockAll()

        session.novelUnlocked.value shouldBe false

        session.unlockNovel()
        session.novelUnlocked.value shouldBe true
    }

    @Test
    fun `leaving and returning to the same shelf keeps the same access`() {
        // 在小说隐藏空间里打开一本小说 → 返回书架：Tab 没变，策略不触发锁定，
        // 用户仍然在隐藏空间里（这是既定设计：同一次访问内保持）。
        val session = HiddenSpaceSession()
        session.unlockNovel()

        val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
            onNovelShelf = true,
            onComicShelf = false,
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        if (targets.lockNovel) session.lockNovel()

        session.novelUnlocked.value shouldBe true
    }

    @Test
    fun `locking does not touch any stored data`() {
        // 隐私隔离只改变"可见性"，绝不修改阅读进度/分类归属。
        // HiddenSpaceSession 只持有两个 Boolean，没有 repository 依赖 —— 这是结构性保证。
        val session = HiddenSpaceSession()
        session.unlockNovel()
        session.lockAll()
        session.unlockComic()
        session.comicUnlocked.value shouldBe true
    }
}
