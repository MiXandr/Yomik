package eu.kanade.tachiyomi.ui.novels.reader

import eu.kanade.tachiyomi.ui.novels.reader.TypographyChangeKind.Kind
import eu.kanade.tachiyomi.ui.novels.reader.TypographyChangeKind.LayoutParams
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * 守住局部重排架构的**正确性闸门**。
 *
 * 这个判定决定"能否复用旧断行、只重算几何"。判错的后果不是性能问题，而是**渲染事故**：
 * 用旧断行去画新字号 → 文字重叠、错位、缺字。
 *
 * 开发中这里出过真实缺陷：判定写在"把新参数写进字段"之后，导致 `new.width == this.width`
 * 自己和自己比恒为 true，字号变化被误判成几何变化。这个测试就是为了让同样的错误不可能再犯。
 */
class TypographyChangeKindTest {

    /** 基准参数快照。 */
    private fun base() = LayoutParams(
        fontPx = 47.25f,
        typefaceId = "DEFAULT",
        contentWidth = 954,
        alignment = "NORMAL",
        firstLineIndent = 2,
        letterSpacingEm = 0.06f,
        lineSpacing = 1.0f,
        paragraphSpacing = 30,
    )

    // ---- 1) 几何变化：可以走快速路径 ---------------------------------------

    @Test
    fun `line spacing change alone is geometry only`() {
        val kind = TypographyChangeKind.classify(base(), base().copy(lineSpacing = 1.3f))
        assertEquals(Kind.GEOMETRY_ONLY, kind, "行距变化不该触发文字重排")
    }

    @Test
    fun `paragraph spacing change alone is geometry only`() {
        val kind = TypographyChangeKind.classify(base(), base().copy(paragraphSpacing = 60))
        assertEquals(Kind.GEOMETRY_ONLY, kind, "段距变化不该触发文字重排")
    }

    @Test
    fun `line and paragraph spacing changing together is still geometry only`() {
        val kind = TypographyChangeKind.classify(
            base(),
            base().copy(lineSpacing = 1.25f, paragraphSpacing = 5),
        )
        assertEquals(Kind.GEOMETRY_ONLY, kind)
    }

    @Test
    fun `identical params need no relayout at all`() {
        assertEquals(Kind.NOTHING, TypographyChangeKind.classify(base(), base()))
    }

    // ---- 2) 断行变化：必须完整重建（核心） --------------------------------

    @Test
    fun `font size change forces a full relayout`() {
        // 最重要的一条：字号变了，每行放几个字就变了，旧断行缓存必须作废。
        val kind = TypographyChangeKind.classify(base(), base().copy(fontPx = 39.375f))
        assertEquals(Kind.FULL_RELAYOUT, kind, "字号变化必须完整重排，否则文字会重叠")
    }

    @Test
    fun `width change forces a full relayout`() {
        // 左右边距 / 横竖屏切换都会改文本列宽。
        assertEquals(
            Kind.FULL_RELAYOUT,
            TypographyChangeKind.classify(base(), base().copy(contentWidth = 700)),
        )
    }

    @Test
    fun `typeface change forces a full relayout`() {
        assertEquals(
            Kind.FULL_RELAYOUT,
            TypographyChangeKind.classify(base(), base().copy(typefaceId = "serif")),
        )
    }

    @Test
    fun `alignment change forces a full relayout`() {
        assertEquals(
            Kind.FULL_RELAYOUT,
            TypographyChangeKind.classify(base(), base().copy(alignment = "CENTER")),
        )
    }

    @Test
    fun `first line indent change forces a full relayout`() {
        // 缩进会改变首行的宽度预算，进而改变整段断行。
        assertEquals(
            Kind.FULL_RELAYOUT,
            TypographyChangeKind.classify(base(), base().copy(firstLineIndent = 4)),
        )
    }

    @Test
    fun `letter spacing change forces a full relayout`() {
        // 字间距直接影响每行能放几个字。
        assertEquals(
            Kind.FULL_RELAYOUT,
            TypographyChangeKind.classify(base(), base().copy(letterSpacingEm = 0.12f)),
        )
    }

    // ---- 3) 组合变化：断行项优先（不能被子类判成几何变化） ----------------

