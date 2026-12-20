package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 阅读器控制交互的源码级回归测试（2026-12-15）：
 *
 *  1. 工具栏「下一章」从章首进入目标章（即使目标章以前读到过中间）；
 *  2. 显式打开 / 章内 seek 必须作废上一次滚动留下的 `pendingReplayFraction`，
 *     否则重组时旧位置会盖掉本次请求的位置（拖进度条不动、下一章落到一半）；
 *  3. 点击工具栏按钮会重启 3 秒自动隐藏计时，并把程序化跳转造成的 fraction 变化与
 *     「用户滑动」区分开。
 *
 * 这些是 ViewModel/Composable 内部的状态流约束，JVM 单测没有 Android 运行时，
 * 因此沿用本目录 `NovelToolbarAutoHidePreferenceTest` 的做法直接断言源码结构；
 * 运行时行为另在模拟器上实测（见 agent/2026-12-15-READER-CONTROLS.md）。
 */
class NovelReaderControlsBehaviorTest {

    private fun repoFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("找不到 $relative（工作目录=${File(".").absolutePath}）")
    }

    private val screenSource by lazy {
        repoFile("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderScreen.kt").readText()
    }

    private fun blockAfter(marker: String): String {
        val start = screenSource.indexOf(marker)
        (start >= 0) shouldBe true
        return screenSource.substring(start)
    }

    /** Whitespace-insensitive view, so ktlint wrapping call sites never breaks these structure checks. */
    private fun compact(source: String): String = source.replace(Regex("\\s+"), " ")

    @Test
    fun `next chapter opens the target chapter at its start`() {
        val next = blockAfter("fun next() {").substringBefore("\n    }")
        next shouldContain "openChapter(currentIndex.value + 1, fractionOverride = 0f)"
    }

    @Test
    fun `explicit open and seek discard the stale replay fraction`() {
        val open = blockAfter("fun openChapter(").substringBefore("fun seekToOverallProgress(")
        open shouldContain "pendingReplayFraction = null"

        val searchHit = blockAfter("fun openSearchHit(").substringBefore("fun onChapterRequested(")
        searchHit shouldContain "pendingReplayFraction = null"

        val requested = blockAfter("fun onChapterRequested(").substringBefore("fun previous()")
        requested shouldContain "pendingReplayFraction = null"
        // 视图请求邻章（快速翻页/边界翻章）同样要从目标章首（前进）或章尾（后退）开始。
        requested shouldContain "_pendingFraction.value = startFraction"

        val seek = blockAfter("fun seekInChapter(").substringBefore("private var pendingSave")
        seek shouldContain "pendingReplayFraction = null"
    }

    @Test
    fun `toolbar button clicks restart the auto-hide timer`() {
        screenSource shouldContain "val noteToolbarInteraction: () -> Unit = {"
        val note = blockAfter("val noteToolbarInteraction: () -> Unit = {").substringBefore("\n    }")
        // 计时重置必须走事件流（scrollActivity.tryEmit），不能再用 snapshot 状态
        // scrollTick：后者在组合期被当作 LaunchedEffect key 读取，会让每个滚动 tick 重组整屏。
        note shouldContain "scrollActivity.tryEmit(Unit)"
        note shouldContain "scrollAccumulatedPx = 0f"
        note shouldContain "lastScrollFraction = null"

        // 顶部 4 个 IconButton 与底部「上一章 / 下一章」都要经由该回调。
        // 调用点可以是单行内联，也可以被 ktlint 折成多行；比较前统一压缩空白。
        val toolbar = compact(screenSource)
        toolbar shouldContain "IconButton(onClick = { noteToolbarInteraction() onBack() })"
        toolbar shouldContain "noteToolbarInteraction() showToc = true"
        toolbar shouldContain "noteToolbarInteraction() onOpenSearch()"
        toolbar shouldContain "noteToolbarInteraction() showSettings = true"
        toolbar shouldContain "noteToolbarInteraction() onPrevious()"
        toolbar shouldContain "noteToolbarInteraction() onNext()"
        Regex("noteToolbarInteraction\\(\\)").findAll(screenSource).count() shouldBeGreaterThanOrEqual 6
    }
}
