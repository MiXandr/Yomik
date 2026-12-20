package tachiyomi.data

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.CoroutineContext

// 默认查询/映射上下文必须是 IO：旧默认 EmptyCoroutineContext 让 subscribe() 的 SQLDelight
// 查询与行映射运行在**收集者**的上下文上；大量 ViewModel 在 viewModelScope(Main.immediate) 中
// 直接收集（GetLibraryManga、DashboardViewModel、GlobalSearchViewModel…），整表查询 + 排序 +
// 映射因此落在主线程，造成主界面/搜索/切页的慢 UI 帧。
// 需要别的上下文（如 tests 的调度器）仍可通过 context 参数显式传入。
fun <T : Any> Query<T>.subscribeToList(
    context: CoroutineContext = Dispatchers.IO,
): Flow<List<T>> = asFlow().mapToList(context)

fun <T : Any> Query<T>.subscribeToOne(
    context: CoroutineContext = Dispatchers.IO,
): Flow<T> = asFlow().mapToOne(context)

fun <T : Any> Query<T>.subscribeToOneOrNull(
    context: CoroutineContext = Dispatchers.IO,
): Flow<T?> = asFlow().mapToOneOrNull(context)
