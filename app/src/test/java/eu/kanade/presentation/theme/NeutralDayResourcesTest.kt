package eu.kanade.presentation.theme

import eu.kanade.presentation.theme.colorscheme.NeutralLightColorScheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Day XML, native platform themes and the widget mirror the warm neutral Compose foundation. */
class NeutralDayResourcesTest {
    private fun root(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res/values-v31/themes.xml").exists()) return dir
            dir = dir.parentFile
        }
        error("Yomik source root not found from ${File(".").absolutePath}")
    }

    private fun colors(file: File): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("color")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as org.w3c.dom.Element
            e.getAttribute("name") to e.textContent.trim().replace("#", "").uppercase()
        }
    }

    private fun hex(c: androidx.compose.ui.graphics.Color): String =
        "%02X%02X%02X".format(
            (c.red * 255 + 0.5f).toInt(),
            (c.green * 255 + 0.5f).toInt(),
            (c.blue * 255 + 0.5f).toInt(),
        )

    private val roleColor = mapOf<String, androidx.compose.ui.graphics.Color>(
        "primaryContainer" to NeutralLightColorScheme.Selected,
        "onPrimaryContainer" to NeutralLightColorScheme.PrimaryText,
        "secondaryContainer" to NeutralLightColorScheme.Selected,
        "onSecondaryContainer" to NeutralLightColorScheme.PrimaryText,
        "tertiaryContainer" to NeutralLightColorScheme.Selected,
        "onTertiaryContainer" to NeutralLightColorScheme.PrimaryText,
        "background" to NeutralLightColorScheme.Page,
        "onBackground" to NeutralLightColorScheme.PrimaryText,
        "surface" to NeutralLightColorScheme.Page,
        "onSurface" to NeutralLightColorScheme.PrimaryText,
        "surfaceVariant" to NeutralLightColorScheme.Low,
        "onSurfaceVariant" to NeutralLightColorScheme.SecondaryText,
        "outline" to NeutralLightColorScheme.Outline,
        "outlineVariant" to NeutralLightColorScheme.Divider,
        "inverseSurface" to NeutralLightColorScheme.InverseSurface,
        "inverseOnSurface" to NeutralLightColorScheme.InverseOnSurface,
        "surfaceTint" to NeutralLightColorScheme.PrimaryText,
        "surfaceDim" to NeutralLightColorScheme.SurfaceDim,
        "surfaceBright" to NeutralLightColorScheme.SurfaceBright,
        "surfaceContainerLowest" to NeutralLightColorScheme.Lowest,
        "surfaceContainerLow" to NeutralLightColorScheme.Low,
        "surfaceContainer" to NeutralLightColorScheme.Container,
        "surfaceContainerHigh" to NeutralLightColorScheme.Card,
        "surfaceContainerHighest" to NeutralLightColorScheme.Control,
    )

    @Test
    fun `day XML default and named presets match the neutral role palette`() {
        val core = File(root(), "presentation-core/src/main/res")
        val expectedKeys = mapOf(
            "catppuccin" to 35, "greenapple" to 35, "lavender" to 35, "midnightdusk" to 28, "monochrome" to 35,
            "nord" to 32, "strawberry" to 35, "tachiyomi" to 33, "tako" to 28, "tealturqoise" to 28,
            "tidalwave" to 28, "tokyonight" to 35, "yinyang" to 28, "yotsuba" to 28,
        )
        val files = File(core, "values").listFiles { f ->
            f.name.startsWith("colors_") && f.name != "colors.xml"
        }!!
        assertEquals(expectedKeys.size, files.size, "every light palette must be checked")
        files.forEach { file ->
            val prefix = file.name.removePrefix("colors_").removeSuffix(".xml")
            val day = colors(file)
            val keyPrefix = day.keys.first().substringBefore("_")
            assertEquals(expectedKeys.getValue(prefix), day.size, "$prefix light palette key count changed")
            roleColor.forEach { (role, token) ->
                val actual = day["${keyPrefix}_$role"]
                if (actual != null) assertEquals(hex(token), actual, "$prefix light $role must be neutral")
            }
            val scrimKey = "${keyPrefix}_scrim"
            if (scrimKey in day) {
                assertEquals("000000", day.getValue(scrimKey).takeLast(6), "$prefix scrim must be neutral black")
            }
        }
        val dayDefault = colors(File(core, "values/colors_tachiyomi.xml"))
        listOf(
            "primary" to "242424",
            "onPrimary" to "FFFFFF",
            "secondary" to "64635E",
            "onSecondary" to "FFFFFF",
            "tertiary" to "64635E",
            "onTertiary" to "FFFFFF",
            "inversePrimary" to "C4C1BA",
        ).forEach { (role, value) -> assertEquals(value, dayDefault["tachiyomi_$role"], "default day $role") }
        val nightCatppuccin = colors(File(core, "values-night/colors_catppuccin.xml"))
        assertEquals(
            "000000",
            nightCatppuccin.getValue("catppuccin_scrim").takeLast(6),
            "night Catppuccin scrim must not be navy",
        )
    }

    @Test
    fun `day authored accents and error ink in XML snapshots are retained`() {
        val dayFiles = File(root(), "presentation-core/src/main/res/values")
        // Authored accent/error hex values, before only neutral role aliases were rewritten.
        val authored = mapOf(
            "catppuccin" to
                mapOf(
                    "primary" to "8839EF", "onPrimary" to "DCE0E8", "secondary" to "8839EF", "onSecondary" to "DCE0E8",
                    "tertiary" to "8839EF", "onTertiary" to "DCE0E8", "inversePrimary" to "CBA6F7", "error" to "D20F39",
                    "onError" to "DCE0E8", "errorContainer" to "FF68001C", "onErrorContainer" to "D61C41",
                ),
            "greenapple" to
                mapOf(
                    "primary" to "005927", "onPrimary" to "FFFFFF", "secondary" to "005927", "onSecondary" to "FFFFFF",
                    "tertiary" to "9D0012", "onTertiary" to "FFFFFF", "inversePrimary" to "7ADB8F", "error" to "BA1A1A",
                    "onError" to "FFFFFF", "errorContainer" to "FFDAD6", "onErrorContainer" to "410002",
                ),
            "lavender" to
                mapOf(
                    "primary" to "6D41C8", "onPrimary" to "FFFFFF", "secondary" to "7B46AF", "onSecondary" to "EDE2FF",
                    "tertiary" to "EDE2FF", "onTertiary" to "7B46AF", "inversePrimary" to "A177FF", "error" to "BA1A1A",
                    "onError" to "FFFFFF", "errorContainer" to "FFDAD6", "onErrorContainer" to "410002",
                ),
            "midnightdusk" to
                mapOf(
                    "primary" to "BB0054",
                    "onPrimary" to "FFFFFF",
                    "secondary" to "BB0054",
                    "onSecondary" to "FFFFFF",
                    "tertiary" to "006638",
                    "onTertiary" to "FFFFFF",
                    "inversePrimary" to "FFB1C4",
                ),
            "monochrome" to
                mapOf(
                    "primary" to "000000", "onPrimary" to "FFFFFF", "secondary" to "000000", "onSecondary" to "FFFFFF",
                    "tertiary" to "888888", "onTertiary" to "FFFFFF", "inversePrimary" to "FFFFFF", "error" to "000000",
                    "onError" to "FFFFFF", "errorContainer" to "000000", "onErrorContainer" to "FFFFFF",
                ),
            "nord" to
                mapOf(
                    "primary" to "5E81AC", "onPrimary" to "000000", "secondary" to "81A1C1", "onSecondary" to "2E3440",
                    "tertiary" to "88C0D0", "onTertiary" to "2E3440", "inversePrimary" to "8CA8CD",
                    "onError" to "ECEFF4", "errorContainer" to "BF616A", "onErrorContainer" to "000000",
                ),
            "strawberry" to
                mapOf(
                    "primary" to "A10833", "onPrimary" to "FFFFFF", "secondary" to "A10833", "onSecondary" to "FFFFFF",
                    "tertiary" to "5F441D", "onTertiary" to "FFFFFF", "inversePrimary" to "FFB2B8", "error" to "BA1A1A",
                    "onError" to "FFFFFF", "errorContainer" to "FFDAD6", "onErrorContainer" to "410002",
                ),
            "tako" to
                mapOf(
                    "primary" to "66577E",
                    "onPrimary" to "F3B375",
                    "secondary" to "66577E",
                    "onSecondary" to "F3B375",
                    "tertiary" to "F3B375",
                    "onTertiary" to "574360",
                    "inversePrimary" to "D6BAFF",
                ),
            "tealturqoise" to
                mapOf(
                    "primary" to "008080",
                    "onPrimary" to "FFFFFF",
                    "secondary" to "008080",
                    "onSecondary" to "FFFFFF",
                    "tertiary" to "FF7F7F",
                    "onTertiary" to "000000",
                    "inversePrimary" to "40E0D0",
                ),
            "tidalwave" to
                mapOf(
                    "primary" to "006780",
                    "onPrimary" to "FFFFFF",
                    "secondary" to "006780",
                    "onSecondary" to "FFFFFF",
                    "tertiary" to "92F7BC",
                    "onTertiary" to "001C3B",
                    "inversePrimary" to "FF987F",
                ),
            "tokyonight" to
                mapOf(
                    "primary" to "2E7DE9", "onPrimary" to "FFFFFF", "secondary" to "007197", "onSecondary" to "FFFFFF",
                    "tertiary" to "9854F1", "onTertiary" to "FFFFFF", "inversePrimary" to "7890DD", "error" to "F52A65",
                    "onError" to "FFFFFF", "errorContainer" to "E6B4C7", "onErrorContainer" to "6E132D",
                ),
            "yinyang" to
                mapOf(
                    "primary" to "000000",
                    "onPrimary" to "FFFFFF",
                    "secondary" to "000000",
                    "onSecondary" to "FFFFFF",
                    "tertiary" to "FFFFFF",
                    "onTertiary" to "000000",
                    "inversePrimary" to "A6A6A6",
                ),
            "yotsuba" to
                mapOf(
                    "primary" to "AE3200",
                    "onPrimary" to "FFFFFF",
                    "secondary" to "AE3200",
                    "onSecondary" to "FFFFFF",
                    "tertiary" to "6B5E2F",
                    "onTertiary" to "FFFFFF",
                    "inversePrimary" to "FFB59D",
                ),
        )
        assertEquals(13, authored.size)
        authored.forEach { (prefix, roles) ->
            val day = colors(File(dayFiles, "colors_$prefix.xml"))
            val keyPrefix = day.keys.first().substringBefore("_")
            roles.forEach { (role, value) ->
                assertEquals(value, day["${keyPrefix}_$role"], "$prefix must retain authored day $role")
            }
        }
    }

    @Test
    fun `day native Monet theme, widget and text selectors use neutral roles and original alphas`() {
        val project = root()
        val theme = File(project, "app/src/main/res/values-v31/themes.xml").readText()
        assertTrue(!theme.contains("m3_sys_color_dynamic_light_"), "day dynamic palette leaked")
        assertTrue(!theme.contains("m3_dynamic_"), "day dynamic text leaked")
        listOf("primary", "onPrimary", "primaryContainer", "surface", "surfaceVariant", "inverseSurface", "outline")
            .forEach { assertTrue(theme.contains("@color/tachiyomi_$it"), "day native role missing $it") }
        assertTrue(theme.contains("@color/m3_default_color_primary_text"))
        assertTrue(theme.contains("@color/m3_dark_default_color_primary_text"))
        assertTrue(theme.contains("@color/m3_hint_foreground"))
        assertTrue(theme.contains("@color/m3_highlighted_text"))
        val widget = File(project, "presentation-widget/src/main/res/values-v31/colors_appwidget.xml").readText()
        assertTrue(!widget.contains("m3_sys_color_dynamic_light_"))
        listOf(
            "surface",
            "onSurface",
            "surfaceVariant",
            "onSurfaceVariant",
            "secondaryContainer",
            "onSecondaryContainer",
        )
            .forEach { assertTrue(widget.contains("@color/tachiyomi_$it"), "day widget alias missing $it") }

        val dayDir = File(project, "app/src/main/res/color")
        val nightDir = File(project, "app/src/main/res/color-night")
        val pairFiles = listOf(
            "m3_dark_default_color_primary_text.xml", "m3_dark_default_color_secondary_text.xml",
            "m3_dark_highlighted_text.xml", "m3_dark_hint_foreground.xml", "m3_dark_primary_text_disable_only.xml",
            "m3_default_color_primary_text.xml", "m3_default_color_secondary_text.xml", "m3_highlighted_text.xml",
            "m3_hint_foreground.xml", "m3_primary_text_disable_only.xml",
        )
        pairFiles.forEach { name ->
            val night = File(nightDir, name).readText().replace("\r\n", "\n")
            val day = File(dayDir, name).readText().replace("\r\n", "\n")
            var expected = night
            if (name.startsWith("m3_dark_")) {
                expected = expected
                    .replace("@color/yomik_dark_primary_text", "@color/yomik_day_inverse_primary_text")
                    .replace("@color/yomik_dark_secondary_text", "@color/yomik_day_inverse_secondary_text")
                    .replace("@color/yomik_dark_highlight", "@color/yomik_day_inverse_highlight")
            } else {
                expected = expected
                    .replace("@color/yomik_inverse_primary_text", "@color/yomik_day_primary_text")
                    .replace("@color/yomik_inverse_secondary_text", "@color/yomik_day_secondary_text")
                    .replace("@color/yomik_inverse_highlight", "@color/yomik_day_highlight")
            }
            assertEquals(expected, day, "$name must keep native selector states/alphas")
            assertTrue(!day.contains("@color/yomik_dark_"), "$name day selector must not use night ink")
            assertTrue(!day.contains("m3_dynamic_"), "$name uses app-owned day ink")
        }
        val coreColors = colors(File(project, "presentation-core/src/main/res/values/colors.xml"))
        assertEquals("242424", coreColors.getValue("yomik_day_primary_text"))
        assertEquals("64635E", coreColors.getValue("yomik_day_secondary_text"))
        assertEquals("E2E0DB", coreColors.getValue("yomik_day_divider"))
        assertEquals("E6E6E6", coreColors.getValue("yomik_day_inverse_primary_text"))
        assertEquals("999999", coreColors.getValue("yomik_day_inverse_secondary_text"))
        assertTrue(
            File(
                project,
                "presentation-core/src/main/res/values/colors.xml",
            ).readText().contains("@color/yomik_day_divider"),
        )
        assertEquals("F5F4F0", colors(File(project, "app/src/main/res/values/colors.xml")).getValue("brand_surface"))
        assertEquals(
            "101010",
            colors(File(project, "app/src/main/res/values-night/colors.xml")).getValue("brand_surface"),
        )
    }
}
