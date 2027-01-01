package eu.kanade.tachiyomi.ui.remotemanga

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import eu.kanade.presentation.comic.ComicSectionHeader
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.remotemanga.EndpointResult
import eu.kanade.tachiyomi.data.remotemanga.ProbeFailure
import eu.kanade.tachiyomi.data.remotemanga.RemoteComicReaderEntry
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager
import eu.kanade.tachiyomi.data.remotemanga.RemoteDeleteResult
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerConfig
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApi
import eu.kanade.tachiyomi.data.remotemanga.retryIntervalMs
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.VerticalGridFastScroller
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.rememberRefreshIndicator
import tachiyomi.presentation.core.components.material.padding
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.foundation.lazy.items as lazyItems
import tachiyomi.presentation.core.i18n.stringResource as stringRes

/** YACReader 库的根文件夹 id（folder/0 为空占位，实际根为 1）。 */
internal const val ROOT_FOLDER_ID = 1

/**
 * 浏览页连接-同步阶段（页面级状态机，供 [RemoteBrowseScreen]/[RemoteFolderScreen] 共用）。
 * 底层端点探测状态在 [RemoteConnectionManager]（CONNECTING/LAN/TAILSCALE/OFFLINE），
 * 这里负责把「连接 + 取库/取目录」两个阶段组合成 UI 可呈现的完整状态。
 */
internal enum class RemoteSyncPhase {
    /** 首次连接尝试中（轻量进度）。 */
    CONNECTING,

    /** 连接失败，自动重试中（含失败次数与最近失败原因）。 */
    RETRYING,

    /** 连接成功，正在加载漫画库/文件夹内容。 */
    LOADING_LIBRARY,

    /** 连接成功但库/内容加载失败，自动重试中。 */
    LOAD_FAILED,

    /** 已就绪（展示数据）。 */
    READY,
}

/**
 * 离线诊断文本：列出全部已配置端点与最近一次探测失败的具体原因，
 * 并把最常见的"端口过期/服务器未启动"（拒绝/超时）与"协议/响应异常"区分开，
 * 避免只显示一句笼统的"无法连接"让用户无从下手。
 * internal：ServerConfigScreen 的「测试连接」结果行也复用 [probeFailureText] 呈现失败原因。
 */
@Composable
internal fun offlineDetailText(server: RemoteServerConfig, conn: RemoteConnectionManager): String {
    // buildList/forEach 均为 inline lambda，可在其中调用 @Composable stringRes；
    // 不能用 map/joinToString 这类非 inline 变换（Compose 编译器会拒绝）。
    val tried = buildList {
        server.lan.takeIf { it.isNotBlank() }?.let { add("$it (${stringRes(MR.strings.remote_lan)})") }
        server.tailscale.takeIf { it.isNotBlank() }?.let { add("$it (${stringRes(MR.strings.remote_tailscale)})") }
    }
    // 失败明细（含上次成功端点/8080 兜底候选）以"端点（原因）"成对呈现；
    // 无失败记录时退化为"已配置端点（网络错误）"，保证明细与端点始终配对、不混淆。
    val reasons = if (conn.lastProbeFailures.isEmpty()) {
        if (tried.isEmpty()) {
            listOf(stringRes(MR.strings.remote_probe_io))
        } else {
            buildList { tried.forEach { add("${stringRes(MR.strings.remote_probe_io)}") } }
        }
    } else {
        buildList { conn.lastProbeFailures.forEach { add(probeFailureText(it)) } }
    }
    return stringRes(MR.strings.remote_offline_detail, tried.joinToString("、"), reasons.joinToString("; "))
}

@Composable
internal fun probeFailureText(f: ProbeFailure): String {
    val reason = when {
        f.reason.startsWith("http:") -> stringRes(
            MR.strings.remote_probe_http,
            f.reason.substringAfter("http:").toIntOrNull() ?: 0,
        )
        f.reason == "refused" -> stringRes(MR.strings.remote_probe_refused)
        f.reason == "timeout" -> stringRes(MR.strings.remote_probe_timeout)
        f.reason == "dns" -> stringRes(MR.strings.remote_probe_dns)
        f.reason == "unreachable" -> stringRes(MR.strings.remote_probe_unreachable)
        f.reason == "invalid" -> stringRes(MR.strings.remote_probe_invalid)
        else -> stringRes(MR.strings.remote_probe_io)
    }
    return "${f.endpoint}（$reason）"
}

/** 连接阶段是否属于"失败但仍在自动重试"（用于决定是否显示重试/设置入口）。 */
private fun RemoteSyncPhase.isRetrying(): Boolean =
    this == RemoteSyncPhase.RETRYING || this == RemoteSyncPhase.LOAD_FAILED

/**
 * [tachiyomi.core.common.util.system.logcat] 的显式接收者转发。
 *
 * `Any.logcat(...)` 依赖隐式接收者，而 [RemoteBrowseContent] 从 Screen 的成员方法提取成顶层
 * @Composable 之后不再有 `this`，直接用会编译不过。这里用 [Unit] 当接收者转发一次，
 * 日志内容、优先级与调用形态（尾随 lambda）都和别处完全一致，不引入第二套日志实现。
 */
private inline fun remoteLogcat(
    priority: LogPriority = LogPriority.DEBUG,
    throwable: Throwable? = null,
    message: () -> String = { "" },
) = Unit.logcat(priority = priority, throwable = throwable, message = message)

/**
 * 阶段状态面板（无缓存数据时全屏居中显示；有缓存时用 [RemoteSyncStatusBanner] 轻量提示）。
 * 失败阶段提供「重试」（立即打断退避）与「服务器设置」两个入口，但**不阻塞自动重试继续**。
 */
