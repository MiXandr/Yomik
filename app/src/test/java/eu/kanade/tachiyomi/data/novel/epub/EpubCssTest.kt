package eu.kanade.tachiyomi.data.novel.epub

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test

class EpubCssTest {

    // ---- parser ----

    @Test
    fun `parses rules with comments stripped`() {
        val rules = EpubCssParser.parse(
            """
            /* header */
            h1 { font-size: 2em; }
            p { margin-bottom: 1em; /* inline comment */ }
            """.trimIndent(),
        )
        rules.size shouldBe 2
        rules[0].selector shouldBe "h1"
        rules[0].declarations["font-size"] shouldBe "2em"
        rules[1].declarations["margin-bottom"] shouldBe "1em"
    }

    @Test
    fun `splits comma selectors into separate rules with source order`() {
        val rules = EpubCssParser.parse("h1, h2, .title { font-weight: bold; }")
        rules.map { it.selector } shouldBe listOf("h1", "h2", ".title")
        rules.map { it.order } shouldBe listOf(0, 1, 2)
    }

    @Test
    fun `drops unsupported selectors without failing the sheet`() {
        val rules = EpubCssParser.parse("p:hover { color: red; } div > p { margin: 0; } p { color: blue; }")
        rules.map { it.selector } shouldBe listOf("p")
    }

    @Test
    fun `declaration values with quotes and parens split correctly`() {
        val decls = EpubCssParser.parseDeclarations(
            "font-family: \"Times New Roman\", serif; background: url(a.png); color: rgb(1, 2, 3);",
        )
        decls["font-family"] shouldBe "\"Times New Roman\", serif"
        decls["background"] shouldBe "url(a.png)"
        decls["color"] shouldBe "rgb(1, 2, 3)"
    }

    @Test
    fun `specificity counts ids classes and elements`() {
        EpubCssParser.specificityOf("#id .cls div") shouldBe Triple(1, 1, 1)
        EpubCssParser.specificityOf(".a .b") shouldBe Triple(0, 2, 0)
        EpubCssParser.specificityOf("p") shouldBe Triple(0, 0, 1)
        EpubCssParser.specificityOf("*") shouldBe Triple(0, 0, 0)
    }

    // ---- matching + cascade ----

    @Test
    fun `matches elements classes ids and descendants`() {
        val doc = Jsoup.parse("<html><body><div id=\"a\" class=\"box\"><p class=\"inner\">x</p></div></body></html>")
        val div = doc.selectFirst("div")!!
        val p = doc.selectFirst("p")!!
        EpubCssParser.matches("div", div) shouldBe true
        EpubCssParser.matches(".box", div) shouldBe true
        EpubCssParser.matches("#a", div) shouldBe true
        EpubCssParser.matches("div.box#a", div) shouldBe true
        EpubCssParser.matches("div p", p) shouldBe true
        EpubCssParser.matches("body .inner", p) shouldBe true
        EpubCssParser.matches("p.box", p) shouldBe false
    }

    @Test
    fun `higher specificity wins over earlier rule`() {
        val doc = Jsoup.parse("<html><body><p class=\"x\">t</p></body></html>")
        val p = doc.selectFirst("p")!!
        val rules = EpubCssParser.parse("p { color: red; } p.x { color: blue; }")
        val style = EpubCssParser.computeStyle(p, rules, EpubTextStyle.NONE, 0)
        style.colorArgb shouldBe 0xFF0000FF.toInt()
    }

    @Test
    fun `inline style wins over stylesheet`() {
        val doc = Jsoup.parse("<html><body><p class=\"x\" style=\"color: green;\">t</p></body></html>")
        val p = doc.selectFirst("p")!!
        val rules = EpubCssParser.parse("p.x { color: red; }")
        val style = EpubCssParser.computeStyle(p, rules, EpubTextStyle.NONE, 0)
        style.colorArgb shouldBe 0xFF008000.toInt()
    }

    @Test
    fun `display none hides the block`() {
        val doc = Jsoup.parse("<html><body><p style=\"display: none\">t</p></body></html>")
        val p = doc.selectFirst("p")!!
        val style = EpubCssParser.computeStyle(p, emptyList(), EpubTextStyle.NONE, 0)
        style.hidden shouldBe true
    }

    // ---- properties ----

    @Test
    fun `font size converts px pt em percent and keywords`() {
        val inherited = EpubTextStyle(fontSizeRatio = 1f)
        val rules = EpubCssParser.parse(
            """
            .a { font-size: 24px; }
            .b { font-size: 12pt; }
            .c { font-size: 1.5em; }
            .d { font-size: 120%; }
            .e { font-size: x-large; }
            .f { font-size: larger; }
            """.trimIndent(),
        )
        val doc = Jsoup.parse(
            "<html><body><p class=\"a\"></p><p class=\"b\"></p><p class=\"c\"></p><p class=\"d\"></p><p class=\"e\"></p><p class=\"f\"></p></body></html>",
        )
        doc.select("p").map { EpubCssParser.computeStyle(it, rules, inherited, 0).fontSizeRatio } shouldBe
            listOf(24f / 16f, 12f * 4f / 3f / 16f, 1.5f, 1.2f, 1.5f, 1.2f)
    }

