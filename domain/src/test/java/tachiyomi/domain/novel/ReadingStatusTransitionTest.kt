package tachiyomi.domain.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.model.ReadingStatusTransition

/**
 * P1-2 回归测试：已读完的书**不能**因为重新打开/保存阅读位置而丢失完成时间或回退状态。
 *
 * 复现的历史缺陷（`NovelRepositoryImpl.updateReaderPosition`）：
 * ```
 * updateReadingState(readingStatus = status.name)              // 阅读器推导值无条件写入
 * updateCompletedAt(if (status == COMPLETED) now else null)    // 非完成即清空
 * ```
 * 阅读器只能从"停在哪一章/章内进度"推导状态，所以一本读完的书只要被重新打开、往下翻几页
 * 再退出，推导值就是 `READING` → 状态回退 **且** `completed_at` 被写成 NULL。
 *
 * 这里断言两件事：
 *  1. [ReadingStatusTransition]（生产代码）的单调推进规则；
 *  2. 把该规则按 `updateReaderPosition` / `setReadingStatus` 的实际写法套到一份内存状态上，
 *     跑完整序列：**读完 → 关闭 → 重开 → 读一段 → 退出 → 再打开**，
 *     完成时间与状态都必须保持正确。
 *
 * 说明：`data` 模块的既有单测（`DatabaseHealthTest`、`DatabaseMigrationsTest`）同样是
 * "断言纯决策函数 + 复刻调用点写法"的风格；这里沿用，因为 JVM 侧没有 sqldelight 的
 * JDBC driver（见本轮报告"测试局限"一节）。
 */
class ReadingStatusTransitionTest {

    // --- 单调推进规则 -----------------------------------------------------------------

    @Test
    fun `completed is never demoted by a position save`() {
        ReadingStatusTransition.next(ReadingStatus.COMPLETED, ReadingStatus.READING) shouldBe
            ReadingStatus.COMPLETED
    }

    @Test
    fun `reading advances to completed`() {
        ReadingStatusTransition.next(ReadingStatus.READING, ReadingStatus.COMPLETED) shouldBe
            ReadingStatus.COMPLETED
    }

    @Test
    fun `unread advances to reading and to completed`() {
        ReadingStatusTransition.next(ReadingStatus.UNREAD, ReadingStatus.READING) shouldBe
            ReadingStatus.READING
        ReadingStatusTransition.next(ReadingStatus.UNREAD, ReadingStatus.COMPLETED) shouldBe
            ReadingStatus.COMPLETED
    }

    @Test
    fun `identical statuses stay put`() {
        ReadingStatusTransition.next(ReadingStatus.READING, ReadingStatus.READING) shouldBe
            ReadingStatus.READING
        ReadingStatusTransition.next(ReadingStatus.COMPLETED, ReadingStatus.COMPLETED) shouldBe
            ReadingStatus.COMPLETED
    }

    @Test
    fun `explicit unread request is honoured so reset still works`() {
        // 重置进度必须能把书改回未读，这是用户显式操作，不属于"位置保存的回退"。
        ReadingStatusTransition.next(ReadingStatus.COMPLETED, ReadingStatus.UNREAD) shouldBe
            ReadingStatus.UNREAD
        ReadingStatusTransition.next(ReadingStatus.READING, ReadingStatus.UNREAD) shouldBe
            ReadingStatus.UNREAD
    }

    @Test
    fun `missing row falls back to the requested status`() {
        ReadingStatusTransition.next(null, ReadingStatus.READING) shouldBe ReadingStatus.READING
        ReadingStatusTransition.next(null, ReadingStatus.COMPLETED) shouldBe ReadingStatus.COMPLETED
    }

    // --- 完成时间的写入时机 -----------------------------------------------------------

    @Test
    fun `completion time is stamped only on the first crossing`() {
        ReadingStatusTransition.crossesIntoCompleted(ReadingStatus.UNREAD, ReadingStatus.COMPLETED) shouldBe true
        ReadingStatusTransition.crossesIntoCompleted(ReadingStatus.READING, ReadingStatus.COMPLETED) shouldBe true
        // 已完成的书再次请求完成：保留原始时间，不刷新。
        ReadingStatusTransition.crossesIntoCompleted(ReadingStatus.COMPLETED, ReadingStatus.COMPLETED) shouldBe false
        ReadingStatusTransition.crossesIntoCompleted(ReadingStatus.COMPLETED, ReadingStatus.READING) shouldBe false
        ReadingStatusTransition.crossesIntoCompleted(null, ReadingStatus.COMPLETED) shouldBe true
    }

