package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.util.DebugLogger
import dev.mihon.injekt.patchInjekt
import eu.kanade.domain.DomainModule
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import org.conscrypt.Conscrypt
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.security.Security
import java.util.concurrent.Executors

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory {

    private val basePreferences: BasePreferences by injectLazy()
    private val networkPreferences: NetworkPreferences by injectLazy()

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()
        patchInjekt()

        // P2-30：日志脱敏开关必须在**任何**日志产生之前设置。
        // 默认是 false（= 按 Release 规则脱敏），这里把它对齐到真实构建类型：
        //   Debug   → true  ：日志保留完整的服务器地址与本地路径，便于排障
        //   Release → false ：地址掩码、路径只留文件名
        // 凭据在任何构建下都由 SensitiveLog.credential() 抹除，不受此开关影响。
        SensitiveLog.debugBuild = BuildConfig.DEBUG

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this))
        Injekt.importModule(DomainModule())

        setupNotificationChannels()

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        // P1-17：隐藏空间的进程级锁定兜底。`HiddenSpaceSession.lockAll()` 此前没有任何
        // 调用方，导致"切后台不锁"与"两个隐藏空间互不联动"。这里复用同一个
        // ProcessLifecycleOwner（不新增第二条前后台判定链路），只在 ON_STOP 收权。
        runCatching {
            eu.kanade.tachiyomi.data.library.registerHiddenSpaceLocking(
                session = Injekt.get(),
                lifecycleOwner = ProcessLifecycleOwner.get(),
            )
        }.onFailure {
            logcat(LogPriority.ERROR, it) { "Failed to register hidden-space locking" }
        }

        val scope = ProcessLifecycleOwner.get().lifecycleScope

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode.changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))
                        setSmallIcon(R.drawable.ic_glasses_24dp)
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        basePreferences.hardwareBitmapThreshold.let { preference ->
            if (!preference.isSet()) preference.set(GLUtil.DEVICE_TEXTURE_LIMIT)
        }

        basePreferences.hardwareBitmapThreshold.changes()
            .onEach { ImageUtil.hardwareBitmapThreshold = it }
            .launchIn(scope)

        setAppCompatDelegateThemeMode(Injekt.get<UiPreferences>().themeMode.get())

        // Updates widget update：WidgetManager 的解析链（UpdatesRepository → Database）会打开
        // 数据库文件，移到后台线程构造，避免主线程 DB 打开；init 只搭建 flow
        // （内部已 flowOn(Dispatchers.Default)，launchIn 不依赖调用线程）。
        Executors.newSingleThreadExecutor().execute {
            WidgetManager(Injekt.get(), Injekt.get()).apply { init(scope) }
        }

        if (!LogcatLogger.isInstalled) {
            val minLogPriority = when {
                networkPreferences.verboseLogging.get() -> LogPriority.VERBOSE
                BuildConfig.DEBUG -> LogPriority.DEBUG
                else -> LogPriority.INFO
            }
            LogcatLogger.install()
            LogcatLogger.loggers += AndroidLogcatLogger(minLogPriority)
        }

        initializeMigrator()

        // 自动备份仍保持下线：手工创建/恢复备份入口已恢复，但不再注册周期任务。
        //
        // **必须显式取消，不能只删掉注册代码**：WorkManager 的周期任务持久化在自己的数据库里，
        // 与我们的代码无关 —— 老用户升级后，上次注册的 `BackupCreator` 周期任务会继续按原间隔
        // 运行，持续在磁盘上写备份文件，而界面上已经没有任何开关能停掉它。
        // `cancelAutoBackup` 幂等（对不存在的任务是无操作），放主线程启动早期即可，开销可忽略。
        runCatching {
            eu.kanade.tachiyomi.data.backup.create.BackupCreateJob.cancelAutoBackup(this)
        }.onFailure {
            logcat(LogPriority.ERROR, it) { "Failed to cancel legacy auto-backup task" }
        }
        runCatching {
            eu.kanade.tachiyomi.data.library.RetiredLibraryJobs.cancel(this)
        }.onFailure {
            logcat(LogPriority.ERROR, it) { "Failed to cancel legacy online-source update workers" }
        }

        // P1-10：以下三个启动任务都会**写数据库**（隐藏空间补齐 / schema 修复 / 隐藏归属校正）。
        // 旧实现与迁移链并发启动：迁移体里也可能读库（如 CategoryPreferencesCleanupMigration），
        // 于是存在"迁移还没跑完、别的路径已经在改同一批表"的并发窗口。
        // 现在统一等迁移链结束（成功/失败都会结束）再依次执行，且失败也只记日志，不阻塞启动。
        scope.launch(Dispatchers.IO) {
            val migrated = Migrator.awaitSafely()
            if (!migrated) {
                logcat(LogPriority.WARN) { "Startup DB maintenance runs after incomplete migration" }
            }

            // 隐藏空间是软件自带的系统空间：启动时做一次幂等补齐（缺失才创建）。
            // 正常情况下 schema 建表语句 / 迁移 18 已经建好，这里只是最后一道保险，
            // 保证"全新安装"和"从旧版升级"都不会出现隐藏空间缺失。
            runCatching {
                Injekt.get<eu.kanade.tachiyomi.data.library.HiddenSpaceInitializer>().ensureInitialized()
            }

            // P0-3c: schema-18 repair. SQLDelight's generated migrate() runs each `.sqm` statement
            // without a transaction, so an interrupted migration 18 could leave a half-migrated
            // database whose user_version was still 17 — and re-running the bare
            // `ALTER TABLE ... ADD COLUMN` then fails with "duplicate column name", making the upgrade
            // permanently unretryable (the only escape being "clear app data" = losing the library).
            // This runs the same additions idempotently, inside one transaction, so an interrupted
            // upgrade converges on the next launch instead of wedging the app.
            runCatching {
                val database = Injekt.get<tachiyomi.data.Database>()
                val driver = Injekt.get<app.cash.sqldelight.db.SqlDriver>()
                val applied = tachiyomi.data.migration.DatabaseMigrations.repairSchema18(database, driver)
                if (applied.isNotEmpty()) {
                    logcat { "Schema-18 repair applied: ${applied.joinToString()}" }
                }
            }.onFailure { e ->
                // Never crash the app over a repair attempt: the normal migrate path already ran.
                logcat(LogPriority.ERROR, e) { "Schema-18 repair failed" }
            }

            // 审计 R2-D3：schema 19（mangas.hidden / novels.hidden）是唯一没有幂等修复路径的
            // 非幂等迁移。迁移在两条 ALTER 之间被打断时，user_version 仍是 18，下次启动重跑 19
            // 会 "duplicate column name" 永久卡死。同样用事务 + pragma 探测收敛。
            runCatching {
                val database = Injekt.get<tachiyomi.data.Database>()
                val driver = Injekt.get<app.cash.sqldelight.db.SqlDriver>()
                val applied = tachiyomi.data.migration.DatabaseMigrations.repairSchema19(database, driver)
                if (applied.isNotEmpty()) {
                    logcat { "Schema-19 repair applied: ${applied.joinToString()}" }
                }
            }.onFailure { e ->
                logcat(LogPriority.ERROR, e) { "Schema-19 repair failed" }
            }

            // P0-1（第二级）: make the materialised `hidden` flags match the hidden-space category links.
            // Normally a no-op (every write path keeps them in sync inside its own transaction); this is
            // the convergence point for rows that were moved into the hidden space before the column
            // existed, or by a path that predates the sync.
            runCatching {
                val driver = Injekt.get<app.cash.sqldelight.db.SqlDriver>()
                val (comics, novels) = tachiyomi.data.migration.HiddenSpaceMembership.reconcile(driver)
                logcat { "Hidden-space reconcile: comics=$comics novels=$novels" }
            }.onFailure { e ->
                logcat(LogPriority.ERROR, e) { "Hidden-space reconcile failed" }
            }
        }
    }

    private fun initializeMigrator() {
        val preferenceStore = Injekt.get<PreferenceStore>()
        val preference = preferenceStore.getInt(Preference.appStateKey("last_version_code"), 0)
        logcat { "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE}" }
        migrateServerNavigationVisibility(previousVersion = preference.get(), preferenceStore = preferenceStore)
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations,
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    /**
     * Fresh installs default the server-manga navigation entry to off; existing installs keep
     * their saved value. Before this change the preference's default was on and was often never
     * written to disk, so "key absent" on an upgrade must become on (legacy behaviour) rather
     * than accidentally flipping existing users off. A fresh install explicitly persists false,
     * which also makes later upgrades skip this one-time step. Explicit saved true/false is never
     * overwritten. Called only while the stored last_version_code differs from this build.
     */
    private fun migrateServerNavigationVisibility(previousVersion: Int, preferenceStore: PreferenceStore) {
        SourcePreferences.migrateNavigationVisibility(
            visible = preferenceStore.getBoolean(SourcePreferences.SHOW_SERVER_MANGA_IN_NAVIGATION_KEY, false),
            previousVersion = previousVersion,
            currentVersion = BuildConfig.VERSION_CODE,
        )
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(this).apply {
            val callFactoryLazy = lazy { Injekt.get<NetworkHelper>().client }
            components {
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory
                add(TachiyomiImageDecoder.Factory())
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy))
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy))
                // Keyer
                add(MangaCoverKeyer())
                add(MangaKeyer())
            }

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context)
                    .build(),
            )

            crossfade((300 * this@App.animatorDurationScale).toInt())
            allowRgb565(DeviceUtil.isLowRamDevice(this@App))
            if (networkPreferences.verboseLogging.get()) logger(DebugLogger())

            // Coil 默认会为每次图片加载新建线程，这里用受限调度器约束并发。
            //
            // 2026-11-12：书架快速滑动时封面"加载不过来"的直接原因是**解码并发只有 3**。
            // 快速滑动一次会同时请求一屏 6~9 张封面，3 路解码要排两轮以上，
            // 表现就是先看到灰色占位、滑动停下后才陆续补上。
            // 现在按 CPU 核数自适应（上限 6），并在低内存设备上保持保守（仍是 3），
            // 避免为了流畅而牺牲小内存机型的稳定性。
            val isLowRam = DeviceUtil.isLowRamDevice(this@App)
            val cpuCores = Runtime.getRuntime().availableProcessors()
            val decoderParallelism = if (isLowRam) {
                3
            } else {
                (cpuCores - 1).coerceIn(3, 6)
            }
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(8))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(decoderParallelism))
        }
            .build()
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart()
    }

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped()
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode.set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
