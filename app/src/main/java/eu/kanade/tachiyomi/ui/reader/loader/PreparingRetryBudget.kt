package eu.kanade.tachiyomi.ui.reader.loader

/**
 * 412（服务端仍在解压/开档）重试的**总时长预算**（P1-19）。
 *
 * ## 为什么必须按"总时长"而不是"次数"限流
 *
 * 旧实现只按次数：`AUTO_RETRY_ATTEMPTS = 40` 次 × 每次退避（封顶 2s）≈ 80s **纯等待**，
 * 还没算每次请求本身的耗时；一旦服务端持续 412，用户就要盯着转圈数分钟，且中途没有任何
 * 反馈、没有取消入口。次数是"客户端发了几次请求"，不是"用户等了多久" —— 后者才是体验指标。
 *
 * 现在两道闸门同时生效，**先到者停**：
 * - 次数上限（保留，防止极端高频重试）；
 * - 总时长预算（[maxTotalMs]，默认 60s）—— 这是用户实际等待时间的硬上限。
 *
 * ## 取消语义
 *
 * 等待一律走 `delay()`，它天然响应协程取消：页面被回收 / 用户切页 → `PagerPageHolder`
 * 取消 loadJob → `delay` 抛出 `CancellationException` → [RemotePageLoader.loadPage] 原样
 * 抛出，不会留下在后台继续发请求的"孤儿"循环。
 * [remainingMs] 在每次等待前重新计算，因此取消后不可能再发下一次请求。
 *
 * 该类是**纯逻辑**（时钟可注入），因此"预算耗尽即停""等待不会超过剩余预算"这些性质
 * 由 JVM 单测直接锁定（见 `PreparingRetryBudgetTest`）。
 */
internal class PreparingRetryBudget(
    private val maxTotalMs: Long = DEFAULT_MAX_TOTAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val startedAt: Long = clock()

    /** 已经等待/重试了多久。 */
    fun elapsedMs(): Long = (clock() - startedAt).coerceAtLeast(0L)

    /** 预算还剩多少（不会为负）。 */
    fun remainingMs(): Long = (maxTotalMs - elapsedMs()).coerceAtLeast(0L)

    /** 预算是否已经用完 —— 用完就必须停止重试并报明确的错误。 */
    fun exhausted(): Boolean = remainingMs() <= 0L

    /**
     * 第 [attempt] 次失败后应等待多久。
     *
     * 取「指数退避」与「剩余预算」的较小值：既保留合理退避（避免高频请求打爆服务端），
     * 又保证等待本身不会越过总预算 —— 否则最后一次等待可能把总时长顶到 60s 以上。
     */
    fun nextDelayMs(attempt: Int): Long =
        minOf(RemotePageLoader.preparingBackoffMs(attempt), remainingMs())

    companion object {
        /** 412 从第一次探测到放弃的**总**时长上限（用户可见等待的硬上限）。 */
        const val DEFAULT_MAX_TOTAL_MS: Long = 60_000L
    }
}
