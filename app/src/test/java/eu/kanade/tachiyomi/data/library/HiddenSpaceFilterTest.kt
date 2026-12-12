package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus

/**
 * `HiddenSpaceFilter` 的隔离规则测试。
 *
 * 断言的是需求第五部分的核心不变量：**隐藏空间里的书不进入普通展示/统计，
 * 但它本身的数据（进度等）不受影响**（本类从不修改数据，只过滤列表）。
 */
class HiddenSpaceFilterTest {

    private fun novel(id: Long, title: String = "n$id") = Novel(
        id = id,
        title = title,
        author = null,
        type = NovelType.SINGLE_FILE,
        format = NovelFormat.TXT,
        relativePath = "$title.txt",
        coverPath = null,
        fileSize = 1,
        chapterCount = 1,
        dateAdded = 0,
        dateModified = 0,
        lastReadAt = null,
        currentChapterPath = null,
        currentChapterPosition = 0.0,
        readingProgress = 0.0,
        favorite = false,
        readingStatus = ReadingStatus.UNREAD,
        metadataStatus = MetadataStatus.PENDING,
        lastOpenedAt = null,
        completedAt = null,
        totalReadingTime = 0,
        onShelf = true,
    )

    @Test
    fun `hidden novels are removed from the ordinary list`() {
        val all = listOf(novel(1), novel(2), novel(3))

        val visible = HiddenSpaceFilter.excludingHidden(all, hiddenNovelIds = setOf(2))

        visible.map { it.id } shouldBe listOf(1L, 3L)
    }

    @Test
    fun `empty hidden set keeps everything`() {
        val all = listOf(novel(1), novel(2))

        HiddenSpaceFilter.excludingHidden(all, hiddenNovelIds = emptySet()) shouldBe all
    }

    @Test
    fun `hidden ids that match nothing change nothing`() {
        val all = listOf(novel(1), novel(2))

        HiddenSpaceFilter.excludingHidden(all, hiddenNovelIds = setOf(99)) shouldBe all
    }

    @Test
    fun `filtering preserves order`() {
        val all = listOf(novel(3), novel(1), novel(2))

        val visible = HiddenSpaceFilter.excludingHidden(all, hiddenNovelIds = setOf(1))

        visible.map { it.id } shouldBe listOf(3L, 2L)
    }

    @Test
    fun `novel and comic namespaces never collide`() {
        // 小说 id 1 在小说隐藏空间，漫画 id 1 在普通书架：两者是不同命名空间，
        // 因此漫画侧判断不能用小说集合。
        val hiddenNovels = setOf(1L)
        val hiddenComics = emptySet<Long>()

        HiddenSpaceFilter.isHiddenNovel(1, hiddenNovels) shouldBe true
        HiddenSpaceFilter.isHiddenComic(1, hiddenComics) shouldBe false
    }

    @Test
    fun `empty input stays empty`() {
        HiddenSpaceFilter.excludingHidden(emptyList(), hiddenNovelIds = setOf(1)) shouldBe emptyList()
    }
}