    // --- 完整用户序列 -----------------------------------------------------------------

    /**
     * 复刻 `NovelRepositoryImpl.updateReaderPosition` 的落库语义：
     * 先按 [ReadingStatusTransition] 解析出最终状态，再"仅在首次完成时"写完成时间。
     */
    private class FakeNovelStore(status: ReadingStatus = ReadingStatus.UNREAD, completedAt: Long? = null) {
        var status: ReadingStatus = status
            private set
        var completedAt: Long? = completedAt
            private set

        /** 阅读位置保存（读者路径）。 */
        fun saveReaderPosition(requested: ReadingStatus, now: Long) {
            val resolved = ReadingStatusTransition.next(this.status, requested)
            if (ReadingStatusTransition.crossesIntoCompleted(this.status, resolved)) {
                completedAt = now
            }
            status = resolved
        }

        /** 显式"标记完成 / 标记未完成"（设置页或详情页按钮）。 */
        fun setStatus(requested: ReadingStatus, now: Long) {
            when {
                requested != ReadingStatus.COMPLETED -> completedAt = null
                ReadingStatusTransition.crossesIntoCompleted(status, requested) -> completedAt = now
            }
            status = requested
        }

        /** 重置进度（显式操作，等价于 `resetReadingProgress`）。 */
        fun resetProgress() {
            status = ReadingStatus.UNREAD
            completedAt = null
        }
    }

    @Test
    fun `finishing a book then reopening it keeps status and completion time`() {
        val store = FakeNovelStore()
        val shared = 1_000_000L

        // 1. 读到末章末尾 → 阅读器推导 COMPLETED → 完成时间写入。
        store.saveReaderPosition(ReadingStatus.READING, now = shared - 5_000)
        store.saveReaderPosition(ReadingStatus.COMPLETED, now = shared)
        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe shared

        // 2. 关闭再重开，只翻几页就退出：阅读器推导 READING。
        store.saveReaderPosition(ReadingStatus.READING, now = shared + 10_000)
        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe shared

        // 3. 再打开一次，仍然停在中间。
        store.saveReaderPosition(ReadingStatus.READING, now = shared + 20_000)
        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe shared

        // 4. 再次读到末尾：状态不变，完成时间不被刷新。
        store.saveReaderPosition(ReadingStatus.COMPLETED, now = shared + 30_000)
        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe shared
    }

    @Test
    fun `user can still explicitly mark a finished book as unfinished`() {
        val store = FakeNovelStore(status = ReadingStatus.COMPLETED, completedAt = 42L)

        store.setStatus(ReadingStatus.READING, now = 100L)

        store.status shouldBe ReadingStatus.READING
        store.completedAt shouldBe null
    }

    @Test
    fun `explicitly marking completed twice keeps the first completion time`() {
        val store = FakeNovelStore()

        store.setStatus(ReadingStatus.COMPLETED, now = 42L)
        store.setStatus(ReadingStatus.COMPLETED, now = 99L)

        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe 42L
    }

    @Test
    fun `reset progress returns the book to unread without a completion time`() {
        val store = FakeNovelStore(status = ReadingStatus.COMPLETED, completedAt = 42L)

        store.resetProgress()

        store.status shouldBe ReadingStatus.UNREAD
        store.completedAt shouldBe null

        // 重置后重新开始读，进度推进规则照常生效。
        store.saveReaderPosition(ReadingStatus.READING, now = 100L)
        store.status shouldBe ReadingStatus.READING
        store.completedAt shouldBe null
    }

    @Test
    fun `legacy row already completed but with null completion time is not regressed`() {
        // 兼容旧库：历史缺陷已经把某些书的 completed_at 清成 NULL，而状态仍是 COMPLETED
        // （或反之）。仅凭位置保存不得擅自补写或清掉任何东西 —— 保持原样即可。
        val store = FakeNovelStore(status = ReadingStatus.COMPLETED, completedAt = null)

        store.saveReaderPosition(ReadingStatus.READING, now = 100L)

        store.status shouldBe ReadingStatus.COMPLETED
        store.completedAt shouldBe null
    }
}
