package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 隐藏空间的**会话级解锁状态**。
 *
 * 设计要点（对应需求第三部分）：
 *  - 入口是书架上连续点击 6 次，**不显示任何提示/次数/进度/解锁动画**，因此书架 UI 里
 *    不能有任何"因解锁而改变外观"的元素，只能改变**数据（哪些书可见）**；
 *  - 解锁态是**内存态、不落库**：进程重启自动回到锁定，不会因为数据库里有痕迹而暴露；
 *  - 锁定是默认态，且没有"记住上次状态"的偏好项——隐藏空间的存在本身也不该被持久化记录。
 *
 * 小说与漫画各自独立解锁一次（[unlockNovel] / [unlockComic]），因为两者是独立的隐藏空间，
 * 用户可能只想临时看其中一个。
 *
 * ## P1-17：锁定必须有**真实调用方**
 *
 * 此前 [lockAll] 全仓零调用，等于"设计了一个从未接线的安全兜底"：
 * 用户在小说隐藏空间里切到漫画书架，小说侧仍然是解锁态；切后台再回来也还是解锁态。
 * 现在由 `HiddenSpaceLifecycleObserver`（挂在 `ProcessLifecycleOwner`）与
 * `HomeScreen` 的 Tab 切换统一驱动，见 [HiddenSpacePrivacyPolicy]。
 */
class HiddenSpaceSession {

    private val _comicUnlocked = MutableStateFlow(false)
    val comicUnlocked: StateFlow<Boolean> = _comicUnlocked.asStateFlow()

    private val _novelUnlocked = MutableStateFlow(false)
    val novelUnlocked: StateFlow<Boolean> = _novelUnlocked.asStateFlow()

    /** 任意一个隐藏空间已解锁（供需要统一判断的场合使用）。 */
    val anyUnlocked: Boolean get() = _comicUnlocked.value || _novelUnlocked.value

    fun unlockComic() {
        _comicUnlocked.value = true
    }

    fun unlockNovel() {
        _novelUnlocked.value = true
    }

    fun lockComic() {
        _comicUnlocked.value = false
    }

    fun lockNovel() {
        _novelUnlocked.value = false
    }

    /**
     * 全部重新锁定（最安全的默认行为）。
     *
     * 调用时机（每条都有明确理由，不做"任何重组都锁"的过度反应）：
     *  1. **切到别的 Tab**：小说/漫画隐藏空间互相隔离，离开书架就不该继续保持解锁；
     *  2. **应用进入后台（ON_STOP）**：回到桌面/锁屏后不应保持解锁，避免被旁人看到；
     *  3. 回到普通书架（各页自己的返回键处理）。
     *
     * 刻意**不**在以下场景锁定（否则会把正常使用打断）：
     *  - 打开对话框、弹出菜单、切换筛选/排序（同页重组）；
     *  - 打开详情页/阅读器（它们不在书架 Tab 上，但用户仍处于"这一次访问"中；
     *    真正的离开由 Tab 切换与进程 ON_STOP 兜底）。
     */
    fun lockAll() {
        _comicUnlocked.value = false
        _novelUnlocked.value = false
    }
}

/**
 * 隐藏空间锁定策略（纯函数，便于 JVM 单测覆盖全部组合）。
 *
 * 把"什么时候该锁"从生命周期回调里抽出来，避免测试只能靠模拟器点来点去。
 *
 * ## 为什么按"每一侧"分别判定，而不是一刀切
 *
 * 两个隐藏空间是**相互独立**的：用户可能同时在小说和漫画各解锁过一次吗？不会 ——
 * 入口在各自书架，但**解锁态可以同时存在**（先解锁小说，切到漫画再解锁漫画）。
 * 因此正确的规则是：
 *
 *  > 只要某个隐藏空间**当前不在它自己的书架上**，就收回它自己的解锁态。
 *
 * 这样：
 *  - 停留在小说书架 → 小说侧保持解锁（不打断阅读），漫画侧若曾解锁则收回；
 *  - 切到漫画书架 → 漫画侧可继续（用户刚解锁的），小说侧收回；
 *  - 切到任何非书架 Tab（仪表盘/更多/电脑漫画…）→ 两侧都收回；
 *  - 打开详情页/阅读器（同 Tab 内导航，`tabNavigator.current` 不变）→ **不触发**。
 *
 * 一刀切（"任何 Tab 变化都 lockAll"）会把"切到漫画书架"理解为全体收回，
 * 但更重要的是它会**误伤**停留场景，因此这里按侧判定。
 */
object HiddenSpacePrivacyPolicy {

    /** 本次 Tab 变化需要收回哪一侧的解锁态。 */
    data class LockTargets(
        val lockNovel: Boolean,
        val lockComic: Boolean,
    ) {
        val any: Boolean get() = lockNovel || lockComic
    }

    /**
     * 当前可见 Tab 变化后，应当收回哪些隐藏空间的解锁态。
     *
     * @param onNovelShelf 当前 Tab 是否是小说书架（[NovelsTab]）
     * @param onComicShelf 当前 Tab 是否是本地漫画书架（[LibraryTab]）
     * @param novelUnlocked 小说隐藏空间当前是否解锁
     * @param comicUnlocked 漫画隐藏空间当前是否解锁
     */
    fun lockTargetsForTab(
        onNovelShelf: Boolean,
        onComicShelf: Boolean,
        novelUnlocked: Boolean,
        comicUnlocked: Boolean,
    ): LockTargets = LockTargets(
        // 只有"已解锁 + 已不在自己的书架"才需要收回。
        lockNovel = novelUnlocked && !onNovelShelf,
        lockComic = comicUnlocked && !onComicShelf,
    )

    /**
     * 应用进入后台（ProcessLifecycleOwner ON_STOP）时应收回哪一侧。
     *
     * 恒为两侧全部收回：无论当前在哪一页、是否解锁，进程进入后台就交还访问权。
     * 对未解锁的状态调用是幂等无副作用的。
     */
    fun lockTargetsForBackground(novelUnlocked: Boolean, comicUnlocked: Boolean): LockTargets =
        LockTargets(lockNovel = novelUnlocked, lockComic = comicUnlocked)
}
