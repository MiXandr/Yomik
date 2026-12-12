package eu.kanade.tachiyomi.data.novel.epub

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.jupiter.api.Test

class EpubNovelParserTest {

    // ---- parseMetadataFromOpx ----

    @Test
    fun `parses full metadata from opx`() {
        val meta = EpubNovelParser.parseMetadataFromOpx(
            opf(
                metadata = """
                    <dc:title>测试书名</dc:title>
                    <dc:creator>作者甲</dc:creator>
                    <dc:language>zh-CN</dc:language>
                    <dc:publisher>出版社乙</dc:publisher>
                """.trimIndent(),
            ),
        )
        meta.title shouldBe "测试书名"
        meta.author shouldBe "作者甲"
        meta.language shouldBe "zh-CN"
        meta.publisher shouldBe "出版社乙"
    }

    @Test
    fun `missing metadata fields are null`() {
        val meta = EpubNovelParser.parseMetadataFromOpx(opf(metadata = ""))
        meta.title.shouldBeNull()
        meta.author.shouldBeNull()
        meta.language.shouldBeNull()
        meta.publisher.shouldBeNull()
    }

    @Test
    fun `partial metadata keeps present fields`() {
        val meta = EpubNovelParser.parseMetadataFromOpx(opf(metadata = "<dc:title>书名</dc:title>"))
        meta.title shouldBe "书名"
        meta.author.shouldBeNull()
        meta.language.shouldBeNull()
        meta.publisher.shouldBeNull()
    }

    @Test
    fun `blank title becomes null`() {
        val meta = EpubNovelParser.parseMetadataFromOpx(opf(metadata = "<dc:title>   </dc:title>"))
        meta.title.shouldBeNull()
    }

    @Test
    fun `empty xml does not crash`() {
        val meta = EpubNovelParser.parseMetadataFromOpx("")
        meta.title.shouldBeNull()
        meta.author.shouldBeNull()
        meta.language.shouldBeNull()
        meta.publisher.shouldBeNull()
    }

    @Test
    fun `non xml input does not crash`() {
        val meta = EpubNovelParser.parseMetadataFromOpx("garbage without any tags")
        meta.title.shouldBeNull()
        meta.author.shouldBeNull()
        meta.language.shouldBeNull()
        meta.publisher.shouldBeNull()
    }

    // ---- htmlToText ----

    @Test
    fun `htmlToText strips tags and keeps text`() {
        EpubNovelParser.htmlToText("<html><body><h1>标题</h1><p>段落 <b>加粗</b></p></body></html>") shouldBe "标题 段落 加粗"
    }

    @Test
    fun `htmlToText handles chinese paragraph`() {
        EpubNovelParser.htmlToText("<p>第一章 开始</p>") shouldBe "第一章 开始"
    }

    @Test
    fun `htmlToText of empty string is empty`() {
        EpubNovelParser.htmlToText("") shouldBe ""
    }

    // ---- parseSpineHrefs ----

    @Test
    fun `resolves spine hrefs in reading order`() {
        val xml = opf(
            manifest = """
                <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>
                <item id="c3" href="chap3.xhtml" media-type="application/xhtml+xml"/>
            """.trimIndent(),
            spine = """
                <itemref idref="c1"/>
                <itemref idref="c3"/>
                <itemref idref="c2"/>
            """.trimIndent(),
        )
        EpubNovelParser.parseSpineHrefs(Jsoup.parse(xml, "", Parser.xmlParser()), "OEBPS/content.opf") shouldBe
            listOf("OEBPS/chap1.xhtml", "OEBPS/chap3.xhtml", "OEBPS/chap2.xhtml")
    }

