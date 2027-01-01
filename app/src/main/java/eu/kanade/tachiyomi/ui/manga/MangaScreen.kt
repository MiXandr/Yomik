package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.BookFileMenuActions
import eu.kanade.presentation.components.NavigatorAdaptiveSheet
import eu.kanade.presentation.components.ResetBookProgressDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.manga.ChapterSettingsDialog
import eu.kanade.presentation.manga.ChapterViewMode
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.manga.EditCoverAction
import eu.kanade.presentation.manga.MangaScreen
import eu.kanade.presentation.manga.components.MangaCoverDialog
import eu.kanade.presentation.manga.components.ScanlatorFilterDialog
import eu.kanade.presentation.manga.components.SetIntervalDialog
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard
import eu.kanade.tachiyomi.data.library.handleShelfActionResult
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.novels.NovelDetailScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.search.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.openBookLocationWithFeedback
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaScreen(
    private val mangaId: Long,
    val fromSource: Boolean = false,
) : Screen() {

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val viewModel = viewModel<MangaViewModel>(
            factory = MangaViewModel.Factory,
            extras = CreationExtras {
                set(MangaViewModel.MANGA_ID_KEY, mangaId)
                set(MangaViewModel.IS_FROM_SOURCE_KEY, fromSource)
            },
        )

        val state by viewModel.state.collectAsStateWithLifecycle()

        // 本地漫画章节点击前的自愈守卫：章节文件失效（删除/改名/移动后未刷新）时先跑一次
        // 增量扫描修正书库再打开，避免 Reader 直接报「未找到章节」；健康路径零开销。
        val openGuard = remember { Injekt.get<LocalComicOpenGuard>() }

        fun openChapter(context: Context, chapter: Chapter) {
            val manga = viewModel.manga
            if (manga != null && manga.isLocal()) {
                scope.launch {
                    val resolved = openGuard.resolveChapter(manga, chapter)
                    if (resolved != null) {
                        context.startActivity(ReaderActivity.newIntent(context, resolved.mangaId, resolved.id))
                    } else {
                        context.toast(context.stringResource(MR.strings.local_comic_file_missing))
                        navigator.pop()
                    }
                }
                return
            }
            context.startActivity(ReaderActivity.newIntent(context, chapter.mangaId, chapter.id))
        }

        fun continueReading(context: Context, unreadChapter: Chapter?) {
            if (unreadChapter != null) openChapter(context, unreadChapter)
        }

        if (state is MangaViewModel.State.Loading) {
            LoadingScreen()
            return
        }

        val successState = state as MangaViewModel.State.Success
        androidx.compose.runtime.LaunchedEffect(mangaId, successState.chapters.isNotEmpty()) {
            if (successState.chapters.isNotEmpty()) {
                android.util.Log.i("ZipPerfTrace", "manga_screen_chapters_ready count=${successState.chapters.size}")
            }
        }
        // 本地漫画不显示网络漫画的「书架 / 即将更新 / 进度记录」按钮（MangaActionRow 三按钮）。
        val isLocal = remember { successState.source.isLocal() }

        // 章节选择页显示模式（文字列表 / 图片网格）：仅本地漫画提供切换；会话内记忆
        // （原生配置变更/进程重建保留），退出页面后回到默认文字列表。切换只改展示，
        // 不触碰章节数据/排序/进度。
        var chapterViewMode by rememberSaveable { mutableStateOf(ChapterViewMode.LIST) }

        var showDeleteDialog by remember { mutableStateOf(false) }
        var showResetProgressDialog by remember { mutableStateOf(false) }

        // 文件管理菜单：仅本地漫画（网络漫画没有本地文件，沿用原有筛选/刷新菜单）。
        // 动作全部通过当前 ViewModel / 当前 manga 取得 id 与路径，不会误操作其它漫画。
        val fileMenuActions: BookFileMenuActions? = remember(isLocal) {
            if (!isLocal) {
                null
            } else {
                BookFileMenuActions(
                    onRescan = viewModel::rescanCurrent,
                    onOpenLocation = {
                        viewModel.manga?.let { manga ->
                            openBookLocationWithFeedback(
                                context = context,
                                snackbarHostState = viewModel.snackbarHostState,
                                scope = scope,
                                libraryDir = LocalLibraryRoot.COMIC_DIR,
                                relativePath = manga.url,
                            )
                        }
                    },
                    onResetProgress = { showResetProgressDialog = true },
                    onRemoveOrDelete = { showDeleteDialog = true },
                )
            }
        }

        MangaScreen(
            state = successState,
            snackbarHostState = viewModel.snackbarHostState,
            nextUpdate = successState.manga.expectedNextUpdate,
            isTabletUi = isTabletUi(),
            chapterSwipeStartAction = viewModel.chapterSwipeStartAction,
            chapterSwipeEndAction = viewModel.chapterSwipeEndAction,
            navigateUp = navigator::pop,
            onChapterClicked = { openChapter(context, it) },
            onAddToLibraryClicked = {
                viewModel.toggleFavorite()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }.takeIf { !isLocal },
            onWebViewClicked = null,
            onWebViewLongClicked = null,
            onFilterButtonClicked = viewModel::showSettingsDialog,
            // 本地漫画「共 X 章」点击直接切换排序方向，不弹章节设置对话框
            onFlipChapterSortDirection = viewModel::flipChapterSortDirection,
            onRefresh = viewModel::fetchAllFromSource,
            onContinueReading = { continueReading(context, viewModel.getNextUnreadChapter()) },
            onSearch = { query, global -> scope.launch { performSearch(navigator, query, global) } },
            onCoverClicked = viewModel::showCoverDialog,
            onShareClicked = null,
            onEditCategoryClicked = viewModel::showChangeCategoryDialog.takeIf { successState.manga.favorite },
            onEditFetchIntervalClicked = viewModel::showSetFetchIntervalDialog.takeIf {
                successState.manga.favorite && !isLocal
            },
            onMultiBookmarkClicked = viewModel::bookmarkChapters,
            onMultiMarkAsReadClicked = viewModel::markChaptersRead,
            onMarkPreviousAsReadClicked = viewModel::markPreviousChapterRead,
            onChapterSwipe = viewModel::chapterSwipe,
            onChapterSelected = viewModel::toggleSelection,
            onAllChapterSelected = viewModel::toggleAllSelection,
            onInvertSelection = viewModel::invertSelection,
            // 章节选择页视图模式（本地漫画）：切换只改展示形式，模式为本次进入的会话状态
            chapterViewMode = chapterViewMode,
            onToggleChapterViewMode = {
                chapterViewMode = if (chapterViewMode == ChapterViewMode.LIST) {
                    ChapterViewMode.GRID
                } else {
                    ChapterViewMode.LIST
                }
            },
            onChapterCoverRequested = viewModel::requestChapterCover,
            // 章节行/卡片进入可见范围时按需统计页数（首屏只算可见 + 小预取窗口）。
            onChapterVisible = viewModel::requestChapterPageCount,
            fileMenuActions = fileMenuActions,
            switchToNovelId = successState.switchToNovelId,
            onSwitchToNovel = { novelId ->
                // 与导航栏状态同步：先把 Home 的当前槽位切到小说（Home 重新组合时消费该事件，
                // 返回书架即落在小说 Tab），再用小说详情替换当前漫画详情（不保留旧页在返回栈）。
                HomeScreen.openTabNow(HomeScreen.Tab.NovelShelf)
                navigator.replace(NovelDetailScreen(novelId))
            },
        )

        // 删除进度记录 / 移出书架或删除文件：与小说详情页共用同一组确认框与业务入口。
        if (showResetProgressDialog) {
            ResetBookProgressDialog(
                onDismissRequest = { showResetProgressDialog = false },
                onConfirm = { viewModel.resetProgress() },
            )
        }
        if (showDeleteDialog) {
            DeleteLibraryMangaDialog(
                onDismissRequest = { showDeleteDialog = false },
                fileName = successState.manga.title,
                fileScope = "${LocalLibraryRoot.COMIC_DIR}/${successState.manga.url}",
                onRemoveFromShelf = {
                    showDeleteDialog = false
                    viewModel.removeFromShelf { navigator.pop() }
                },
                onDeleteFiles = {
                    showDeleteDialog = false
                    viewModel.deleteFiles { result ->
                        handleShelfActionResult(context, result) { navigator.pop() }
                    }
                },
            )
        }

        var showScanlatorsDialog by remember { mutableStateOf(false) }

        val onDismissRequest = { viewModel.dismissDialog() }
        when (val dialog = successState.dialog) {
            null -> {}
            is MangaViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    onConfirm = { include, _ ->
                        viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                    },
                )
            }
            is MangaViewModel.Dialog.DuplicateManga -> {
                DuplicateMangaDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.toggleFavorite(onRemoved = {}, checkDuplicate = false) },
                    onOpenManga = { navigator.push(MangaScreen(it.id)) },
                )
            }
            MangaViewModel.Dialog.SettingsSheet -> ChapterSettingsDialog(
                onDismissRequest = onDismissRequest,
                manga = successState.manga,
                isLocal = isLocal,
                onUnreadFilterChanged = viewModel::setUnreadFilter,
                onBookmarkedFilterChanged = viewModel::setBookmarkedFilter,
                onSortModeChanged = viewModel::setSorting,
                onDisplayModeChanged = viewModel::setDisplayMode,
                onSetAsDefault = viewModel::setCurrentSettingsAsDefault,
                onResetToDefault = viewModel::resetToDefaultSettings,
                scanlatorFilterActive = successState.scanlatorFilterActive,
                onScanlatorFilterClicked = { showScanlatorsDialog = true },
            )
            MangaViewModel.Dialog.FullCover -> {
                val sm = viewModel<MangaCoverViewModel>(
                    factory = MangaCoverViewModel.Factory,
                    extras = CreationExtras {
                        set(MangaCoverViewModel.MANGA_ID_KEY, successState.manga.id)
                    },
                )
                val manga by sm.state.collectAsState()
                if (manga != null) {
                    val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                        if (it == null) return@rememberLauncherForActivityResult
                        sm.editCover(context, it)
                    }
                    MangaCoverDialog(
                        manga = manga!!,
                        snackbarHostState = sm.snackbarHostState,
                        isCustomCover = remember(manga) { manga!!.hasCustomCover() },
                        onShareClick = { sm.shareCover(context) },
                        onSaveClick = { sm.saveCover(context) },
                        onEditClick = {
                            when (it) {
                                EditCoverAction.EDIT -> getContent.launch("image/*")
                                EditCoverAction.DELETE -> sm.deleteCustomCover(context)
                            }
                        },
                        onDismissRequest = onDismissRequest,
                    )
                } else {
                    LoadingScreen(Modifier.systemBarsPadding())
                }
            }
            is MangaViewModel.Dialog.SetFetchInterval -> {
                SetIntervalDialog(
                    interval = dialog.manga.fetchInterval,
                    nextUpdate = dialog.manga.expectedNextUpdate,
                    onDismissRequest = onDismissRequest,
                    onValueChanged = { interval: Int -> viewModel.setFetchInterval(dialog.manga, interval) }
                        .takeIf { viewModel.isUpdateIntervalEnabled },
                )
            }
        }

        if (showScanlatorsDialog) {
            ScanlatorFilterDialog(
                availableScanlators = successState.availableScanlators,
                excludedScanlators = successState.excludedScanlators,
                onDismissRequest = { showScanlatorsDialog = false },
                onConfirm = viewModel::setExcludedScanlators,
            )
        }
    }

    /**
     * Perform a search using the provided query.
     *
     * @param query the search query to the parent controller
     */
    private suspend fun performSearch(navigator: Navigator, query: String, global: Boolean) {
        if (global) {
            navigator.push(GlobalSearchScreen(query))
            return
        }

        if (navigator.size < 2) {
            return
        }

        when (val previousController = navigator.items[navigator.size - 2]) {
            is HomeScreen -> {
                navigator.pop()
                previousController.search(query)
            }
        }
    }
}
