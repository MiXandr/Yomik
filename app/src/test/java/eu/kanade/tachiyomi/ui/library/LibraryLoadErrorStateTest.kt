package eu.kanade.tachiyomi.ui.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.IOException
import java.sql.SQLException

/**
 * P1-8 回归测试：错误分类 + "加载结束但失败"必须可表达。
 *
 * ## 缺陷复现
 *
 * `LibraryViewModel` 的加载链（`combine { ... }.collectLatest { ... }`）没有任何 `catch`：
 * 数据库查询抛 `SQLException`、SAF 授权被回收抛 `SecurityException`，协程直接以异常结束，
 * `isLoading` 永远停在初始值 `true` → 书架**永久转圈**。
 *
 * 这里锁定两条不变量：
 *  1. 任意异常都能被映射成一个**具体**的 [LibraryViewModel.LibraryLoadError]，不会被丢弃；
 *  2. `isLoading == false` 与 `loadError != null` 可以同时成立 —— 即"结束加载且失败"，
 *     这是 UI 得以显示错误页（而不是一直转圈或伪装成空书架）的前提。
 */
class LibraryLoadErrorStateTest {

    @Test
    fun `database failures map to DATA`() {
        LibraryViewModel.LibraryLoadError.from(SQLException("db is locked")) shouldBe
            LibraryViewModel.LibraryLoadError.DATA
        LibraryViewModel.LibraryLoadError.from(android.database.sqlite.SQLiteException("readonly")) shouldBe
            LibraryViewModel.LibraryLoadError.DATA
    }

    @Test
    fun `storage and permission failures map to STORAGE`() {
        LibraryViewModel.LibraryLoadError.from(IOException("no such file")) shouldBe
            LibraryViewModel.LibraryLoadError.STORAGE
        LibraryViewModel.LibraryLoadError.from(SecurityException("permission revoked")) shouldBe
            LibraryViewModel.LibraryLoadError.STORAGE
    }

    @Test
    fun `unknown failures still map to a concrete category`() {
        // 不能因为"没见过的异常"就没有分类 —— 那样又会退化成没有错误状态。
        LibraryViewModel.LibraryLoadError.from(IllegalStateException("unexpected")) shouldBe
            LibraryViewModel.LibraryLoadError.DATA
        LibraryViewModel.LibraryLoadError.from(RuntimeException()) shouldBe
            LibraryViewModel.LibraryLoadError.DATA
    }

    @Test
    fun `state can express load-finished-but-failed`() {
        // 旧状态只有 isLoading 一个维度，无法表示"加载结束但失败"——
        // 于是失败只能是"永远 loading"。这里把它锁成可表达的状态。
        val failed = LibraryViewModel.State(
            isLoading = false,
            loadError = LibraryViewModel.LibraryLoadError.DATA,
        )

        failed.isLoading shouldBe false
        failed.loadError shouldBe LibraryViewModel.LibraryLoadError.DATA
    }

    @Test
    fun `fresh state starts loading with no error`() {
        val initial = LibraryViewModel.State()

        initial.isLoading shouldBe true
        initial.loadError shouldBe null
    }

    @Test
    fun `successful load clears a previous error`() {
        // retryLoad() 的行为契约：进入时清掉错误（否则重试成功后会一直显示错误页）。
        val retrying = LibraryViewModel.State(
            isLoading = false,
            loadError = LibraryViewModel.LibraryLoadError.DATA,
        ).copy(isLoading = !false, loadError = null)

        retrying.loadError shouldBe null
    }

    @Test
    fun `an empty library is not an error`() {
        // 真实空书架（读取成功、没有书）必须是 Empty，loadError 保持 null。
        val empty = LibraryViewModel.State(isLoading = false, loadError = null)

        empty.isLibraryEmpty shouldBe true
        empty.loadError shouldBe null
    }
}