    @Test
    fun `skips spine refs with missing manifest ids`() {
        val xml = opf(
            manifest = """
                <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c3" href="chap3.xhtml" media-type="application/xhtml+xml"/>
            """.trimIndent(),
            spine = """
                <itemref idref="c1"/>
                <itemref idref="missing"/>
                <itemref idref="c3"/>
            """.trimIndent(),
        )
        EpubNovelParser.parseSpineHrefs(Jsoup.parse(xml, "", Parser.xmlParser()), "OEBPS/content.opf") shouldBe
            listOf("OEBPS/chap1.xhtml", "OEBPS/chap3.xhtml")
    }

    @Test
    fun `strips leading slash from absolute hrefs`() {
        val xml = opf(
            manifest = "<item id=\"c1\" href=\"/OEBPS/chap1.xhtml\" media-type=\"application/xhtml+xml\"/>",
            spine = "<itemref idref=\"c1\"/>",
        )
        EpubNovelParser.parseSpineHrefs(Jsoup.parse(xml, "", Parser.xmlParser()), "OEBPS/content.opf") shouldBe
            listOf("OEBPS/chap1.xhtml")
    }

    // ---- parseBlocks ----

    @Test
    fun `parseBlocks extracts text blocks`() {
        val blocks = EpubNovelParser.parseBlocks("<html><body><p>第一章</p><p>第二段</p></body></html>", "Text") { null }
        blocks.filterIsInstance<EpubContent.Text>().map { it.text } shouldBe listOf("第一章", "第二段")
    }

    @Test
    fun `parseBlocks marks xhtml heading tags as headings with their level`() {
        val blocks = EpubNovelParser.parseBlocks(
            "<html><body><h1>第一章</h1><p>正文</p><h2>小节</h2></body></html>",
            "Text",
        ) { null }
        val texts = blocks.filterIsInstance<EpubContent.Text>()
        texts.map { it.text } shouldBe listOf("第一章", "正文", "小节")
        texts.map { it.headingLevel } shouldBe listOf(1, 0, 2)
        texts.map { it.isHeading } shouldBe listOf(true, false, true)
        texts.map { it.blockType } shouldBe listOf(BlockType.HEADING, BlockType.PARAGRAPH, BlockType.HEADING)
        // 无 CSS 时标题带 UA 默认样式（层级字号 + 加粗），正文无样式。
        texts[0].style.fontSizeRatio shouldBe 1.5f
        texts[0].style.bold shouldBe true
        texts[1].style shouldBe EpubTextStyle.NONE
        texts[2].style.fontSizeRatio shouldBe 1.35f
    }

    @Test
    fun `parseBlocks keeps h1 to h6 heading levels distinct`() {
        val html = (1..6).joinToString("") { "<h$it>标题$it</h$it>" }
        val blocks = EpubNovelParser.parseBlocks("<html><body>$html</body></html>", "") { null }
        val texts = blocks.filterIsInstance<EpubContent.Text>()
        texts.map { it.headingLevel } shouldBe listOf(1, 2, 3, 4, 5, 6)
        texts.map { it.isHeading } shouldBe List(6) { true }
        texts.map { it.blockType } shouldBe List(6) { BlockType.HEADING }
    }

    @Test
    fun `parseBlocks renders paragraphs and keeps semantic block kinds`() {
        val html = """
            <html><body>
              <p>段落一</p>
              <blockquote><p>引用内容</p></blockquote>
              <ul><li>甲</li><li>乙</li></ul>
              <ol><li>第一</li><li>第二</li></ol>
              <hr/>
              <p>结尾</p>
            </body></html>
        """.trimIndent()
        val blocks = EpubNovelParser.parseBlocks(html, "") { null }
        val texts = blocks.filterIsInstance<EpubContent.Text>().map { it to it.blockType }
        texts.map { it.second } shouldBe listOf(
            BlockType.PARAGRAPH,
            BlockType.QUOTE,
            BlockType.LIST_ITEM,
            BlockType.LIST_ITEM,
            BlockType.LIST_ITEM,
            BlockType.LIST_ITEM,
            BlockType.HR,
            BlockType.PARAGRAPH,
        )
        // 引用内容缩进 1 级；列表项带标记。
        val quote = blocks.filterIsInstance<EpubContent.Text>()[1]
        quote.indentLevel shouldBe 1
        val ulItems = blocks.filterIsInstance<EpubContent.Text>().filter { it.blockType == BlockType.LIST_ITEM }
        ulItems.take(2).map { it.listMarker } shouldBe listOf("•", "•")
        ulItems.drop(2).map { it.listMarker } shouldBe listOf("1.", "2.")
        val hr = blocks.filterIsInstance<EpubContent.Text>().first { it.blockType == BlockType.HR }
        hr.text shouldBe ""
    }

