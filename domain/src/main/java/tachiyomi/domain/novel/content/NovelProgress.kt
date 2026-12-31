package tachiyomi.domain.novel.content

import kotlin.math.roundToLong

/**
 * 整本小说的阅读进度模型。
 *
 * 这里有两套**不能混用**的口径：
 *
 * 1. **整体阅读进度**（[overallFromReadState] / [nextOverall]）：按已读章节记录计算，
 *    供阅读器底部、详情页、书架/仪表盘使用，只增不减；回看旧章节不会降低它。
 * 2. **位置换算**（[overall] / [resolve]）：把“当前章节下标 + 章内比例”与百分数互转，
 *    只用于按百分比跳转和搜索命中位置展示。它不表示读完了多少章节，绝不能拿它覆盖
 *    持久化的整体阅读进度。
 *
 * 位置换算公式：`position = (chapterIndex + withinChapterFraction) / chapterCount`
 *
 * - [chapterCount] = 阅读器实际加载的章节数（EPUB 已剔除纯封面页、TXT 已按识别出的章节切分）。
 * - [withinChapterFraction] = 该章在自己的**已排版文档**中的位置（`ChapterDoc.fractionAt`），
 *   即「本章可滚动范围」的比例 —— 不是字节比例，也不是字符比例。
 * 反算（跳转）是上式在**同一份章节结构**上的精确逆运算：先按章节数定位章节，再把章内余量
 * 作为章内 fraction。绝不按文件字节数乘百分比 —— 那样对多章节 TXT / EPUB 必然错位。
 *
 * ## 显示精度（3 位小数）
 *
 * 一位小数在两种场景下明显失真：
 *  - 短篇小说很多、单本篇幅很长时，0.1% 的粒度会把相邻章节压成同一个数字；
 *  - 接近完成时 `99.95 → 100.0` 的四舍五入会**谎报已读完**。
 *
 * 现在统一保留 [DECIMALS] 位小数（例如 `12.345%`），并遵守一条硬规则：
 * **只有真正读到 100% 才显示 `100.000`**，任何未完成的位置最多显示 `99.999`。
 * 舍入**只做一次**（从原始 percent 直接取整数毫百分比），避免多次取整累积误差 ——
 * 这也是 [format] 不再先调 [toPercent] 的原因：那等于取整两次。
 */
object NovelProgress {

    /** 显示小数位数。 */
    const val DECIMALS: Int = 3

    /** 1% 对应的最小显示单位（十分之一毫 = 1/1000 个百分点）。 */
    private const val MILLI_PER_PERCENT: Long = 1000L

    /** 100% 的毫百分比整数表示。 */
    private const val MILLI_FULL: Long = 100L * MILLI_PER_PERCENT

    /** 反算结果：目标章节下标 + 章内位置（0..1）。 */
    data class Target(val chapterIndex: Int, val fraction: Float)

    /** 把「第 [chapterIndex] 章、章内 [fraction]」换算成整本进度（0..1）。 */
    fun overall(chapterIndex: Int, fraction: Float, chapterCount: Int): Double {
        if (chapterCount <= 0) return 0.0
        val i = chapterIndex.coerceIn(0, chapterCount - 1)
        val f = fraction.coerceIn(0f, 1f).toDouble()
        return ((i.toDouble() + f) / chapterCount.toDouble()).coerceIn(0.0, 1.0)
    }

    /**
     * 按**已读章节记录**计算整本阅读进度（与 [overall] 的“当前位置”口径严格区分）。
     *
     * 公式：
     *
     * `overall = (已读完章节数 + 当前未读章节的章内进度) / 章节总数`
     *
     * - [readChapterCount] 是 `novel_chapters.read` 中已标记读完的章节数。当前打开的章节
     *   就算在中间位置，只要还没读完，就不计入已读章节数。
     * - 章内进度只加给**阅读前沿**（[firstUnreadChapterIndex]）：用户顺着读到的下一章。
     *   回看旧章节、跳到后面的未读章节，或者打开的是已读章节，都不会额外增加百分比。
     * - 不使用 [currentChapterIndex] 的章节序号乘以均分来估算整体进度；它只用于判断当前
     *   打开的章节是不是阅读前沿。因此全书读完后回看第 1 章，读过的章节数仍是
     *   [chapterCount]，结果仍为 100%。
     *
     * 这是只考虑“已读记录”的计算；历史最高进度由调用方通过 [nextOverall] 保留。
     */
    fun overallFromReadState(
        readChapterCount: Int,
        chapterCount: Int,
        firstUnreadChapterIndex: Int?,
        currentChapterIndex: Int,
        currentFraction: Float,
        currentChapterRead: Boolean,
    ): Double {
        if (chapterCount <= 0) return 0.0
        val read = readChapterCount.coerceIn(0, chapterCount)
        if (read >= chapterCount) return 1.0
        val onFrontier = !currentChapterRead && currentChapterIndex == firstUnreadChapterIndex
        val partial = if (onFrontier && currentFraction.isFinite()) {
            currentFraction.coerceIn(0f, 1f).toDouble()
        } else {
            0.0
        }
        return ((read.toDouble() + partial) / chapterCount.toDouble()).coerceIn(0.0, 1.0)
    }

