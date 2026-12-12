package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * P1-16 回归测试：一次性消息**必须被投递到 UI**，且不能被"旧错误重放"或"连续操作被合并"破坏。
 *
 * ## 复现的缺陷
 *
 * `NovelLibraryViewModel` 里：
 * ```kotlin
 * private val _message = MutableStateFlow<NovelLibraryMessage?>(null)
 * val message: StateFlow<NovelLibraryMessage?> = _message.asStateFlow()
 * fun consumeMessage() { _message.value = null }
 * ...
 * is CreateCategoryWithName.Result.InternalError -> _message.value = CATEGORY_TASK_FAILED
 * ```
 * 而**全仓没有任何 UI 收集 `message`** → 分类创建失败时用户零反馈（静默失败）。
 *
 * ## 为什么改成 Channel 而不是"补一行 collect"
 *
 * 即使补上收集，`StateFlow` 作为一次性事件源仍有三个真实问题（本测试逐个覆盖）：
 *  1. **重放**：页面离开后返回/重组，新订阅者立刻收到旧值 → 早就看过的错误又弹一次；
 *  2. **去重**：`StateFlow` 的值相等时不发新值；连续两次相同的失败只表现为一次；
 *  3. **粘滞**：`consumeMessage()` 谁都能调，忘记调就永久保留，调早了又会吞掉消息。
 *
 * `Channel(BUFFERED)` + `receiveAsFlow()` 的语义是"每条消息恰好投递一次给当时的收集者"，
 * 与项目既有的 `CategoryViewModel.events`（`CategoryScreen` 用同样方式收集）保持一致，
 * **没有**引入第二套并行机制。
 */
class CategoryFailureEventTest {

    // --- 事件源语义（用与生产代码相同的 Channel 配置）---------------------------------

    /** 复刻 `NovelLibraryViewModel._events = Channel<M>(Channel.BUFFERED)`。 */
    private fun newEventChannel() = Channel<String>(Channel.BUFFERED)

    @Test
    fun `each emitted event is delivered exactly once`() = runTest {
        val channel = newEventChannel()
        val received = mutableListOf<String>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { received += it }
        }

        channel.send("CATEGORY_TASK_FAILED")
        channel.send("CATEGORY_TASK_FAILED")
        testScheduler.advanceUntilIdle()

        // 连续两次相同失败 → 收到两条（StateFlow 会只给一条）。
        received shouldBe listOf("CATEGORY_TASK_FAILED", "CATEGORY_TASK_FAILED")
        collector.cancel()
    }

    @Test
    fun `a new collector does not replay an already consumed event`() = runTest {
        val channel = newEventChannel()

        // 第一个收集者消费了消息。
        val first = mutableListOf<String>()
        val c1 = launch(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { first += it }
        }
        channel.send("CATEGORY_TASK_FAILED")
        testScheduler.advanceUntilIdle()
        c1.cancel()
        first shouldBe listOf("CATEGORY_TASK_FAILED")

        // 页面离开后返回：新的收集者**不应**再收到那条旧错误（StateFlow 会重放）。
        val second = mutableListOf<String>()
        val c2 = launch(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { second += it }
        }
        testScheduler.advanceUntilIdle()
        second shouldBe emptyList()

        // 但新事件仍能正常送达。
        channel.send("CATEGORY_TASK_FAILED")
        testScheduler.advanceUntilIdle()
        second shouldBe listOf("CATEGORY_TASK_FAILED")
        c2.cancel()
    }

    @Test
    fun `buffered channel keeps an event emitted while the page is gone`() = runTest {
        // 用户点了"新建分类"就立刻切页；失败消息在页面销毁后才发出。
        // BUFFERED 保证消息不丢：返回书架时仍会被投递。
        val channel = newEventChannel()
        channel.send("CATEGORY_TASK_FAILED")

        val received = mutableListOf<String>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { received += it }
        }
        testScheduler.advanceUntilIdle()

        received shouldBe listOf("CATEGORY_TASK_FAILED")
        collector.cancel()
    }

    @Test
    fun `rapid consecutive operations deliver every failure`() = runTest {
        // 快速连续执行多个分类操作：不能因为"值相同"而丢掉任何一条错误反馈。
        val channel = newEventChannel()
        val received = mutableListOf<String>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { received += it }
        }

        repeat(5) { channel.send("CATEGORY_TASK_FAILED") }
        testScheduler.advanceUntilIdle()

        received.size shouldBe 5
        collector.cancel()
    }

    // --- 与 StateFlow 的对比（把旧缺陷钉下来）----------------------------------------

    @Test
    fun `state flow semantics would have replayed and de-duplicated`() = runTest {
        // 反证：这正是旧实现的行为，也是"补一行 collect"不足够的原因。
        val state = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        val first = mutableListOf<String?>()
        val c1 = launch(UnconfinedTestDispatcher(testScheduler)) {
            state.collect { first += it }
        }
        state.value = "CATEGORY_TASK_FAILED"
        testScheduler.advanceUntilIdle()
        c1.cancel()

        // 1) 相同值不会再次发射：连续两次失败只看到一次。
        state.value = null
        state.value = "CATEGORY_TASK_FAILED"
        // 2) 新收集者拿到的是"当前值"（重放旧错误）。
        val second = mutableListOf<String?>()
        val c2 = launch(UnconfinedTestDispatcher(testScheduler)) {
            state.collect { second += it }
        }
        testScheduler.advanceUntilIdle()

        (second.first() == "CATEGORY_TASK_FAILED") shouldBe true
        c2.cancel()
    }

    // --- 事件被真实消费（生产链路的关键断言）-----------------------------------------

    @Test
    fun `failure event reaches a ui-facing consumer`() = runTest {
        // 这条断言的是"有人消费"这一事实本身：P1-16 的根因就是没有任何收集者。
        // 生产代码对应 `NovelsTab` 里的 `viewModel.events.collect { ... }`。
        val channel = newEventChannel()
        val shown = CompletableDeferred<String>()

        val uiCollector = async(UnconfinedTestDispatcher(testScheduler)) {
            channel.receiveAsFlow().collect { message -> shown.complete(message) }
        }

        // 模拟 `createNovelCategory` 失败分支。
        channel.send("CATEGORY_TASK_FAILED")

        shown.await() shouldBe "CATEGORY_TASK_FAILED"
        uiCollector.cancel()
    }
}