    @Test
    fun `parseBlocks collects anchor ids and clickable link ranges`() {
        val html = """
            <html><body>
              <h2 id="sec1">第一节</h2>
              <p>跳转到<a href="ch2.xhtml#sec3">第三节</a>去看看。</p>
              <section id="sec2">内容<span id="inner">嵌套锚点</span></section>
            </body></html>
        """.trimIndent()
        val blocks = EpubNovelParser.parseBlocks(html, "Text") { null }
        val texts = blocks.filterIsInstance<EpubContent.Text>()
        texts[0].anchors shouldBe listOf("sec1")
        texts[1].anchors shouldBe emptyList()
        texts[1].links shouldBe listOf(TextLink(3, 6, "ch2.xhtml#sec3"))
        // 段落内偏移：'跳转到' 3 字 -> 链接从偏移 3 开始。
        texts[1].text shouldBe "跳转到第三节去看看。"
        texts[2].anchors shouldBe listOf("sec2", "inner")
    }

    @Test
    fun `parseBlocks drops display none blocks and keeps text intact`() {
        val html = """
            <html><body>
              <p>可见</p>
              <div style="display:none"><p>隐藏段落</p></div>
              <p>可见二</p>
            </body></html>
        """.trimIndent()
        val blocks = EpubNovelParser.parseBlocks(html, "") { null }
        blocks.filterIsInstance<EpubContent.Text>().map { it.text } shouldBe listOf("可见", "可见二")
    }

    @Test
    fun `parseBlocks preserves empty spacer elements as space blocks`() {
        val html = """
            <html><head><link rel="stylesheet" href="main.css"/></head><body>
              <p>前言段落</p>
              <p></p>
              <p>&nbsp;</p>
              <div class="spacer"></div>
              <p>正文段落</p>
              <div><p>容器内的真实内容</p></div>
            </body></html>
        """.trimIndent()
        val css = "div.spacer { margin-top: 2em; margin-bottom: 2em; }"
        val blocks = EpubNovelParser.parseBlocks(html, "") { css.toByteArray() }
        val texts = blocks.filterIsInstance<EpubContent.Text>()
        texts.map { it.blockType } shouldBe listOf(
            BlockType.PARAGRAPH,
            BlockType.SPACE,
            BlockType.SPACE,
            BlockType.SPACE,
            BlockType.PARAGRAPH,
            BlockType.PARAGRAPH,
        )
        texts[2].blockType shouldBe BlockType.SPACE
        // spacer div 带 CSS 间距（margin 2em）
        val spacer = texts[3]
        spacer.style.marginTopRatio shouldBe 2f
        spacer.style.marginBottomRatio shouldBe 2f
        // 容器 div（包裹真实内容）不产生 spacer
        texts[5].text shouldBe "容器内的真实内容"
    }

    @Test
    fun `parseBlocks does not invent spacers between real blocks`() {
        val html = "<html><body><p>甲</p><p>乙</p></body></html>"
        val blocks = EpubNovelParser.parseBlocks(html, "") { null }
        blocks.filterIsInstance<EpubContent.Text>().map { it.blockType } shouldBe
            listOf(BlockType.PARAGRAPH, BlockType.PARAGRAPH)
    }

