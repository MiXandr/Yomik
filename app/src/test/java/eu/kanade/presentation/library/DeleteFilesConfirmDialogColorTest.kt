package eu.kanade.presentation.library

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 锁死删除对话框的**明暗对比关系**与角色映射。
 *
 * ## 当前约定（用户 2026-11-13 定稿）
 *
 * 二级确认（点「删除文件」之后）：
 *  - **删除本地文件 = DARK（深色实底），在左**
 *  - **取消 = LIGHT（浅色实底），在右**
 *
 * 一级选项：
 *  - **移出书架 = DARK（强调）**
 *  - **删除文件 = 描边弱化**
 *
 * 注意历史：这套映射被改过多次（取消深/删除浅 → 反过来），用户也反复强调过
 * "不要再次弄反"。因此测试断言的是**底层的明暗不变式**（DARK 一定比 LIGHT 暗，
 * 且在深色主题下依然成立），而不是某个具体主题槽位 —— 前者不会再被翻转。
 */
class DeleteFilesConfirmDialogColorTest {

    private val schemes: List<Pair<String, ColorScheme>> = listOf(
        "light" to lightColorScheme(),
        "dark" to darkColorScheme(),
    )

    @Test
    fun `DARK role is always darker than LIGHT role in every theme`() {
        schemes.forEach { (name, scheme) ->
            val (darkContainer, _) = actionEmphasisColors(ActionEmphasis.DARK, scheme)
            val (lightContainer, _) = actionEmphasisColors(ActionEmphasis.LIGHT, scheme)
            assertTrue(
                darkContainer.luminance() < lightContainer.luminance(),
                "[$name] DARK(${darkContainer.luminance()}) 必须比 LIGHT" +
                    "(${lightContainer.luminance()}) 更暗",
            )
        }
    }

    @Test
    fun `LIGHT role stays actually light`() {
        schemes.forEach { (name, scheme) ->
            val (lightContainer, _) = actionEmphasisColors(ActionEmphasis.LIGHT, scheme)
            assertTrue(
                lightContainer.luminance() > 0.5f,
                "[$name] LIGHT 角色的底色必须真的是浅色，实际 luminance=${lightContainer.luminance()}",
            )
        }
    }

    @Test
    fun `neither role uses an error-red container`() {
        // 用户明确不要"危险动作=红色实底"的常规做法；两个角色都不得等于 error。
        schemes.forEach { (name, scheme) ->
            ActionEmphasis.entries.forEach { emphasis ->
                val (container, _) = actionEmphasisColors(emphasis, scheme)
                assertTrue(
                    container != scheme.error,
                    "[$name] $emphasis 不得使用 error 危险色",
                )
            }
        }
    }

    @Test
    fun `roles map to the two distinct surfaces`() {
        val scheme = lightColorScheme()
        val dark = actionEmphasisColors(ActionEmphasis.DARK, scheme).first
        val light = actionEmphasisColors(ActionEmphasis.LIGHT, scheme).first
        assertTrue(dark != light, "深/浅两个角色必须产生不同的底色，否则用户无法区分")
        // DARK 必须取自两个候选容器中更暗的那个。注意不能用"固定等于 inverseSurface"断言：
        // M3 的 inverseSurface 在**深色主题下是浅色**，写死槽位会让深浅关系在深色主题下反转
        // （这正是本测试第一次运行抓到的真实缺陷）。
        val candidates = listOf(scheme.inverseSurface, scheme.surfaceContainerLow)
        assertTrue(dark == candidates.minBy { it.luminance() }, "DARK 角色应取更暗的候选容器")
        assertTrue(light == candidates.maxBy { it.luminance() }, "LIGHT 角色应取更亮的候选容器")
    }

    @Test
    fun `order invariant holds even when the theme inverts its surfaces`() {
        // 回归保护：深色主题下 inverseSurface 反而比 surfaceContainerLow 更亮。
        // 若不按明度排序，深浅关系会在此翻转。
        val darkTheme = darkColorScheme()
        assertTrue(
            darkTheme.inverseSurface.luminance() > darkTheme.surfaceContainerLow.luminance(),
            "前提：深色主题下 inverseSurface 反而更亮（这正是写死槽位会翻车的原因）",
        )
        val (darkContainer, _) = actionEmphasisColors(ActionEmphasis.DARK, darkTheme)
        val (lightContainer, _) = actionEmphasisColors(ActionEmphasis.LIGHT, darkTheme)
        assertTrue(
            darkContainer.luminance() < lightContainer.luminance(),
            "深色主题下 DARK(${darkContainer.luminance()}) 仍必须比 LIGHT" +
                "(${lightContainer.luminance()}) 更暗",
        )
    }

    @Test
    fun `emphasis enum keeps luminance-based naming`() {
        // 枚举按"视觉明暗"命名而非语义，避免后来者看到 Delete 就顺手改回红色危险色。
        val names = ActionEmphasis.entries.map { it.name }
        assertTrue("STRONG" !in names, "残留 STRONG：说明配色枚举被改回了语义命名")
        assertTrue(names.containsAll(listOf("DARK", "LIGHT")), "配色角色应为 DARK / LIGHT，实际=$names")
    }
}
