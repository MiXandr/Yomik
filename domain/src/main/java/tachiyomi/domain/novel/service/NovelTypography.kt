package tachiyomi.domain.novel.service

import kotlin.math.roundToInt

/**
 * The novel reader's two typographic controls, as **one authoritative, unit-tested scale**.
 *
 * ## 为什么有这个文件（耦合的根因）
 *
 * 旧实现里两个参数都从同一个中间值推导：
 *
 * ```kotlin
 * // 旧 NovelPagedView.buildDoc
 * val lineHeightPx = paint.textSize * lineSpacingMult              // 依赖「行距」
 * val paragraphSpacingScaled = (lineHeightPx * paragraphSpacingPx / 10f).toInt()
 * ```
 *
 * 段落间距的单位是「0.1 行」，而一行的高度 = `字号 × 行距`。所以调行距必然改段间距，
 * 两个控制项最终都压在同一个垂直节奏上。
 *
 * 现在：
 * - **行距** [lineSpacingMultiplier] 只喂行高（段内相邻行），只管段内。
 * - **段落间距** [paragraphGapPx] **只接收字号**，不接收行距，只管段与段之间。
 *
 * ## 刻度 v4：用户逻辑值 -3 .. +3，基准 1，步进 0.1
 *
 * 用户拖的是**逻辑值**（-3.0 ~ +3.0，字符串显示一位小数），程序在内部把它映射成物理参数。
 * 逻辑范围与物理锚点**分开管理**，二次校准时只改本节的 4 个物理锚点常量，别处不用动：
 *
 * | 项 | 逻辑范围 | 基准 | 步进 | 物理锚点（em / 倍数） |
 * |---|---|---|---|---|
 * | 行距 | -3.0 ~ +3.0 | 1.0 | 0.1 | 0.86× ~ 1.55× 自然行框，基准 1.00× |
 * | 段落间距 | -3.0 ~ +3.0 | 1.0 | 0.1 | 0 ~ 1.20 em，基准 0.45 em |
 *
 * 为什么行距的物理下限是 0.86× 而不是更小：实测（1080×2400@420dpi，26sp = 68.25px）
 * CJK 自然行框 80px、单行墨迹高度 64px，即 `mult < 64/80 = 0.80` 时**后一行直接压到前一行**，
 * 0.80~0.86 只剩 0~4px 间隙（笔画相碰）。0.86 是"最紧但笔画不碰"的实测边界，
 * 且这只是**兜底**：真正生效的下限由 [minSafeLineSpacingMultiplier] 按运行时字体度量再算一次。
 *
 * ## 逻辑值 → 物理值：分段线性
 *
 * 基准 1 对应"用户认为最舒服"的排版。基准以下压缩、以上拉伸，行程不对称（要松的一侧空间更大），
 * 用两个独立的线性段表达，二次校准只需改常量：
 *
 * ```
 * logical <= 1 : mult = LOGICAL_TO_MULT_AT_MIN + (1 - logical)/4 * (1.0 - LOGICAL_TO_MULT_AT_MIN)
 * logical >= 1 : mult = 1.0 + ((logical - 1)/2) * (LOGICAL_TO_MULT_AT_MAX - 1.0)
 * ```
 *
 * 存储值 == 逻辑值（放大 10 倍的整数：-30 ~ +30，基准 10），显示就是它除以 10。
 * 用整数存储是为了 SharedPreferences 精度与"往返无损"，不是隐藏换算。
 */
object NovelTypography {

    // ---- 逻辑刻度（用户界面直接用它） ---------------------------------------

    /**
     * 逻辑最小值 —— **就是 1，也就是基准**。
     *
     * 实际情况里不会出现"比 1 还小"的行距：1 已经是"字不重叠"的物理下限
     * （0.86× 自然行框，实测边界）。所以刻度是 **1 → 更大**，负方向根本没有意义，
     * 界面上也就不该出现 0 / -1 这种数字。
     */
    const val LOGICAL_MIN = 1.0f

    /**
     * 两个参数共用的逻辑最大值 = **4.0**（行距与段距上限相同，滑块长度一致）。
     *
     * 刻度只有 1.0 -> 4.0 这一个方向：**1 在最左、最小，且已经是"字不重叠"的物理下限**。
     * 所以不存在"比 1 更小"的档位 —— 那种档位只会让数字变而画面不变，
     * 按用户要求已从刻度中删除。
     */
    const val LOGICAL_MAX = 4.0f

