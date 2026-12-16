package eu.kanade.tachiyomi.data.novel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import tachiyomi.domain.novel.interactor.GetNovels
import tachiyomi.domain.novel.model.Novel

/**
 * 应用级的小说库 DB 快照（"缓存优先"的单一数据源）。
 *
 * 在 App 启动时被预热（见 AppModule 的异步初始化块），以 `SharingStarted.Eagerly`
 * 立刻开始收集 SQLDelight 的 novels 流——因此用户首次进入「小说」页时，这里通常
 * 已经持有最近一次 DB 快照，UI 第一帧就能直接显示书架，而不是先渲染空状态再等
 * 数据库查询返回（即首次进入白屏/空闪的根因修复）。
 *
 * 快照只读，写入仍走 NovelRepository；扫描器每次完成后 DB flow 会自动发出新快照，
 * UI 通过该 flow 增量更新（无需重新进入页面）。
 */
class NovelLibraryStore(
    getNovels: GetNovels,
    scope: CoroutineScope,
) {

    /** 最新一部小说快照；应用启动后由 [scope] 持续收集（进程存活期间始终最新）。
     *  查询在 IO 线程执行（原实现用 lifecycleScope=Main 收集，启动预热时主线程跑全表 SELECT）。
     *
     *  **只含书架上的小说**（`on_shelf = 1`）：被「移除书架」的书不应出现在书架、继续阅读
     *  或仪表盘统计里。隐藏空间的过滤在更上层按 id 集合完成（见 `HiddenSpaceFilter`），
     *  因为隐藏空间是"分类关联"而不是"书架状态"，两者语义不同、不能合并。 */
    val novels: StateFlow<List<Novel>> = getNovels.subscribeShelf()
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * 隐藏空间书架上的小说（`on_shelf = 1 AND hidden = 1`）。
     *
     * 必须**单独**订阅：上面 [novels] 的查询是 `hidden = 0`，隐藏书不在其中。
     * 小说书架的隐藏空间分支此前用 `novels.filter { it.id in hiddenIds }` 取数，
     * 在过滤之后自然恒为空 —— 这就是"小说移进隐藏空间后，隐藏空间显示『还没有小说』"
     * 的根因（与漫画侧同一形态）。
     */
    val hiddenNovels: StateFlow<List<Novel>> = getNovels.subscribeHiddenShelf()
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
}
