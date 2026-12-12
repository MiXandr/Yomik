package tachiyomi.domain.novel.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.novel.service.NovelTypography.V3_LINE_SPACING_DEFAULT
import tachiyomi.domain.novel.service.NovelTypography.V3_PARAGRAPH_SPACING_DEFAULT

/**
 * 迁移矩阵（v4 刻度）。
 *
 * 迁移最容易出错的地方不是公式，而是**读原始存储类型**：老版本把行距存成 `Float`，
 * 新类型是 `Int`；`getInt()` 碰到 Float 会抛 `ClassCastException`，而
 * `AndroidPreference.get()` 捕获后会**把该键删掉并返回默认值** —— 用户设置就静默丢了。
 * 所以这里的用例多数是"读得出来 + 方向不变 + 不越界"。
 */
class NovelTypographyMigrationTest {

    private fun prefs(vararg entries: Pair<String, Any>): NovelReaderPreferences =
        NovelReaderPreferences(seeded(*entries))

    /** 构造一个带初始值的 store（InMemoryPreferenceStore 在构造时快照，之后 set 不回写）。 */
    private fun seeded(vararg entries: Pair<String, Any>): InMemoryPreferenceStore =
        InMemoryPreferenceStore(
            entries.map { (k, v) ->
                @Suppress("UNCHECKED_CAST")
                when (v) {
                    is Int -> InMemoryPreferenceStore.InMemoryPreference(k, v, v)
                    is Float -> InMemoryPreferenceStore.InMemoryPreference(k, v, v)
                    else -> error("unsupported seed $v")
                }
            }.asSequence(),
        )

    @Test
    fun `a brand new install lands exactly on the user baseline and its middle`() {
        // 键全都不存在 = 全新安装 → 必须是「1.0 / 1.0」，且滑块停在**最左端**（1 即最小值）。
        val prefs = prefs()

        prefs.migrateTypographyIfNeeded()

        assertEquals(NovelTypography.STORED_DEFAULT, prefs.lineHeight.get())
        assertEquals(NovelTypography.STORED_DEFAULT, prefs.paragraphSpacing.get())
        assertEquals(1.0f, NovelTypography.logicalOf(prefs.lineHeight.get()), 1e-6f)
        assertEquals(0f, NovelTypography.lineSpacingToSliderPosition(prefs.lineHeight.get()), 1e-6f)
        assertEquals(0f, NovelTypography.paragraphSpacingToSliderPosition(prefs.paragraphSpacing.get()), 1e-6f)
    }