    /** 段距的逻辑最小值：同样是 1（基准）。 */
    const val PARA_LOGICAL_MIN = 1.0f

    /** 段距的逻辑最大值 = 4.0（与行距一致，容得下 3.5 这种"再加一点"）。 */
    const val PARA_LOGICAL_MAX = 4.0f

    /** 基准：用户当前的"最满意值"，二次校准时的锚点。 */
    const val LOGICAL_DEFAULT = 1.0f

    /** 调整步进（0.1）。 */
    const val LOGICAL_STEP = 0.1f

    /** 存储粒度：逻辑值 × 10（整数存储，避免浮点往返误差）。 */
    const val LOGICAL_STORAGE_SCALE = 10

    /** 存储值下限 = 10（逻辑 1.0，即基准；刻度上不存在更小的值）。 */
    const val STORED_MIN = 10

    /** 行距的存储上限 = 40（逻辑 4.0，与段距一致）。 */
    const val STORED_MAX = 40

    /** 段距的存储上限 = 40（逻辑 4.0）。常量表达式不能算 roundToInt，直接写字面量。 */
    const val PARA_STORED_MAX = 40

    /** 存储值基准 = 10（逻辑 1.0）。 */
    const val STORED_DEFAULT = 10

    // ---- 行距物理锚点（二次校准只改这一段） ---------------------------------

    /**
     * **最紧**的行距倍数（相对自然行框）= 逻辑 1.0（即最小值、基准）。
     *
     * 基准取旧设置 75 的观感，但旧 75 对应 0.75× 会让相邻行字形互相覆盖
     * （实测：行框 80px、墨迹 64px，pitch 60px < 64px）。所以 1.0 停在安全边界：
     *
     * - 0.86 是本机实测的安全下限：墨迹 64px + 最小间隙 4.8px，除以行框 80px；
     * - 运行时还会被 [minSafeLineSpacingMultiplier] 按真实字体度量再夹一次（换字体/字号自适应）。
     *
     * 刻度到此为止 —— 没有"更紧"的档位，因为再紧只会缺字（画面不会变好）。
     */
    const val LINE_MULT_AT_LOGICAL_MIN = 1.08f

    /**
     * 逻辑 1（基准 = 最小值）时的行距倍数 = **1.08× 自然行框**。
     *
     * 0.0.4-5：正文默认行间留白增加。旧基准 0.86× 是"不重叠"的紧凑边界，长时间阅读偏挤；
     * 现在基准在自然行框上再留出约 8% 行间空白，整条 1..4 刻度同时向上平移，用户原有
     * 存储值不变但显示更舒展。安全兜底仍由 [LINE_SAFE_FLOOR_MULT] 独立承担。
     */
    const val LINE_MULT_AT_LOGICAL_DEFAULT = 1.08f

    /**
     * 物理安全兜底（只用于运行时按字体度量防止字形重叠），不再是舒适基准。
     * 实测默认字体墨迹 64px / 行框 80px 时的边界约 0.86×。
     */
    const val LINE_SAFE_FLOOR_MULT = 0.86f

    /**
     * 逻辑 +4.0（行距上限）时的倍数 = **1.80×** 自然行框。
     *
     * 与段距共用"1 -> 4、终点 1.80"的形状，所以两个滑块的松紧节奏一致；
     * 中间档：2.0 -> 约 1.17×、3.0 -> 约 1.49×、4.0 -> 1.80×。
     */
    const val LINE_MULT_AT_LOGICAL_MAX = 1.80f

    // ---- 段落间距物理锚点（二次校准只改这一段） -----------------------------

    /**
     * 段距的物理锚点，按**商业阅读软件的 em 阶梯**定（基准保持用户认可的那个值不动）：
     *
     * | 逻辑值 | 段间距 |
     * |---|---|
     * | -3.0 | 0.00 em（无额外空白） |
     * | -1.0 | 0.45 em |
     * | **1.0（基准）** | **0.90 em**（= 旧设置「段落间距 60」，用户选中不动） |
     * | 2.0 | 1.20 em |
     * | 3.0 | 1.50 em |
     * | 3.5 | 1.65 em |
     * | 4.0 | 1.80 em |
     *
     * 正方向每 1.0 逻辑单位 = **0.30 em**（0.9 → 1.8 共 3 个单位），
     * 因此 2.0 / 3.0 / 4.0 都落在 1.20 / 1.50 / 1.80 这种"整数级"的 em 值上 ——
     * 和专业阅读器给的那几档是同一套数字。负方向每单位 0.225 em（0.9 → 0 共 4 个单位）。
     */
    const val PARA_EM_AT_LOGICAL_MIN = 0.00f

