package eu.kanade.tachiyomi.ui.novels.reader

import eu.kanade.tachiyomi.data.novel.epub.BlockType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType

class ReaderAnnotationUiLogicTest {

    @Test
    fun `hex parser accepts valid six digit colors with or without hash`() {
        assertEquals(0xFFFFE066.toInt(), ReaderAnnotationUiLogic.parseHexColor("#FFE066"))
        assertEquals(0xFF000000.toInt(), ReaderAnnotationUiLogic.parseHexColor("000000"))
        assertEquals("#FFFFFF", ReaderAnnotationUiLogic.formatHexColor(0xFFFFFFFF.toInt()))
        assertEquals("#012345", ReaderAnnotationUiLogic.formatHexColor(0xFF012345.toInt()))
    }

    @Test
    fun `hex parser rejects invalid input`() {
        assertNull(ReaderAnnotationUiLogic.parseHexColor("#FFF"))
        assertNull(ReaderAnnotationUiLogic.parseHexColor("GGGGGG"))
        assertNull(ReaderAnnotationUiLogic.parseHexColor("#GG0000"))
        assertNull(ReaderAnnotationUiLogic.parseHexColor(""))
    }

    @Test
    fun `anchor blocks match segment ordinal rules excluding space hr and images`() {
        val spec = ChapterSpec(
            index = 0,
            title = "Chapter",
            prevTitle = null,
            nextTitle = null,
            blocks = listOf(
                ChapterSpec.BlockSpec.Text("leading heading", blockType = BlockType.HEADING, isHeading = true, anchors = listOf("h1")),
                ChapterSpec.BlockSpec.Text("", blockType = BlockType.SPACE),
                ChapterSpec.BlockSpec.Image(null, 100, 100),
                ChapterSpec.BlockSpec.Hr,
                ChapterSpec.BlockSpec.Text("first body paragraph"),
                ChapterSpec.BlockSpec.Text("second body paragraph"),
            ),
        )
        val blocks = ReaderAnnotationUiLogic.anchorBlocksForSpec(spec)
        assertEquals(listOf(0, 1, 2), blocks.map { it.ordinal })
        assertEquals(listOf("leading heading", "first body paragraph", "second body paragraph"), blocks.map { it.rawText })
        assertEquals(listOf("h1"), blocks[0].elementIds)
    }

    @Test
    fun `candidate chapter prefers exact chapter key over stale hint`() {
        val chapters = listOf(
            ReaderChapter("C0", "book.txt", 0, 100),
            ReaderChapter("C1", "book.txt", 100, 250),
            ReaderChapter("C2", "book.txt", 250, 400),
        )
        val anchor = TextAnchorV1(
            chapterKey = "txt-b:250",
            chapterIndexHint = 0,
            startBlock = 0,
            startUtf16 = 3,
            endBlock = 0,
            endUtf16 = 8,
        )
        assertEquals(2, ReaderAnnotationUiLogic.candidateChapterIndex(anchor, NovelFormat.TXT, NovelType.SINGLE_FILE, chapters))
        assertEquals(
            1,
            ReaderAnnotationUiLogic.candidateChapterIndex(
                anchor.copy(chapterKey = "missing", chapterIndexHint = 1),
                NovelFormat.TXT,
                NovelType.SINGLE_FILE,
                chapters,
            ),
        )
    }

    @Test
    fun `chapter keys distinguish formats and epub content refs strip fragment`() {
        val epub = ReaderAnnotationUiLogic.chapterKeyFor(NovelFormat.EPUB, NovelType.SINGLE_FILE, "Text/ch.xhtml#p1", "a.epub", -1, 0)
        assertEquals("epub:Text/ch.xhtml#p1", epub)
        assertEquals("Text/ch.xhtml", ReaderAnnotationUiLogic.contentRefFor("Text/ch.xhtml#p1"))
        val txt = ReaderAnnotationUiLogic.chapterKeyFor(NovelFormat.TXT, NovelType.SINGLE_FILE, null, "book.txt", 4096, 0)
        assertTrue(txt.startsWith("txt-b:4096"))
    }
}
