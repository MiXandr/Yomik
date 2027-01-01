package eu.kanade.tachiyomi.di

import android.app.Application
import android.content.Context
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.FileProvider
import com.eygraber.sqldelight.androidx.driver.SqliteJournalMode
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import eu.kanade.tachiyomi.data.novel.NovelLibraryStore
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.AndroidSourceManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import nl.adaptivity.xmlutil.XmlDeclMode
import nl.adaptivity.xmlutil.core.XmlVersion
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.migration.DatabaseHealth
import tachiyomi.data.migration.DatabaseSchemaPreflight
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

private val lock = Any()
private val SCHEMA_FAILURE_MARKERS = listOf(
    "duplicate column",
    "already exists",
    "no such table",
    "no such column",
    "no such view",
    "no such index",
    "no such trigger",
)

/** Name of the SQLDelight database file, shared by the driver factory and the crash-recovery path. */
private const val DB_NAME = "tachiyomi.db"

/**
 * Creates the SQLDelight driver for [DB_NAME].
 *
 * Extracted so the corruption-recovery path in [AppModule] can retry construction against a fresh
 * database file without duplicating the configuration.
 */
private fun createDriver(app: Application): SqlDriver = AndroidxSqliteDriver(
    driver = BundledSQLiteDriver(),
    databaseType = AndroidxSqliteDatabaseType.FileProvider(app, DB_NAME),
    schema = Database.Schema,
    configuration = AndroidxSqliteConfiguration(
        isForeignKeyConstraintsEnabled = true,
        // WAL：写不再阻塞读，消除大书库在「后台扫描/元数据更新 + 阅读进度写入」
        // 并发时的 "database is locked"（上游 0.21.0 同类修复）。
        // 仅改变日志模式，不改 schema、不动数据；SQLite 会在文件头记录该模式，
        // 需要回退时执行 PRAGMA journal_mode=DELETE 即可。
        journalMode = SqliteJournalMode.WAL,
    ),
)

class AppModule(val app: Application) : InjektModule {

    private var sqlDriverRef: WeakReference<SqlDriver>? = null