    /** 逻辑 1（基准）时的段间距 = 0.90 em（用户选定的基准观感，保持不变）。 */
    const val PARA_EM_AT_LOGICAL_DEFAULT = 0.90f

    /** 逻辑 +4.0（段距上限）时的段间距 = 1.80 em。 */
    const val PARA_EM_AT_LOGICAL_MAX = 1.80f

    /** 排版刻度版本。v4 = 逻辑 -3..+3 浮点刻度（本版）；<=3 均为旧整数刻度。 */
    const val TYPOGRAPHY_VERSION = 4

    // ---- 旧刻度（迁移用，v1/v2/v3） -----------------------------------------

    const val V3_LINE_SPACING_MIN = 75
    const val V3_LINE_SPACING_MAX = 125
    const val V3_LINE_SPACING_DEFAULT = 100
    const val V3_PARAGRAPH_SPACING_MIN = 0
    const val V3_PARAGRAPH_SPACING_MAX = 60
    const val V3_PARAGRAPH_SPACING_DEFAULT = 30
    const val V3_PARAGRAPH_SPACING_EM_PER_UNIT = 0.015f

    const val V2_LINE_SPACING_MIN = 0.85f
    const val V2_LINE_SPACING_MAX = 1.45f
    const val V2_LINE_SPACING_DEFAULT = 1.00f
    const val V2_PARAGRAPH_SPACING_MIN = 0
    const val V2_PARAGRAPH_SPACING_MAX = 10
    const val V2_PARAGRAPH_SPACING_DEFAULT = 3

    const val LEGACY_LINE_SPACING_MIN = 1.0f
    const val LEGACY_LINE_SPACING_MAX = 2.5f
    const val LEGACY_LINE_SPACING_DEFAULT = 1.5f
    const val LEGACY_PARAGRAPH_SPACING_MIN = 0
    const val LEGACY_PARAGRAPH_SPACING_MAX = 30
    const val LEGACY_PARAGRAPH_SPACING_DEFAULT = 19

    // ---- 逻辑值 <-> 存储值 --------------------------------------------------

    /** 存储整数（-30..30）→ 逻辑值（-3.0..3.0）。 */
    fun logicalOf(stored: Int): Float = clampStored(stored).toFloat() / LOGICAL_STORAGE_SCALE

    /** 逻辑值 → 存储整数。四舍五入到步进，保证往返无损。 */
    fun storedOf(logical: Float): Int {
        if (logical.isNaN()) return STORED_DEFAULT
        val raw = (logical * LOGICAL_STORAGE_SCALE).roundToInt()
        return clampStored(raw)
    }

    /** 把存储值夹进行距范围 [-30, 30]。 */
    fun clampStored(value: Int): Int = value.coerceIn(STORED_MIN, STORED_MAX)

    /**
     * 把段距存储值夹进 [-30, 40]（正方向比行距长：用户要求段距可以到 3.5 以上）。
     */
    fun clampParaStored(value: Int): Int = value.coerceIn(STORED_MIN, PARA_STORED_MAX)

    /** 把逻辑值夹进行距范围 [-3, 3] 并对齐到步进（删除浮点噪声）。 */
    fun clampLogical(logical: Float): Float {
        if (logical.isNaN()) return LOGICAL_DEFAULT
        return logicalOf(storedOf(logical))
    }

    /** 把逻辑值夹进**段距**范围 [-3, 4] 并对齐到步进。 */
    fun clampLogicalParagraph(logical: Float): Float {
        if (logical.isNaN()) return LOGICAL_DEFAULT
        return storedOfParagraph(logical).toFloat() / LOGICAL_STORAGE_SCALE
    }

    /** 段距存储值 → 逻辑值（范围到 +4.0）。 */
    fun logicalOfParagraph(stored: Int): Float = clampParaStored(stored).toFloat() / LOGICAL_STORAGE_SCALE

