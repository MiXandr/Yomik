package tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 0.0.5 回归：整本进度只能按已读记录推进，并且只能取历史最高值。
 *
 * 数据模块的 JVM 单测没有 Android SQLite 驱动，无法直接实例化仓库；这里锁定持久化实现
 * 必须使用的纯决策函数/数据库入口，防止以后又在某条保存路径上写回索引换算出的进度。
 */
class NovelReadingProgressPersistenceTest {

    @Test
    fun `reader position saves read-record progress and never overwrites with chapter index math`() {
        val source = sourceFile("data/src/main/java/tachiyomi/data/novel/NovelRepositoryImpl.kt")

        source.contains("NovelProgress.nextOverall(") shouldBe true
        source.contains("readingProgress = nextProgress") shouldBe true
        source.contains("readingProgress = progress") shouldBe false
        source.contains("stored.readingProgress") shouldBe true
        source.contains("chapterIndex") shouldBe true
    }

    @Test
    fun `finishing a chapter advances progress even before the next position save`() {
        val source = sourceFile("data/src/main/java/tachiyomi/data/novel/NovelRepositoryImpl.kt")

        source.contains("advanceReadingProgress(") shouldBe true
        source.contains("readCount.toDouble() / chapters.size.toDouble()") shouldBe true
        source.contains("if (read && chapters.isNotEmpty())") shouldBe true
    }

    @Test
    fun `legacy progress migration only marks read and preserves existing flags`() {
        val sql = sourceFile("data/src/main/sqldelight/tachiyomi/migrations/23.sqm")

        sql.contains("UPDATE novel_chapters", ignoreCase = true) shouldBe true
        sql.contains("SET read = 1", ignoreCase = true) shouldBe true
        sql.contains("WHERE read = 0", ignoreCase = true) shouldBe true
        sql.contains("n.reading_progress", ignoreCase = true) shouldBe true
        // 绝不能因为迁移把任何已读标记清掉或删除历史行。
        sql.contains("SET read = 0", ignoreCase = true) shouldBe false
        sql.contains("DELETE ", ignoreCase = true) shouldBe false
    }

    private fun sourceFile(relativePath: String): String {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("E:/agent_workspace/Yomik", relativePath),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate $relativePath from ${File(".").absolutePath}")
    }
}