    @Test
    fun `legacy float line height is read without being deleted`() {
        // 关键回归：旧版本把行距存成 Float。若迁移路径用 getInt() 直接读，会抛
        // ClassCastException 并被 AndroidPreference.get() 删键 → 这里必须能正常读到值。
        val store = seeded(
            "pref_novel_typography_version" to 0,
            "pref_novel_line_height" to 1.5f,
            "pref_novel_paragraph_spacing_lines" to 19,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        // 旧默认 1.5 → 新基准 1.0；旧默认 19 → 新基准 1.0。
        assertEquals(NovelTypography.STORED_DEFAULT, prefs.lineHeight.get())
        assertEquals(NovelTypography.STORED_DEFAULT, prefs.paragraphSpacing.get())
        // 键仍在（没有被 ClassCastException 删掉）。
        assertTrue(prefs.lineHeight.isSet())
        assertTrue(prefs.paragraphSpacing.isSet())
    }

    @Test
    fun `v2 float multiplier migrates onto the logical scale`() {
        // v2 行距 1.30（比 v2 基准 1.00 松）→ 基准以上，且不越界。
        val store = seeded(
            "pref_novel_typography_version" to 2,
            "pref_novel_line_height" to 1.30f,
            "pref_novel_paragraph_spacing_lines" to 7,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertTrue(prefs.lineHeight.get() > NovelTypography.STORED_DEFAULT, "v2 1.30 应迁到基准以上")
        assertTrue(prefs.lineHeight.get() <= NovelTypography.STORED_MAX)
        assertTrue(prefs.paragraphSpacing.get() > NovelTypography.STORED_DEFAULT, "v2 段距 7 应迁到基准以上")
        assertTrue(prefs.paragraphSpacing.get() <= NovelTypography.STORED_MAX)
    }

    @Test
    fun `v2 natural multiplier lands at or above the v4 baseline`() {
        // v2 的 1.00× 是自然行框，比新基准（安全下限 0.86×）更松，因此不低于基准。
        val store = seeded(
            "pref_novel_typography_version" to 2,
            "pref_novel_line_height" to 1.00f,
            "pref_novel_paragraph_spacing_lines" to NovelTypography.V2_PARAGRAPH_SPACING_DEFAULT,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertTrue(prefs.lineHeight.get() >= NovelTypography.STORED_DEFAULT)
        assertTrue(prefs.paragraphSpacing.get() in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
    }

    @Test
    fun `the old 75 and 60 settings map exactly onto the v4 baseline`() {
        // 用户指定的基准 = 旧「行距 75 / 段落间距 60」。
        val store = seeded(
            "pref_novel_typography_version" to 3,
            "pref_novel_line_height" to NovelTypography.V3_LINE_SPACING_MIN,
            "pref_novel_paragraph_spacing_lines" to NovelTypography.V3_PARAGRAPH_SPACING_MAX,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertEquals(NovelTypography.STORED_DEFAULT, prefs.lineHeight.get())
        assertEquals(NovelTypography.STORED_DEFAULT, prefs.paragraphSpacing.get())
    }

    @Test
    fun `v3 settings never migrate below the baseline`() {
        // 新刻度 1 就是最小值：迁移结果必须 >= 10，不能出现负数或 0。
        val tight = prefs(
            "pref_novel_typography_version" to 3,
            "pref_novel_line_height" to 80,
            "pref_novel_paragraph_spacing_lines" to 10,
        ).also { it.migrateTypographyIfNeeded() }
        assertTrue(tight.lineHeight.get() >= NovelTypography.STORED_MIN)
        assertTrue(tight.paragraphSpacing.get() >= NovelTypography.STORED_MIN)

        val loose = prefs(
            "pref_novel_typography_version" to 3,
            "pref_novel_line_height" to 120,
            "pref_novel_paragraph_spacing_lines" to 55,
        ).also { it.migrateTypographyIfNeeded() }
        assertTrue(loose.lineHeight.get() >= tight.lineHeight.get())
        assertTrue(loose.lineHeight.get() in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
    }

    @Test
    fun `the v3 value that used to overlap glyphs is no longer reachable as a tight setting`() {
        // 旧刻度 75 = 0.75× 行框，本轮实测会让相邻行字形互相覆盖 4px。
        // 迁移后它仍应是一个合法的"紧"值，但实际生效的倍数不会低于安全下限。
        val prefs = prefs(
            "pref_novel_typography_version" to 3,
            "pref_novel_line_height" to NovelTypography.V3_LINE_SPACING_MIN,
        ).also { it.migrateTypographyIfNeeded() }

        val stored = prefs.lineHeight.get()
        assertTrue(stored in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
        val mult = NovelTypography.lineSpacingMultiplierOf(stored)
        assertTrue(mult >= NovelTypography.LINE_MULT_AT_LOGICAL_MIN, "迁移后的倍数 $mult 低于安全下限")
        assertTrue(
            mult >= NovelTypography.minSafeLineSpacingMultiplier(80f, 64f) - 0.001f,
            "迁移结果必须在实测安全下限之上，实得 $mult",
        )
    }

    @Test
    fun `a deliberately loose legacy line spacing stays loose after migration`() {
        val store = seeded(
            "pref_novel_typography_version" to 0,
            "pref_novel_line_height" to 2.2f,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertTrue(
            prefs.lineHeight.get() > NovelTypography.STORED_DEFAULT,
            "宽松行距偏好被迁移成了 ${prefs.lineHeight.get()}",
        )
    }

    @Test
    fun `a deliberately tight legacy setting stays tight after migration`() {
        val store = seeded(
            "pref_novel_typography_version" to 0,
            "pref_novel_line_height" to NovelTypography.LEGACY_LINE_SPACING_MIN,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        // 基准已是安全下限：比它更紧的旧偏好**不会**被迁到基准以下（否则会缺字）。
        assertTrue(
            prefs.lineHeight.get() >= NovelTypography.STORED_MIN,
            "紧凑行距偏好落到了范围外：${prefs.lineHeight.get()}",
        )
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            prefs.lineHeight.get(),
            "比安全下限更紧的旧偏好应停在基准",
        )
    }

    @Test
    fun `migration is idempotent and never re-runs on later launches`() {
        val prefs = prefs()
        prefs.migrateTypographyIfNeeded()

        // 用户迁移后自己调到 +2.0（存储 20），第二次启动不能被再换算一次。
        prefs.lineHeight.set(20)
        prefs.migrateTypographyIfNeeded()

        assertEquals(20, prefs.lineHeight.get(), "第二次启动把用户的新值又迁移了一遍")
    }

    @Test
    fun `migration never produces an out-of-range value`() {
        for (legacyLine in listOf(0.1f, 1.0f, 1.5f, 2.5f, 9f)) {
            for (legacyPara in listOf(-3, 0, 19, 30, 999)) {
                val store = seeded(
                    "pref_novel_typography_version" to 0,
                    "pref_novel_line_height" to legacyLine,
                    "pref_novel_paragraph_spacing_lines" to legacyPara,
                )
                val prefs = NovelReaderPreferences(store)
                prefs.migrateTypographyIfNeeded()

                val line = prefs.lineHeight.get()
                val para = prefs.paragraphSpacing.get()
                assertTrue(
                    line in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX,
                    "旧行距 $legacyLine 迁移后越界：$line",
                )
                assertTrue(
                    para in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX,
                    "旧段距 $legacyPara 迁移后越界：$para",
                )
            }
        }
    }

    @Test
    fun `v3 range never produces an out-of-range value`() {
        for (v3Line in NovelTypography.V3_LINE_SPACING_MIN..NovelTypography.V3_LINE_SPACING_MAX) {
            for (v3Para in NovelTypography.V3_PARAGRAPH_SPACING_MIN..NovelTypography.V3_PARAGRAPH_SPACING_MAX step 7) {
                val prefs = prefs(
                    "pref_novel_typography_version" to 3,
                    "pref_novel_line_height" to v3Line,
                    "pref_novel_paragraph_spacing_lines" to v3Para,
                )
                prefs.migrateTypographyIfNeeded()
                assertTrue(prefs.lineHeight.get() in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
                assertTrue(prefs.paragraphSpacing.get() in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
            }
        }
    }

    @Test
    fun `already migrated install is left completely untouched`() {
        val store = seeded(
            "pref_novel_typography_version" to NovelTypography.TYPOGRAPHY_VERSION,
            "pref_novel_line_height" to 20,
            "pref_novel_paragraph_spacing_lines" to -12,
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertEquals(20, prefs.lineHeight.get())
        assertEquals(-12, prefs.paragraphSpacing.get())
    }

    @Test
    fun `version present but keys missing still lands on the baseline`() {
        // 手工清理 prefs / 部分恢复备份：版本号在、两个键不在。
        for (staleVersion in listOf(0, 2, 3)) {
            val store = seeded("pref_novel_typography_version" to staleVersion)
            val prefs = NovelReaderPreferences(store)

            prefs.migrateTypographyIfNeeded()

            assertEquals(
                NovelTypography.STORED_DEFAULT,
                prefs.lineHeight.get(),
                "version=$staleVersion + 键缺失时行距应为基准值",
            )
            assertEquals(
                NovelTypography.STORED_DEFAULT,
                prefs.paragraphSpacing.get(),
                "version=$staleVersion + 键缺失时段距应为基准值",
            )
        }
    }

    @Test
    fun `one key present one missing migrates only the stored one`() {
        val store = seeded(
            "pref_novel_typography_version" to 2,
            "pref_novel_line_height" to 1.20f,
            // 段距键缺失
        )
        val prefs = NovelReaderPreferences(store)

        prefs.migrateTypographyIfNeeded()

        assertTrue(prefs.lineHeight.get() > NovelTypography.STORED_DEFAULT)
        assertEquals(NovelTypography.STORED_DEFAULT, prefs.paragraphSpacing.get())
    }

    @Test
    fun `the baseline is the minimum of the scale by design`() {
        // 用户明确要求：1 就是最小值（也就是基准），不存在更紧的档位。
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.STORED_DEFAULT)
        assertTrue(NovelTypography.STORED_DEFAULT < NovelTypography.STORED_MAX)
        // 两个参数上限一致（4.0）；保留独立常量只是为了将来能单独调整。
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.PARA_STORED_MAX)
    }

    @Test
    fun `stored values are clamped before they reach the layout`() {
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.clampStored(-999))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.clampStored(999))
    }
}