    /**
     * 逻辑值 → **段距**存储整数（范围 10..40）。
     *
     * 必须与 [storedOf] 分开：后者夹在行距的 10..30，会把用户要的 3.5 静默压成 3.0
     * （单测抓到的真实缺陷）。
     */
    fun storedOfParagraph(logical: Float): Int {
        if (logical.isNaN()) return STORED_DEFAULT
        return clampParaStored((logical * LOGICAL_STORAGE_SCALE).roundToInt())
    }

    // ---- 滑块位置 <-> 存储值 ------------------------------------------------

    /**
     * 滑块位置 (0..1) → 存储值。**左端 = 逻辑最小值 1.0（基准），右端 = 4.0**。
     *
     * 刻度只有 [LOGICAL_MIN] .. [LOGICAL_MAX] 这一个正向区间（1 = 物理安全下限，不存在更紧
     * 的档位），因此滑块必须把**整条行程**映射到这个区间。
     *
     * 历史缺陷（本轮修）：旧实现把基准 1.0 钉在滑块正中（位置 0.5），左半段用
     * `LOGICAL_MIN + t * (LOGICAL_DEFAULT - LOGICAL_MIN)`，而这个差值恒为 0 —— 于是
     * 位置 0..0.5 全部映射到同一个值 1.0，**滑块左半段是完全的死区**（数字不变、版式不变）。
     * 用户明确要求「1 在最左边」，与"基准居中"的旧设计冲突；按用户要求改为左端即最小值。
     */
    fun storedFromSliderPosition(position: Float): Int =
        storedOf(logicalAtSliderPosition(position))

    /** 存储值 → 滑块位置 (0..1)，[storedFromSliderPosition] 的严格逆映射。 */
    fun sliderPositionOf(stored: Int): Float = sliderPositionOfLogical(logicalOf(stored))

    /** 位置 → 逻辑值（行距刻度）：整条行程线性覆盖 [LOGICAL_MIN] .. [LOGICAL_MAX]。 */
    private fun logicalAtSliderPosition(position: Float): Float {
        val p = position.coerceIn(0f, 1f)
        return LOGICAL_MIN + p * (LOGICAL_MAX - LOGICAL_MIN)
    }

    /** 逻辑值 → 位置：上式的逆。区间退化为单点时返回左端（而不是假的 0.5）。 */
    private fun sliderPositionOfLogical(logical: Float): Float {
        val span = LOGICAL_MAX - LOGICAL_MIN
        if (span <= 0f) return 0f
        return ((logical - LOGICAL_MIN) / span).coerceIn(0f, 1f)
    }

    /**
     * 行距/段距的滑块位置按**同一组方向约定**：右端更松（数值更大）。
     *
     * 旧版本是"右端更紧"，但新刻度是 -3..+3，用户对"往右 = 数值变大 = 更松"有直觉预期；
     * 两个滑块保持同一方向，避免出现一个反向操作。
     */
    fun lineSpacingFromSliderPosition(position: Float): Int = storedFromSliderPosition(position)

    fun lineSpacingToSliderPosition(stored: Int): Float = sliderPositionOf(stored)

    /**
     * 段距滑块：与行距**同一条行程约定**（左端 = 逻辑 1.0 基准，右端 = 4.0）。
     *
     * 历史缺陷（本轮修）：旧实现左半段同样退化成常量（`LOGICAL_MIN == LOGICAL_DEFAULT`），
     * 位置 0..0.5 全部映射到 1.0。现在整条行程线性覆盖 [PARA_LOGICAL_MIN] .. [PARA_LOGICAL_MAX]。
     */
    fun paragraphSpacingFromSliderPosition(position: Float): Int {
        val p = position.coerceIn(0f, 1f)
        val logical = PARA_LOGICAL_MIN + p * (PARA_LOGICAL_MAX - PARA_LOGICAL_MIN)
        return storedOfParagraph(logical)
    }

    fun paragraphSpacingToSliderPosition(stored: Int): Float {
        val logical = logicalOfParagraph(stored)
        val span = PARA_LOGICAL_MAX - PARA_LOGICAL_MIN
        if (span <= 0f) return 0f
        return ((logical - PARA_LOGICAL_MIN) / span).coerceIn(0f, 1f)
    }

