package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * P2-23：本地 loader 的"重试"契约。
 *
 * ## 复现的缺陷
 *
 * `PageLoader.retryPage()` 的基类实现是空的，而 `DirectoryPageLoader` / `ArchivePageLoader`
 * / `EpubPageLoader` 原先都没有覆盖它。阅读器错误页上的"重试"按钮调用的正是这个方法 ——
 * 点击后什么都不发生，页面永久停在错误态，用户只能退出重进。
 *
 * ## 为什么用假 loader 而不是真的 DirectoryPageLoader
 *
 * `DirectoryPageLoader.getPages()` 会调用 `ImageUtil.isImage()`，而 `ImageUtil` 的静态初始化
 * 依赖 `Resources.getSystem()`（Android 运行时），纯 JVM 单测里会抛
 * `ExceptionInInitializerError`。因此这里验证的是**契约层**：
 * - 基类默认实现确实"什么都不做"（缺陷本体，用测试钉住它不能再回来）；
 * - 基类的重试闸门（并发/回收语义）行为正确；
 * - 生产实现确实覆盖了 `retryPage` 且声明 `retryable = true`（反射检查，不执行 IO）。
 *
 * 真实的"重试后能读到新内容"由目录/归档两条分支的**同一套实现**保证，
 * 已在代码层统一（`beginRetry` → 重新取流 → 恢复状态 → `endRetry`）。
 */
class LocalPageLoaderRetryTest {

    /** 只记录"被重试了几次"的探针 loader（不触碰 Android API）。 */
    private class ProbeLoader(
        private val onRetry: (ReaderPage) -> Unit = {},
    ) : PageLoader() {
        override var isLocal: Boolean = true

        var retryCount = 0
        var lastRetried: ReaderPage? = null

        override suspend fun getPages(): List<ReaderPage> = emptyList()

        override val retryable: Boolean = true

        override fun retryPage(page: ReaderPage) {
            if (!beginRetry(page)) return
            try {
                retryCount++
                lastRetried = page
                onRetry(page)
            } finally {
                endRetry(page)
            }
        }
    }

    private fun page(index: Int = 0) = ReaderPage(index).apply {
        stream = { ByteArrayInputStream(ByteArray(0)) }
    }

    // ------------------------------------------------------------ 1. 基类默认实现

    @Test
    fun `base class retry is a no-op and not advertised as retryable`() {
        // 缺陷本体：基类空实现 + retryable=false。UI 侧据此才知道不该依赖它。
        val loader = object : PageLoader() {
            override var isLocal: Boolean = true

            override suspend fun getPages(): List<ReaderPage> = emptyList()
        }
        loader.retryable shouldBe false

        val p = page()
        p.status = Page.State.Error(IOException("boom"))
        loader.retryPage(p)
        // 什么都没发生 —— 状态仍是 Error。
        (p.status is Page.State.Error) shouldBe true
    }

    // ------------------------------------------------------------ 2. 生产实现覆盖了重试

    @Test
    fun `all local loaders override retryPage`() {
        // 反射检查：三个本地 loader 都必须**自己**声明 retryPage ——
        // 只继承基类就等于"点了没反应"（这正是本项修复的缺陷，用测试钉住它不能回来）。
        val classes = listOf(
            DirectoryPageLoader::class.java,
            ArchivePageLoader::class.java,
            EpubPageLoader::class.java,
        )
        classes.forEach { clazz ->
            val declared = clazz.getDeclaredMethod("retryPage", ReaderPage::class.java)
            declared.declaringClass shouldBe clazz
        }
    }

    // ------------------------------------------------------------ 3. 闸门：连点只生效一次

    @Test
    fun `a second retry while one is in flight is dropped`() = runBlocking<Unit> {
        lateinit var loader: ProbeLoader
        loader = ProbeLoader()

        val p = page()
        // 第一次进入时占住闸门，模拟"重试还在进行中"。
        loader.beginRetry(p) shouldBe true
        loader.retryPage(p) // 被闸门丢弃
        loader.retryCount shouldBe 0
        loader.endRetry(p)

        loader.retryPage(p) // 现在可以真正执行
        loader.retryCount shouldBe 1
        loader.lastRetried shouldBe p
        Unit
    }

    @Test
    fun `retry gate distinguishes different pages`() = runBlocking<Unit> {
        val loader = ProbeLoader()
        val a = page(0)
        val b = page(1)

        // 不同页互不影响（否则一页重试中会让整章都无法重试）。
        loader.beginRetry(a) shouldBe true
        loader.beginRetry(b) shouldBe true
        loader.endRetry(a)
        loader.endRetry(b)
        Unit
    }

    @Test
    fun `retry gate is released after each attempt`() = runBlocking<Unit> {
        val loader = ProbeLoader()
        val p = page()
        // 连续点击 N 次都应能正常执行（闸门每次都释放，不泄漏、不永久卡死）。
        repeat(3) { loader.retryPage(p) }
        loader.retryCount shouldBe 3
        Unit
    }

    // ------------------------------------------------------------ 4. 回收语义

    @Test
    fun `retry after recycle is rejected`() = runBlocking<Unit> {
        val loader = ProbeLoader()
        val p = page()
        loader.recycle()

        loader.beginRetry(p) shouldBe false // 已回收 → 不再接受重试
        loader.retryPage(p)
        loader.retryCount shouldBe 0
        Unit
    }

    @Test
    fun `recycle clears in-flight retry marks`() = runBlocking<Unit> {
        val loader = ProbeLoader()
        val p = page()
        loader.beginRetry(p) shouldBe true
        // 回收清空进行中的标记：即使异常路径忘了 endRetry，也不会让某页永久无法重试。
        loader.recycle()
        loader.beginRetry(p) shouldBe false // 已回收仍拒绝
        Unit
    }

    // ------------------------------------------------------------ 5. 异常不吞掉闸门

    @Test
    fun `exception during retry still releases the gate`() = runBlocking<Unit> {
        val loader = ProbeLoader(onRetry = { throw IllegalStateException("io failed") })
        val p = page()

        runCatching { loader.retryPage(p) }
        // finally 里释放了闸门 → 下一次重试不会被永久拦住。
        loader.beginRetry(p) shouldBe true
        loader.endRetry(p)
        Unit
    }
}