    /**
     * 计算新的**整体阅读进度**：在历史最高进度 [storedProgress] 与按已读记录算出的值之间
     * 取较大者，确保普通阅读/回看永远不降低进度。
     *
     * 显式“重置阅读进度”不走这里（它由 `resetReadingProgress` 直接清零），否则用户将无法
     * 重置已读完的书。
     */
    fun nextOverall(
        storedProgress: Double,
        readChapterCount: Int,
        chapterCount: Int,
        firstUnreadChapterIndex: Int?,
        currentChapterIndex: Int,
        currentFraction: Float,
        currentChapterRead: Boolean,
    ): Double {
        val stored = if (storedProgress.isFinite()) {
            storedProgress.coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val fromReads = overallFromReadState(
            readChapterCount = readChapterCount,
            chapterCount = chapterCount,
            firstUnreadChapterIndex = firstUnreadChapterIndex,
            currentChapterIndex = currentChapterIndex,
            currentFraction = currentFraction,
            currentChapterRead = currentChapterRead,
        )
        return maxOf(stored, fromReads)
    }

    /**
     * 把整本进度 [progress]（0..1）反算成目标章节 + 章内位置。
     *
     * 边界语义（用户明确要求）：
     *  - `0%` → 第 0 章章首；
     *  - `100%` → 最后一章的**最后有效阅读位置**（章内 1.0，即文档滚动末尾），而不是「下一章开头」；
     *  - 中间值按章节均分插值，不越界。
     */
    fun resolve(progress: Double, chapterCount: Int): Target {
        if (chapterCount <= 0) return Target(0, 0f)
        val p = progress.coerceIn(0.0, 1.0)
        if (p >= 1.0) return Target(chapterCount - 1, 1f)
        val scaled = p * chapterCount
        var index = scaled.toInt()
        if (index >= chapterCount) index = chapterCount - 1
        if (index < 0) index = 0
        val fraction = (scaled - index).toFloat().coerceIn(0f, 1f)
        return Target(index, fraction)
    }

    /**
     * 0..1 进度 → 显示用百分数（[DECIMALS] 位小数，四舍五入），例如 0.123456 → 12.346。
     *
     * 未完成时不会返回 100.0（见 [roundMilli]），因此调用方拿到的数值本身就是诚实的。
     */
    fun toPercent(progress: Double): Double = roundMilli(percentOf(progress)).toDouble() / MILLI_PER_PERCENT

    /**
     * 0..1 进度 → 显示文本，例如 "12.346"（不含百分号，由调用方拼 i18n 格式串）。
     *
     * **只取整一次**：直接把原始 progress 换成百分数后交给 [formatPercent]，
     * 而不是 `formatPercent(toPercent(p))` —— 那样会把已经取整过的值再取整一次。
     */
    fun format(progress: Double): String = formatPercent(percentOf(progress))

    /** 章内比例（0..1 的 Float，阅读器里到处用）→ 显示文本；语义同 [format]。 */
    fun formatFraction(fraction: Float): String =
        if (fraction.isNaN()) formatPercent(0.0) else format(fraction.toDouble())

    /**
     * 百分数 → 显示文本（[DECIMALS] 位小数，固定宽度，不随系统 Locale 变小数点）。
     *
     * 例：`12.345`、`99.999`、`100.000`。
     */
    fun formatPercent(percent: Double): String {
        val milli = roundMilli(percent)
        val whole = milli / MILLI_PER_PERCENT
        val frac = milli % MILLI_PER_PERCENT
        return "$whole.${frac.toString().padStart(DECIMALS, '0')}"
    }

    /**
     * 解析用户输入的百分数文本。
     *
     * 接受：`0`、`25`、`53.25`、`53.251`、`  75.5  `、`100`（整串必须都是数字与至多一个小数点）。
     * 拒绝：空串、负数、超过 100、多个小数点、非数字、指数写法、NaN/Infinity。
     *
     * @return 0..100 的 Double；非法输入返回 null（调用方据此禁用确认按钮并提示，不执行跳转）。
     */
    fun parsePercent(input: String): Double? {
        val s = input.trim()
        // 3 位小数后合法输入最长是 "100.000"（7 字符），留一位余量。
        if (s.isEmpty() || s.length > 8) return null
        // 只允许数字与至多一个小数点（显式拒绝 +、-、e、逗号、空格等）。
        var dots = 0
        for (c in s) {
            when {
                c.isDigit() -> Unit
                c == '.' -> {
                    dots++
                    if (dots > 1) return null
                }
                else -> return null
            }
        }
        if (s == ".") return null
        val v = s.toDoubleOrNull() ?: return null
        if (v.isNaN() || v.isInfinite()) return null
        return if (v in 0.0..100.0) v else null
    }

    /** 0..1 的进度 → 百分数，非法/越界/非有限值一律归到合法区间。 */
    private fun percentOf(progress: Double): Double =
        if (!progress.isFinite()) 0.0 else progress.coerceIn(0.0, 1.0) * 100.0

    /**
     * 百分数 → 千分之一百分点为单位的整数（**唯一的一处取整**）。
     *
     * 关键规则：`percent < 100` 时绝不舍入到 `100.000`。99.9996% 若按常规四舍五入会变成
     * 100.000%，而用户其实还剩一屏没读 —— 那是最容易被投诉成「谎报读完」的一类显示缺陷。
     */
    private fun roundMilli(percent: Double): Long {
        if (!percent.isFinite()) return 0L
        val p = percent.coerceIn(0.0, 100.0)
        var milli = (p * MILLI_PER_PERCENT).roundToLong()
        if (milli >= MILLI_FULL && p < 100.0) milli = MILLI_FULL - 1
        return milli.coerceIn(0L, MILLI_FULL)
    }
}