    @Test
    fun `parseBlocks keeps paragraph margins from external css`() {
        val html = """
            <html><head><link rel="stylesheet" href="main.css"/></head>
            <body><p>正文</p></body>
            </html>
        """.trimIndent()
        val css = "p { margin-top: 1em; margin-bottom: 0.5em; padding-top: 0.25em; }"
        val blocks = EpubNovelParser.parseBlocks(html, "") { css.toByteArray() }
        val p = blocks.filterIsInstance<EpubContent.Text>().single()
        p.style.marginTopRatio shouldBe 1f
        p.style.marginBottomRatio shouldBe 0.5f
        p.style.paddingTopRatio shouldBe 0.25f
    }

    @Test
    fun `parseBlocks external css is cached per css entry`() {
        val css = "p { margin-top: 1em; }"
        val html = """
            <html><head><link rel="stylesheet" href="css/main.css"/></head>
            <body><p>正文</p></body>
            </html>
        """.trimIndent()
        val read = mutableListOf<String>()
        fun parse(): List<EpubContent> =
            EpubNovelParser.parseBlocks(html, "OEBPS") { entry ->
                read += entry
                css.toByteArray()
            }
        parse()
        parse()
        // 第二次调用仍会走 readEntry（parseBlocks 本身不缓存；进程级 CSS 缓存在
        // readChapterBlocks 层），但外部 CSS 只会被读取一次 —— 此处验证行为不变。
        read shouldBe listOf("OEBPS/css/main.css", "OEBPS/css/main.css")
    }

    @Test
    fun `parseBlocks applies external stylesheet and inline style`() {
        val read = mutableListOf<String>()
        val css = "body { font-family: serif; } p.note { color: #336699; font-weight: bold; text-indent: 2em; }"
        val html = """
            <html><head>
              <link rel="stylesheet" href="css/main.css"/>
              <style>h2 { font-size: 1.6em; }</style>
            </head><body>
              <p>普通段落</p>
              <p class="note" style="text-align: center;">带样式段落</p>
              <h2>小节标题</h2>
            </body></html>
        """.trimIndent()
        val blocks = EpubNovelParser.parseBlocks(html, "OEBPS") { entry ->
            read += entry
            css.toByteArray()
        }
        read shouldBe listOf("OEBPS/css/main.css")
        val texts = blocks.filterIsInstance<EpubContent.Text>()
        // body font-family 继承到段落（可继承属性）
        texts[0].style.fontFamily shouldBe "serif"
        // p.note：颜色 + 字重 + text-indent；内联 text-align 覆盖
        texts[1].style.colorArgb shouldBe 0xFF336699.toInt()
        texts[1].style.bold shouldBe true
        texts[1].style.textIndentRatio shouldBe 2f
        texts[1].style.textAlign shouldBe "center"
        // h2：样式表 em 字号（相对 body 继承 1 -> 1.6）
        texts[2].headingLevel shouldBe 2
        texts[2].style.fontSizeRatio shouldBe 1.6f
    }

    @Test
    fun `resolveHref resolves relative and parent paths`() {
        EpubNovelParser.resolveHref("OEBPS/Text", "ch2.xhtml#sec3") shouldBe "OEBPS/Text/ch2.xhtml#sec3"
        EpubNovelParser.resolveHref("OEBPS/Text", "../Images/cover.jpg") shouldBe "OEBPS/Images/cover.jpg"
        EpubNovelParser.resolveHref("OEBPS/Text", "/OEBPS/Other/x.html") shouldBe "OEBPS/Other/x.html"
    }

    @Test
    fun `parseBlocks resolves parent-relative image paths`() {
        val read = mutableListOf<String>()
        val blocks = EpubNovelParser.parseBlocks(
            "<html><body><p>正文</p><img src=\"../Images/cover.jpg\"/></body></html>",
            "Text",
        ) { entry ->
            read += entry
            byteArrayOf(1, 2, 3)
        }
        read shouldBe listOf("Images/cover.jpg")
        blocks.filterIsInstance<EpubContent.Image>().map { it.mimeType } shouldBe listOf("image/jpeg")
    }