    override fun InjektRegistrar.registerInjectables() {
        addSingleton(app)
        addSingleton<Context>(app)

        addSingletonFactory<SqlDriver> {
            synchronized(lock) {
                sqlDriverRef?.get()?.let { return@synchronized it }

                // P0-1: finish an interrupted migration **before** SQLDelight opens the file.
                //
                // The generated `migrate()` runs its `.sqm` statements without a transaction and with
                // bare `ALTER TABLE … ADD COLUMN`. If a previous upgrade was killed half-way, the
                // columns it already added are still there while `user_version` is still old, so the
                // next `migrate()` throws `duplicate column name` — and because this driver only
                // migrates on first use, that throw happens inside the very first query, before any
                // post-open repair could run. It would then repeat on every launch, leaving "clear
                // app data" (i.e. losing the library) as the only escape.
                //
                // `DatabaseSchemaPreflight` opens the raw file without SQLDelight, completes only the
                // migrations that are actually half-applied, and advances `user_version` inside the
                // same transaction, so the blocks that would have thrown are skipped. A clean
                // database, a fresh install and an already-migrated one are all left untouched.
                runCatching {
                    val result = DatabaseSchemaPreflight.repairIfNeeded(
                        databaseFile = app.getDatabasePath(DB_NAME),
                        targetVersion = Database.Schema.version,
                        backupDirectory = app.getExternalFilesDir("database-backups") ?: app.filesDir,
                    ) { detail -> logcat(LogPriority.WARN) { detail } }
                    if (result.changed) {
                        logcat {
                            "Schema preflight: v${result.versionBefore} -> v${result.versionAfter} " +
                                "(${result.completed.joinToString()})"
                        }
                    }
                    result.backupFile?.let { backup ->
                        logcat {
                            "Schema preflight: pre-migration snapshot ${backup.name}"
                        }
                    }
                }.onFailure { e ->
                    // Never block startup on a repair attempt; the normal path still runs.
                    logcat(LogPriority.ERROR, e) { "Schema preflight failed" }
                }

                // P0-3d: corruption must not become a permanent crash loop. Opening a structurally
                // corrupt `tachiyomi.db` used to throw here, the crash handler relaunched the app,
                // and the same file threw again — the only escape being "clear app data", i.e.
                // losing the library. On structural corruption the file is *quarantined* (renamed,
                // never deleted) and a fresh database is created; the user is told through
                // `DatabaseRecoveryNotice` and can restore from a backup.
                //
                // The verdict comes from `DatabaseHealth.classify`, which only accepts structural
                // corruption — "database is locked", a full disk or a read-only file are ordinary
                // errors and must keep the database untouched.
                val driver = try {
                    createDriver(app)
                } catch (e: Throwable) {
                    val backupDir = app.getExternalFilesDir("database-backups") ?: app.filesDir
                    val verdict = DatabaseHealth.classify(e.message ?: e.toString())
                    if (verdict != DatabaseHealth.Verdict.Corrupt) {
                        val raw = e.message ?: e.toString()
                        val schemaFailure = SCHEMA_FAILURE_MARKERS.any { raw.contains(it, ignoreCase = true) }
                        if (!schemaFailure) throw e
                        throw tachiyomi.data.migration.DatabaseMigrationFailureException(
                            message = "数据库无法安全升级（原数据库未被删除或重建）。请勿清除应用数据。" +
                                "升级前快照（如已生成）位于 ${backupDir.absolutePath}，" +
                                "原库位于 ${app.getDatabasePath(DB_NAME).absolutePath}。" +
                                "请通过 USB/文件管理器备份这些文件后到 " +
                                "https://github.com/MiXandr/Yomik/issues 反馈恢复，或用已有的 .tachibk 备份恢复书库。" +
                                "原始错误：$raw",
                            cause = e,
                        )
                    }
                    val quarantined = DatabaseHealth.quarantineAll(app.getDatabasePath(DB_NAME))
                    DatabaseRecoveryNotice.record(quarantined)
                    logcat(LogPriority.ERROR, e) {
                        "Database was corrupt; quarantined to ${quarantined.joinToString { it.name }}"
                    }
                    createDriver(app)
                }
                driver.also { sqlDriverRef = WeakReference(it) }
            }
        }
        addSingletonFactory {
            Database(
                driver = get(),
                historyAdapter = History.Adapter(
                    last_readAdapter = DateColumnAdapter,
                ),
                mangasAdapter = Mangas.Adapter(
                    genreAdapter = StringListColumnAdapter,
                    update_strategyAdapter = UpdateStrategyColumnAdapter,
                    memoAdapter = MemoColumnAdapter,
                ),
                chaptersAdapter = Chapters.Adapter(
                    memoAdapter = MemoColumnAdapter,
                ),
            )
        }

        addSingletonFactory {
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        }
        addSingletonFactory<XML> {
            XML.v1 {
                policy {
                    ignoreUnknownChildren()
                    autoPolymorphic = true
                }
                xmlDeclMode = XmlDeclMode.Charset
                xmlVersion = XmlVersion.XML10
                setIndent(2)
            }
        }
        addSingletonFactory<ProtoBuf> {
            ProtoBuf
        }

        addSingletonFactory { ChapterCache(app, get()) }
        addSingletonFactory { CoverCache(app) }

        addSingletonFactory { NetworkHelper(app, get()) }

        // P0-1: the hidden-space unlock state is a process-wide singleton. It was previously only
        // resolved through `Injekt.get()` at call sites whose defaults happened to work, but the
        // novel library ViewModel resolves it during construction — so a cold start that opened the
        // Novels tab crashed with "No registered instance or factory for type HiddenSpaceSession".
        // Registering it explicitly makes every consumer (both shelves) resolve the same instance,
        // which is also the correct semantics: unlocking one shelf must not touch the other.
        addSingletonFactory { eu.kanade.tachiyomi.data.library.HiddenSpaceSession() }

        // Global search -> shelf "locate file" hand-off (one process-wide channel for both shelves).
        addSingletonFactory { eu.kanade.tachiyomi.data.library.LibraryLocate() }

        // Global smart search index builder (stateless; resolves its repositories from Injekt).
        // Its novel chapter plan provider is resolved through Injekt as well, so it has to be
        // registered explicitly (the search screen normally constructs its own instance).
        addSingletonFactory { eu.kanade.tachiyomi.ui.novels.search.NovelSearchEngine() }
        addSingletonFactory { eu.kanade.tachiyomi.ui.search.GlobalSearchIndexer() }

        // P0-1: also resolved by `NovelLibraryViewModel`'s constructor. Like `HiddenSpaceSession`
        // above, it was resolved through `Injekt.get()` without ever being registered, so opening
        // the Novels tab on a fresh install threw
        // "No registered instance or factory for type LocalFileRemover".
        addSingletonFactory {
            eu.kanade.tachiyomi.data.library.LocalFileRemover(get())
        }

        addSingletonFactory<SourceManager> { AndroidSourceManager(app, get()) }

        addSingletonFactory { ImageSaver(app) }

        addSingletonFactory { AndroidStorageFolderProvider(app) }
        addSingletonFactory { LocalLibraryRoot(app, get(), get()) }
        addSingletonFactory { LocalSourceFileSystem(get()) }
        addSingletonFactory { LocalCoverManager(app, get()) }
        addSingletonFactory { StorageManager(app, get(), get()) }
        // P1-12: 第 4 个参数是与阅读器共享的大 TXT 索引缓存。扫描器把索引写进这个
        // 进程级单例，阅读器/详情页打开同一本书时直接命中 —— 这是"详情页章节数 ==
        // 阅读器章节数"的实现基础，因此必须注入**同一个**实例（不要改成 new）。
        addSingletonFactory { NovelLibraryScanner(app, get(), get(), get()) }
        addSingletonFactory { NovelLibraryStore(get(), ProcessLifecycleOwner.get().lifecycleScope) }
        addSingletonFactory {
            eu.kanade.tachiyomi.data.comic.ComicLibraryScanner(app, get(), get(), get(), get(), get(), get())
        }
        // 新增内容通知中心：漫画与小说共用同一个实例（这样一次刷新能合并成一批弹窗）。
        addSingletonFactory { eu.kanade.tachiyomi.data.library.ScanNotificationCenter() }
        // 统一刷新调度器：漫画 + 小说走同一个刷新窗口。
        addSingletonFactory {
            eu.kanade.tachiyomi.data.library.UnifiedRefreshCoordinator(get(), get(), get())
        }
        // 统一的移除/删除业务入口：漫画与小说共用同一份规则。
        //
        // 0.21.3.16：新增 coverCache / tocExpansionStore / appContext 三个依赖。
        // 原因是「统一」必须真正包含**索引与缓存清理**这一整段（上一轮漏了漫画的封面缓存，
        // 也漏了小说详情页路径的目录缓存/展开状态），否则两端行为仍然不一致。
        addSingletonFactory {
            eu.kanade.tachiyomi.data.library.UnifiedBookActionHandler(
                localFileRemover = get(),
                mangaRepository = get(),
                novelRepository = get(),
                novelScanner = get(),
                coverCache = get(),
                tocExpansionStore = get(),
                encodingOverrides = get(),
                novelChapterSortStore = get(),
                appContext = app,
            )
        }
        addSingletonFactory { eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard(get(), get(), get()) }

        // 阅读统计：进程级前台计时器。构造时即捕获一次 legacy 累计量（INSERT OR IGNORE，幂等），
        // 保证 baseline 早于任何新的阅读会话写入；重复构造/重启不会覆盖已捕获值。
        //
        // P2-33：小说基线的捕获必须排除**隐藏空间**里的书，否则升级前就已隐藏的书，
        // 其历史阅读时长会被永久固化进「公开空间」的总时长（INSERT OR IGNORE 之后无法修正）。
        // 隐藏空间成员身份只在 app 层可知（domain 不依赖具体分类 id），所以以惰性快照的形式
        // 注入：捕获协程内取一次快照，与读取 legacy 总和处于同一时刻。
        addSingletonFactory {
            eu.kanade.tachiyomi.data.stats.ReadingTimeTracker(
                sessionRepository = get(),
                baselineRepository = get(),
                hiddenNovelIds = {
                    Injekt.get<tachiyomi.domain.category.interactor.GetHiddenSpaceIds>()
                        .novelIdsSnapshot()
                },
            )
        }

        // ---- 电脑漫画（YACReader /v2） ----
        addSingletonFactory {
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }
        addSingletonFactory { eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore(app) }
        addSingletonFactory { eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb(app) }
        addSingletonFactory {
            eu.kanade.tachiyomi.data.remotemanga.YacReaderApi(get(), onNetworkError = {
                Injekt.get<eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager>().markFailed()
            })
        }
        addSingletonFactory { eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager() }
        addSingletonFactory { eu.kanade.tachiyomi.data.remotemanga.RemoteComicReaderEntry(get(), get(), get(), get()) }

        // 后台预热昂贵组件（DB 打开、扩展扫描、小说库快照收集），加快冷启动。
        // 原实现误用 ContextCompat.getMainExecutor（主线程执行器），把这些初始化全部压到
        // 主线程上串行执行，拖慢首帧后的交互；这些组件均不依赖主线程（AndroidSourceManager
        // 内部已建 IO scope，SQLDelight 线程安全），换后台执行器无副作用。
        Executors.newSingleThreadExecutor().execute {
            // 审计 R2-P1（稳定性）：**每一步都必须容错**。
            // 这里原本是一串裸 `get<...>()`：其中任何一步抛异常（DB 打不开、磁盘满、
            // 扩展包损坏…）都会顺着默认的 UncaughtExceptionHandler 直接**杀掉进程**，
            // 而用户此时已经在看 UI 了 —— 等于"冷启动随机崩溃"；同时后面的步骤
            // （阅读统计 baseline、小说库预热）会被整体跳过，于是又回到
            // "进小说页先看到空书架"的老症状。
            // 预热是纯优化，任何一步失败都只应降级，不应影响应用可用性。
            prewarm("NetworkHelper") { get<NetworkHelper>() }
            prewarm("SourceManager") { get<SourceManager>() }
            prewarm("Database") { get<Database>() }
            // 阅读统计 timer 预热：构造即捕获 baseline（早于任何 reader 会话写入）。
            prewarm("ReadingTimeTracker") { get<eu.kanade.tachiyomi.data.stats.ReadingTimeTracker>() }
            // 预热小说库快照：启动即开始收集 novels 流，首次进入「小说」页时首个 frame 就有数据。
            prewarm("NovelLibraryStore") { get<NovelLibraryStore>() }
        }
    }

    /**
     * 预热单步容错执行器。失败只记日志（DEBUG 级汇总、ERROR 带堆栈），绝不向线程抛出。
     * 与 App.kt 的迁移任务处理方式保持一致。
     */
    private inline fun prewarm(name: String, block: () -> Unit) {
        runCatching(block).onFailure { e ->
            logcat(LogPriority.ERROR, e) { "Prewarm step '$name' failed; continuing with remaining steps" }
        }
    }
}