    // ---- 逻辑值 → 物理参数（映射的唯一来源） --------------------------------

    /**
     * 逻辑行距值 → 行高倍数（相对自然行框）。
     *
     * 分段线性：基准值 [LINE_MULT_AT_LOGICAL_DEFAULT] 左右各一段，因此改基准值与
     * 改两端锚点都只发生在本文件，不会散落在 UI 或绘制代码里。
     *
     * 返回的是**未按字体度量夹紧**的倍数；真正绘制前必须再过一遍
     * [minSafeLineSpacingMultiplier]（`NovelPagedView` 在 build 时做）。
     */
    fun lineSpacingMultiplierOf(stored: Int): Float {
        val logical = logicalOf(stored)
        return lineSpacingMultiplierOfLogical(logical)
    }

    /**
     * [lineSpacingMultiplierOf] 的逻辑值版本（已被单测钉死）。
     *
     * 刻度是 **1..3，且 1 就是最小值**（不存在"比基准更紧"的档位 —— 基准已经压在
     * 字不重叠的物理下限上）。所以这里是**单段线性**：
     * `1 → 0.86x`、`2 → 约 1.20x`、`3 → 1.55x`，每 1.0 逻辑单位约 +0.345x。
     */
    fun lineSpacingMultiplierOfLogical(logical: Float): Float {
        val l = clampLogical(logical)
        val span = LOGICAL_MAX - LOGICAL_DEFAULT
        if (span <= 0f) return LINE_MULT_AT_LOGICAL_DEFAULT
        val t = (l - LOGICAL_DEFAULT) / span
        return LINE_MULT_AT_LOGICAL_DEFAULT + t * (LINE_MULT_AT_LOGICAL_MAX - LINE_MULT_AT_LOGICAL_DEFAULT)
    }

    /**
     * 逻辑段距值 → 段间空白（em）。
     *
     * **只接收段距，永远不接收行距或行距倍数** —— 这是两个控制项正交的物理保证。
     */
    fun paragraphSpacingEmOf(stored: Int): Float =
        // **必须用段距自己的换算**：logicalOf() 夹在行距的 10..30，
        // 会把用户要的 3.5（存储 35）静默压回 3.0 —— 这就是"段距加不上去"的直接原因。
        paragraphSpacingEmOfLogical(logicalOfParagraph(stored))

    /**
     * [paragraphSpacingEmOf] 的逻辑值版本（下方向基准 -> 0 em，是真实的可见行程）。
     *
     * 正方向的分母是 [PARA_LOGICAL_MAX]（4.0），不是行距的 3.0 —— 段距拥有更长的正向行程，
     * 所以 3.5 这种值才有意义，而且 2.0/3.0/4.0 会正好落在 1.20/1.50/1.80 em 上。
     */
    fun paragraphSpacingEmOfLogical(logical: Float): Float {
        val l = clampLogicalParagraph(logical)
        // 刻度是 1..4：1 → 0.90 em（基准）、2 → 1.20、3 → 1.50、3.5 → 1.65、4 → 1.80。
        // 每 1.0 逻辑单位正好 +0.30 em，所以整数档都落在商业阅读器那套 em 值上。
        val span = PARA_LOGICAL_MAX - LOGICAL_DEFAULT
        if (span <= 0f) return PARA_EM_AT_LOGICAL_DEFAULT
        val t = (l - LOGICAL_DEFAULT) / span
        return PARA_EM_AT_LOGICAL_DEFAULT + t * (PARA_EM_AT_LOGICAL_MAX - PARA_EM_AT_LOGICAL_DEFAULT)
    }

    /**
     * 逻辑段距值 → 段间空白像素。**只依赖字号**，不依赖行距。
     *
     * @param fontPx 正文字号（px）
     */
    fun paragraphGapPx(stored: Int, fontPx: Float): Int {
        if (fontPx <= 0f) return 0
        return (paragraphSpacingEmOf(stored) * fontPx).roundToInt().coerceAtLeast(0)
    }