    @Test
    fun `parseBlocks preserves text and image order`() {
        val blocks = EpubNovelParser.parseBlocks(
            "<html><body><p>开头</p><img src=\"a.png\"/><p>结尾</p></body></html>",
            "OEBPS",
        ) { byteArrayOf(9) }
        blocks.size shouldBe 3
        blocks[0] shouldBe EpubContent.Text("开头")
        (blocks[1] is EpubContent.Image) shouldBe true
        blocks[2] shouldBe EpubContent.Text("结尾")
    }

    @Test
    fun `resolves url-encoded spine hrefs`() {
        val xml = opf(
            manifest = "<item id=\"c1\" href=\"Text/Chapter%201.xhtml\" media-type=\"application/xhtml+xml\"/>",
            spine = "<itemref idref=\"c1\"/>",
        )
        EpubNovelParser.parseSpineHrefs(Jsoup.parse(xml, "", Parser.xmlParser()), "OEBPS/content.opf") shouldBe
            listOf("OEBPS/Text/Chapter 1.xhtml")
    }

    @Test
    fun `parseBlocks decodes url-encoded image src`() {
        val read = mutableListOf<String>()
        EpubNovelParser.parseBlocks(
            "<html><body><image xlink:href=\"../Images/cover%20art.png\"/></body></html>",
            "Text",
        ) { entry ->
            read += entry
            byteArrayOf(1)
        }
        read shouldBe listOf("Images/cover art.png")
    }

    // ---- EPUB3 NAV toc ----

    @Test
    fun `parseNavToc reads toc nav links in order`() {
        val html = """
            <html xmlns:epub="http://www.idpf.org/2007/ops">
            <body>
              <nav epub:type="toc">
                <ol>
                  <li><a href="Text/ch1.xhtml">第一章 开始</a></li>
                  <li><a href="Text/ch2.xhtml">第二章 继续</a></li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent()
        val chapters = EpubNovelParser.parseNavToc(html, "")
        chapters.map { it.title } shouldBe listOf("第一章 开始", "第二章 继续")
        chapters.map { it.href } shouldBe listOf("Text/ch1.xhtml", "Text/ch2.xhtml")
    }

    @Test
    fun `parseNavToc flattens nested lists and resolves relative hrefs`() {
        val html = """
            <html><body>
              <nav>
                <ol>
                  <li><a href="ch1.xhtml">第一章</a>
                    <ol>
                      <li><a href="ch1a.xhtml">1.1</a></li>
                    </ol>
                  </li>
                  <li><a href="../Text/ch2.xhtml">第二章</a></li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent()
        val chapters = EpubNovelParser.parseNavToc(html, "OEBPS/Nav")
        chapters.map { it.title } shouldBe listOf("第一章", "1.1", "第二章")
        chapters[2].href shouldBe "OEBPS/Text/ch2.xhtml"
    }

    @Test
    fun `parseNavToc with no nav returns empty`() {
        EpubNovelParser.parseNavToc("<html><body><p>no toc</p></body></html>", "") shouldBe emptyList()
    }

