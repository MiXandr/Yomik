package eu.kanade.tachiyomi.ui.novels.reader

/**
 * 判定一次排版参数变化能否走「只重算几何」的快速路径。
 *
 * ## 为什么单独抽出来并加单测
 *
 * 这是整个局部重排架构的**正确性闸门**：
 *
 * - 走快速路径 ⇒ 复用每段缓存的「自然断行」（`setLineSpacing(0f,1f)` 的结果），只按倍数换算
 *   高度。**前提是断行没变**。
 * - 一旦断行真的变了（字号/字体/宽度/对齐/缩进/字间距），却仍然走快速路径，就会**用旧断行
 *   去画新参数** —— 直接后果是文字重叠、错位、缺字。这不是性能问题，是渲染事故。
 *
 * 开发过程中这里出过一个真实缺陷：判定写在"把新参数写进字段"之后，于是
 * `horizontalPadding == hPad` 变成自己和自己比、恒为 true，字号变化被误判成几何变化。
 * 把判定抽成纯函数后，就不可能再出现这种顺序问题，并且可以用单测把闸门钉死。
 */
object TypographyChangeKind {

    /** 一次 [LayoutParams] 变化对排版的影响级别。 */
    enum class Kind {
        /** 什么都没变：不需要任何重排。 */
        NOTHING,

        /** 只有行距/段距变了：断行不变，**只重算几何**即可（微秒级）。 */
        GEOMETRY_ONLY,

        /** 断行会变（字号/字体/宽度/对齐/缩进/字间距）：必须完整重建文档。 */
        FULL_RELAYOUT,
    }

    /**
     * 影响排版的一组参数快照。只包含**决定断行与否**的那些维度，以及行距/段距。
     *
     * @param fontPx 正文字号（px）
     * @param typefaceId 字体标识（同一 Typeface 用同一值比较）
     * @param contentWidth 文本列宽（px）
     * @param alignment 对齐方式
     * @param firstLineIndent 首行缩进全角空格数
     * @param letterSpacingEm 字间距（em）
     * @param lineSpacing 行距倍数
     * @param paragraphSpacing 段落间距（单位值）
     */
    data class LayoutParams(
        val fontPx: Float,
        val typefaceId: String,
        val contentWidth: Int,
        val alignment: String,
        val firstLineIndent: Int,
        val letterSpacingEm: Float,
        val lineSpacing: Float,
        val paragraphSpacing: Int,
    )

    /** 决定**断行**的参数是否一致（这些一变，断行结果就不同）。 */
    fun sameLineBreaking(a: LayoutParams, b: LayoutParams): Boolean =
        a.fontPx == b.fontPx &&
            a.typefaceId == b.typefaceId &&
            a.contentWidth == b.contentWidth &&
            a.alignment == b.alignment &&
            a.firstLineIndent == b.firstLineIndent &&
            a.letterSpacingEm == b.letterSpacingEm

    /**
     * 判定一次变化属于哪一类。
     *
     * 顺序很重要：**先判断行相关**，再判行距/段距。这样"字号和行距同时变"会正确地归类为
     * [Kind.FULL_RELAYOUT]（必须重建），而不会被行距那一条抢先判成几何变化。
     */
    fun classify(old: LayoutParams, new: LayoutParams): Kind {
        val lineBreakingSame = sameLineBreaking(old, new)
        val geometrySame = old.lineSpacing == new.lineSpacing &&
            old.paragraphSpacing == new.paragraphSpacing

        return when {
            lineBreakingSame && geometrySame -> Kind.NOTHING
            lineBreakingSame -> Kind.GEOMETRY_ONLY
            else -> Kind.FULL_RELAYOUT
        }
    }
}