    @Test
    fun `heading UA defaults apply without css and css overrides them`() {
        val doc = Jsoup.parse("<html><body><h1></h1><h3 class=\"small\"></h3></body></html>")
        val h1 = doc.selectFirst("h1")!!
        val h3 = doc.selectFirst("h3")!!
        val style1 = EpubCssParser.computeStyle(h1, emptyList(), EpubTextStyle.NONE, 1)
        style1.fontSizeRatio shouldBe 1.5f
        style1.bold shouldBe true
        val rules = EpubCssParser.parse("h3.small { font-size: 1em; font-weight: normal; }")
        val style3 = EpubCssParser.computeStyle(h3, rules, EpubTextStyle.NONE, 3)
        style3.fontSizeRatio shouldBe 1f
        style3.bold shouldBe false
    }

    @Test
    fun `margin and indent parse as ratios to base font`() {
        val doc = Jsoup.parse("<html><body><p style=\"margin-bottom: 2em; text-indent: 1.5em;\">t</p></body></html>")
        val p = doc.selectFirst("p")!!
        val style = EpubCssParser.computeStyle(p, emptyList(), EpubTextStyle.NONE, 0)
        style.marginBottomRatio shouldBe 2f
        style.textIndentRatio shouldBe 1.5f
    }

    @Test
    fun `padding parses as ratios to base font`() {
        val doc = Jsoup.parse(
            "<html><body><p style=\"padding-top: 1em; padding-bottom: 0.5em; padding-left: 2em;\">t</p></body></html>",
        )
        val p = doc.selectFirst("p")!!
        val style = EpubCssParser.computeStyle(p, emptyList(), EpubTextStyle.NONE, 0)
        style.paddingTopRatio shouldBe 1f
        style.paddingBottomRatio shouldBe 0.5f
        style.paddingLeftRatio shouldBe 2f
    }

    @Test
    fun `margin and padding shorthand expand to four sides with longhand override`() {
        EpubCssParser.expandBoxShorthand("1em", null) shouldBe listOf(1f, 1f, 1f, 1f)
        EpubCssParser.expandBoxShorthand("1em 2em", null) shouldBe listOf(1f, 2f, 1f, 2f)
        EpubCssParser.expandBoxShorthand("1em 2em 3em", null) shouldBe listOf(1f, 2f, 3f, 2f)
        EpubCssParser.expandBoxShorthand("1em 2em 3em 4em", null) shouldBe listOf(1f, 2f, 3f, 4f)
        EpubCssParser.expandBoxShorthand("3em 0", null) shouldBe listOf(3f, 0f, 3f, 0f)
        EpubCssParser.expandBoxShorthand("bogus", null).shouldBeNull()

        val doc = Jsoup.parse(
            "<html><body><p style=\"margin: 1em 2em; padding: 3em 0 1em; margin-top: 5em;\">t</p></body></html>",
        )
        val p = doc.selectFirst("p")!!
        val style = EpubCssParser.computeStyle(p, emptyList(), EpubTextStyle.NONE, 0)
        // margin 简写 -> top/bottom=1em, left/right=2em；长写 margin-top 覆盖为 5em
        style.marginTopRatio shouldBe 5f
        style.marginBottomRatio shouldBe 1f
        style.marginLeftRatio shouldBe 2f
        // padding 简写 -> top=3em, left/right=0, bottom=1em
        style.paddingTopRatio shouldBe 3f
        style.paddingBottomRatio shouldBe 1f
        style.paddingLeftRatio shouldBe 0f
    }

    @Test
    fun `colors parse hex rgb and names`() {
        val doc = Jsoup.parse(
            "<html><body>" +
                "<p class=\"a\"></p><p class=\"b\"></p><p class=\"c\"></p><p class=\"d\"></p>" +
                "</body></html>",
        )
        val rules = EpubCssParser.parse(
            ".a { color: #abc; } .b { color: #112233; } .c { color: rgb(255, 0, 0); } .d { color: navy; }",
        )
        val styles = doc.select("p").map { EpubCssParser.computeStyle(it, rules, EpubTextStyle.NONE, 0).colorArgb }
        styles shouldBe listOf(0xFFAABBCC.toInt(), 0xFF112233.toInt(), 0xFFFF0000.toInt(), 0xFF000080.toInt())
    }

    @Test
    fun `unknown family falls back to generic and null`() {
        val doc = Jsoup.parse("<html><body><p class=\"a\"></p><p class=\"b\"></p></body></html>")
        val rules = EpubCssParser.parse(
            ".a { font-family: \"Songti SC\", serif; } .b { font-family: \"Noto Custom\"; }",
        )
        val styles = doc.select("p").map { EpubCssParser.computeStyle(it, rules, EpubTextStyle.NONE, 0) }
        styles[0].fontFamily shouldBe "serif"
        styles[1].fontFamily.shouldBeNull()
    }
}