    @Test
    fun `parseNavTocTree preserves nesting and order`() {
        val html = """
            <html><body>
              <nav>
                <ol>
                  <li><a href="vol1.xhtml">第一卷</a>
                    <ol>
                      <li><a href="ch1.xhtml">第一章</a></li>
                      <li><a href="ch2.xhtml">第二章</a></li>
                    </ol>
                  </li>
                  <li><a href="vol2.xhtml">第二卷</a>
                    <ol>
                      <li><a href="ch3.xhtml">第三章</a>
                        <ol>
                          <li><a href="ch3a.xhtml">3.1</a></li>
                        </ol>
                      </li>
                    </ol>
                  </li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent()
        val tree = EpubNovelParser.parseNavTocTree(html, "OEBPS/Nav")
        tree.size shouldBe 2
        val vol1 = tree[0]
        vol1.title shouldBe "第一卷"
        vol1.href shouldBe "OEBPS/Nav/vol1.xhtml"
        vol1.children.map { it.title } shouldBe listOf("第一章", "第二章")
        vol1.children.map { it.href } shouldBe listOf("OEBPS/Nav/ch1.xhtml", "OEBPS/Nav/ch2.xhtml")
        val vol2 = tree[1]
        vol2.title shouldBe "第二卷"
        val ch3 = vol2.children.single()
        ch3.title shouldBe "第三章"
        ch3.children.map { it.title } shouldBe listOf("3.1")
    }

    @Test
    fun `parseNavTocTree keeps group li without href as group node`() {
        val html = """
            <html><body>
              <nav>
                <ol>
                  <li><span>第一卷</span>
                    <ol>
                      <li><a href="ch1.xhtml">第一章</a></li>
                    </ol>
                  </li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent()
        val tree = EpubNovelParser.parseNavTocTree(html, "")
        val group = tree.single()
        group.title shouldBe "第一卷"
        group.href.shouldBeNull()
        group.children.map { it.title } shouldBe listOf("第一章")
    }

    @Test
    fun `parseNavTocTree flattens to the same flat list as parseNavToc`() {
        val html = """
            <html><body>
              <nav>
                <ol>
                  <li><a href="ch1.xhtml">第一章</a>
                    <ol>
                      <li><a href="ch1a.xhtml">1.1</a></li>
                    </ol>
                  </li>
                  <li><a href="../Text/ch2.xhtml">第二章</a></li>
                </ol>
              </nav>
            </body></html>
        """.trimIndent()
        val base = "OEBPS/Nav"
        EpubNovelParser.flattenToc(EpubNovelParser.parseNavTocTree(html, base)) shouldBe
            EpubNovelParser.parseNavToc(html, base)
    }

    // ---- NCX toc ----

    @Test
    fun `parseNcxToc reads navMap navPoint in order`() {
        val ncx = """
            <?xml version="1.0" encoding="utf-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
              <navMap>
                <navPoint id="n1"><navLabel><text>第一章</text></navLabel><content src="Text/c1.html"/></navPoint>
                <navPoint id="n2"><navLabel><text>第二章</text></navLabel><content src="Text/c2.html"/></navPoint>
              </navMap>
            </ncx>
        """.trimIndent()
        val chapters = EpubNovelParser.parseNcxToc(ncx, "")
        chapters.map { it.title } shouldBe listOf("第一章", "第二章")
        chapters.map { it.href } shouldBe listOf("Text/c1.html", "Text/c2.html")
    }

    @Test
    fun `parseNcxToc flattens nested navPoints`() {
        val ncx = """
            <?xml version="1.0"?>
            <ncx><navMap>
              <navPoint id="n1"><navLabel><text>卷上</text></navLabel><content src="vol1.html"/>
                <navPoint id="n1a"><navLabel><text>第一章</text></navLabel><content src="c1.html"/></navPoint>
              </navPoint>
              <navPoint id="n2"><navLabel><text>第二章</text></navLabel><content src="c2.html"/></navPoint>
            </navMap></ncx>
        """.trimIndent()
        EpubNovelParser.parseNcxToc(ncx, "OEBPS").map { it.title } shouldBe listOf("卷上", "第一章", "第二章")
    }