@Composable
private fun RemoteSyncStatusPanel(
    phase: RemoteSyncPhase,
    attempt: Int,
    server: RemoteServerConfig?,
    conn: RemoteConnectionManager,
    isFolder: Boolean,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(MaterialTheme.padding.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (phase) {
            RemoteSyncPhase.CONNECTING -> {
                Text(
                    stringRes(MR.strings.remote_connecting),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                CircularProgressIndicator(Modifier.padding(top = MaterialTheme.padding.medium))
            }

            RemoteSyncPhase.RETRYING -> {
                val configInvalid = conn.lastProbeFailures.any { it.reason == "invalid" }
                Text(
                    text = if (configInvalid) {
                        stringRes(MR.strings.remote_retrying_config)
                    } else {
                        stringRes(MR.strings.remote_retrying, attempt)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                if (server != null) {
                    Text(
                        text = offlineDetailText(server, conn),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                    )
                }
                retryRow(onRetry, onSettings)
            }

            RemoteSyncPhase.LOADING_LIBRARY -> {
                Text(
                    text = stringRes(
                        if (isFolder) MR.strings.remote_loading_folder else MR.strings.remote_loading_library,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                CircularProgressIndicator(Modifier.padding(top = MaterialTheme.padding.medium))
            }

            RemoteSyncPhase.LOAD_FAILED -> {
                Text(
                    text = stringRes(
                        if (isFolder) MR.strings.remote_folder_load_failed_retry else MR.strings.remote_load_failed,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                if (server != null) {
                    Text(
                        text = offlineDetailText(server, conn),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                    )
                }
                retryRow(onRetry, onSettings)
            }

            RemoteSyncPhase.READY -> Unit
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.retryRow(onRetry: () -> Unit, onSettings: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = MaterialTheme.padding.medium),
    ) {
        Button(
            onClick = onRetry,
            colors = AppControlDefaults.buttonColors(),
        ) {
            Icon(Icons.Outlined.Refresh, contentDescription = null)
            Text(
                stringRes(MR.strings.action_retry),
                modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
            )
        }
        TextButton(onClick = onSettings, modifier = Modifier.padding(start = MaterialTheme.padding.small)) {
            Text(stringRes(MR.strings.remote_server_settings))
        }
    }
}

/** 有缓存数据时的轻量阶段横幅（不阻挡内容浏览；失败阶段仍自动重试）。 */
@Composable
private fun RemoteSyncStatusBanner(phase: RemoteSyncPhase, attempt: Int, isFolder: Boolean) {
    val text = when (phase) {
        RemoteSyncPhase.CONNECTING -> stringRes(MR.strings.remote_connecting)
        RemoteSyncPhase.RETRYING -> {
            if (Injekt.get<RemoteConnectionManager>().lastProbeFailures.any { it.reason == "invalid" }) {
                stringRes(MR.strings.remote_retrying_config)
            } else {
                stringRes(MR.strings.remote_retrying, attempt)
            }
        }

        RemoteSyncPhase.LOADING_LIBRARY -> stringRes(
            if (isFolder) MR.strings.remote_loading_folder else MR.strings.remote_loading_library,
        )
        RemoteSyncPhase.LOAD_FAILED -> stringRes(
            if (isFolder) MR.strings.remote_folder_load_failed_retry else MR.strings.remote_load_failed,
        )
        RemoteSyncPhase.READY -> return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (phase != RemoteSyncPhase.RETRYING && phase != RemoteSyncPhase.LOAD_FAILED) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
        )
    }
}

/**
 * 宿主要求「主体再来一次同步」的句柄。
 *
 * 独立浏览页的刷新按钮在它**自己的** TopAppBar 里，而同步触发器（single-flight 重试循环）
 * 在主体内部。为了不让主体出现第二份实现，这里只暴露一个极薄的回调槽位：
 * 宿主持有句柄并调用 `refresh()`，主体在组合时把内部触发器挂上来。
 */
class RemoteBrowseSyncHandle {
    internal var onRefresh: (() -> Unit)? = null

    fun refresh() {
        onRefresh?.invoke()
    }
}

/**
 * 服务器主页的**主体**：Library 列表（缓存优先 + 后台同步 + 自动重试）。
 *
 * 这是「服务器书库」唯一的实现，两个宿主共用同一份代码：
 *  - [RemoteBrowseScreen]（独立页）：自带 Scaffold + TopAppBar（返回箭头 / 服务器名 / 刷新），
 *    由多服务器选择页、仪表盘等入口直接 push，行为与旧实现完全一致；
 *  - 漫画页的共享框架（`ComicLibraryPage`）：**没有**第二个 TopAppBar —— 顶部工具栏、
 *    来源切换栏、背景与底栏都由宿主页面提供（用户要求：切换数据源时页面顶部结构不准重建）。
 *
 * 因此本 Composable 只画主体内容，内边距由宿主传入（`contentPadding`），
 * 里面**不再**出现 `Scaffold`/`TopAppBar`。
 *
 * 手动刷新：独立页由顶栏按钮调用 [RemoteBrowseSyncHandle.refresh]；共享框架没有第二个顶栏，
 * 因此主体自己保留一个下拉刷新入口 —— 两者驱动的是**同一个** `triggerSync()` 触发器，
 * 重试/退避/single-flight 逻辑完全没有分叉。
 *
 * @param embedded 是否内嵌在宿主页面（无上层可返回）。服务器被删除时，独立页会 pop 自己，
 *   内嵌时则不动（绝不能 pop 掉 HomeScreen）。
 * @param syncHandle 可选的刷新句柄，供自带顶栏的宿主接上刷新按钮。
 */
@Composable
fun RemoteBrowseContent(
    serverId: String,
    contentPadding: PaddingValues,
    embedded: Boolean = true,
    syncHandle: RemoteBrowseSyncHandle? = null,
) {
    val navigator = LocalNavigator.currentOrThrow
    val context = LocalContext.current
    val store = remember { Injekt.get<RemoteServerStore>() }
    val db = remember { Injekt.get<RemoteIndexDb>() }
    val api = remember { Injekt.get<YacReaderApi>() }
    val conn = remember { Injekt.get<RemoteConnectionManager>() }
    val server = remember(serverId) { store.get(serverId) }

    // 文本在 composable 上下文取好（不能在被 scope.launch 的函数里调用 @Composable stringResource）。
    val noLibrariesText = stringRes(MR.strings.remote_no_libraries)
    val identityChangedText = stringRes(MR.strings.remote_identity_changed)

    var libraries by remember { mutableStateOf<List<RemoteIndexDb.LibraryRow>>(emptyList()) }
    var syncing by remember { mutableStateOf(false) }
    var noLibraries by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf(RemoteSyncPhase.CONNECTING) }
    var retryAttempt by remember { mutableStateOf(0) }
    // 单书库自动进入：rememberSaveable 防覆盖（返回后不再重复压页）。
    var autoEntered by rememberSaveable { mutableStateOf(false) }
    // 服务器身份指纹不符提示（兜底/切换端点后连到的是不同服务）。
    var identityWarning by remember { mutableStateOf(false) }
    // 已通过默认端口兜底自动发现并更新了端口（toast 提示一次）。
    var portAutoUpdated by remember { mutableStateOf(false) }

    // 手动刷新/重试请求：打断自动重试的退避等待，立即重试（single-flight 由循环保证）。
    val refreshRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 4) }
    fun triggerSync() {
        refreshRequests.tryEmit(Unit)
    }

    // 自带顶栏的宿主（[RemoteBrowseScreen]）通过句柄把顶栏的刷新按钮接到**同一个**
    // 触发器上：刷新逻辑只有这一份，不因为宿主不同而分叉。
    // 用 SideEffect 而不是 LaunchedEffect：这里只是挂一个回调，不需要协程，
    // 且必须在每次成功组合之后才生效（组合中断时不会写进句柄）。
    SideEffect { syncHandle?.onRefresh = { triggerSync() } }

    /** 恰好一个书库时 push 文件夹页进入浏览（push：返回=书库列表，正常导航不产生中间页）。 */
    fun enterFolderIfSingle(lib: RemoteIndexDb.LibraryRow?): Boolean {
        if (autoEntered || lib == null) return false
        autoEntered = true
        navigator.push(RemoteFolderScreen(serverId, lib.remoteId, ROOT_FOLDER_ID, "", libName = lib.name))
        return true
    }

    /** 单次「连接 + 取库列表」；成功（含空库/身份提示等确定状态）返回 true，否则 false 由循环重试。 */
    suspend fun runSyncLibrariesOnce(fresh: RemoteServerConfig): Boolean {
        if (syncing) return true
        syncing = true
        noLibraries = false
        try {
            val result = conn.ensureEndpoint(fresh)
            val ok = result as? EndpointResult.Ok
            if (ok == null) {
                phase = RemoteSyncPhase.RETRYING
                return false
            }
            phase = RemoteSyncPhase.LOADING_LIBRARY
            // F-01：带上用户为该服务器配置的凭据（未配置时为空凭据，服务端若已启用
            // 鉴权会返回 401；这里不把 401 当成"网络失败"，见 YacReaderApi）。
            val remote = api.getLibraries(
                ok.baseUrl,
                fresh.credential,
                allowInsecureCredential = fresh.allowsPlaintextCredential,
            )
            if (remote == null) {
                // 端点探测已通过（/v2/version 可达），但库列表请求失败：
                // 服务器响应异常或协议不兼容，与"网络不可达"严格区分。
                phase = RemoteSyncPhase.LOAD_FAILED
                return false
            }

            // 服务器身份指纹校验：与已存书库 UUID 集合完全不相交 → 疑似不同服务器/服务。
            // 只在身份可信（指纹匹配或首次连接）时才允许自动更新配置/记录上次端点；
            // 库重构（旧库被删除/重建）时重新发现/浏览仍照常进行，只是不做自动配置改写。
            val (storedUuids, remoteUuids) = withContext(Dispatchers.IO) {
                val stored = db.getLibraries(serverId).map { it.uuid }.toSet()
                val freshUuids = remote.map { it.uuid }.toSet()
                stored to freshUuids
            }
            val mismatch =
                storedUuids.isNotEmpty() && remoteUuids.isNotEmpty() && storedUuids.intersect(remoteUuids).isEmpty()
            identityWarning = mismatch
            if (mismatch) {
                remoteLogcat(LogPriority.WARN) {
                    "Remote: identity changed at ${SensitiveLog.endpoint(
                        ok.endpoint,
                    )}, stored=${storedUuids.size} uuids, remote=${remoteUuids.size} uuids"
                }
            } else {
                withContext(Dispatchers.IO) {
                    store.markGood(fresh.id, ok.endpoint, ok.discoveredPort)
                }
                if (ok.discoveredPort != null && !portAutoUpdated) {
                    portAutoUpdated = true
                    context.toast(context.stringResource(MR.strings.remote_port_auto_updated, ok.discoveredPort))
                }
            }

            if (remote.isEmpty()) {
                // 连接成功但服务器没有书库：独立空状态（不是离线），也不属于可重试错误。
                noLibraries = true
                phase = RemoteSyncPhase.READY
                return true
            }
            val rows = remote.map { RemoteIndexDb.LibraryRow(it.id.toInt(), it.uuid, it.name) }
            // SQLite 写 + 全表查询移到 IO 线程（调用方在主线程协程，直接跑会 ANR/StrictMode）。
            libraries = withContext(Dispatchers.IO) {
                db.upsertLibraries(serverId, rows, System.currentTimeMillis())
                db.getLibraries(serverId)
            }
            // 新鲜结果恰好一个书库 → 自动进入（覆盖缓存为空/离线重试成功的场景）。
            if (libraries.size == 1) {
                if (enterFolderIfSingle(libraries[0])) {
                    phase = RemoteSyncPhase.READY
                    return true
                }
            }
            phase = RemoteSyncPhase.READY
            return true
        } catch (e: CancellationException) {
            // 页面退出/协程取消：传播取消，不落 OFFLINE 状态、不吞异常。
            throw e
        } catch (e: Exception) {
            remoteLogcat(LogPriority.ERROR, throwable = e) { "Remote: library sync failed" }
            phase = RemoteSyncPhase.LOAD_FAILED
            return false
        } finally {
            syncing = false
        }
    }

    LaunchedEffect(Unit) {
        if (server == null) {
            // 独立页：服务器已被删除 → 退回上层（书库列表/选择页）。
            // 内嵌在宿主页面时**不能** pop：那会把宿主（HomeScreen）一起弹掉。
            if (!embedded) navigator.pop()
            return@LaunchedEffect
        }
        // 缓存优先：先显示本地索引（查询放 IO 线程）。
        val cached = withContext(Dispatchers.IO) { db.getLibraries(serverId) }
        libraries = cached
        // 缓存恰好一个书库 → 直接进入漫画浏览页；文件夹页自身会做缓存优先 + 后台同步，
        // 若该缓存的库在服务器上已不存在（库被删除/重建），它会把关联关系重新建立或返回书库列表。
        if (cached.size == 1 && enterFolderIfSingle(cached[0])) return@LaunchedEffect
        // 页面级自动重试/刷新循环：离开页面即取消；每次重读最新配置；手动刷新可打断退避；
        // 就绪（READY）后依然消费手动刷新（删除后同步/下拉刷新/刷新按钮），不会变成空操作。
        var attempt = 0
        var ready = false
        while (currentCoroutineContext().isActive) {
            val fresh = store.get(serverId) ?: return@LaunchedEffect
            if (!ready) {
                phase = if (attempt == 0) RemoteSyncPhase.CONNECTING else RemoteSyncPhase.RETRYING
            }
            val done = runSyncLibrariesOnce(fresh)
            if (done) {
                ready = true
                attempt = 0
                retryAttempt = 0
                // 就绪后挂起等待下一次手动刷新（有缓存内容时 phase 保持 READY，不闪状态）。
                refreshRequests.first()
                continue
            }
            attempt++
            retryAttempt = attempt
            val delay = retryIntervalMs(attempt, conn.lastProbeFailures)
            withTimeoutOrNull(delay) { refreshRequests.first() } ?: Unit
        }
    }

    // 主体：只画内容，**不再**自建 Scaffold/TopAppBar —— 顶部结构由宿主页面提供。
    //
    // 下拉刷新只在**没有自带顶栏**的宿主上启用（共享漫画页没有第二个 TopAppBar 可放刷新按钮，
    // 又不能让用户失去刷新入口）。独立页 [RemoteBrowseScreen] 自带顶栏刷新按钮，
    // 这里 `enabled = false` → 手势不拦截，与旧实现（纯 Box）行为完全一致。
    // 两条入口驱动的是**同一个** triggerSync()（打断退避 + single-flight 均由那条循环保证）。
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = syncing && libraries.isNotEmpty(),
        onRefresh = { triggerSync() },
    )
    PullRefresh(
        refreshing = refreshIndicator.refreshing,
        enabled = syncHandle == null,
        onRefresh = refreshIndicator.onRefresh,
        indicatorPadding = PaddingValues(top = contentPadding.calculateTopPadding()),
    ) {
        Box(Modifier.padding(contentPadding).fillMaxSize()) {
            when {
                // 有缓存/已加载内容：显示列表，失败阶段仅以轻量横幅提示（不阻挡浏览，重试继续）。
                libraries.isNotEmpty() -> Column(Modifier.fillMaxSize()) {
                    if (phase.isRetrying()) {
                        RemoteSyncStatusBanner(phase, retryAttempt, isFolder = false)
                    }
                    if (identityWarning) {
                        Text(
                            text = identityChangedText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(MaterialTheme.padding.medium),
                        )
                    }
                    LazyColumn(
                        contentPadding = PaddingValues(MaterialTheme.padding.medium),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        lazyItems(libraries, key = { it.remoteId }) { lib ->
                            Card(
                                Modifier.fillMaxWidth().clickable {
                                    // YACReader 库的根文件夹 id 为 1（folder/0 为空占位）。
                                    // pathName 用空串表示库根，面包屑不显示 "root"。
                                    navigator.push(
                                        RemoteFolderScreen(
                                            serverId,
                                            lib.remoteId,
                                            ROOT_FOLDER_ID,
                                            "",
                                            libName = lib.name,
                                        ),
                                    )
                                },
                            ) {
                                Column(Modifier.padding(MaterialTheme.padding.medium)) {
                                    androidx.compose.material3.Icon(
                                        Icons.Outlined.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Text(
                                        lib.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                                    )
                                }
                            }
                        }
                    }
                }

                noLibraries -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(MaterialTheme.padding.large),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (identityWarning) {
                        Text(
                            text = identityChangedText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = MaterialTheme.padding.small),
                        )
                    }
                    Text(
                        text = noLibrariesText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                syncing && libraries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))

                // 无缓存且阶段失败/进行中：全屏阶段面板。
                phase != RemoteSyncPhase.READY -> RemoteSyncStatusPanel(
                    phase = phase,
                    attempt = retryAttempt,
                    server = server,
                    conn = conn,
                    isFolder = false,
                    onRetry = { triggerSync() },
                    onSettings = { navigator.push(RemoteServerSettingsScreen) },
                )

                libraries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

/**
 * 服务器主页**独立页**：[RemoteBrowseContent] 的宿主，自带 Scaffold + TopAppBar
 * （服务器名 / 返回箭头 / 刷新），供多服务器选择页、仪表盘等入口 push 打开。
 *
 * 它自己**不实现任何浏览/同步逻辑**，只负责顶栏；主体与漫画页共享框架用的是同一份
 * [RemoteBrowseContent]，因此不存在两套实现漂移。
 *
 * [embedded] = true 时内嵌在 Tab 内（无返回键、单书库自动进入用 push）。
 */
class RemoteBrowseScreen(
    private val serverId: String,
    private val embedded: Boolean = false,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val store = remember { Injekt.get<RemoteServerStore>() }
        val server = remember(serverId) { store.get(serverId) }
        // 刷新按钮在顶栏，触发器在主体内部；句柄把两者接起来（同一份刷新逻辑）。
        val syncHandle = remember(serverId) { RemoteBrowseSyncHandle() }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(server?.name ?: "") },
                    navigationIcon = {
                        // 内嵌于 Tab 时无上层可返回：返回交给系统 Back/底部导航，避免 pop 掉 HomeScreen。
                        if (!embedded) {
                            IconButton(onClick = { navigator.pop() }) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = stringRes(MR.strings.action_back),
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { syncHandle.refresh() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringRes(MR.strings.action_refresh))
                        }
                    },
                )
            },
        ) { contentPadding ->
            RemoteBrowseContent(
                serverId = serverId,
                contentPadding = contentPadding,
                embedded = embedded,
                syncHandle = syncHandle,
            )
        }
    }
}

