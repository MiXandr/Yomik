package eu.kanade.tachiyomi.ui.home

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-level regression constraints for the home bottom navigation (0.0.5-2 / 0.0.5-4 / 0.0.5-5).
 *
 * The project has no Robolectric/UI-test harness for the Voyager + Compose home shell, so the
 * invariants that caused the user-visible bugs are pinned here while the pure behaviour is
 * exercised on-device:
 *  - "tap the selected tab again" must be judged against the resting pager page and the clicked
 *    tab only, never against an eagerly changed TabNavigator.current;
 *  - the comics filter sheet reselect event is never queued while the comics page is absent;
 *  - a stale comics settings sheet cannot survive on another tab;
 *  - the floating bar drag keeps the pre-0.0.5-2 absolute mapping (no relative drag / velocity
 *    flick — those broke normal short swipes and jumped two pages on long ones);
 *  - bottom-bar tab taps slide over a short, fixed-duration tween (keeping the page-switch
 *    animation) instead of restarting the long default spring on every rapid tap, while external
 *    tab changes keep the default Pager animation;
 *  - a just-committed tab cannot be "reselect"-ed within the anti-mis-touch window, so tapping
 *    Manga on the Dashboard (even twice quickly) never pops the comics Filter/Sort/Display sheet;
 *  - both library tabs (comics and novels) open their own Filter/Sort/Display panel when the
 *    already-selected tab is tapped again, via the same non-buffered, tab-gated reselect event;
 *  - horizontal page swipes use a lower snap positional threshold than the default half page.
 */
class HomeTabNavigationTest {

    private fun source(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $rel")
    }

