package eu.kanade.presentation.theme

import eu.kanade.presentation.theme.colorscheme.NeutralDarkColorScheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The XML/night resources power Android views and are verified against the Compose foundation. */
class NeutralNightResourcesTest {
    private val android = "{http://schemas.android.com/apk/res/android}"

    private fun root(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res/values-night-v31/themes.xml").exists()) return dir
            dir = dir.parentFile
        }
        error("Yomik source root not found from ${File(".").absolutePath}")
    }

    private fun colors(file: File): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("color")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as org.w3c.dom.Element
            e.getAttribute("name") to
                (
                    e.textContent.trim().uppercase() + (
                        if (e.hasAttribute(
                                "alpha",
                            )
                        ) {
                            "@${e.getAttribute("alpha")}"
                        } else {
                            ""
                        }
                        )
                    )
        }
    }

    private fun hex(c: androidx.compose.ui.graphics.Color): String =
        "#%02X%02X%02X".format(
            (c.red * 255 + 0.5f).toInt(),
            (c.green * 255 + 0.5f).toInt(),
            (c.blue * 255 + 0.5f).toInt(),
        )

    private val originalNightAccents = mapOf(
        "catppuccin" to
            mapOf(
                "primary" to "#CBA6F7", "secondary" to "#CBA6F7", "tertiary" to "#CBA6F7", "onPrimary" to "#11111B",
                "onSecondary" to "#11111B", "onTertiary" to "#11111B", "inversePrimary" to "#8839EF",
                "error" to "#F38BA8", "onError" to "#11111B", "errorContainer" to "#FFFF0558",
                "onErrorContainer" to "#EF9FB4",
            ),
        "tokyonight" to
            mapOf(
                "primary" to "#82AAFF", "secondary" to "#86E1FC", "tertiary" to "#C099FF", "onPrimary" to "#1B1D2B",
                "onSecondary" to "#1B1D2B", "onTertiary" to "#1B1D2B", "inversePrimary" to "#3D5C9E",
                "error" to "#FF757F", "onError" to "#1B1D2B", "errorContainer" to "#C53B53",
                "onErrorContainer" to "#FF8D94",
            ),
        "greenapple" to
            mapOf(
                "primary" to "#7ADB8F", "secondary" to "#7ADB8F", "tertiary" to "#FFB3AC", "onPrimary" to "#003917",
                "onSecondary" to "#003917", "onTertiary" to "#680008", "inversePrimary" to "#006D32",
                "error" to "#FFB4AB", "onError" to "#690005", "errorContainer" to "#93000A",
                "onErrorContainer" to "#FFDAD6",
            ),
        "lavender" to
            mapOf(
                "primary" to "#A177FF", "secondary" to "#A177FF", "tertiary" to "#CDBDFF", "onPrimary" to "#3D0090",
                "onSecondary" to "#FFFFFF", "onTertiary" to "#360096", "inversePrimary" to "#6D41C8",
                "error" to "#FFB4AB", "onError" to "#690005", "errorContainer" to "#93000A",
                "onErrorContainer" to "#FFDAD6",
            ),
        "midnightdusk" to
            mapOf(
                "primary" to "#F02475", "secondary" to "#F02475", "tertiary" to "#55971C", "onPrimary" to "#FFFFFF",
                "onSecondary" to "#16151D", "onTertiary" to "#16151D", "inversePrimary" to "#F02475", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
        "monochrome" to
            mapOf(
                "primary" to "#FFFFFF", "secondary" to "#FFFFFF", "tertiary" to "#777777", "onPrimary" to "#000000",
                "onSecondary" to "#000000", "onTertiary" to "#FFFFFF", "inversePrimary" to "#000000",
                "error" to "#FFFFFF", "onError" to "#000000", "errorContainer" to "#FFFFFF",
                "onErrorContainer" to "#000000",
            ),
        "nord" to
            mapOf(
                "primary" to "#88C0D0", "secondary" to "#81A1C1", "tertiary" to "#5E81AC", "onPrimary" to "#2E3440",
                "onSecondary" to "#2E3440", "onTertiary" to "#000000", "inversePrimary" to "#397E91", "error" to null,
                "onError" to "#2E3440", "errorContainer" to "#BF616A", "onErrorContainer" to "#000000",
            ),
        "strawberry" to
            mapOf(
                "primary" to "#FFB2B8", "secondary" to "#ED4A65", "tertiary" to "#E8C08E", "onPrimary" to "#67001D",
                "onSecondary" to "#201A1A", "onTertiary" to "#201A1A", "inversePrimary" to "#B61F40",
                "error" to "#FFB4AB", "onError" to "#690005", "errorContainer" to "#93000A",
                "onErrorContainer" to "#FFDAD6",
            ),
        "tako" to
            mapOf(
                "primary" to "#F3B375", "secondary" to "#F3B375", "tertiary" to "#66577E", "onPrimary" to "#38294E",
                "onSecondary" to "#38294E", "onTertiary" to "#F3B375", "inversePrimary" to "#84531E", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
        "tealturqoise" to
            mapOf(
                "primary" to "#40E0D0", "secondary" to "#40E0D0", "tertiary" to "#BF1F2F", "onPrimary" to "#000000",
                "onSecondary" to "#000000", "onTertiary" to "#FFFFFF", "inversePrimary" to "#008080", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
        "tidalwave" to
            mapOf(
                "primary" to "#5ed4fc", "secondary" to "#5ed4fc", "tertiary" to "#92f7bc", "onPrimary" to "#003544",
                "onSecondary" to "#003544", "onTertiary" to "#001c3b", "inversePrimary" to "#a12b03", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
        "yinyang" to
            mapOf(
                "primary" to "#FFFFFF", "secondary" to "#FFFFFF", "tertiary" to "#000000", "onPrimary" to "#5A5A5A",
                "onSecondary" to "#5A5A5A", "onTertiary" to "#FFFFFF", "inversePrimary" to "#CECECE", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
        "yotsuba" to
            mapOf(
                "primary" to "#FFB59D", "secondary" to "#FFB59D", "tertiary" to "#D7C68D", "onPrimary" to "#5F1600",
                "onSecondary" to "#5F1600", "onTertiary" to "#3A2F05", "inversePrimary" to "#AE3200", "error" to null,
                "onError" to null, "errorContainer" to null, "onErrorContainer" to null,
            ),
    )

    @Test
    fun `night XML base and named presets mirror neutral roles and retain accents`() {
        val project = root()
        val core = File(project, "presentation-core/src/main/res")
        val light = colors(File(core, "values/colors_tachiyomi.xml"))
        val dark = colors(File(core, "values-night/colors_tachiyomi.xml"))
        val expected = mapOf(
            "primary" to NeutralDarkColorScheme.PrimaryText, "onPrimary" to NeutralDarkColorScheme.Page,
            "primaryContainer" to NeutralDarkColorScheme.Selected,
            "onPrimaryContainer" to NeutralDarkColorScheme.PrimaryText,
            "inversePrimary" to NeutralDarkColorScheme.InversePrimary,
            "secondary" to NeutralDarkColorScheme.NeutralSecondary, "onSecondary" to NeutralDarkColorScheme.Page,
            "secondaryContainer" to NeutralDarkColorScheme.Selected,
            "onSecondaryContainer" to NeutralDarkColorScheme.PrimaryText,
            "tertiary" to NeutralDarkColorScheme.NeutralTertiary, "onTertiary" to NeutralDarkColorScheme.Page,
            "tertiaryContainer" to NeutralDarkColorScheme.Selected,
            "onTertiaryContainer" to NeutralDarkColorScheme.PrimaryText,
            "background" to NeutralDarkColorScheme.Page, "onBackground" to NeutralDarkColorScheme.PrimaryText,
            "surface" to NeutralDarkColorScheme.Page, "onSurface" to NeutralDarkColorScheme.PrimaryText,
            "surfaceVariant" to NeutralDarkColorScheme.Low, "onSurfaceVariant" to NeutralDarkColorScheme.SecondaryText,
            "surfaceTint" to NeutralDarkColorScheme.PrimaryText, "inverseSurface" to NeutralDarkColorScheme.PrimaryText,
            "inverseOnSurface" to NeutralDarkColorScheme.Card,
            "outline" to NeutralDarkColorScheme.Outline, "outlineVariant" to NeutralDarkColorScheme.Divider,
            "surfaceContainerLowest" to NeutralDarkColorScheme.Lowest,
            "surfaceContainerLow" to NeutralDarkColorScheme.Low,
            "surfaceContainer" to NeutralDarkColorScheme.Container,
            "surfaceContainerHigh" to NeutralDarkColorScheme.Card,
            "surfaceContainerHighest" to NeutralDarkColorScheme.Control,
        )
        expected.forEach { (role, color) ->
            val hex = hex(color)
            assertEquals(hex, dark["tachiyomi_$role"], "night XML $role must mirror Compose")
        }
        assertTrue(light.isNotEmpty())
        val themeFiles = File(core, "values-night").listFiles { f ->
            f.name.startsWith("colors_") &&
                f.name != "colors_tachiyomi.xml" &&
                f.name != "colors.xml"
        }!!
        assertEquals(13, themeFiles.size)
        themeFiles.forEach { file ->
            val prefix = file.name.removePrefix("colors_").removeSuffix(".xml")
            val day = colors(File(core, "values/${file.name}"))
            val night = colors(file)
            val p = "${prefix}_"
            assertEquals(day.keys, night.keys, "$prefix must keep its complete palette key set")
            // The night XML palettes have their own accents (intentionally not the light ones).
            // Lock their authored values so the neutral surface refactor does not lose them.
            val xmlPrefix = night.keys.first().substringBefore("_") + "_"
            originalNightAccents.getValue(prefix).forEach { (role, authored) ->
                if (authored != null) {
                    assertEquals(authored.uppercase(), night["$xmlPrefix$role"], "$prefix must retain night $role")
                } else {
                    // These presets omit some roles here and inherit them from their native base style.
                    assertTrue(night["$xmlPrefix$role"] == null, "$prefix unexpectedly defines $role")
                }
            }
            NeutralDarkColorScheme.let { n ->
                listOf(
                    "onPrimaryContainer" to n.PrimaryText, "onSecondaryContainer" to n.PrimaryText,
                    "onTertiaryContainer" to n.PrimaryText,
                    "primaryContainer" to n.Selected, "secondaryContainer" to n.Selected,
                    "tertiaryContainer" to n.Selected,
                    "background" to n.Page, "onBackground" to n.PrimaryText, "surface" to n.Page,
                    "onSurface" to n.PrimaryText,
                    "surfaceVariant" to n.Low, "onSurfaceVariant" to n.SecondaryText, "outline" to n.Outline,
                    "inverseSurface" to n.PrimaryText, "inverseOnSurface" to n.Card, "surfaceContainerLow" to n.Low,
                    "surfaceContainer" to n.Container, "surfaceContainerHigh" to n.Card,
                    "surfaceContainerHighest" to n.Control,
                ).forEach { (role, wanted) ->
                    val actual = night[p + role]
                    // Some presets intentionally omit roles in XML and inherit them from base.
                    // If a role exists in both day/night, it must be the neutral night value.
                    if (actual != null) assertEquals(hex(wanted), actual, "$prefix night $role should be neutral")
                }
            }
        }
    }

    @Test
    fun `night dynamic palette and widget aliases cannot resolve to wallpaper colors`() {
        val project = root()
        val nightTheme = File(project, "app/src/main/res/values-night-v31/themes.xml").readText()
        val lightTheme = File(project, "app/src/main/res/values-v31/themes.xml").readText()
        assertTrue(nightTheme.contains("@color/tachiyomi_primary"))
        assertTrue(!nightTheme.contains("m3_sys_color_dynamic_dark_"), "dynamic night roles leaked")
        assertTrue(!nightTheme.contains("m3_dynamic_dark_"), "dynamic night text leaked")
        assertTrue(nightTheme.contains("@color/m3_dark_default_color_primary_text"))
        assertTrue(nightTheme.contains("@color/m3_dark_hint_foreground"))
        assertTrue(
            lightTheme.contains("@color/tachiyomi_primary"),
            "the day Monet palette uses the neutral app palette",
        )
        assertTrue(!lightTheme.contains("m3_sys_color_dynamic_light_"), "dynamic day roles leaked")
        assertTrue(!lightTheme.contains("m3_dynamic_"), "dynamic day text leaked")
        val widgets = File(project, "presentation-widget/src/main/res/values-night-v31/colors_appwidget.xml").readText()
        assertTrue(!widgets.contains("m3_sys_color_dynamic_dark_"))
        listOf(
            "surface",
            "onSurface",
            "surfaceVariant",
            "onSurfaceVariant",
            "secondaryContainer",
            "onSecondaryContainer",
        ).forEach {
            assertTrue(widgets.contains("@color/tachiyomi_$it"), "night widget alias missing $it")
        }
        // App-owned night overrides keep the original alpha roles while switching the base tint.
        val selectors = File(project, "app/src/main/res/color-night")
        val disabled = selectors.resolve("m3_dark_default_color_primary_text.xml").readText()
        assertTrue(disabled.contains("state_enabled=\"false\"") && disabled.contains("material_emphasis_disabled"))
        assertTrue(disabled.contains("@color/yomik_dark_primary_text"))
        val hint = selectors.resolve("m3_dark_hint_foreground.xml").readText()
        assertTrue(hint.contains("state_pressed=\"true\"") && hint.contains("material_emphasis_high_type"))
        assertTrue(hint.contains("material_emphasis_medium"))
        assertTrue(File(project, "app/src/main/res/color-night/m3_dynamic_dark_hint_foreground.xml").exists().not())
    }
}
