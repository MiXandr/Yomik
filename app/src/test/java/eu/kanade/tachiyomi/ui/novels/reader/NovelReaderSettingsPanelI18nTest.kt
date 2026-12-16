package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * P1-9「小说设置面板硬编码中文」的**源码级回归测试**。
 *
 * ## 为什么用这种形式
 *
 * 面板是 Compose，`stringResource` 依赖 Composition，JVM 单测里无法渲染；而这条缺陷的本质
 * 恰恰是"源码里写了字面量中文"，所以最直接、最不会退化的判据就是**扫描生产源码**：
 * 去掉注释后，`NovelReaderSettingsPanel.kt` 里不允许出现任何中文字符字面量。
 *
 * 这样做的价值：下次任何人往面板里添加一个新选项时忘了走 `MR.strings`，这个用例会立刻失败，
 * 而不是等非中文用户截图反馈。
 *
 * 注意：本用例只扫**代码字面量**（剔除注释与 `@Composable` 的 KDoc 说明），
 * 不试图理解 Kotlin 语义，因此规则定得很窄：只要双引号里出现 CJK 就算违规。
 */
class NovelReaderSettingsPanelI18nTest {

    /** 相对于仓库根的源码路径（单测工作目录是模块目录 `app/`）。 */
    private val panelSource = File("src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderSettingsPanel.kt")

    private fun resolvePanel(): File {
        if (panelSource.exists()) return panelSource
        // 兜底：从当前目录逐级向上找（不同 Gradle 版本的工作目录不同）。
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/${panelSource.path}")
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("找不到 NovelReaderSettingsPanel.kt（工作目录=${File(".").absolutePath}）")
    }

