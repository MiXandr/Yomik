package mihon.core.migration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * 应用级迁移调度器。
 *
 * ## P1-10：为什么这里不再提供阻塞式入口
 *
 * 旧实现把 `awaitAndRelease()` 放在 `MainActivity.onCreate()` 里，内部是 `runBlocking { await() }`：
 * 主线程**同步等待**所有迁移跑完。迁移体里包含 WorkManager 注册、SharedPreferences 读写，以及
 * （`CategoryPreferencesCleanupMigration`）数据库读取，冷启动/升级时这些工作会让首帧被拖住，
 * 严重时触发 ANR。
 *
 * 现在迁移只在 [scope]（`Dispatchers.IO`）里跑，启动页通过 [awaitSafely] **异步**等待，
 * 主线程没有任何阻塞点。`awaitAndRelease()` 已删除：它唯一的调用方就是那个阻塞点。
 *
 * ## 设计约束
 *
 * - **同一次启动只跑一次**：[initialize] 带进程级守卫，重复调用直接返回（不会重复执行迁移）。
 * - **失败不能挂住启动**：迁移抛异常时记录日志并把 `finished` 置位，调用方按"尽力而为"继续启动，
 *   不会无限停留在启动页。迁移失败不删除任何用户数据，也不回写 `last_version_code`。
 * - **与数据库访问的顺序**：迁移本身在 IO 线程串行执行（`fold` 链），调用方（`App`）中会写库的
 *   启动任务先 `await()` 迁移完成再动手，避免与迁移并发读写。
 */
object Migrator {

    private var result: Deferred<Boolean>? = null

    @Volatile
    private var started = false

    private val _finished = MutableStateFlow(false)

    /** 迁移链是否已经结束（成功、失败或无需迁移都会置 true）。只用于启动页判定。 */
    val finished: StateFlow<Boolean> = _finished.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)

    /** 迁移失败原因（成功为 null）。供诊断日志/后续 UI 展示，不参与启动阻塞。 */
    val failure: StateFlow<String?> = _failure.asStateFlow()

    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun initialize(
        old: Int,
        new: Int,
        migrations: List<Migration>,
        dryrun: Boolean = false,
        onMigrationComplete: () -> Unit,
    ) {
        synchronized(this) {
            if (started) {
                logcat { "Migrator: already initialized in this process, skipping duplicate run" }
                return
            }
            started = true
        }

        val migrationContext = MigrationContext(dryrun, old)
        val migrationJobFactory = MigrationJobFactory(migrationContext, scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory, onMigrationComplete)
        val strategy = migrationStrategyFactory.create(old, new)

        // 外层 async 只负责「把异常变成结果」：迁移链内部的异常若直接抛给 await()，
        // 启动页协程会被取消，用户看到的是永久停在启动页。
        result = scope.async {
            try {
                strategy(migrations).await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Migrator: migration chain failed" }
                _failure.value = e.message ?: e.javaClass.simpleName
                false
            } finally {
                _finished.value = true
            }
        }
    }

    /** 等待迁移链结束；未启动时立即返回 false。调用方必须自行处理失败（见 [awaitSafely]）。 */
    suspend fun await(): Boolean {
        val result = result ?: return false
        return result.await()
    }

    /**
     * 供启动流程使用：等待迁移结束，但**永不向外抛异常**（取消除外）。
     *
     * 返回值只用于日志/诊断；启动流程只关心"结束与否"。
     */
    suspend fun awaitSafely(): Boolean {
        return try {
            await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Migrator: await failed" }
            false
        }
    }

    /** 仅供测试隔离进程级状态（生产流程每个进程只会 initialize 一次，不需要重置）。 */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        synchronized(this) {
            started = false
            result = null
            _finished.value = false
            _failure.value = null
        }
    }
}