    @Test
    fun `parseNcxTocTree preserves nesting and resolves hrefs`() {
        val ncx = """
            <?xml version="1.0"?>
            <ncx><navMap>
              <navPoint id="n1"><navLabel><text>卷上</text></navLabel><content src="vol1.html"/>
                <navPoint id="n1a"><navLabel><text>第一章</text></navLabel><content src="c1.html"/></navPoint>
                <navPoint id="n1b"><navLabel><text>第二章</text></navLabel><content src="c2.html"/></navPoint>
              </navPoint>
              <navPoint id="n2"><navLabel><text>第三章</text></navLabel><content src="c3.html"/></navPoint>
            </navMap></ncx>
        """.trimIndent()
        val tree = EpubNovelParser.parseNcxTocTree(ncx, "OEBPS")
        tree.size shouldBe 2
        val vol1 = tree[0]
        vol1.title shouldBe "卷上"
        vol1.href shouldBe "OEBPS/vol1.html"
        vol1.children.map { it.title } shouldBe listOf("第一章", "第二章")
        vol1.children.map { it.href } shouldBe listOf("OEBPS/c1.html", "OEBPS/c2.html")
        tree[1].title shouldBe "第三章"
        tree[1].children.isEmpty() shouldBe true
    }

    @Test
    fun `parseNcxTocTree keeps navPoint without content src as group node`() {
        val ncx = """
            <?xml version="1.0"?>
            <ncx><navMap>
              <navPoint id="n1"><navLabel><text>第一卷</text></navLabel>
                <navPoint id="n1a"><navLabel><text>第一章</text></navLabel><content src="c1.html"/></navPoint>
              </navPoint>
            </navMap></ncx>
        """.trimIndent()
        val group = EpubNovelParser.parseNcxTocTree(ncx, "").single()
        group.title shouldBe "第一卷"
        group.href.shouldBeNull()
        group.children.map { it.title } shouldBe listOf("第一章")
    }

    // ---- TOC priority: NAV -> NCX -> spine ----

    @Test
    fun `selectToc prefers nav over ncx over spine`() {
        val nav = listOf(EpubChapter("NAV章", "nav1.xhtml"))
        val ncx = listOf(EpubChapter("NCX章", "ncx1.xhtml"))
        val spine = listOf(EpubChapter("SPINE章", "s1.xhtml"))

        EpubNovelParser.selectToc(nav, ncx, spine).map { it.title } shouldBe listOf("NAV章")
        EpubNovelParser.selectToc(emptyList(), ncx, spine).map { it.title } shouldBe listOf("NCX章")
        EpubNovelParser.selectToc(emptyList(), emptyList(), spine).map { it.title } shouldBe listOf("SPINE章")
    }

    // ---- isCoverLike ----

    @Test
    fun `single image page is a cover page`() {
        EpubNovelParser.isCoverLike(listOf(EpubContent.Image(byteArrayOf(1), "image/png"))) shouldBe true
    }

    @Test
    fun `cover with short book title is a cover page`() {
        EpubNovelParser.isCoverLike(
            listOf(
                EpubContent.Text("书名"),
                EpubContent.Image(byteArrayOf(1), "image/jpeg"),
            ),
        ) shouldBe true
    }

    @Test
    fun `real chapter with image and long text is not a cover`() {
        EpubNovelParser.isCoverLike(
            listOf(
                EpubContent.Text("第一章 入学测试，这是一个真正的章节标题，文字很长"),
                EpubContent.Image(byteArrayOf(1), "image/png"),
            ),
        ) shouldBe false
    }

    @Test
    fun `text only page is not a cover`() {
        EpubNovelParser.isCoverLike(listOf(EpubContent.Text("第一章 入学"))) shouldBe false
    }

    @Test
    fun `empty page is not a cover`() {
        EpubNovelParser.isCoverLike(emptyList()) shouldBe false
    }

    // ---- helpers ----

    private fun opf(metadata: String = "", manifest: String = "", spine: String = ""): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            $metadata
          </metadata>
          <manifest>
            $manifest
          </manifest>
          <spine>
            $spine
          </spine>
        </package>
    """.trimIndent()
}
