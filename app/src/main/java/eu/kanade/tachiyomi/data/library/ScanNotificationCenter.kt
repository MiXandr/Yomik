package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一次刷新发现的**新增内容批次**（漫画 + 小说合并展示）。
 *
 * ## 为什么需要一个统一的批次类型
 *
 * 漫画与小说原本各自扫描、各自更新书架，彼此不知道对方这一轮发现了什么。需求要求
 * 「一次刷新同时发现漫画和小说时统一展示」，所以两侧都把结果交到这里合并：
 * 由 [ScanNotificationCenter] 在**同一次刷新窗口**内累积，窗口关闭时合并成一批发出。
 *
 * @param batchId 单调递增的批次标识。UI 用它去重：同一批次绝不允许弹第二次
 *   （需求「不能因为刷新被触发多次而重复弹出同一批新增内容」）。
 * @param items 只含**真正入库成功**的条目；失败项单独放在 [failures]，绝不混入。
 */
data class ScanDiscoveryBatch(
    val batchId: Long,
    val items: List<ScanDiscoveredItem>,
    val failures: List<ScanDiscoveryFailure> = emptyList(),
) {
    val isEmpty: Boolean get() = items.isEmpty()

    val comicCount: Int get() = items.count { it.isComic }
    val novelCount: Int get() = items.count { !it.isComic }
}

/**
 * 一个被成功导入的新条目。
 *
 * @param name 展示名（小说：含扩展名的文件名 / 目录名；漫画：archive 名或目录名）。
 * @param isComic true = 漫画，false = 小说。
 * @param relativePath 相对库目录的路径，供点击条目时定位；找不到就只展示、不误导跳转。
 */
data class ScanDiscoveredItem(
    val name: String,
    val isComic: Boolean,
    val relativePath: String,
)

/**
 * 导入失败的条目。**必须与成功项分开**：需求明确「不能将未成功导入的文件错误地显示为新增成功」。
 *
 * [relativePath] 与成功项同义（相对库目录的路径），仅用于批次内去重，不展示给用户。
 */
data class ScanDiscoveryFailure(
    val name: String,
    val isComic: Boolean,
    val reason: String,
    val relativePath: String = name,
)

/**
 * 漫画 / 小说共用的「新增内容」通知中心。
 *
 * ## 设计要点（直接对应需求第六阶段）
 *
 * 1. **统一**：漫画与小说都往这里投递，UI 只订阅一份状态，不区分来源。
 * 2. **不重复弹**：每批带 [ScanDiscoveryBatch.batchId]；UI 记住上次展示过的 id，
 *    同 id 不再弹。扫描被触发多次但内容相同时，不会重复打扰。
 * 3. **不误报**：只有 `added` 成功的条目才进入 [ScanDiscoveryBatch.items]；
 *    解析/入库失败的进 `failures`，弹窗里单独一段展示。
 * 4. **不合并成假批次**：没有新增内容时批次为 null，UI 不弹窗。
 *
 * ## 为什么用 `window` 累积而不是"扫完谁就先发谁"
 *
 * 一次用户刷新可能同时触发两个扫描（小说 WorkManager + 漫画协程）。若各自立刻弹窗，
 * 用户会连续看到两个窗口，且漫画/小说被割裂。这里用 [beginWindow]/[endWindow] 把
 * 同一次刷新内的结果攒成一批 —— 窗口的生命周期由 [UnifiedRefreshCoordinator] 掌控。
 */
class ScanNotificationCenter {

    private val _batch = MutableStateFlow<ScanDiscoveryBatch?>(null)

    /** 待展示的新增内容批次；null = 没有需要提示的内容。 */
    val batch: StateFlow<ScanDiscoveryBatch?> = _batch.asStateFlow()

    private val lock = Any()
    private var nextBatchId = 1L

    // 当前窗口内累积的结果。窗口外（无窗口）投递的内容立即单独成批。
    private var windowOpen = false
    private var pendingItems = mutableListOf<ScanDiscoveredItem>()
    private var pendingFailures = mutableListOf<ScanDiscoveryFailure>()

    /** 同一轮扫描内已见过的路径，防止"扫描多个目录"重复上报同一文件（需求 6.5）。 */
    private val seenPaths = mutableSetOf<String>()

    /** 打开一个累积窗口（一次用户刷新开始）。 */
    fun beginWindow() {
        synchronized(lock) {
            windowOpen = true
            pendingItems = mutableListOf()
            pendingFailures = mutableListOf()
            seenPaths.clear()
        }
    }

    /**
     * 投递一批发现结果。
     *
     * @return 若窗口未开启，则立即成批发出并返回该批次；窗口开启时返回 null（等 [endWindow]）。
     */
    fun report(
        items: List<ScanDiscoveredItem>,
        failures: List<ScanDiscoveryFailure> = emptyList(),
    ): ScanDiscoveryBatch? {
        synchronized(lock) {
            val freshItems = items.filter { seenPaths.add("${it.isComic}:${it.relativePath}") }
            val freshFailures = failures.filter { seenPaths.add("${it.isComic}:${it.relativePath}") }
            if (!windowOpen) {
                return publish(freshItems, freshFailures)
            }
            pendingItems += freshItems
            pendingFailures += freshFailures
            return null
        }
    }

    /**
     * 关闭窗口并合并发布。**没有新增内容时不发布任何批次**（需求 6.1：不该弹就不弹）。
     *
     * @return 本次发布的批次；没有内容则为 null。
     */
    fun endWindow(): ScanDiscoveryBatch? {
        synchronized(lock) {
            windowOpen = false
            val items = pendingItems
            val failures = pendingFailures
            pendingItems = mutableListOf()
            pendingFailures = mutableListOf()
            seenPaths.clear()
            if (items.isEmpty() && failures.isEmpty()) return null
            return publish(items, failures)
        }
    }

    /** 用户关闭弹窗：清掉当前批次，下一次有新增时才会再弹。 */
    fun dismiss() {
        _batch.value = null
    }

    private fun publish(
        items: List<ScanDiscoveredItem>,
        failures: List<ScanDiscoveryFailure>,
    ): ScanDiscoveryBatch {
        val batch = ScanDiscoveryBatch(
            batchId = nextBatchId++,
            items = items,
            failures = failures,
        )
        _batch.value = batch
        return batch
    }
}
