package eu.kanade.tachiyomi.ui.reader.setting

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.i18n.MR

/**
 * 0.0.4-5 阅读模式 / 点按区域精简后的用户可见契约。
 *
 * 旧持久化值的迁移都在纯函数层验证：没有 DEFAULT / CONTINUOUS_VERTICAL 枚举项可再被界面选中，
 * 旧值 0（默认）、5（条漫-页间空隙）与非法值统一落到 WEBTOON（条漫）；点按区域旧默认 0
 * 统一落到「关闭」(5)，默认偏好也是关闭。
 */
class ReadingModeAndTapZoneMigrationTest {

    @Test
    fun `only the four supported reading modes remain`() {
        ReadingMode.entries.map { it.flagValue } shouldContainExactly listOf(1, 2, 3, 4)
        ReadingMode.entries.map { it.name } shouldContainExactly
            listOf("LEFT_TO_RIGHT", "RIGHT_TO_LEFT", "VERTICAL", "WEBTOON")
        ReadingMode.entries.map { it.flagValue } shouldContainExactly
            ReadingMode.entries.map { ReadingMode.fromPreference(it.flagValue).flagValue }
    }

    @Test
    fun `legacy default and removed gapped webtoon both resolve to webtoon`() {
        ReadingMode.fromPreference(null) shouldBe ReadingMode.WEBTOON
        ReadingMode.fromPreference(0) shouldBe ReadingMode.WEBTOON
        ReadingMode.fromPreference(5) shouldBe ReadingMode.WEBTOON
        ReadingMode.fromPreference(99) shouldBe ReadingMode.WEBTOON
        ReadingMode.fromPreference(1) shouldBe ReadingMode.LEFT_TO_RIGHT
        ReadingMode.fromPreference(2) shouldBe ReadingMode.RIGHT_TO_LEFT
        ReadingMode.fromPreference(3) shouldBe ReadingMode.VERTICAL
        ReadingMode.fromPreference(4) shouldBe ReadingMode.WEBTOON
        ReadingMode.isPagerType(0) shouldBe false
        ReadingMode.isPagerType(4) shouldBe false
        ReadingMode.isPagerType(1) shouldBe true
    }

    @Test
    fun `tap zone labels contain only the five requested options in one row order`() {
        ReaderPreferences.TapZoneValues shouldContainExactly listOf(5, 1, 2, 3, 4)
        ReaderPreferences.TapZones.size shouldBe 5
        // 标签顺序：关闭、L 形、Kindle、两侧、左右（与存储值一一对应）。
        ReaderPreferences.TapZones shouldContainExactly listOf(
            MR.strings.disabled_nav,
            MR.strings.l_nav,
            MR.strings.kindlish_nav,
            MR.strings.edge_nav,
            MR.strings.right_and_left_nav,
        )
    }

    @Test
    fun `legacy default and unknown tap zones normalize to disabled`() {
        ReaderPreferences.normalizeTapZone(null) shouldBe 5
        ReaderPreferences.normalizeTapZone(0) shouldBe 5
        ReaderPreferences.normalizeTapZone(-1) shouldBe 5
        ReaderPreferences.normalizeTapZone(6) shouldBe 5
        (1..5).forEach { ReaderPreferences.normalizeTapZone(it) shouldBe it }
    }
}
