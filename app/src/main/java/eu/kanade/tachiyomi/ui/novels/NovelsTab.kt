package eu.kanade.tachiyomi.ui.novels

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.category.components.CategoryCreateDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.BatchRemoveFromShelfDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.DiscoveredContentDialog
import eu.kanade.presentation.library.components.LibraryLocateUi
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.novel.NovelLibraryScreen
import eu.kanade.presentation.theme.ReadingCenterTheme
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.data.library.HiddenSpaceTapDetector
import eu.kanade.tachiyomi.data.library.LibraryLocate
import eu.kanade.tachiyomi.data.library.ScanNotificationCenter
import eu.kanade.tachiyomi.data.local.LocalFileImporter
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.search.GlobalSearchScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data object NovelsTab : Tab {

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 0u,
            title = stringResource(MR.strings.label_novels),
            icon = rememberVectorPainter(Icons.Outlined.AutoStories),
        )

    override suspend fun onReselect(navigator: Navigator) {
        // 与漫画 Tab（LibraryTab）一致：再次点击已选中的小说 Tab 打开小说书库自己的
        // 筛选/排序/显示面板。Never suspend waiting for the library page: a reselect request
        // belongs to the tap that produced it. If the page is not composed to receive it right
        // now (or the user has already navigated elsewhere), drop it instead of leaving it
        // queued to pop the panel at some later, unrelated moment.
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<NovelLibraryViewModel>()
        val haptic = LocalHapticFeedback.current
        // remember：Channel.receiveAsFlow() 每个 Channel 只允许取一次，重组时重复取会抛异常。
        val settingsSheetEvents = remember { requestSettingsSheetEvent.receiveAsFlow() }

        val scanState by viewModel.scanState.collectAsStateWithLifecycle()
        val novels by viewModel.novels.collectAsStateWithLifecycle()
        val readingFilter by viewModel.readingFilter.collectAsStateWithLifecycle()
        val searchQuery by viewModel.searchQueryState.collectAsStateWithLifecycle()
        val displayMode by viewModel.displayMode.collectAsStateWithLifecycle()
        val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
        val sortAscending by viewModel.sortAscendingState.collectAsStateWithLifecycle()
        val rootUri by viewModel.rootUri.collectAsStateWithLifecycle()
        val hiddenSpaceUnlocked by viewModel.hiddenSpaceUnlocked.collectAsStateWithLifecycle()
        val selection by viewModel.selectionState.collectAsStateWithLifecycle()
        val dialog by viewModel.dialog.collectAsStateWithLifecycle()
        val categoryTabs by viewModel.categoryTabs.collectAsStateWithLifecycle()
        val selectedCategoryId by viewModel.selectedCategoryIdState.collectAsStateWithLifecycle()
        val deleteResult by viewModel.deleteResult.collectAsStateWithLifecycle()
        val columnsPortrait by viewModel.columnsPortrait.collectAsStateWithLifecycle()
        val columnsLandscape by viewModel.columnsLandscape.collectAsStateWithLifecycle()

        // Global search -> "locate file on shelf": reset every shelf filter, scroll to the novel
        // and play the accent highlight. The UI-side request is cleared after the animation.
        val locateBus = remember { Injekt.get<LibraryLocate>() }
        var locateUi by remember { mutableStateOf<LibraryLocateUi?>(null) }
        LaunchedEffect(Unit) {
            locateBus.requests.collect { request ->
                if (request == null || request.kind != LibraryLocate.Kind.NOVEL) return@collect
                viewModel.prepareForLocate()
                locateUi = LibraryLocateUi(id = request.id, token = request.token)
                locateBus.consume(request)
            }
        }
        LaunchedEffect(locateUi?.token) {
            val current = locateUi ?: return@LaunchedEffect
            delay(2600)
            if (locateUi?.token == current.token) locateUi = null
        }
        // The shelf search is debounced: only report failure if the target is still missing once
        // the refreshed (unfiltered) shelf list has landed.
        val locateFailedMessage = stringResource(MR.strings.global_search_locate_failed)
        LaunchedEffect(locateUi?.token, novels) {
            val current = locateUi ?: return@LaunchedEffect
            if (novels.none { it.id == current.id }) {
                delay(1400)
                if (locateUi?.token == current.token && novels.none { it.id == current.id }) {
                    context.toast(locateFailedMessage)
                    locateUi = null
                }
            }
        }

        // 隐藏空间：按返回键先回到普通书架（有进必须有出）。
        BackHandler(enabled = hiddenSpaceUnlocked) {
            viewModel.exitHiddenSpace()
        }

        // 多选 / 搜索优先消费返回键，保证与漫画端一致的"逐层退出"。
        BackHandler(enabled = selection.isNotEmpty()) {
            viewModel.clearSelection()
        }

        // 隐藏空间入口检测器：只累计标题区域的点击（无任何提示/次数/进度/动画）。
        val hiddenSpaceTapDetector = remember { HiddenSpaceTapDetector() }

        val rootPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        it,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                }
                viewModel.setRoot(it.toString())
            }
        }

        // F08: copy user-selected TXT/EPUB files into the current root/novel, then use the normal
        // scanner. The source document stays untouched and is never persisted as a library entry.
        val importer = remember { LocalFileImporter(context, Injekt.get()) }
        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNotEmpty()) {
                scope.launch {
                    val summary = importer.importDocuments(uris, LocalFileImporter.Target.NOVEL)
                    if (summary.hasOutcome) {
                        context.toast(importer.summaryMessage(summary))
                    }
                    if (summary.imported > 0) viewModel.scan()
                }
            }
        }

        // 与仪表盘、漫画书库共用同一个 ReadingCenter 背景主题，避免三者出现底色色差。
        ReadingCenterTheme {
        NovelLibraryScreen(
            scanState = scanState,
            novels = novels,
            readingFilter = readingFilter,
            categories = categoryTabs,
            selectedCategoryId = selectedCategoryId,
            searchQuery = searchQuery,
            displayMode = displayMode,
            sortMode = sortMode,
            sortAscending = sortAscending,
            rootUri = rootUri,
            selection = selection,
            columnsPortrait = columnsPortrait,
            columnsLandscape = columnsLandscape,
            onFilterChange = viewModel::setReadingFilter,
            onClearFilters = viewModel::clearFilters,
            onSelectCategory = viewModel::setSelectedCategoryId,
            onSearchQueryChange = viewModel::setSearchQuery,
            onDisplayModeChange = viewModel::setDisplayMode,
            onColumnsChange = viewModel::setColumns,
            onSortModeChange = viewModel::setSortMode,
            onToggleSortDirection = viewModel::toggleSortDirection,
            onScan = viewModel::scan,
            onPickRoot = { rootPicker.launch(null) },
            onCreateNovelDir = viewModel::createNovelDirectory,
            onImportClick = {
                try {
                    importLauncher.launch(arrayOf("*/*"))
                } catch (_: Exception) {
                    context.toast(MR.strings.file_picker_error)
                }
            },
            onOpenNovel = { novelId -> navigator.push(NovelDetailScreen(novelId)) },
            hiddenSpaceUnlocked = hiddenSpaceUnlocked,
            onTitleTap = {
                if (hiddenSpaceTapDetector.onTap(System.currentTimeMillis())) {
                    viewModel.enterHiddenSpace()
                }
            },
            // 多选：点击已选中模式下为切换选择，未选中时为打开书籍；长按进入选择。
            onToggleSelection = viewModel::toggleSelection,
            onToggleRangeSelection = { novel ->
                viewModel.toggleRangeSelection(novel)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            locate = locateUi,
            onGlobalSearchClicked = { navigator.push(GlobalSearchScreen(searchQuery)) },
            onClickUnselectAll = viewModel::clearSelection,
            onClickSelectAll = viewModel::selectAll,
            onClickInvertSelection = viewModel::invertSelection,
            settingsSheetEvents = settingsSheetEvents,
            // 底部动作栏：与漫画端共用同一组件（分类 / 删除），由 Scaffold 摆放到底部。
            bottomBar = {
                LibraryBottomActionMenu(
                    visible = selection.isNotEmpty(),
                    onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                    onDeleteClicked = viewModel::openDeleteDialog,
                )
            },
        )
        }

        when (val current = dialog) {
            null -> {}
            NovelLibraryDialog.SettingsSheet -> {
                // 设置对话框由 NovelLibraryScreen 内部的 showSettingsDialog 状态渲染，
                // 这里只需把对话框状态复位（筛选图标点击走 onClickFilter）。
                viewModel.closeDialog()
            }
            NovelLibraryDialog.CreateCategory -> {
                CategoryCreateDialog(
                    onDismissRequest = viewModel::closeDialog,
                    onCreate = { name ->
                        viewModel.closeDialog()
                        viewModel.createNovelCategory(name)
                    },
                    categories = categoryTabs.map { it.name },
                )
            }
            is NovelLibraryDialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = current.initialSelection,
                    onDismissRequest = viewModel::closeDialog,
                    onEditCategories = {
                        viewModel.closeDialog()
                        navigator.push(CategoryScreen())
                    },
                    onConfirm = { include, exclude ->
                        viewModel.closeDialog()
                        viewModel.setNovelCategories(include, exclude)
                    },
                )
            }
            is NovelLibraryDialog.DeleteNovel -> {
                val target = current.novels.singleOrNull()
                if (target != null) {
                    // 单本：提供「移出书架 / 删除本地文件」二选一，删除文件再走二级确认。
                    DeleteLibraryMangaDialog(
                        onDismissRequest = viewModel::closeDialog,
                        fileName = target.title,
                        fileScope = target.relativePath,
                        onRemoveFromShelf = {
                            viewModel.closeDialog()
                            viewModel.removeFromShelf(current.novels)
                        },
                        onDeleteFiles = {
                            viewModel.closeDialog()
                            viewModel.deleteFiles(current.novels)
                        },
                    )
                } else {
                    // 批量：只允许「移出书架」。一次勾选多本时"删除范围"无法逐本交代清楚，
                    // 误删不可逆，因此批量不提供删除文件（与漫画端同一策略）。
                    BatchRemoveFromShelfDialog(
                        count = current.novels.size,
                        onDismissRequest = viewModel::closeDialog,
                        onConfirm = {
                            viewModel.closeDialog()
                            viewModel.removeFromShelf(current.novels)
                        },
                    )
                }
            }
        }

        // 分类等操作的失败反馈（P1-16）。
        //
        // 用 `collect` 而不是 `collectLatest`：collectLatest 会在新消息到达时**取消前一个**
        // 处理体，快速连续两次分类失败时，第一条 toast 可能还没显示就被取消 → 关键错误丢失。
        // Channel + receiveAsFlow 保证每条消息恰好被消费一次，页面离开/返回不会重放旧错误
        // （这也是为什么它不能是 StateFlow）。
        LaunchedEffect(Unit) {
            viewModel.events.collect { event ->
                when (event) {
                    NovelLibraryMessage.CATEGORY_TASK_FAILED ->
                        context.toast(MR.strings.internal_error)
                    NovelLibraryMessage.SCAN_FAILED ->
                        // 全库扫描失败：书架有数据时界面保留书架（不整屏替换），但必须给出
                        // 明确反馈——否则"刷新失败"与"刷新成功但没新书"在界面上无法区分，
                        // 用户只能靠反复刷新试探（正是默认刷新不可靠的一部分）。
                        context.toast(MR.strings.novel_scan_failed)
                    // 其余消息保留给后续批次接线，当前不静默吞掉：显式忽略并保持编译期穷举。
                    NovelLibraryMessage.DELETE_FILES_DONE,
                    NovelLibraryMessage.DELETE_FILES_FAILED,
                    NovelLibraryMessage.DELETE_FILES_REFUSED,
                    -> Unit
                }
            }
        }

        // 删除结果反馈：明确告知用户"删了几个/被拒绝/无法确认"而不是静默失败。
        LaunchedEffect(deleteResult) {
            val result = deleteResult ?: return@LaunchedEffect
            // 与漫画端**同一套判定顺序**（0.21.3.16 统一）：
            //  busy            → 本次什么都没做，不报成功也不报失败；
            //  succeeded>0     → 目标状态已达成（含"本来就不存在"，记录已清理）；
            //  sharedReference → 同一路径还被别的记录引用，拒绝删除；
            //  refused         → 路径不可信，拒绝删除；
            //  else            → 无法确认（记录与阅读进度已保留）。
            val succeeded = result.deleted + result.alreadyAbsent
            val messageRes = when {
                result.busy -> null
                succeeded > 0 -> MR.strings.delete_files_done
                result.sharedReference > 0 -> MR.strings.delete_files_shared_reference
                result.refused > 0 -> MR.strings.delete_files_refused
                else -> MR.strings.delete_files_failed
            }
            if (messageRes != null) {
                context.toast(messageRes)
            }
            viewModel.consumeDeleteResult()
        }

        // 「发现新内容」弹窗：漫画与小说共用一个批次，同一次刷新只弹一次。
        //
        // 去重靠批次 id：扫描被触发多次但内容相同时不会重复打扰（需求 6.1）。
        // 关窗后调用 dismiss() 清空，否则返回重进书架会立刻又弹同一条旧提示。
        //
        // ⚠ `shownBatchId` **只能在关窗时**写入。若在组合期就写（哪怕放在 LaunchedEffect 里），
        // 下一帧 `batchToShow` 立刻变成 null，弹窗会在出现的同一瞬间被自己隐藏掉
        // （本轮实测踩到：40 个新增文件正常入库，但弹窗一闪都不闪）。
        val discoveryBatch by viewModel.discoveryBatch.collectAsStateWithLifecycle()
        val notificationCenter = remember { Injekt.get<ScanNotificationCenter>() }
        val shownBatchId = rememberSaveable { mutableStateOf<Long?>(null) }
        val batchToShow = discoveryBatch?.takeIf {
            !it.isEmpty && it.batchId != shownBatchId.value
        }
        if (batchToShow != null) {
            DiscoveredContentDialog(
                batch = batchToShow,
                onDismiss = {
                    shownBatchId.value = batchToShow.batchId
                    notificationCenter.dismiss()
                },
            )
        }

        // 多选模式下隐藏底部导航栏 —— 与漫画书架（LibraryTab）完全一致。
        //
        // 不这么做会同时出现两个问题（真机实测）：
        //  1. 底部动作栏与底部导航栏**同时存在**，中间夹着一大片空白，观感很乱；
        //  2. 动作栏被顶到导航栏上方，而不是像漫画端那样贴底。
        // 漫画端正是靠这行 `HomeScreen.showBottomNav(!selectionMode)` 解决的，
        // 小说端此前漏了，属于 UI 统一时的遗漏项。
        LaunchedEffect(selection.isEmpty()) {
            HomeScreen.showBottomNav(selection.isEmpty())
        }

        LaunchedEffect(Unit) {
            // 打开书架：UI 立即显示已入库数据（不阻塞、不整屏刷新）。
            // 后台静默自动扫描（受 lastScanTime 策略限频：冷启一次 + 每 5 分钟一次）：
            // 扫描全在 IO 线程跑，增量 diff，有新书/修改/删除才更新索引，无变化不动。
            (context as? MainActivity)?.ready = true
            viewModel.checkRootOnly()
            viewModel.scanAuto()
        }
    }

    // For opening the settings sheet from the bottom navigation's "tap the selected tab again".
    // RENDEZVOUS + trySend: delivered immediately only while the library page is collecting;
    // never buffered, so no stale event can surface on another tab later.
    private val requestSettingsSheetEvent = Channel<Unit>()
    private fun requestOpenSettingsSheet() {
        requestSettingsSheetEvent.trySend(Unit)
    }
}