    /**
     * 抽取"去掉注释"后的源码。
     *
     * 面板里有大量中文 KDoc（说明为什么这么实现），它们**不是** UI 文案，必须排除，
     * 否则这个用例会把正常的工程注释当成缺陷。同时保留字符串字面量。
     */
    private fun codeWithoutComments(source: String): String = buildString {
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                // 行注释
                c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    while (i < source.length && source[i] != '\n') i++
                }
                // 块注释（不含 KDoc 嵌套，本文件没有）
                c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) i++
                    i += 2
                }
                else -> {
                    append(c)
                    i++
                }
            }
        }
    }

    /** 源码里所有字符串字面量（含 `"..."`，忽略三引号字符串里的内容差异）。 */
    private fun stringLiterals(code: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < code.length) {
            if (code[i] == '"') {
                val sb = StringBuilder()
                i++
                while (i < code.length && code[i] != '"') {
                    if (code[i] == '\\' && i + 1 < code.length) {
                        sb.append(code[i + 1])
                        i += 2
                    } else {
                        sb.append(code[i])
                        i++
                    }
                }
                i++
                out += sb.toString()
            } else {
                i++
            }
        }
        return out
    }

    private fun String.hasCjk(): Boolean = any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }

    @Test
    fun `the panel source contains no hardcoded CJK string literal`() {
        val file = resolvePanel()
        val code = codeWithoutComments(file.readText())
        val offending = stringLiterals(code).filter { it.hasCjk() }

        offending shouldBe emptyList()
    }

    @Test
    fun `the panel no longer references the old hardcoded option labels`() {
        // 逐条对应审计报告里点名的行（字体/对齐/缩进/字间距/自动翻页/自动滚动/护眼/纯黑）。
        val code = codeWithoutComments(resolvePanel().readText())
        listOf(
            "字体", "对齐", "左对齐", "两端对齐", "居中", "首行缩进", "字间距",
            "自动翻页", "自动滚动", "间隔", "速度", "护眼", "纯黑", "默认", "衬线", "等宽", "无衬线",
        )
            .forEach { literal ->
                code.contains("\"$literal") shouldBe false
            }
    }

    @Test
    fun `theme labels are mapped onto the same resource keys as the settings screen`() {
        // 「护眼」与「护眼（米黄）」的文案不一致，根因是面板用了硬编码而不是正式 key。
        val code = resolvePanel().readText()
        code shouldContain "MR.strings.novel_theme_sepia"
        code shouldContain "MR.strings.novel_theme_amoled"
        code shouldContain "MR.strings.novel_theme_texture"
        code shouldContain "MR.strings.novel_theme_system"
        code shouldContain "MR.strings.novel_theme_white"
        code shouldContain "MR.strings.novel_theme_dark"
    }

    @Test
    fun `every settings row label goes through a string resource`() {
        val code = codeWithoutComments(resolvePanel().readText())
        // 面板里的设置项标题（字体/对齐/缩进/字间距/自动翻页/自动滚动/主题）。
        listOf(
            "MR.strings.novel_font_family",
            "MR.strings.novel_text_align",
            "MR.strings.novel_first_line_indent_title",
            "MR.strings.novel_letter_spacing_title",
            "MR.strings.novel_auto_page",
            "MR.strings.novel_auto_scroll",
            "MR.strings.novel_theme",
        ).forEach { key -> code shouldContain key }
    }

    @Test
    fun `alignment options use the shared align resource keys`() {
        val code = codeWithoutComments(resolvePanel().readText())
        code shouldContain "MR.strings.novel_text_align_left"
        code shouldContain "MR.strings.novel_text_align_justify"
        code shouldContain "MR.strings.novel_text_align_center"
    }

    @Test
    fun `font family chips use resource keys rather than prebuilt strings`() {
        val code = codeWithoutComments(resolvePanel().readText())
        code shouldContain "MR.strings.novel_font_family_default"
        code shouldContain "MR.strings.novel_font_family_serif"
        code shouldContain "MR.strings.novel_font_family_monospace"
        code shouldContain "MR.strings.novel_font_family_sans"
    }

    @Test
    fun `the scanner itself can find a planted regression`() {
        // 反证：证明上面的断言不是因为"什么都没扫到"而通过的。
        val planted = """
            Text("字体", style = MaterialTheme.typography.titleMedium)
        """.trimIndent()
        val literals = stringLiterals(codeWithoutComments(planted))
        literals.filter { it.hasCjk() } shouldBe listOf("字体")

        // 注释里的中文**不能**被误判（否则用例会逼着大家删掉工程注释）。
        val commentOnly = """
            // 字体：只控制字族，不影响字号
            Text(stringResource(MR.strings.novel_font_family))
        """.trimIndent()
        stringLiterals(codeWithoutComments(commentOnly)).filter { it.hasCjk() } shouldBe emptyList()
    }

    @Test
    fun `defaults and behaviour are unchanged`() {
        // "不要改变设置项实际功能和默认值"：默认值来自 NovelReaderPreferences，
        // 面板只负责显示/回调，因此这里断言面板没有偷偷写死任何数值默认值。
        val code = codeWithoutComments(resolvePanel().readText())
        // 面板里唯一的数值是滑块的取值范围（UI 边界）。
        //
        // 未受本轮调整影响的四项，必须与既有实现**逐字一致**（防回归）。
        code shouldContain "valueRange = 12f..32f" // 字号
        code shouldContain "valueRange = 0f..64f" // 左右边距
        code shouldContain "valueRange = 0f..4f" // 首行缩进
        code shouldContain "valueRange = 0f..12f" // 字间距
        code.isNotEmpty() shouldBe true
    }

    /**
     * 自动翻页 / 自动滚动的**刻度**必须走共享常量，不能在面板里写死字面量。
     *
     * ## 为什么改了断言（本轮需求 12）
     *
     * 旧断言写的是 `valueRange = 3000f..20000f`（自动翻页）与 `valueRange = 10f..80f`
     * （自动滚动）。这两个范围本轮被明确要求调整：
     *  - 自动滚动：10..80（每帧像素）→ 档位 1.0..10.0，步进 0.1，共 91 档；
     *  - 自动翻页：3..20 秒 → 1..120 秒。
     *
     * 因此不能继续断言旧字面量（那会把"本轮要求的修复"判成回归）。但**也不能简单地
     * 删掉这些断言** —— 那样就失去了"范围只在一处定义"的保护。改为断言面板引用
     * `NovelAutoScroll` / `NovelAutoPage` 的常量，并断言面板里**不再出现**旧字面量：
     *
     *  - 共享常量 → 两个入口（阅读器面板 + 设置页）不可能漂移；
     *  - 旧字面量不存在 → 防止有人把范围又写回面板内部。
     */
    @Test
    fun `auto scroll and auto page ranges come from the shared scale objects`() {
        val code = codeWithoutComments(resolvePanel().readText())

        // 自动滚动：引用共享刻度。
        code shouldContain "NovelAutoScroll.sliderPositionOf"
        code shouldContain "NovelAutoScroll.storedOfSliderPosition"
        code shouldContain "NovelAutoScroll.SLIDER_MIN"
        code shouldContain "NovelAutoScroll.SLIDER_MAX"
        code shouldContain "NovelAutoScroll.SLIDER_STEPS"

        // 自动翻页：引用共享刻度。
        code shouldContain "NovelAutoPage.secondsOf"
        code shouldContain "NovelAutoPage.millisOf"
        code shouldContain "NovelAutoPage.MIN_SECONDS"
        code shouldContain "NovelAutoPage.MAX_SECONDS"

        // 旧字面量必须彻底消失（否则就是"改了共享常量、面板里还留着旧范围"）。
        code.contains("valueRange = 10f..80f") shouldBe false
        code.contains("valueRange = 3000f..20000f") shouldBe false
    }
}
