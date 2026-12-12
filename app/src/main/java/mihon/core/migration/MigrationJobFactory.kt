package mihon.core.migration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import tachiyomi.core.common.util.system.logcat

class MigrationJobFactory(
    private val migrationContext: MigrationContext,
    private val scope: CoroutineScope,
) {

    fun create(migrations: List<Migration>): Deferred<Boolean> = with(scope) {
        return migrations.sortedBy { it.version }
            .fold(CompletableDeferred(true)) { acc: Deferred<Boolean>, migration: Migration ->
                if (!migrationContext.dryrun) {
                    logcat {
                        "Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                    }
                    // DEFAULT：async 按 scope（Migrator.scope = Dispatchers.IO）调度，而不是
                    // UNDISPATCHED 在调用线程（App.onCreate 主线程）立即同步执行到第一个挂起点
                    // （迁移体多为无挂起点的 WorkManager 注册/pref 读写，原实现在主线程跑完）。
                    // fold 链按序 await 语义不变，仅迁移线程从主线程移到 IO。
                    async(start = CoroutineStart.DEFAULT) {
                        val prev = acc.await()
                        migration(migrationContext) || prev
                    }
                } else {
                    logcat {
                        "(Dry-run) Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                    }
                    CompletableDeferred(true)
                }
            }
    }
}
