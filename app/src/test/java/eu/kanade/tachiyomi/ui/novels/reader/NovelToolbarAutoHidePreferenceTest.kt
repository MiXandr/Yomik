package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 「滑动自动隐藏工具栏」开关（0.0.2 需求 7 补充）的源码级回归测试。
 *
 * ## 为什么用源码断言而不是 Compose 测试
 *
 * 这条需求的核心约束是三条**结构性**事实：
 *  1. 偏好键独立存在、默认值为 `true`（默认开启）；
 *  2. 关闭时只取消"滑动触发"，**必须保留**延时隐藏；
 *  3. 设置面板的开关走 `MR.strings`（与其它行同一套样式，不引入硬编码文案）。
 *
 * 三者都是"源码里有没有这样写"的问题，JVM 单测直接扫源码最不会退化；
 * Compose 渲染测试既无法在 JVM 里跑，也抓不到"延时隐藏是否还在"这种语义。
 */
class NovelToolbarAutoHidePreferenceTest {

    private fun repoFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("找不到 $relative（工作目录=${File(".").absolutePath}）")
    }

    private val preferencesSource by lazy {
        repoFile("domain/src/main/java/tachiyomi/domain/novel/service/NovelReaderPreferences.kt").readText()
    }

    private val screenSource by lazy {
        repoFile("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderScreen.kt").readText()
    }

    private val panelSource by lazy {
        repoFile("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderSettingsPanel.kt").readText()
    }

    /** Whitespace-insensitive view, so ktlint wrapping the Switch call never breaks these structure checks. */
    private fun compact(source: String): String = source.replace(Regex("\\s+"), " ")

    @Test
    fun `the preference key exists and defaults to enabled`() {
        preferencesSource shouldContain "pref_novel_toolbar_swipe_auto_hide"
        // 默认值必须是 true（需求：默认开启）。断言键名与紧跟其后的默认值同时出现。
        val block = preferencesSource.substringAfter("pref_novel_toolbar_swipe_auto_hide")
        block.substringBefore(")").shouldContain("true")
    }

    @Test
    fun `the swipe auto-hide is gated on the preference but the delay hide is not`() {
        // 滑动触发的那段 effect：条件里必须出现开关（`!toolbarSwipeAutoHide`）。
        // 用"从 collect 之前最近的一个 LaunchedEffect 起点"切片，避免依赖具体行号。
        val swipeBlockStart = screenSource.lastIndexOf(
            "LaunchedEffect(controlsVisible, interactingWithControls, toolbarSwipeAutoHide)",
        )
        (swipeBlockStart >= 0) shouldBe true
        val swipeBlock = screenSource.substring(swipeBlockStart).substringBefore("delay(TOOLBAR_AUTO_HIDE_DELAY_MS)")
        swipeBlock shouldContain "!toolbarSwipeAutoHide"

        // 延时隐藏的那段 effect：key **不得**包含开关，且必须真的执行隐藏。
        // 这一条是需求的关键语义 —— 关闭滑动触发后，延时隐藏必须仍然生效。
        // 计时重置改为 scrollActivity 事件流：key 不能再包含滚动计数的 snapshot 状态
        // （scrollTick 曾被组合期读取，导致工具栏可见时每个滚动 tick 重组整屏）。
        val delayKey = "LaunchedEffect(controlsVisible, interactingWithControls)"
        val delayStart = screenSource.lastIndexOf(delayKey)
        (delayStart >= 0) shouldBe true
        val delayBlock = screenSource.substring(delayStart).substringBefore("// 点击工具栏上的任何按钮")
        delayBlock shouldContain "TOOLBAR_AUTO_HIDE_DELAY_MS"
        delayBlock shouldContain "scrollActivity.first()"
        delayBlock shouldContain "controlsVisible = false"
        delayBlock.contains("toolbarSwipeAutoHide") shouldBe false
        // 组合期不得再读取滚动计数的 snapshot 状态。
        screenSource.contains("var scrollTick by remember") shouldBe false
    }

    @Test
    fun `the settings panel exposes the switch through string resources`() {
        panelSource shouldContain "MR.strings.novel_toolbar_swipe_auto_hide"
        // 0.0.4-5：只保留开关标题与 Switch，不再显示下方的介绍性说明。
        panelSource.contains("novel_toolbar_swipe_auto_hide_summary") shouldBe false
        compact(panelSource) shouldContain "Switch( checked = toolbarSwipeAutoHide"
        panelSource shouldContain "onToolbarSwipeAutoHideChange"
    }

    @Test
    fun `the switch is wired through the reader screen to the view model`() {
        screenSource shouldContain "readerPreferences.toolbarSwipeAutoHide.stateIn"
        screenSource shouldContain "readerPreferences.toolbarSwipeAutoHide.set(enabled)"
        screenSource shouldContain "onToolbarSwipeAutoHideChange = viewModel::setToolbarSwipeAutoHide"
    }
}