/** 文件夹内容：子文件夹 + 漫画网格（缓存优先 + 后台同步 + 自动重试 + 删除交互）。 */
class RemoteFolderScreen(
    private val serverId: String,
    private val libraryId: Int,
    private val folderId: Int,
    private val pathName: String,
    private val libName: String,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val store = remember { Injekt.get<RemoteServerStore>() }
        val db = remember { Injekt.get<RemoteIndexDb>() }
        val api = remember { Injekt.get<YacReaderApi>() }
        val conn = remember { Injekt.get<RemoteConnectionManager>() }
        val scope = rememberCoroutineScope()
        val server = remember(serverId) { store.get(serverId) }

        var folders by remember { mutableStateOf<List<RemoteIndexDb.FolderRow>>(emptyList()) }
        var comics by remember { mutableStateOf<List<RemoteIndexDb.ComicRow>>(emptyList()) }
        var syncing by remember { mutableStateOf(false) }
        // 同步进行中又被请求刷新（删除后立即刷新 / 下拉 / 刷新按钮）：结束后必须补跑一轮，
        // 否则删除已成功但界面停留在旧数据。
        var refreshPending by remember { mutableStateOf(false) }
        var baseUrl by remember { mutableStateOf<String?>(null) }
        var phase by remember { mutableStateOf(RemoteSyncPhase.CONNECTING) }
        var retryAttempt by remember { mutableStateOf(0) }
        // 网络/协议失败但本地索引仍可用：显示缓存内容并给出"同步失败"提示，而不是静默伪装成空/正常。
        var syncFailed by remember { mutableStateOf(false) }
        // 当前有效库 id：服务器重建书库后 id 可能漂移（uuid 稳定、id 变，真机实测 3→2），
        // 同步时按 uuid 匹配刷新后本页内统一使用，避免陈旧 id 请求 404。
        var effectiveLibraryId by remember { mutableStateOf(libraryId) }

        // 删除交互状态。
        var pendingDeleteComic by remember { mutableStateOf<RemoteIndexDb.ComicRow?>(null) }
        var pendingDeleteFolder by remember { mutableStateOf<RemoteIndexDb.FolderRow?>(null) }
        var deleting by remember { mutableStateOf(false) }
        var deletingName by remember { mutableStateOf<String?>(null) }

        // 手动刷新/重试请求：打断自动重试的退避等待。
        val refreshRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 4) }
        fun triggerSync() {
            refreshRequests.tryEmit(Unit)
        }

        /** 单次「连接 + 取目录内容」；成功返回 true，失败返回 false 由循环重试。 */
        suspend fun runSyncContentOnce(fresh: RemoteServerConfig): Boolean {
            if (syncing) {
                // 已有同步在跑：**不能**直接把这次刷新丢掉（删除后的立即刷新会因此失效，
                // 界面停留在旧数据）。标记 pending，让当前同步结束后再跑一轮。
                refreshPending = true
                return true
            }
            syncing = true
            refreshPending = false
            syncFailed = false
            try {
                val ok = conn.ensureEndpoint(fresh) as? EndpointResult.Ok
                if (ok == null) {
                    phase = RemoteSyncPhase.RETRYING
                    return false
                }
                baseUrl = ok.baseUrl
                phase = RemoteSyncPhase.LOADING_LIBRARY
                // Fix E：库 id 漂移自愈 / 库重构重新关联。连接成功后先按 remoteId/uuid 匹配刷新 id，
                // 避免用陈旧 id 请求；缓存库在服务器上已不存在时按规则重新建立关联或返回书库列表。
                var effective = libraryId
                val serverLibs = api.getLibraries(
                    ok.baseUrl,
                    fresh.credential,
                    allowInsecureCredential = fresh.allowsPlaintextCredential,
                )
                if (serverLibs != null) {
                    val cachedUuid = withContext(Dispatchers.IO) {
                        db.getLibraries(serverId).firstOrNull { it.remoteId == libraryId }?.uuid
                    }
                    // 优先级：同 remoteId 精确匹配 > 同 uuid 匹配（防"两库同 uuid"歧义）。
                    val match = serverLibs.firstOrNull { it.id.toInt() == libraryId }
                        ?: cachedUuid?.let { uuid -> serverLibs.firstOrNull { it.uuid == uuid } }
                    when {
                        match != null -> {
                            effective = match.id.toInt()
                            if (effective != libraryId) {
                                withContext(Dispatchers.IO) {
                                    db.upsertLibraries(
                                        serverId,
                                        serverLibs.map { RemoteIndexDb.LibraryRow(it.id.toInt(), it.uuid, it.name) },
                                        System.currentTimeMillis(),
                                    )
                                    // 迁移旧 id 下的 folders/comics（保留索引与阅读进度）。
                                    db.migrateLibraryId(serverId, libraryId, effective)
                                }
                                effectiveLibraryId = effective
                                logcat(LogPriority.WARN) { "Remote: library id drift healed $libraryId -> $effective" }
                            }
                        }

                        cachedUuid != null -> {
                            // 缓存库在服务器上不存在：库被删除/重建/重命名。
                            when {
                                // 服务器仅一个库 → 安全重新关联（迁移索引与阅读进度，不删数据）。
                                serverLibs.size == 1 -> {
                                    val newLib = serverLibs.first()
                                    withContext(Dispatchers.IO) {
                                        db.upsertLibraries(
                                            serverId,
                                            serverLibs.map {
                                                RemoteIndexDb.LibraryRow(it.id.toInt(), it.uuid, it.name)
                                            },
                                            System.currentTimeMillis(),
                                        )
                                        db.migrateLibraryId(serverId, libraryId, newLib.id.toInt())
                                    }
                                    effective = newLib.id.toInt()
                                    effectiveLibraryId = effective
                                    logcat(LogPriority.WARN) {
                                        "Remote: library re-discovered $libraryId -> $effective (uuid $cachedUuid => ${newLib.uuid})"
                                    }
                                    context.toast(MR.strings.remote_library_reorganized)
                                }

                                // 多库且无法唯一确定关联：不静默合并/不删数据，返回书库列表让用户选择。
                                else -> {
                                    logcat(LogPriority.WARN) {
                                        "Remote: cached library uuid $cachedUuid not found, ${serverLibs.size} libraries on server; returning to library list"
                                    }
                                    context.toast(MR.strings.remote_library_gone_pop)
                                    navigator.pop()
                                    return false
                                }
                            }
                        }
                    }
                }
                // 扫描状态感知（Fix A′）：服务端扫描中间态下 folder content 因 INNER JOIN 丢项
                // 可能返回部分/空结果（但永远 200，客户端无法从 [] 区分"真空"与"扫描中"）。
                // 先询问 /v2/libraries/update/status；若正在扫描，则只 upsert 不清理。
                val libraryUpdating = api.isLibraryUpdating(
                    ok.baseUrl,
                    fresh.credential,
                    allowInsecureCredential = fresh.allowsPlaintextCredential,
                )
                val items = api.getFolderContent(
                    ok.baseUrl,
                    effective,
                    folderId,
                    fresh.credential,
                    allowInsecureCredential = fresh.allowsPlaintextCredential,
                )
                // 请求失败（null）≠ 文件夹真空（空列表）：失败时保留本地索引与进度，
                // 不做 upsert + NOT IN 增量删除（否则一次瞬态网络失败就清空整个文件夹缓存）。
                if (items == null) {
                    syncFailed = true
                    phase = RemoteSyncPhase.LOAD_FAILED
                    logcat(LogPriority.WARN) { "Remote: folder content fetch failed, keeping cached index" }
                    return false
                }
                val folderRows = items.filter { it.isFolder }.map {
                    RemoteIndexDb.FolderRow(
                        it.remoteId,
                        it.parentId.toIntOrNull() ?: 0,
                        it.folderName ?: it.id,
                        it.numChildren ?: 0,
                        it.firstComicHash ?: "",
                    )
                }
                val comicRows = items.filter { !it.isFolder }.map {
                    RemoteIndexDb.ComicRow(
                        it.remoteId,
                        it.fileName ?: it.id,
                        it.title ?: "",
                        it.hash ?: "",
                        it.numPages ?: 0,
                        it.currentPage ?: 0,
                        it.read == true,
                    )
                }
                val syncedAt = System.currentTimeMillis()
                // SQLite 事务写 + 全表查询移到 IO 线程（LaunchedEffect/scope 在主线程）。
                val (newFolders, newComics) = withContext(Dispatchers.IO) {
                    db.upsertFolders(serverId, effective, folderId, folderRows, syncedAt, libraryUpdating)
                    db.upsertFolderComics(serverId, effective, folderId, comicRows, syncedAt, libraryUpdating)
                    db.getChildFolders(serverId, effective, folderId) to
                        db.getComics(serverId, effective, folderId)
                }
                folders = newFolders
                comics = newComics
                // 单书库快速路径（ServerMangaTab 缓存==1 直达 RemoteFolderScreen）不经书库选择页，
                // 这里补齐 lastGoodEndpoint 记录与"默认端口兜底发现新端口"的自动更新。
                store.markGood(fresh.id, ok.endpoint, ok.discoveredPort)
                phase = RemoteSyncPhase.READY
                return true
            } catch (e: CancellationException) {
                // 页面退出/协程取消：传播取消，不落 OFFLINE 状态、不吞异常。
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Remote: folder sync failed" }
                syncFailed = true
                phase = RemoteSyncPhase.LOAD_FAILED
                return false
            } finally {
                syncing = false
            }
        }

        /**
         * 删除成功（或"目标已不存在"）后**立即**重新获取当前文件夹 content 并刷新界面（P6）。
         *
         * 为什么不复用 triggerSync()：那个循环会先 ensureEndpoint + 拉 /v2/libraries +
         * 查扫描状态，链路长且可能被"正在同步"吞掉。删除后要的是**只重取本文件夹 content**，
         * 不等整库重新扫描、不显示整页导入遮罩（本页无遮罩 UI，只有列表内的进度条）。
         *
         * 失败处理：不删除本地行、保留界面现状并标记 syncFailed —— 以服务器为准，
         * 用户下次刷新/重进时自然收敛（绝不提前把本地记录永久删掉）。
         */
        suspend fun refreshFolderContentAfterDelete(fresh: RemoteServerConfig): Boolean {
            val ok = conn.ensureEndpoint(fresh) as? EndpointResult.Ok ?: return false
            baseUrl = ok.baseUrl
            val libraryUpdating = api.isLibraryUpdating(
                ok.baseUrl,
                fresh.credential,
                allowInsecureCredential = fresh.allowsPlaintextCredential,
            )
            val items = api.getFolderContent(
                ok.baseUrl,
                effectiveLibraryId,
                folderId,
                fresh.credential,
                allowInsecureCredential = fresh.allowsPlaintextCredential,
            ) ?: return false
            val folderRows = items.filter { it.isFolder }.map {
                RemoteIndexDb.FolderRow(
                    it.remoteId,
                    it.parentId.toIntOrNull() ?: 0,
                    it.folderName ?: it.id,
                    it.numChildren ?: 0,
                    it.firstComicHash ?: "",
                )
            }
            val comicRows = items.filter { !it.isFolder }.map {
                RemoteIndexDb.ComicRow(
                    it.remoteId,
                    it.fileName ?: it.id,
                    it.title ?: "",
                    it.hash ?: "",
                    it.numPages ?: 0,
                    it.currentPage ?: 0,
                    it.read == true,
                )
            }
            val syncedAt = System.currentTimeMillis()
            val (newFolders, newComics) = withContext(Dispatchers.IO) {
                db.upsertFolders(serverId, effectiveLibraryId, folderId, folderRows, syncedAt, libraryUpdating)
                db.upsertFolderComics(serverId, effectiveLibraryId, folderId, comicRows, syncedAt, libraryUpdating)
                db.getChildFolders(serverId, effectiveLibraryId, folderId) to
                    db.getComics(serverId, effectiveLibraryId, folderId)
            }
            folders = newFolders
            comics = newComics
            return true
        }

        /** 删除单本漫画（服务器磁盘真实文件 + 索引行；结果不明确时保持本地状态）。 */
        fun deleteComic(comic: RemoteIndexDb.ComicRow) {
            if (deleting) return
            scope.launch {
                deleting = true
                deletingName = comic.fileName
                try {
                    val fresh = store.get(serverId) ?: return@launch
                    val ok = conn.ensureEndpoint(fresh) as? EndpointResult.Ok
                    if (ok == null) {
                        context.toast(MR.strings.remote_delete_network)
                        return@launch
                    }
                    val result = api.deleteComic(
                        baseUrl = ok.baseUrl,
                        libraryId = effectiveLibraryId,
                        comicId = comic.remoteId,
                        credential = fresh.credential,
                        allowInsecureTransport = fresh.allowPlaintextDeletion,
                    )
                    when (result) {
                        // P6：成功 → 立即删本地行 + 立即重取本文件夹 content（不等整库扫描）。
                        RemoteDeleteResult.Success -> {
                            withContext(Dispatchers.IO) {
                                db.deleteComicRow(serverId, effectiveLibraryId, comic.remoteId)
                            }
                            // 内存列表即时移除该行（不等服务器往返），随后以服务器 content 为准刷新。
                            comics = comics.filterNot { it.remoteId == comic.remoteId }
                            context.toast(context.stringResource(MR.strings.remote_delete_success, comic.fileName))
                            if (!refreshFolderContentAfterDelete(fresh)) triggerSync()
                        }

                        // P6：重复删除返回 404 = 目标已不在 → 按**成功**处理（同样删本地行 + 刷新）。
                        RemoteDeleteResult.NotFound -> {
                            withContext(Dispatchers.IO) {
                                db.deleteComicRow(serverId, effectiveLibraryId, comic.remoteId)
                            }
                            comics = comics.filterNot { it.remoteId == comic.remoteId }
                            context.toast(MR.strings.remote_delete_not_found)
                            if (!refreshFolderContentAfterDelete(fresh)) triggerSync()
                        }

                        // F-01：未授权。**文件一定没被动过**，所以绝不能提示"删除失败"
                        // （那会让用户以为删了一半或状态未知）。明确要求检查访问密钥。
                        RemoteDeleteResult.Unauthorized -> {
                            logcat(LogPriority.WARN) {
                                "Remote: delete rejected as unauthorized; no files were touched"
                            }
                            context.toast(MR.strings.remote_delete_unauthorized)
                        }

                        // P0-3：明文连接上的删除被本地拒绝。**没有发出请求**，服务器完全没被触碰。
                        // 提示必须给出两条真正的出路（启用 HTTPS / 显式接受风险），而不是笼统的"删除失败"。
                        RemoteDeleteResult.InsecureTransport -> {
                            logcat(LogPriority.WARN) {
                                "Remote: delete blocked locally — cleartext transport (P0-3)"
                            }
                            context.toast(MR.strings.remote_delete_insecure_transport)
                        }

                        // 真正失败：**不动**本地行（绝不提前永久删除），重新同步让界面以服务器为准。
                        RemoteDeleteResult.Rejected -> {
                            context.toast(MR.strings.remote_delete_rejected)
                            triggerSync()
                        }
                        RemoteDeleteResult.Failed -> {
                            context.toast(MR.strings.remote_delete_failed)
                            triggerSync()
                        }
                        RemoteDeleteResult.NetworkError -> {
                            // 结果未知：保持本地行不变，提示稍后确认；随后以同步结果收敛。
                            context.toast(MR.strings.remote_delete_network)
                            triggerSync()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Remote: delete comic failed" }
                    context.toast(MR.strings.remote_delete_failed)
                    triggerSync()
                } finally {
                    deleting = false
                    deletingName = null
                }
            }
        }

        /** 删除整个文件夹（递归，服务器磁盘真实文件 + FK 级联索引）。 */
        fun deleteFolderRow(folder: RemoteIndexDb.FolderRow) {
            if (deleting) return
            scope.launch {
                deleting = true
                deletingName = folder.name
                try {
                    val fresh = store.get(serverId) ?: return@launch
                    val ok = conn.ensureEndpoint(fresh) as? EndpointResult.Ok
                    if (ok == null) {
                        context.toast(MR.strings.remote_delete_network)
                        return@launch
                    }
                    val result = api.deleteFolder(
                        baseUrl = ok.baseUrl,
                        libraryId = effectiveLibraryId,
                        folderId = folder.remoteId,
                        credential = fresh.credential,
                        allowInsecureTransport = fresh.allowPlaintextDeletion,
                    )
                    when (result) {
                        // P6：成功 → 立即删本地行 + 立即重取本文件夹 content（不等整库扫描）。
                        RemoteDeleteResult.Success -> {
                            withContext(Dispatchers.IO) {
                                db.deleteFolderRow(serverId, effectiveLibraryId, folder.remoteId)
                            }
                            // 内存列表即时移除该行（不等服务器往返），随后以服务器 content 为准刷新。
                            folders = folders.filterNot { it.remoteId == folder.remoteId }
                            context.toast(context.stringResource(MR.strings.remote_delete_success, folder.name))
                            if (!refreshFolderContentAfterDelete(fresh)) triggerSync()
                        }

                        // P6：重复删除 404 = 已不在 → 按成功处理（同样删本地行 + 刷新）。
                        RemoteDeleteResult.NotFound -> {
                            withContext(Dispatchers.IO) {
                                db.deleteFolderRow(serverId, effectiveLibraryId, folder.remoteId)
                            }
                            folders = folders.filterNot { it.remoteId == folder.remoteId }
                            context.toast(MR.strings.remote_delete_not_found)
                            if (!refreshFolderContentAfterDelete(fresh)) triggerSync()
                        }

                        // F-01：未授权 → 一个文件都没动过，提示检查凭据而不是"删除失败"。
                        RemoteDeleteResult.Unauthorized -> {
                            logcat(LogPriority.WARN) {
                                "Remote: folder delete rejected as unauthorized; no files were touched"
                            }
                            context.toast(MR.strings.remote_delete_unauthorized)
                        }

                        // P0-3：明文连接上的删除被本地拒绝，**没有发出请求**，服务器未被触碰。
                        RemoteDeleteResult.InsecureTransport -> {
                            logcat(LogPriority.WARN) {
                                "Remote: folder delete blocked locally — cleartext transport (P0-3)"
                            }
                            context.toast(MR.strings.remote_delete_insecure_transport)
                        }

                        // 真正失败：不动本地行，以服务器状态为准重新同步。
                        RemoteDeleteResult.Rejected -> {
                            context.toast(MR.strings.remote_delete_rejected)
                            triggerSync()
                        }
                        RemoteDeleteResult.Failed -> {
                            context.toast(MR.strings.remote_delete_failed)
                            triggerSync()
                        }
                        RemoteDeleteResult.NetworkError -> {
                            context.toast(MR.strings.remote_delete_network)
                            triggerSync()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Remote: delete folder failed" }
                    context.toast(MR.strings.remote_delete_failed)
                    triggerSync()
                } finally {
                    deleting = false
                    deletingName = null
                }
            }
        }

        LaunchedEffect(Unit) {
            if (server == null) {
                navigator.pop()
                return@LaunchedEffect
            }
            // 缓存优先：先显示本地索引（查询放 IO 线程）。
            // 子文件夹在 SQL 层按 parent_id 过滤（原实现取全库再在内存里过滤）。
            val (cachedFolders, cachedComics) = withContext(Dispatchers.IO) {
                db.getChildFolders(serverId, effectiveLibraryId, folderId) to
                    db.getComics(serverId, effectiveLibraryId, folderId)
            }
            folders = cachedFolders
            comics = cachedComics
            // 页面级自动重试/刷新循环：离开页面即取消；每次重读最新配置；手动刷新可打断退避；
            // 就绪（READY）后依然消费手动刷新（删除后同步/下拉刷新/刷新按钮），不会变成空操作。
            var attempt = 0
            var ready = false
            while (currentCoroutineContext().isActive) {
                val fresh = store.get(serverId) ?: return@LaunchedEffect
                if (!ready) {
                    phase = if (attempt == 0) RemoteSyncPhase.CONNECTING else RemoteSyncPhase.RETRYING
                }
                val done = runSyncContentOnce(fresh)
                if (done) {
                    ready = true
                    attempt = 0
                    retryAttempt = 0
                    // 同步期间又被请求刷新（删除后立即刷新等）：立刻补跑一轮，
                    // 不能因为"正在同步"就把这次刷新丢掉。
                    if (refreshPending) {
                        refreshPending = false
                        continue
                    }
                    // 就绪后挂起等待下一次手动刷新（有缓存内容时 phase 保持 READY，不闪状态）。
                    refreshRequests.first()
                    continue
                }
                attempt++
                retryAttempt = attempt
                val delay = retryIntervalMs(attempt, conn.lastProbeFailures)
                withTimeoutOrNull(delay) { refreshRequests.first() } ?: Unit
            }
        }

        fun openComic(comic: RemoteIndexDb.ComicRow) {
            // 内部调试开关（默认 false）：true 时仍走旧 RemoteComicReaderScreen 做行为对照。
            if (Injekt.get<eu.kanade.domain.base.BasePreferences>().useLegacyRemoteReader.get()) {
                navigator.push(RemoteComicReaderScreen(serverId, effectiveLibraryId, libName, comic))
                return
            }
            // 默认：确保 Mihon manga/chapter 镜像（folder→manga、comic→chapter）后，
            // 用 内置阅读器（ReaderActivity）打开 —— 与本地漫画同一套 Reader 体系。
            val folderName = pathName.substringAfterLast(" › ").ifBlank { libName }
            scope.launch {
                try {
                    val entry = Injekt.get<RemoteComicReaderEntry>()
                    withContext(Dispatchers.IO) {
                        entry.openReader(context, serverId, effectiveLibraryId, folderId, folderName, comic)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 镜像/打开失败（如点击的漫画已在服务器端变化、镜像章节校验失败）：
                    // 不再让异常击穿到全局崩溃对话框（"哦嚎"弹窗），而是提示并刷新列表。
                    logcat(LogPriority.ERROR, e) { "Remote: open reader failed" }
                    context.toast(MR.strings.remote_comic_open_failed)
                    triggerSync()
                }
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(displayPath(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringRes(MR.strings.action_back),
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            triggerSync()
                        }) { Icon(Icons.Outlined.Refresh, contentDescription = stringRes(MR.strings.action_refresh)) }
                    },
                )
            },
        ) { contentPadding ->
            // 下拉刷新与本地漫画/章节页共用同一个 PullRefresh 组件：指示器跟随真实同步
            // （syncing）完成复位；内容已加载时下拉显示转圈，初始加载仍用居中转圈。
            val refreshIndicator = rememberRefreshIndicator(
                externalRefreshing = syncing && (folders.isNotEmpty() || comics.isNotEmpty()),
                onRefresh = { triggerSync() },
            )
            PullRefresh(
                refreshing = refreshIndicator.refreshing,
                enabled = true,
                onRefresh = refreshIndicator.onRefresh,
                indicatorPadding = PaddingValues(top = contentPadding.calculateTopPadding()),
            ) {
                Box(Modifier.padding(contentPadding).fillMaxSize()) {
                    when {
                        // 无缓存：阶段面板（连接中/重试中/加载中/加载失败）。
                        folders.isEmpty() && comics.isEmpty() && phase != RemoteSyncPhase.READY ->
                            RemoteSyncStatusPanel(
                                phase = phase,
                                attempt = retryAttempt,
                                server = server,
                                conn = conn,
                                isFolder = true,
                                onRetry = { triggerSync() },
                                onSettings = { navigator.push(RemoteServerSettingsScreen) },
                            )

                        // 同步失败且本地没有任何缓存：显示可区分的失败诊断（阶段面板已覆盖）。
                        syncFailed && folders.isEmpty() && comics.isEmpty() -> RemoteSyncStatusPanel(
                            phase = RemoteSyncPhase.LOAD_FAILED,
                            attempt = retryAttempt,
                            server = server,
                            conn = conn,
                            isFolder = true,
                            onRetry = { triggerSync() },
                            onSettings = { navigator.push(RemoteServerSettingsScreen) },
                        )

                        folders.isEmpty() && comics.isEmpty() -> Text(
                            stringRes(MR.strings.remote_folder_empty),
                            modifier = Modifier.align(Alignment.Center),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        else -> Column(Modifier.fillMaxSize()) {
                            // 有缓存内容：阶段横幅（连接中/重试中）+ 旧"同步失败"提示条。
                            if (phase.isRetrying() || phase == RemoteSyncPhase.CONNECTING ||
                                phase == RemoteSyncPhase.LOADING_LIBRARY
                            ) {
                                RemoteSyncStatusBanner(phase, retryAttempt, isFolder = true)
                            }
                            if (syncFailed) {
                                Text(
                                    text = stringRes(MR.strings.remote_sync_failed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            horizontal = MaterialTheme.padding.medium,
                                            vertical = MaterialTheme.padding.small,
                                        ),
                                )
                            }
                            if (deleting && deletingName != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            horizontal = MaterialTheme.padding.medium,
                                            vertical = MaterialTheme.padding.small,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LinearProgressIndicator(Modifier.weight(1f))
                                    Text(
                                        text = stringRes(MR.strings.remote_deleting_with_name, deletingName.orEmpty()),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(start = MaterialTheme.padding.small),
                                    )
                                }
                            }
                            // 显式持有网格状态，供右侧快速滚动条读取/拖动。
                            val gridState = rememberLazyGridState()
                            val gridContentPadding = PaddingValues(MaterialTheme.padding.medium)
                            val gridColumns = GridCells.Adaptive(minSize = 110.dp)
                            val gridHSpacing = MaterialTheme.padding.small
                            val gridVSpacing = MaterialTheme.padding.small
                            // 与本地书架/漫画详情同一套 VerticalGridFastScroller：
                            // 电脑漫画目录可能有很多本（真实库 Y 有 135 本），没有滚动条很难定位。
                            VerticalGridFastScroller(
                                state = gridState,
                                columns = gridColumns,
                                arrangement = Arrangement.spacedBy(gridHSpacing),
                                contentPadding = gridContentPadding,
                                modifier = Modifier.fillMaxSize(),
                                topContentPadding = MaterialTheme.padding.medium,
                                bottomContentPadding = MaterialTheme.padding.medium,
                            ) {
                                LazyVerticalGrid(
                                    state = gridState,
                                    columns = gridColumns,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = gridContentPadding,
                                    horizontalArrangement = Arrangement.spacedBy(gridHSpacing),
                                    verticalArrangement = Arrangement.spacedBy(gridVSpacing),
                                ) {
                                    // 与本地漫画浏览器一致的「文件夹 / 单漫画」分栏语义。
                                    if (folders.isNotEmpty()) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "foldersHeader") {
                                            ComicSectionHeader(stringRes(MR.strings.local_comic_folders))
                                        }
                                        items(folders, key = { "f${it.remoteId}" }) { folder ->
                                            Column(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .combinedClickable(
                                                        onClick = {
                                                            val childPath = if (pathName.isBlank()) {
                                                                folder.name
                                                            } else {
                                                                " › ${folder.name}"
                                                            }
                                                            navigator.push(
                                                                RemoteFolderScreen(
                                                                    serverId,
                                                                    effectiveLibraryId,
                                                                    folder.remoteId,
                                                                    childPath,
                                                                    libName,
                                                                ),
                                                            )
                                                        },
                                                        onLongClick = { pendingDeleteFolder = folder },
                                                    ),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                Box(
                                                    Modifier.fillMaxWidth().aspectRatio(3f / 4f),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    androidx.compose.material3.Icon(
                                                        Icons.Outlined.Folder,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(40.dp),
                                                    )
                                                }
                                                Text(
                                                    folder.name,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            }
                                        }
                                    }
                                    if (folders.isNotEmpty() && comics.isNotEmpty()) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "sectionDivider") {
                                            HorizontalDivider(
                                                Modifier.padding(
                                                    horizontal = MaterialTheme.padding.medium,
                                                    vertical = MaterialTheme.padding.small,
                                                ),
                                            )
                                        }
                                    }
                                    if (comics.isNotEmpty()) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "comicsHeader") {
                                            ComicSectionHeader(stringRes(MR.strings.local_comic_single))
                                        }
                                        items(comics, key = { "c${it.remoteId}" }) { comic ->
                                            ComicGridItem(
                                                serverId = serverId,
                                                libraryId = effectiveLibraryId,
                                                comic = comic,
                                                baseUrlValue = baseUrl,
                                                onClick = { openComic(comic) },
                                                onLongClick = { if (!deleting) pendingDeleteComic = comic },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---- 删除确认对话框（未经用户确认绝不执行破坏性操作） ----
        pendingDeleteComic?.let { comic ->
            AlertDialog(
                onDismissRequest = { if (!deleting) pendingDeleteComic = null },
                title = { Text(stringRes(MR.strings.remote_delete_comic_title)) },
                text = {
                    Text(stringRes(MR.strings.remote_delete_comic_message, comic.fileName))
                },
                confirmButton = {
                    TextButton(
                        enabled = !deleting,
                        onClick = {
                            pendingDeleteComic = null
                            deleteComic(comic)
                        },
                    ) {
                        Text(stringRes(MR.strings.action_delete))
                    }
                },
                dismissButton = {
                    TextButton(enabled = !deleting, onClick = { pendingDeleteComic = null }) {
                        Text(stringRes(MR.strings.action_cancel))
                    }
                },
            )
        }

        pendingDeleteFolder?.let { folder ->
            AlertDialog(
                onDismissRequest = { if (!deleting) pendingDeleteFolder = null },
                title = { Text(stringRes(MR.strings.remote_delete_folder_title)) },
                text = {
                    Text(stringRes(MR.strings.remote_delete_folder_message, folder.name))
                },
                confirmButton = {
                    TextButton(
                        enabled = !deleting,
                        onClick = {
                            pendingDeleteFolder = null
                            deleteFolderRow(folder)
                        },
                    ) {
                        Text(stringRes(MR.strings.action_delete))
                    }
                },
                dismissButton = {
                    TextButton(enabled = !deleting, onClick = { pendingDeleteFolder = null }) {
                        Text(stringRes(MR.strings.action_cancel))
                    }
                },
            )
        }
    }

    @Composable
    private fun displayPath(): String {
        // pathName 为空表示库根：只显示库名（不出现 "root"）。
        return if (pathName.isBlank()) libName else "$libName › $pathName"
    }

    @Composable
    private fun ComicGridItem(
        serverId: String,
        libraryId: Int,
        comic: RemoteIndexDb.ComicRow,
        baseUrlValue: String?,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
    ) {
        val coverUrl = if (baseUrlValue != null && comic.hash.isNotBlank()) {
            "$baseUrlValue/v2/library/$libraryId/cover/${comic.hash}.jpg"
        } else {
            null
        }
        // 缓存键必须带上**服务器 + 库 + 该漫画自身**的身份，不能只依赖服务端 cover 路径：
        // 电脑端的封面文件名是 comic hash，而 hash 由「文件名 + 大小」推导（见服务端
        // library_creator.cpp pseudoHash），**不包含所在目录**。因此两个不同文件夹里
        // 同名且同大小的漫画会得到相同 hash → 相同封面 URL → Coil 内存/磁盘缓存互相命中，
        // 表现为「某些文件夹里的封面是别的漫画的图」或「换文件夹后封面不刷新」。
        // 用 serverId/libraryId/remoteId 组成稳定内存键，目录归属变化即自动失效。
        val coverCacheKey = "$serverId|$libraryId|${comic.remoteId}|${comic.hash}"
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                if (coverUrl != null) {
                    // 失败/加载中不再静默空白：与 hash 空分支一致的 surfaceVariant 占位色块。
                    val placeholderPainter = ColorPainter(MaterialTheme.colorScheme.surfaceVariant)
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(coverUrl)
                            .memoryCacheKey(coverCacheKey)
                            .diskCacheKey(coverCacheKey)
                            .build(),
                        contentDescription = comic.fileName,
                        contentScale = ContentScale.Crop,
                        placeholder = placeholderPainter,
                        error = placeholderPainter,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(comic.fileName.take(2), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                if (comic.read) {
                    Surface(
                        modifier = Modifier.padding(4.dp).align(Alignment.TopEnd),
                        color = MaterialTheme.colorScheme.primary,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            stringRes(MR.strings.remote_read_badge),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                // 正常浏览时不显示任何删除角标/覆盖框；删除仍通过长按 + 确认对话框触达。
                // 服务器上的漫画左上角保持封面原貌，"可删除"不再靠常驻图标提示。
            }
            Text(
                text = comic.fileName,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
            )
        }
    }
}