    @Test
    fun `reselect only fires for the clicked tab while the pager rests on that page`() {
        val src = source("app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        val onSelect = src.substringAfter("onSelect = { index ->")
            .substringBefore("onDragPosition = { fraction ->")
        onSelect shouldContain "val tab = tabs.getOrNull(index) ?: return@HomeFloatingNavigationBar"
        onSelect shouldContain "val atRestOnClickedPage = pagerRestingAt(pagerState, index)"
        onSelect shouldContain "if (atRestOnClickedPage && wasCommitted && tabStable) {"
        onSelect shouldContain "val tabStable = SystemClock.elapsedRealtime() - tabCommitUptime >="
        onSelect shouldContain "scope.launch { tab.onReselect(navigator) }"
        // Old behaviour: deciding solely from TabNavigator.current, which changes before the
        // pager moves, so a repeated tap could be treated as a reselect of the stale page.
        onSelect shouldNotContain "if (isSelectedSlot(tabNavigator.current, tab)) {"

        val resting = src.substringAfter("private fun pagerRestingAt(")
            .substringBefore("private fun MangaSourceNavigationRailItem(")
        resting shouldContain "!pagerState.isScrollInProgress"
        resting shouldContain "pagerState.currentPage == index"
        resting shouldContain "abs(pagerState.currentPageOffsetFraction) < 1e-4f"

        // A tab change must not be skipped just because currentPage already points at the target
        // while an earlier animation is still travelling away from it.
        src shouldContain "if (target >= 0 && !pagerRestingAt(pagerState, target)) {"
        src shouldNotContain "if (target >= 0 && pagerState.currentPage != target) {"
    }

    @Test
    fun `comics reselect request is delivered immediately or dropped, never queued`() {
        val lib = source("app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryTab.kt")
        lib shouldContain "private val requestSettingsSheetEvent = Channel<Unit>()"
        lib shouldContain "requestSettingsSheetEvent.trySend(Unit)"
        lib shouldNotContain "requestSettingsSheetEvent.send(Unit)"
        lib shouldNotContain "Channel.BUFFERED"
        lib shouldNotContain "Channel.CONFLATED"
    }

    @Test
    fun `a stale comics settings sheet cannot stay on top of another tab`() {
        val comic = source("app/src/main/java/eu/kanade/tachiyomi/ui/library/ComicLibraryPage.kt")
        comic shouldContain "if (tabNavigator.current is LibraryTab) viewModel.showSettingsDialog()"
        comic shouldContain "val onComicsSlot = selectedTab is LibraryTab || selectedTab is ServerMangaTab"
        comic shouldContain "if (!onComicsSlot && viewModel.state.value.dialog is LibraryViewModel.Dialog.SettingsSheet) {"
        comic shouldContain "viewModel.closeDialog()"
    }

    @Test
    fun `novels reselect request is delivered immediately or dropped, never queued`() {
        val lib = source("app/src/main/java/eu/kanade/tachiyomi/ui/novels/NovelsTab.kt")
        lib shouldContain "override suspend fun onReselect(navigator: Navigator) {"
        lib shouldContain "private val requestSettingsSheetEvent = Channel<Unit>()"
        lib shouldContain "requestSettingsSheetEvent.trySend(Unit)"
        lib shouldContain "val settingsSheetEvents = remember { requestSettingsSheetEvent.receiveAsFlow() }"
        lib shouldNotContain "requestSettingsSheetEvent.send(Unit)"
        lib shouldNotContain "Channel.BUFFERED"
        lib shouldNotContain "Channel.CONFLATED"
    }

    @Test
    fun `novels settings sheet opens on reselect only while the novels tab is selected and closes when leaving`() {
        val screen = source("app/src/main/java/eu/kanade/presentation/novel/NovelLibraryScreen.kt")
        screen shouldContain "if (tabNavigator.current is NovelsTab) showSettingsDialog = true"
        screen shouldContain "if (selectedTab !is NovelsTab && showSettingsDialog) {"
        screen shouldContain "showSettingsDialog = false"
        screen shouldContain "settingsSheetEvents: Flow<Unit>? = null,"
        val tab = source("app/src/main/java/eu/kanade/tachiyomi/ui/novels/NovelsTab.kt")
        tab shouldContain "settingsSheetEvents = settingsSheetEvents,"
    }

    @Test
    fun `dashboard reselect only refreshes and never opens the library filter sheet`() {
        val dashboard = source("app/src/main/java/eu/kanade/tachiyomi/ui/dashboard/DashboardTab.kt")
        val reselect = dashboard.substringAfter("override suspend fun onReselect(navigator: Navigator) {")
            .substringBefore("\n    }")
        reselect shouldContain "refreshEvent.send(Unit)"
        reselect shouldNotContain "LibraryTab"
        reselect shouldNotContain "showSettingsDialog"
        reselect shouldNotContain "requestSettingsSheetEvent"
    }

    @Test
    fun `floating bar drag is back to the pre-0_0_5-2 absolute mapping`() {
        val bar = source(
            "presentation-core/src/main/java/tachiyomi/presentation/core/components/material/" +
                "FloatingNavigationBar.kt",
        )
        // 0.0.5-4：恢复更新前（0.0.5-2 之前）的拖动 —— 高亮按手指的绝对槽位连续跟随。
        bar shouldContain "fun indexAt(x: Float): Int {"
        bar shouldContain "((offset.x - paddingPx) / usable * itemCount - 0.5f)"
        bar shouldContain "((change.position.x - paddingPx) / usable * itemCount - 0.5f)"
        // 0.0.5-2 的相对拖动 + 速度甩动是误读需求引入的回归，必须保持移除。
        bar shouldNotContain "dragAmount / slotPx"
        bar shouldNotContain "FlingVelocity"
        bar shouldNotContain "VelocityTracker"
        val onDragStart = bar.substringAfter("onDragStart = {")
            .substringBefore("onHorizontalDrag = {")
        onDragStart shouldContain "onDragPosition(position.floatValue)"
    }

    @Test
    fun `bottom bar taps use a short slide animation while external tab changes keep the default animation`() {
        val src = source("app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        src shouldContain "var quickTapTarget by remember { mutableIntStateOf(-1) }"
        src shouldContain "if (quickTapTarget == target) {"
        src shouldContain "pagerState.animateScrollToPage(target, animationSpec = bottomBarTapSpec)"
        src shouldContain "pagerState.animateScrollToPage(target)"
        // 0.0.5-4 的瞬切会让切换没有动效；不能再回去。
        src shouldNotContain "scrollToPage"

        val onSelect = src.substringAfter("onSelect = { index ->")
            .substringBefore("onDragPosition = { fraction ->")
        // A tap on another tab is marked as a quick-slide switch before committing the tab…
        onSelect shouldContain "quickTapTarget = index"
        // …and a tap on the already committed tab while the pager is still moving re-targets it
        // with the same short slide instead of jumping.
        onSelect shouldContain "pagerState.animateScrollToPage("
        onSelect shouldContain "animationSpec = bottomBarTapSpec"
        onSelect shouldNotContain "scrollToPage"
    }

    @Test
    fun `a freshly committed tab cannot be treated as reselect by a fast extra tap`() {
        val src = source("app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        src shouldContain "private const val RESELECT_MIN_STABLE_MILLIS = 500L"
        src shouldContain "var tabCommitUptime by remember { mutableLongStateOf(0L) }"
        src shouldContain "tabCommitUptime = SystemClock.elapsedRealtime()"
        val onSelect = src.substringAfter("onSelect = { index ->")
            .substringBefore("onDragPosition = { fraction ->")
        onSelect shouldContain "val tabStable = SystemClock.elapsedRealtime() - tabCommitUptime >="
        onSelect shouldContain "if (atRestOnClickedPage && wasCommitted && tabStable) {"
    }

    @Test
    fun `horizontal page swipes commit after a shorter drag than the default half page`() {
        val src = source("app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        src shouldContain "private const val PAGER_SNAP_POSITIONAL_THRESHOLD = 0.3f"
        src shouldContain "PagerDefaults.flingBehavior("
        src shouldContain "snapPositionalThreshold = PAGER_SNAP_POSITIONAL_THRESHOLD"
        src shouldContain "flingBehavior = pagerFlingBehavior,"
    }

    @Test
    fun `a settled page observed while an animation was interrupted only commits the tab at rest`() {
        val src = source("app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt")
        val collector = src.substringAfter("snapshotFlow { pagerState.settledPage }")
            .substringBefore("// 横向滑动翻页用更低的")
        // Interrupted programmatic animations leave settledPage at the nearest page while the
        // pager is still off a snap position; that must not overwrite the tab the user just tapped.
        collector shouldContain "if (pagerRestingAt(pagerState, page) && !isSelectedSlot(tabNavigator.current, target)) {"
    }
}
