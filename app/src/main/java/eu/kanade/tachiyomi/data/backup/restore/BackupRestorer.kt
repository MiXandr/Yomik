package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.NovelRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.chunked
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

@OptIn(ExperimentalAtomicApi::class)
class BackupRestorer(
    private val context: Context,
    private val notifier: BackupNotifier,
    private val isSync: Boolean,

    private val database: Database = Injekt.get(),
    private val categoriesRestorer: CategoriesRestorer = CategoriesRestorer(),
    private val novelRestorer: NovelRestorer = NovelRestorer(),
    private val preferenceRestorer: PreferenceRestorer = PreferenceRestorer(context),
    private val extensionStoreRestorer: ExtensionStoreRestorer = ExtensionStoreRestorer(),
    private val mangaRestorer: MangaRestorer = MangaRestorer(),
) {

    private var restoreAmount = 0
    private val restoreProgress = AtomicInt(0)
    private val errors = CopyOnWriteArrayList<Pair<Date, String>>()

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    suspend fun restore(uri: Uri, options: RestoreOptions) {
        val startTime = System.currentTimeMillis()

        restoreFromFile(uri, options)

        val time = System.currentTimeMillis() - startTime

        val logFile = writeErrorLog()

        notifier.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
    }

    private suspend fun restoreFromFile(uri: Uri, options: RestoreOptions) {
        // 只读 metadata（并统计条目数），不再把整库条目解码进内存。
        // 恢复阶段再逐条解码、逐条写库：任何时刻只持有当前这一条。
        val (entryCount, backup) = BackupDecoder(context).decodeMetadata(uri)

        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreAmount += entryCount
        }
        if (options.categories) {
            restoreAmount += 1
        }
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }
        // P0-3a: novels are their own row, so they get their own progress unit. A backup without
        // novels contributes 0 here and the restore proceeds exactly as before.
        if (options.libraryEntries && backup.backupNovels.isNotEmpty()) {
            restoreAmount += 1
        }

        coroutineScope {
            // 分类必须先于书籍落库：漫画/小说的分类关联按「name + kind」解析，旧实现把
            // 分类恢复与书籍恢复并发启动，书籍可能在一个还没有分类的库上解析链接，导致
            // 恢复后书全部掉出分类（且已有的分类关联会被 delete-then-insert 清掉）。
            if (options.categories) {
                restoreCategories(backup.backupCategories)
            }

            if (options.appSettings) {
                restoreAppPreferences(backup.backupPreferences, backup.backupCategories.takeIf { options.categories })
            }
            if (options.sourceSettings) {
                restoreSourcePreferences(backup.backupSourcePreferences)
            }
            if (options.libraryEntries) {
                restoreMangaFromStream(uri, if (options.categories) backup.backupCategories else emptyList())
            }
            if (options.extensionStores) {
                restoreExtensionStores(backup.backupExtensionStores)
            }
            // P0-3a: novels and reading sessions, both previously absent from the format.
            if (options.libraryEntries && backup.backupNovels.isNotEmpty()) {
                restoreNovels(backup.backupNovels, backup.backupCategories)
            }
            if (options.libraryEntries && backup.backupReadingSessions.isNotEmpty()) {
                restoreReadingSessions(backup.backupReadingSessions)
            }

            // TODO: optionally trigger online library + tracker update
        }
    }

    /**
     * 流式恢复书库条目：边读边写，按 [RESTORE_CHUNK_SIZE] 成组提交事务。
     *
     * 与旧实现的差异（仅内存/IO 形态，行为一致）：
     *  - 旧：整库解码成 List → 排序 → 每 100 条一个事务；
     *  - 新：逐条解码 → 每 100 条一个事务。
     * 排序（[MangaRestorer.sortByNew]）原本用于让"已存在的条目先恢复"，但每个条目的事务
     * 内容与顺序无关（各自按 url+source 查找既有条目），因此流式下不再需要全局排序；
     * 若某批事务整体失败，仍回退到逐条恢复并记录错误（与旧行为一致）。
     */
    private fun CoroutineScope.restoreMangaFromStream(
        uri: Uri,
        backupCategories: List<BackupCategory>,
    ) = launch {
        val errorsLocal = errors
        BackupDecoder(context).decodeEntries(uri)
            .chunked(RESTORE_CHUNK_SIZE)
            .collect { chunk ->
                ensureActive()
                val restoredAsBatch = try {
                    database.transaction {
                        chunk.forEach {
                            ensureActive()
                            mangaRestorer.restore(it, backupCategories)
                        }
                    }
                    true
                } catch (e: Exception) {
                    ensureActive()
                    logcat(LogPriority.WARN, e) { "Batch restore failed, retrying entry by entry" }
                    false
                }

                if (restoredAsBatch) {
                    restoreProgress.addAndFetch(chunk.size)
                } else {
                    chunk.forEach {
                        ensureActive()

                        try {
                            mangaRestorer.restore(it, backupCategories)
                        } catch (e: Exception) {
                            ensureActive()
                            val sourceName = sourceMapping[it.source] ?: it.source.toString()
                            errorsLocal.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }

                notifier.showRestoreProgress(chunk.last().title, restoreProgress.load(), restoreAmount, isSync)
            }
    }

    private suspend fun restoreCategories(backupCategories: List<BackupCategory>) {
        currentCoroutineContext().ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.categories),
            progress,
            restoreAmount,
            isSync,
        )
    }

    /**
     * P0-3a: restores novels, then reports anything that could not be reconciled.
     *
     * Category links are resolved through the categories restored in the same run; a link whose
     * category could not be found is surfaced in [NovelRestorer.Result.unlinkedCategories] and
     * logged — never dropped silently.
     */
    private fun CoroutineScope.restoreNovels(
        backupNovels: List<eu.kanade.tachiyomi.data.backup.models.BackupNovel>,
        backupCategories: List<BackupCategory>,
    ) = launch {
        ensureActive()
        // Reuse the categories restored in this same run (by name+kind) so memberships land on the
        // right rows even when ids changed. `categoriesRestorer` is idempotent, so asking it for the
        // current mapping is safe and does not duplicate work.
        val categoryIdByKey = categoriesRestorer.currentCategoryIdByKey()
        val result = novelRestorer(backupNovels, categoryIdByKey)
        if (result.unlinkedCategories.isNotEmpty()) {
            logcat(LogPriority.WARN) {
                "Novel restore left ${result.unlinkedCategories.size} category link(s) unresolved"
            }
        }

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.dashboard_novel_library),
            progress,
            restoreAmount,
            isSync,
        )
    }

    /** P0-3a: restores reading sessions so statistics survive a device change. */
    private fun CoroutineScope.restoreReadingSessions(
        sessions: List<eu.kanade.tachiyomi.data.backup.models.BackupReadingSession>,
    ) = launch {
        ensureActive()
        novelRestorer.restoreReadingSessions(sessions)
        restoreProgress.incrementAndFetch()
    }

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreApp(
            preferences,
            categories,
        )

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.app_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreSourcePreferences(preferences: List<BackupSourcePreferences>) = launch {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launch {
        backupExtensionStores
            .chunked(100)
            .forEach { chunk ->
                database.transaction {
                    chunk.forEach {
                        ensureActive()

                        try {
                            extensionStoreRestorer(it)
                        } catch (e: Exception) {
                            errors.add(Date() to "Error Adding Repo: ${it.name} : ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }
                notifier.showRestoreProgress(
                    context.stringResource(MR.strings.extensionStores),
                    restoreProgress.load(),
                    restoreAmount,
                    isSync,
                )
            }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("mihon_restore_error.txt")
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        out.write("[${sdf.format(date)}] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}

/** 每批恢复的条目数：成组事务提升吞吐，同时限制单次事务持有量与失败回滚代价。 */
private const val RESTORE_CHUNK_SIZE = 100
