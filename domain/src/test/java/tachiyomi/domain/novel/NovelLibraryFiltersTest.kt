package tachiyomi.domain.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.novel.model.NovelLibraryFilter
import tachiyomi.domain.novel.model.NovelLibraryFilters

/** 小说书库与漫画书库共用同一套三态筛选语义（不过滤 / 只保留 / 排除）。 */
class NovelLibraryFiltersTest {

    @Test
    fun `no filter is active by default`() {
        NovelLibraryFilters.NONE.isActive shouldBe false
        NovelLibraryFilter.entries.forEach {
            NovelLibraryFilters.NONE.stateOf(it) shouldBe TriState.DISABLED
        }
    }

    @Test
    fun `each novel filter dimension is independent and maps to its own state`() {
        val filters = NovelLibraryFilters(
            favorites = TriState.ENABLED_IS,
            unread = TriState.ENABLED_NOT,
            reading = TriState.DISABLED,
            completed = TriState.ENABLED_IS,
        )
        filters.isActive shouldBe true
        filters.stateOf(NovelLibraryFilter.FAVORITES) shouldBe TriState.ENABLED_IS
        filters.stateOf(NovelLibraryFilter.UNREAD) shouldBe TriState.ENABLED_NOT
        filters.stateOf(NovelLibraryFilter.READING) shouldBe TriState.DISABLED
        filters.stateOf(NovelLibraryFilter.COMPLETED) shouldBe TriState.ENABLED_IS
    }
}
