package eu.kanade.tachiyomi.data.library

/**
 * 隐藏空间入口的「连续点击 N 次」检测器。
 *
 * 纯逻辑、无 Android 依赖，因此可以用普通 JVM 单测覆盖全部时序边界。
 *
 * 设计约束（逐条对应需求第三部分）：
 *  1. 连续点击 [requiredTaps] 次即触发，**不产生任何可显示的中间状态**：本类不暴露
 *     "还差几次"，也不提供进度值，UI 不可能误显示出次数提示；
 *  2. 时间窗口 [windowMs] 内必须完成；超时则重新计数（不能"慢慢点六次也算"）；
 *  3. 只接受**点击**（由调用方从标题区域的纯点击手势喂入）：滑动/长按/书籍点击根本不会
 *     走到这里，因此不存在"误判"；
 *  4. 任意一次点击之间的间隔过长即重置，避免零散点击累积成解锁；
 *  5. 触发后立即清零，避免第 7 次点击再次触发。
 *
 * @param requiredTaps 需要的连续点击次数（默认 6）。
 * @param windowMs 相邻两次点击允许的最大间隔（默认 1500ms，人手连续点击很宽裕，
 *   又不足以把"零散点了六下"当成解锁）。
 */
class HiddenSpaceTapDetector(
    private val requiredTaps: Int = DEFAULT_REQUIRED_TAPS,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {

    private var count = 0
    private var lastTapAt = 0L

    /**
     * 记录一次点击。
     *
     * @param now 当前时间（epoch ms），由调用方传入以便单测控制时序。
     * @return true 表示「刚刚达成连续 [requiredTaps] 次」，调用方据此进入隐藏空间。
     */
    fun onTap(now: Long): Boolean {
        if (count > 0 && now - lastTapAt > windowMs) {
            // 间隔过长：前面积累的点击不算数，从本次重新开始。
            count = 0
        }

        lastTapAt = now
        count++

        if (count >= requiredTaps) {
            count = 0
            return true
        }
        return false
    }

    /** 显式重置（例如离开书架、切换分类时）。 */
    fun reset() {
        count = 0
        lastTapAt = 0L
    }

    companion object {
        const val DEFAULT_REQUIRED_TAPS = 6

        /**
         * 相邻点击的最大间隔。
         *
         * 取舍：太短（如 500ms）对慢速点击的用户过于苛刻；太长（如 5000ms）会让"随手点了
         * 六下"也意外解锁。1500ms 介于两者之间，连续点击 6 次即使偏慢也能完成。
         */
        const val DEFAULT_WINDOW_MS = 1_500L
    }
}