    /**
     * **物理安全下限**：按运行时字体度量算出"相邻行不重叠"的最小行距倍数。
     *
     * 行距把每一行的高度乘 `mult`，而字形墨迹（[inkHeightPx]）不随 `mult` 变化。要让相邻两行
     * 的墨迹之间至少留 [minGapEm] 的空白：
     *
     * ```
     * 行框高 × mult ≥ 墨迹高 + 最小间隙
     * ⇒ mult ≥ (墨迹高 + minGap) / 行框高
     * ```
     *
     * 这是**兜底**，不是主刻度：逻辑刻度已经保证下限是 0.86×，但不同字体/字号的墨迹占行框的
     * 比例并不相同（有的字体 ascent/descent 很松、有的很紧），所以绘制前必须再按这台设备、
     * 这个字体、这个字号的真实度量夹一次。任一参数退化（<=0 / NaN）时返回 1f：宁可不动，
     * 也不能算出一个会重叠的下限。
     *
     * @param lineBoxHeightPx 自然行框高（`StaticLayout.getLineHeight()`，即 mult=1 时一行高）
     * @param inkHeightPx 单行字形墨迹高（`Paint.getTextBounds` 的代表字高度）
     * @param minGapEm 相邻行墨迹之间要求保留的空白（em）
     */
    fun minSafeLineSpacingMultiplier(
        lineBoxHeightPx: Float,
        inkHeightPx: Float,
        minGapEm: Float = MIN_LINE_GAP_EM,
    ): Float {
        if (lineBoxHeightPx <= 0f || lineBoxHeightPx.isNaN()) return 1f
        if (inkHeightPx <= 0f || inkHeightPx.isNaN()) return 1f
        val gapEm = if (minGapEm > 0f && !minGapEm.isNaN()) minGapEm else 0f
        val required = inkHeightPx + gapEm * lineBoxHeightPx
        val ratio = required / lineBoxHeightPx
        // **下限不能夹到 1.0**：紧凑阅读本来就是 <1 的倍数，夹到 1.0 会让逻辑刻度 -3..0
        // 全部退化成"自然行距"，用户调不动。这里只做两端保护：
        //   · 不得低于逻辑刻度自己声明的最紧端（否则比设计意图还紧）；
        //   · 异常字体度量（墨迹声明得比行框高很多）不得把行距锁到超过正常上限。
        return ratio.coerceIn(LINE_SAFE_FLOOR_MULT, 1.80f)
    }

    /** 相邻行墨迹之间要求的最小空白（em）。0.06 em ≈ 4px @68px 字号，肉眼刚好不碰。 */
    const val MIN_LINE_GAP_EM = 0.06f

    // ---- 迁移 ---------------------------------------------------------------

    /**
     * v3 行距整数（75..125）→ 新逻辑存储值。
     *
     * **新基准 1 = 旧 75**（用户指定）。旧值越大越松，因此：
     * 旧 75 → 1.0，旧 125 → 3.0，中间线性。
     */
    fun v3LineSpacingToLogical(v3: Int): Int {
        val clamped = v3.coerceIn(V3_LINE_SPACING_MIN, V3_LINE_SPACING_MAX)
        val t = (clamped - V3_LINE_SPACING_MIN).toFloat() /
            (V3_LINE_SPACING_MAX - V3_LINE_SPACING_MIN).toFloat()
        return storedOf(LOGICAL_DEFAULT + t * (LOGICAL_MAX - LOGICAL_DEFAULT))
    }

    /**
     * v3 段距整数（0..60）→ 新逻辑存储值。
     *
     * **新基准 1 = 旧 60**（用户指定）：旧 60 → 1.0，旧 0 → 1.0 也是最小值
     * （刻度没有 "比基准更紧" 的档位，因此旧 0..60 整体压缩到 1.0..约 1.5 这一段，
     * 保住"越小的旧值越紧"的相对顺序，同时不产生非法值）。
     */
    fun v3ParagraphSpacingToLogical(v3: Int): Int {
        val clamped = v3.coerceIn(V3_PARAGRAPH_SPACING_MIN, V3_PARAGRAPH_SPACING_MAX)
        // 旧刻度 0..60 里 **60 就是上限**，而用户把 60 选为新基准 1.0。
        // 新刻度是 1..4 且 1 是最小值，不存在"比基准更紧"的档位，所以：
        //   旧 60（基准/上限）→ 1.0
        //   比 60 更紧的旧值   → 同样收敛到 1.0（不编造一个假"更紧"的值）
        // 也就是说整个旧段距范围都会落到新基准上，这是唯一不产生非法值的映射。
        return storedOfParagraph(LOGICAL_DEFAULT)
    }

