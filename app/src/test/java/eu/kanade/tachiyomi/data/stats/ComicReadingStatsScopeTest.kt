package eu.kanade.tachiyomi.data.stats

import tachiyomi.source.local.LocalSource
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 阅读统计来源口径测试。
 *
 * 口径必须只排除电脑漫画（YACReader 远程）来源，绝不能误伤本地漫画或其它在线扩展源 ——
 * 用户需求只要求隔离电脑端数据，顺手收窄其它来源属于超范围行为。
 */
class ComicReadingStatsScopeTest {

    @Test
    fun `pc remote source is excluded`() {
        ComicReadingStatsScope.isExcluded(RemoteMangaSource.ID) shouldBe true
    }

    @Test
    fun `local source is not excluded`() {
        ComicReadingStatsScope.isExcluded(LocalSource.ID) shouldBe false
    }

    @Test
    fun `online extension sources are not excluded`() {
        ComicReadingStatsScope.isExcluded(249_928_342_712L) shouldBe false
    }

    @Test
    fun `unknown source is treated as included to avoid data loss`() {
        // null = 调用方无法提供来源；按「不排除」处理，宁可统计也不要静默丢数据。
        ComicReadingStatsScope.isExcluded(null) shouldBe false
    }

    @Test
    fun `excluded set contains exactly the pc remote source`() {
        ComicReadingStatsScope.EXCLUDED_SOURCE_IDS shouldBe setOf(RemoteMangaSource.ID)
    }
}