    @Test
    fun `font size and line spacing changing together forces a full relayout`() {
        // 关键回归：如果判定先看行距、再看字号，这种组合会被错判成"只需重算几何"，
        // 于是用旧断行画新字号 —— 正是那个真实缺陷。
        val kind = TypographyChangeKind.classify(
            base(),
            base().copy(fontPx = 39.375f, lineSpacing = 1.4f),
        )
        assertEquals(Kind.FULL_RELAYOUT, kind, "字号+行距同变必须以字号为准，走完整重排")
    }

    @Test
    fun `width and paragraph spacing changing together forces a full relayout`() {
        val kind = TypographyChangeKind.classify(
            base(),
            base().copy(contentWidth = 800, paragraphSpacing = 10),
        )
        assertEquals(Kind.FULL_RELAYOUT, kind)
    }

    // ---- 4) 与快速路径的组合判定 ------------------------------------------

    @Test
    fun `sameLineBreaking ignores spacing but nothing else`() {
        // 直接校验底层判据：只有行距/段距变化时，"断行相同"必须为 true。
        val a = base()
        val b = base().copy(lineSpacing = 1.45f, paragraphSpacing = 0)
        assertEquals(true, TypographyChangeKind.sameLineBreaking(a, b))

        // 任何一个断行维度变了，都必须为 false。
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(fontPx = 50f)))
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(contentWidth = 900)))
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(typefaceId = "serif")))
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(alignment = "CENTER")))
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(firstLineIndent = 0)))
        assertEquals(false, TypographyChangeKind.sameLineBreaking(a, a.copy(letterSpacingEm = 0f)))
    }

    @Test
    fun `every range of the shipped line spacing slider stays geometry only`() {
        // 行距滑块 0.75..1.25 的任意两档之间切换，都不得触发文字重排（这是"行距零重排"的保证）。
        // 与基准值相同时是 NOTHING（连几何都不用算），其余一律 GEOMETRY_ONLY。
        val base = base()
        var v = 0.75f
        while (v <= 1.25f + 1e-4f) {
            val kind = TypographyChangeKind.classify(base, base.copy(lineSpacing = v))
            val expected = if (v == base.lineSpacing) Kind.NOTHING else Kind.GEOMETRY_ONLY
            assertEquals(expected, kind, "行距 $v 被误判")
            v += 0.05f
        }
    }

    @Test
    fun `every range of the shipped paragraph spacing slider stays geometry only`() {
        // 段距滑块 0..60 同理。
        val base = base()
        for (p in 0..60) {
            val kind = TypographyChangeKind.classify(base, base.copy(paragraphSpacing = p))
            val expected = if (p == base.paragraphSpacing) Kind.NOTHING else Kind.GEOMETRY_ONLY
            assertEquals(expected, kind, "段距 $p 被误判")
        }
    }

    // ---- 5) 真实缺陷回归（审计 R18） ---------------------------------------

    @Test
    fun `a stable font id keeps the geometry path open when only spacing changes`() {
        // 缺陷 R-01：曾经用 `Typeface.toString()` 当字体标识，那是 Object 默认实现，
        // 是否稳定取决于平台是否缓存 Typeface 实例。一旦不稳定，每次 setContent 都会判成
        // "字体变了" → 恒 FULL_RELAYOUT → 行距滑块退化为整章重建。
        //
        // 现在真正的判据是「族名 + style 位」（NovelPagedView.stableTypefaceId）。
        // 这里用同样的构造方式断言：字体标识相同 + 只有行距变化 ⇒ 必须仍可走几何快速路径。
        val serifId = "serif/s0b0i0"
        val base = base().copy(typefaceId = serifId)
        val kind = TypographyChangeKind.classify(base, base.copy(lineSpacing = 1.4f))
        assertEquals(Kind.GEOMETRY_ONLY, kind, "字体未变时，行距变化必须能走几何快速路径")
    }

    @Test
    fun `an unstable font id destroys the geometry path - documents why the id must be stable`() {
        // 反证：如果字体标识每次都不一样（旧 toString 的行为），行距滑块就永远走不了快速路径。
        // 这条测试把"为什么必须用稳定标识"钉死在测试里，而不是只写在注释中。
        val base = base().copy(typefaceId = "android.graphics.Typeface@bb3a13a0")
        val now = base.copy(
            typefaceId = "android.graphics.Typeface@cc9e51b7",
            lineSpacing = 1.4f,
        )
        assertEquals(Kind.FULL_RELAYOUT, TypographyChangeKind.classify(base, now))
    }
}
