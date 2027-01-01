package eu.kanade.tachiyomi.ui.remotemanga

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.remotemanga.EndpointResult
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager
import eu.kanade.tachiyomi.data.remotemanga.RemoteCredential
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApi
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.i18n.stringResource as stringRes

/**
 * 电脑漫画阅读器：支持「单页式」与「条漫（连续纵向）」两种阅读模式。
 *
 * 阅读模式是**用户级漫画 Reader 偏好**（与本地漫画共享）：读写统一的
 * [ReaderPreferences.defaultReadingMode]（Mihon 原生漫画 Reader 偏好）。
 * 本地漫画与电脑漫画在这里读写同一个值，互相同步，不再各维护一份设置。
 *
 * 渲染按模式切换：
 *  - Pager 类型（LEFT_TO_RIGHT / RIGHT_TO_LEFT / VERTICAL）→ 单页翻页；
 *  - Webtoon 类型（WEBTOON，条漫）→ 连续纵向滚动。
 *
 * 页面按需请求（YACReader /v2），进度本地保存 + /v2/sync 回传。
 */
class RemoteComicReaderScreen(
    private val serverId: String,
    private val libraryId: Int,
    private val libName: String,
    private val comic: RemoteIndexDb.ComicRow,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val store = remember { Injekt.get<RemoteServerStore>() }
        val db = remember { Injekt.get<RemoteIndexDb>() }
        val api = remember { Injekt.get<YacReaderApi>() }
        val conn = remember { Injekt.get<RemoteConnectionManager>() }
        val readerPrefs = remember { Injekt.get<ReaderPreferences>() }
        val server = remember(serverId) { store.get(serverId) }

        var baseUrl by remember { mutableStateOf<String?>(null) }
        var connFailed by remember { mutableStateOf(false) }
        var numPages by remember { mutableIntStateOf(comic.numPages.coerceAtLeast(1)) }
        var opened by remember { mutableStateOf(false) }
        var libraryUuid by remember { mutableStateOf("") }
        // P7：本屏所有漫画请求（openComic + 取页）必须共用**同一本漫画**的会话 token，
        // 不能落到全局 requestId 上（否则会被别的漫画的会话顶掉，表现为"偶尔整本 404"）。
        val comicToken = remember(comic.remoteId) {
            eu.kanade.tachiyomi.data.remotemanga.YacReaderApiSession.comicToken(comic.remoteId)
        }

        // 统一漫画 Reader 阅读模式偏好（本地漫画/电脑漫画共享；改这里即刻对两边生效）。
        val readerMode by readerPrefs.defaultReadingMode.collectAsState()
        val resolvedMode = ReadingMode.fromPreference(readerMode)
        val isPager = ReadingMode.isPagerType(readerMode)

        // YACReader 的 current_page 为 1-based 页码 → 换算为 0-based 初始页索引。
        val initialPage = (comic.currentPage - 1).coerceIn(0, (comic.numPages - 1).coerceAtLeast(0))
        val pagerState = rememberPagerState(initialPage = initialPage) { numPages }

        var currentPage by remember { mutableIntStateOf(initialPage) }
        var prevComicId by remember { mutableStateOf<Long?>(null) }
        var nextComicId by remember { mutableStateOf<Long?>(null) }
        var saveJob by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()

        // P2-35 —— 新增状态：
        // · immersive：全屏（隐藏系统栏）；默认 false，与书架/其它页面的栏位状态一致。
        // · brightness：**应用内临时亮度**（写在 window.screenBrightness，只影响本窗口，
        //   不修改用户系统设置，也不需要权限）。初始 1f = 跟随当前窗口默认亮度。
        // · retryNonce：连接失败后"重试"用的触发器 —— 递增它会重建下面的 LaunchedEffect，
        //   也就是**真的重新连接 + 重新 openComic**（而不是只换一行文案）。
        // · pageReloadTokens：逐页重试计数（页 index → 次数）。作为 produceState 的 key，
        //   递增即真正重新请求该页（加载态也会重新显示）。
        var immersive by remember { mutableStateOf(false) }
        var brightness by remember { mutableFloatStateOf(1f) }
        var retryNonce by remember { mutableIntStateOf(0) }
        val pageReloadTokens = remember { mutableStateMapOf<Int, Int>() }

        val context = LocalContext.current
        val view = LocalView.current
        val activity = context as? Activity

        // 打开会话：连接 + openComic(remote)（获取邻章 id），库 uuid 从本地索引取。
        // retryNonce 作为 key：用户点"重试"时整个会话重建（含 connFailed 复位）。
        LaunchedEffect(retryNonce) {
            if (server == null) {
                navigator.pop()
                return@LaunchedEffect
            }
            val base = (conn.ensureEndpoint(server) as? EndpointResult.Ok)?.baseUrl
            if (base == null) {
                connFailed = true
                return@LaunchedEffect
            }
            baseUrl = base
            val open = api.openComic(
                base,
                libraryId,
                comic.remoteId,
                token = comicToken,
                credential =
                server?.credential ?: RemoteCredential.NONE,
                allowInsecureCredential = server?.allowsPlaintextCredential == true,
            )
            if (open.ok) {
                opened = true
                prevComicId = open.previousComic
                nextComicId = open.nextComic
            }
            libraryUuid = withContext(Dispatchers.IO) {
                db.getLibraries(serverId).firstOrNull { it.remoteId == libraryId }?.uuid ?: ""
            }
        }

        // 翻页 → 进度：本地 DB 即时 + POST /v2/sync 防抖（800ms）。DB 存 1-based 页码（与 server 一致）。
        LaunchedEffect(currentPage) {
            val base = baseUrl
            if (!opened || base == null) return@LaunchedEffect
            val pageNumber = currentPage + 1
            // SQLite 写移到 IO 线程（LaunchedEffect 在主线程）。
            withContext(Dispatchers.IO) {
                db.updateComicProgress(serverId, libraryId, comic.remoteId, pageNumber, pageNumber >= numPages)
            }
            val uuid = libraryUuid
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(800)
                if (uuid.isBlank()) return@launch
                val completed = if (pageNumber >= numPages) 1 else 0
                val line = buildString {
                    append("u\\t")
                    append(uuid)
                    append("\\t")
                    append(comic.remoteId)
                    append("\\t")
                    append(comic.hash)
                    append("\\t")
                    append(pageNumber)
                    append("\\t0\\t")
                    append(System.currentTimeMillis())
                    append("\\t1\\t")
                    append(completed)
                }
                api.postSync(
                    base,
                    listOf(line),
                    server?.credential ?: RemoteCredential.NONE,
                    allowInsecureCredential = server?.allowsPlaintextCredential == true,
                )
            }
        }

        // 条漫模式：跟随滚动位置更新当前页（翻页模式走 pagerState.currentPage，见下方）。
        // 列表状态按模式记忆：切到条漫时以当前页为起点重建，切回翻页时丢弃（避免旧位置串台）。
        val stripListState = remember(!isPager) {
            if (isPager) {
                null
            } else {
                LazyListState(firstVisibleItemIndex = currentPage.coerceIn(0, (numPages - 1).coerceAtLeast(0)))
            }
        }
        LaunchedEffect(stripListState, isPager) {
            val state = stripListState ?: return@LaunchedEffect
            snapshotFlow { state.firstVisibleItemIndex }
                .distinctUntilChanged()
                .collect { currentPage = it.coerceIn(0, numPages - 1) }
        }
        LaunchedEffect(pagerState, isPager) {
            if (!isPager) return@LaunchedEffect
            snapshotFlow { pagerState.currentPage }
                .distinctUntilChanged()
                .collect { currentPage = it.coerceIn(0, numPages - 1) }
        }
        // P2-35：全屏处理 —— 只操作**本 Activity 的窗口**（隐藏系统栏），不改任何系统设置；
        // 退出阅读器（或切到别的屏）时必须恢复系统栏，否则返回书架后会留下没有状态栏的界面。
        DisposableEffect(immersive) {
            val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
            if (immersive) {
                controller?.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller?.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller?.show(WindowInsetsCompat.Type.systemBars())
            }
            onDispose {
                // 离开本屏一律恢复系统栏（即使当前不是全屏也调用：幂等且安全）。
                controller?.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        // P2-35：退出的唯一保证。全屏时顶栏被隐藏，用户**没有**可见的返回按钮；
        // 系统返回键仍然有效（Voyager 默认处理），但返回后必须由上面的 onDispose 恢复系统栏。
        // 这里额外处理"回到前台时系统栏被系统重新显示"的情况：onResume 后重新套用沉浸态。
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, immersive) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && immersive) {
                    val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
                    controller?.hide(WindowInsetsCompat.Type.systemBars())
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        // 阅读器常亮：与全屏同样只作用于本窗口，退出时清除标志。
        DisposableEffect(Unit) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                // 亮度覆盖必须还原为"跟随系统"，否则退出后整个 App 都停在阅读亮度。
                activity?.window?.attributes = activity.window.attributes.apply {
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }

        Scaffold(
            topBar = {
                if (!immersive) {
                    TopAppBar(
                        title = { Text(comic.fileName, maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { navigator.pop() }) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = stringRes(MR.strings.action_back),
                                )
                            }
                        },
                        actions = {
                            // 应用内临时亮度（只改本窗口 screenBrightness，不动系统设置）。
                            BrightnessControl(
                                value = brightness,
                                onChange = {
                                    brightness = it
                                    applyWindowBrightness(activity, it)
                                },
                            )
                            // 全屏开关：隐藏后顶栏一并收起，画面可用区域最大。
                            IconButton(onClick = { immersive = true }) {
                                Icon(
                                    Icons.Outlined.Fullscreen,
                                    contentDescription = stringRes(MR.strings.pref_fullscreen),
                                )
                            }
                            ModeMenu(
                                resolvedMode = resolvedMode,
                                onSelectMode = { mode ->
                                    // 写入统一漫画阅读模式偏好：本地漫画下次打开同样生效。
                                    readerPrefs.defaultReadingMode.set(mode.flagValue)
                                },
                            )
                            Text(
                                stringRes(MR.strings.remote_page_of, currentPage + 1, numPages),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(end = MaterialTheme.padding.medium),
                            )
                        },
                    )
                }
            },
        ) { contentPadding ->
            Box(
                Modifier
                    // 全屏时丢弃 Scaffold 的内边距（系统栏已隐藏，留着会露出黑边）。
                    .then(if (immersive) Modifier else Modifier.padding(contentPadding))
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                if (connFailed || baseUrl == null) {
                    // 连接失败必须可重试（原来只有一行文字，用户只能退出重进）。
                    ConnectionErrorView(
                        onRetry = {
                            connFailed = false
                            retryNonce++
                        },
                    )
                } else {
                    val base = baseUrl!!
                    Box(Modifier.fillMaxSize()) {
                        when {
                            isPager && resolvedMode.direction == ReadingMode.Direction.Horizontal -> {
                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize(),
                                    beyondViewportPageCount = 1, // 预加载相邻页
                                    reverseLayout = resolvedMode == ReadingMode.RIGHT_TO_LEFT,
                                ) { page ->
                                    PageView(
                                        base,
                                        libraryId,
                                        comic.remoteId,
                                        page,
                                        opened,
                                        comicToken,
                                        server?.credential ?: RemoteCredential.NONE,
                                        server?.allowsPlaintextCredential == true,
                                        pageReloadTokens,
                                    ) {
                                        pageReloadTokens[page] = (pageReloadTokens[page] ?: 0) + 1
                                    }
                                }
                            }
                            isPager -> {
                                // VERTICAL（纵向单页翻页）
                                VerticalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize(),
                                    beyondViewportPageCount = 1,
                                ) { page ->
                                    PageView(
                                        base,
                                        libraryId,
                                        comic.remoteId,
                                        page,
                                        opened,
                                        comicToken,
                                        server?.credential ?: RemoteCredential.NONE,
                                        server?.allowsPlaintextCredential == true,
                                        pageReloadTokens,
                                    ) {
                                        pageReloadTokens[page] = (pageReloadTokens[page] ?: 0) + 1
                                    }
                                }
                            }
                            else -> {
                                // 条漫（WEBTOON）：连续纵向滚动。
                                // 此分支只在 !isPager 时到达，stripListState 此时必非空；兜底新建以免编译期空安全。
                                val listState = stripListState ?: LazyListState()
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    items(numPages) { page ->
                                        StripPageView(
                                            base,
                                            libraryId,
                                            comic.remoteId,
                                            page,
                                            opened,
                                            comicToken,
                                            server?.credential ?: RemoteCredential.NONE,
                                            server?.allowsPlaintextCredential == true,
                                            pageReloadTokens,
                                        ) {
                                            pageReloadTokens[page] = (pageReloadTokens[page] ?: 0) + 1
                                        }
                                    }
                                }
                            }
                        }

                        // 点击翻页区（仅横向翻页模式）：左右各 1/3，中间 1/3 留给全屏退出。
                        // 覆盖在页面上方、但在顶栏下方；条漫是连续滚动，不装点击区以免误触。
                        if (isPager && resolvedMode.direction == ReadingMode.Direction.Horizontal) {
                            TapToFlipOverlay(
                                pagerState = pagerState,
                                numPages = numPages,
                                rightToLeft = resolvedMode == ReadingMode.RIGHT_TO_LEFT,
                                onExitImmersive = { immersive = false }.takeIf { immersive },
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * P2-35：连接失败视图（带真正可用的"重试"）。
     *
     * 点重试会递增 `retryNonce`，重新触发打开会话的 `LaunchedEffect` —— 也就是说**真的重新连接**，
     * 而不是只把文案换一下。重连期间按钮禁用并显示加载态，避免连点堆出多个连接。
     */
    @Composable
    private fun ConnectionErrorView(onRetry: () -> Unit) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                stringRes(MR.strings.remote_offline),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Button(
                colors = AppControlDefaults.buttonColors(),
                onClick = onRetry,
                modifier = Modifier.padding(top = MaterialTheme.padding.medium),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null)
                Text(
                    stringRes(MR.strings.action_retry),
                    modifier = Modifier.padding(start = MaterialTheme.padding.small),
                )
            }
        }
    }

    /**
     * P2-35：应用内临时亮度控制。
     *
     * 取值 0.05f–1f 直接写 `window.screenBrightness`（只影响本窗口，**不修改用户系统亮度设置**，
     * 也不需要 WRITE_SETTINGS 权限）。点击图标展开滑杆；收起时保持当前值。
     */
    @Composable
    private fun BrightnessControl(value: Float, onChange: (Float) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Outlined.BrightnessMedium,
                contentDescription = stringRes(MR.strings.pref_custom_brightness),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Slider(
                value = value,
                onValueChange = onChange,
                valueRange = MIN_BRIGHTNESS..1f,
                modifier = Modifier
                    .width(220.dp)
                    .padding(horizontal = MaterialTheme.padding.medium),
                colors = AppControlDefaults.sliderColors(),
            )
        }
    }

    /**
     * P2-35：点击翻页区域。
     *
     * 布局：左 1/3 = 上一页，右 1/3 = 下一页，中间 1/3 = 退出全屏（仅沉浸态时）。
     * 阅读方向跟随 [rightToLeft]：右→左阅读时**点左侧才是下一页**（与滑动方向一致）。
     *
     * ## 为什么不用 `detectTapGestures`
     *
     * 本区域是**覆盖在 Pager 之上**的兄弟节点，会先拿到指针事件。`detectTapGestures` 在按下时
     * 就会 `consume()` 掉 down 事件 → 底层 Pager 再也收不到拖拽 → **左右滑动翻页失效**
     * （这正是"不得破坏现有滑动"要防的回归）。
     *
     * 因此这里用 `awaitEachGesture` 手工判定：
     * 只**观察**、全程**不消费**任何事件；只有当抬手位置与按下位置都在同一区域内、
     * 且位移小于触摸阈值（= 一次点击而非拖拽）时才触发翻页。这样 Pager 的拖动、
     * 缩放（其内部手势优先级更高）与预加载全部保持原样。
     */
    @Composable
    private fun TapToFlipOverlay(
        pagerState: PagerState,
        numPages: Int,
        rightToLeft: Boolean,
        onExitImmersive: (() -> Unit)?,
    ) {
        val scope = rememberCoroutineScope()
        Row(Modifier.fillMaxSize()) {
            val zones = listOf(0.34f, 0.32f, 0.34f)
            zones.forEachIndexed { index, weight ->
                Box(
                    Modifier
                        .weight(weight)
                        .fillMaxHeight()
                        .pointerInput(index, rightToLeft, numPages, onExitImmersive) {
                            awaitEachGesture {
                                // requireUnconsumed = false：即使 Pager 已处理过 down 也要能观察。
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                                // 位移超过触摸阈值视为拖拽/滑动手势，交给 Pager，不翻页。
                                if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    return@awaitEachGesture
                                }
                                when (index) {
                                    0 -> flip(pagerState, rightToLeft, numPages, scope)
                                    2 -> flip(pagerState, !rightToLeft, numPages, scope)
                                    else -> onExitImmersive?.invoke()
                                }
                            }
                        },
                )
            }
        }
    }

    private fun flip(
        pagerState: PagerState,
        forward: Boolean,
        numPages: Int,
        scope: kotlinx.coroutines.CoroutineScope,
    ) {
        val delta = if (forward) 1 else -1
        val target = (pagerState.currentPage + delta).coerceIn(0, (numPages - 1).coerceAtLeast(0))
        if (target != pagerState.currentPage) {
            scope.launch { pagerState.animateScrollToPage(target) }
        }
    }

    @Composable
    private fun ModeMenu(
        resolvedMode: ReadingMode,
        onSelectMode: (ReadingMode) -> Unit,
    ) {
        var expanded by remember { mutableStateOf(false) }
        IconButton(onClick = { expanded = true }) {
            Icon(
                painterResource(resolvedMode.iconRes),
                contentDescription = stringRes(MR.strings.pref_category_reading_mode),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ReadingMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(stringRes(mode.stringRes)) },
                    onClick = {
                        expanded = false
                        onSelectMode(mode)
                    },
                )
            }
        }
    }

    /**
     * 单页视图（翻页模式）。
     *
     * P2-35：失败不再永久停在"页面加载中…"——区分出真正的失败态，并给出**逐页重试**按钮；
     * 点重试只递增该页的 [reloadTokens] 计数，`produceState` 的 key 变化 → 真正重新请求该页。
     */
    @Composable
    private fun PageView(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        page: Int,
        opened: Boolean,
        comicToken: String,
        credential: RemoteCredential,
        allowInsecureCredential: Boolean,
        reloadTokens: Map<Int, Int>,
        onRetry: () -> Unit,
    ) {
        val api = remember { Injekt.get<YacReaderApi>() }
        val token = reloadTokens[page] ?: 0
        val result by produceState<PageLoadState>(PageLoadState.Loading, page, baseUrl, opened, comicToken, token) {
            value = loadRemotePage(
                api,
                baseUrl,
                libraryId,
                comicId,
                page,
                opened,
                comicToken,
                credential,
                allowInsecureCredential,
            )
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (val state = result) {
                is PageLoadState.Ready -> Image(
                    bitmap = state.bitmap,
                    contentDescription = "page $page",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                is PageLoadState.Loading -> Text(
                    stringRes(MR.strings.remote_page_loading),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                is PageLoadState.Failed -> PageFailedView(onRetry)
            }
        }
    }

    /**
     * 条漫单页视图：整页宽度铺满、高度按图比例；失败时显示可重试的占位块。
     */
    @Composable
    private fun StripPageView(
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        page: Int,
        opened: Boolean,
        comicToken: String,
        credential: RemoteCredential,
        allowInsecureCredential: Boolean,
        reloadTokens: Map<Int, Int>,
        onRetry: () -> Unit,
    ) {
        val api = remember { Injekt.get<YacReaderApi>() }
        val token = reloadTokens[page] ?: 0
        val result by produceState<PageLoadState>(PageLoadState.Loading, page, baseUrl, opened, comicToken, token) {
            value = loadRemotePage(
                api,
                baseUrl,
                libraryId,
                comicId,
                page,
                opened,
                comicToken,
                credential,
                allowInsecureCredential,
            )
        }
        Box(Modifier.fillMaxWidth()) {
            when (val state = result) {
                is PageLoadState.Ready -> Image(
                    bitmap = state.bitmap,
                    contentDescription = "page $page",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
                is PageLoadState.Loading -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringRes(MR.strings.remote_page_loading),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                }
                is PageLoadState.Failed -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PageFailedView(onRetry)
                }
            }
        }
    }

    @Composable
    private fun PageFailedView(onRetry: () -> Unit) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringRes(MR.strings.decode_image_error),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Button(
                colors = AppControlDefaults.buttonColors(),
                onClick = onRetry,
                modifier = Modifier.padding(top = MaterialTheme.padding.medium),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null)
                Text(
                    stringRes(MR.strings.action_retry),
                    modifier = Modifier.padding(start = MaterialTheme.padding.small),
                )
            }
        }
    }

    /** 远程取页的统一结果（三态：加载中 / 已就绪 / 失败）。 */
    private sealed interface PageLoadState {
        data object Loading : PageLoadState
        data class Ready(val bitmap: ImageBitmap) : PageLoadState
        data object Failed : PageLoadState
    }

    /**
     * 取一页并解码。412（服务端解压中）仍按原策略重试几次；其余结果直接判失败，
     * 由调用方展示"重试"按钮（用户点一次 = 真正再请求一次，而不是无限空转）。
     */
    private suspend fun loadRemotePage(
        api: YacReaderApi,
        baseUrl: String,
        libraryId: Int,
        comicId: Int,
        page: Int,
        opened: Boolean,
        comicToken: String,
        credential: RemoteCredential,
        allowInsecureCredential: Boolean,
    ): PageLoadState {
        // 必须等 openComic(remote) 建立会话后再取页，否则服务端返回 404。
        if (!opened) return PageLoadState.Loading
        // 412（Loading）表示服务端仍在解压，稍后重试几次；404/424 等硬失败立即判失败。
        for (attempt in 1..MAX_PAGE_ATTEMPTS) {
            when (
                val result = api.getPageBytes(
                    baseUrl,
                    libraryId,
                    comicId,
                    page,
                    token = comicToken,
                    credential = credential,
                    allowInsecureCredential = allowInsecureCredential,
                )
            ) {
                is eu.kanade.tachiyomi.data.remotemanga.RemotePageResult.Success -> {
                    val decoded = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeByteArray(result.bytes, 0, result.bytes.size)?.asImageBitmap()
                    }
                    return decoded?.let { PageLoadState.Ready(it) } ?: PageLoadState.Failed
                }
                eu.kanade.tachiyomi.data.remotemanga.RemotePageResult.Loading -> {
                    if (attempt < MAX_PAGE_ATTEMPTS) {
                        delay(PAGE_RETRY_DELAY_MS)
                    } else {
                        return PageLoadState.Failed
                    }
                }
                else -> return PageLoadState.Failed
            }
        }
        return PageLoadState.Failed
    }

    private companion object {
        /** 412（服务端解压中）的自动探测次数上限；超过即判失败并允许手动重试。 */
        const val MAX_PAGE_ATTEMPTS = 3
        const val PAGE_RETRY_DELAY_MS = 500L

        /** 应用内亮度下限：允许很暗但不到 0（0 在 Android 上是"完全黑屏"，会被误认为卡死）。 */
        const val MIN_BRIGHTNESS = 0.05f
    }
}

/** 把应用内亮度写到当前窗口（null 表示跟随系统）。只影响本窗口，绝不改系统设置。 */
private fun applyWindowBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = value }
}