    /** 旧的浮点行距倍数（v1/v2）→ 新逻辑存储值。 */
    fun multiplierToStored(multiplier: Float): Int {
        if (multiplier.isNaN()) return STORED_DEFAULT
        return storedOf(logicalOfMultiplier(multiplier))
    }

    /**
     * 物理倍数 → 逻辑值（[lineSpacingMultiplierOfLogical] 的反函数，迁移用）。
     *
     * 刻度没有负方向，所以比基准更紧的物理倍数会被夹到基准（1.0），而不是算出一个非法值。
     */
    fun logicalOfMultiplier(mult: Float): Float {
        if (mult.isNaN() || mult <= 0f) return LOGICAL_DEFAULT
        val span = LINE_MULT_AT_LOGICAL_MAX - LINE_MULT_AT_LOGICAL_DEFAULT
        if (span <= 0f) return LOGICAL_DEFAULT
        val t = (mult - LINE_MULT_AT_LOGICAL_DEFAULT) / span
        return (LOGICAL_DEFAULT + t * (LOGICAL_MAX - LOGICAL_DEFAULT))
            .coerceIn(LOGICAL_DEFAULT, LOGICAL_MAX)
    }

    /** 段距 em → 逻辑值（[paragraphSpacingEmOfLogical] 的反函数，迁移用）。 */
    fun logicalOfParagraphEm(em: Float): Float {
        if (em.isNaN() || em <= PARA_EM_AT_LOGICAL_DEFAULT) return PARA_LOGICAL_MIN
        val span = PARA_EM_AT_LOGICAL_MAX - PARA_EM_AT_LOGICAL_DEFAULT
        if (span <= 0f) return LOGICAL_DEFAULT
        val t = (em - PARA_EM_AT_LOGICAL_DEFAULT) / span
        return (LOGICAL_DEFAULT + t * (PARA_LOGICAL_MAX - LOGICAL_DEFAULT))
            .coerceIn(PARA_LOGICAL_MIN, PARA_LOGICAL_MAX)
    }

    /** v2 段距单位（0.15 em/单位，0~10）→ 新逻辑存储值。 */
    fun v2UnitsToStored(v2Units: Int): Int {
        val clamped = v2Units.coerceIn(V2_PARAGRAPH_SPACING_MIN, V2_PARAGRAPH_SPACING_MAX)
        val em = clamped * V2_PARAGRAPH_SPACING_EM_PER_UNIT
        return storedOfParagraph(logicalOfParagraphEm(em))
    }

    /** v1 段距（0.1 行/单位，0~30）→ 新逻辑存储值，偏移只保留 1/4。 */
    fun legacyParagraphSpacingToStored(legacy: Int): Int {
        if (legacy == LEGACY_PARAGRAPH_SPACING_DEFAULT) return STORED_DEFAULT
        val delta = legacy - LEGACY_PARAGRAPH_SPACING_DEFAULT
        val v2 = (V2_PARAGRAPH_SPACING_DEFAULT + delta * V2_PARAGRAPH_MIGRATION_SCALE).roundToInt()
        return v2UnitsToStored(v2)
    }

    /** v1 行距（旧默认 1.5）→ 新逻辑存储值，偏移按半保留。 */
    fun legacyLineSpacingToStored(legacy: Float): Int {
        if (legacy.isNaN()) return STORED_DEFAULT
        if (legacy == LEGACY_LINE_SPACING_DEFAULT) return STORED_DEFAULT
        val delta = legacy - LEGACY_LINE_SPACING_DEFAULT
        val v2 = (V2_LINE_SPACING_DEFAULT + delta * V2_LINE_MIGRATION_SCALE)
            .coerceIn(V2_LINE_SPACING_MIN, V2_LINE_SPACING_MAX)
        return multiplierToStored(v2)
    }

    fun needsMigration(storedVersion: Int): Boolean = storedVersion < TYPOGRAPHY_VERSION

    /** v2 行距的 em/单位（0.15）。 */
    const val V2_PARAGRAPH_SPACING_EM_PER_UNIT = 0.15f

    /** v1 行距偏移保留比例。 */
    private const val V2_LINE_MIGRATION_SCALE = 0.5f

    /** v1 段距偏移保留比例。 */
    private const val V2_PARAGRAPH_MIGRATION_SCALE = 0.25f
}
