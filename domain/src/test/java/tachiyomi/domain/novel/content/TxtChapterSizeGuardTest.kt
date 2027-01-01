package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.api.Test

class TxtChapterSizeGuardTest {

    @Test
    fun `chapter at limit is allowed and above limit is rejected before allocation`() {
        TxtNovelParser.requireMaterializableChapterSize(TxtNovelParser.MAX_CHAPTER_TEXT_BYTES)
        shouldThrow<ChapterTooLargeException> {
            TxtNovelParser.requireMaterializableChapterSize(TxtNovelParser.MAX_CHAPTER_TEXT_BYTES + 1)
        }
    }

    @Test
    fun `readChapterContent checks size before reading bytes from source`() {
        val limit = TxtNovelParser.MAX_CHAPTER_TEXT_BYTES
        val chapter = NovelChapterIndex(
            title = "正文",
            order = 0,
            startByte = 0L,
            endByte = limit + 1,
            encoding = "UTF-8",
        )
        val source = object : SeekableByteSource {
            override val size: Long get() = limit + 1
            override fun readRange(start: Long, length: Long): ByteArray {
                throw AssertionError("readRange must not be called for an oversized chapter")
            }
        }
        shouldThrow<ChapterTooLargeException> {
            TxtNovelParser.readChapterContent(source, chapter)
        }
    }

    @Test
    fun `paragraph splitter avoids line-list copy and matches reference output`() {
        // Mix of hard wraps, blank lines, indents, CRLF, closing quotes and short lines.
        val wide = "雨下得很大，街上没有行人，屋檐下的水声连成一片".repeat(2)
        val text = buildString {
            repeat(40) {
                appendLine(wide)
                appendLine("，他转身走进屋里。")
                appendLine()
                append("　　缩进段落").append(it).appendLine("。")
                appendLine("短行")
            }
        }
        val expected = referenceSplit(text)
        TxtParagraphs.split(text) shouldBe expected
        TxtParagraphs.split("") shouldBe referenceSplit("")
        TxtParagraphs.split("abc") shouldBe referenceSplit("abc")
    }

    private fun referenceSplit(text: String): List<String> {
        val lines = text.split('\n')
        var maxWidth = 0
        for (raw in lines) {
            val body = raw.trim()
            if (body.isNotEmpty()) maxWidth = maxOf(maxWidth, TxtParagraphs.displayWidth(body))
        }
        val wrapThreshold = if (maxWidth < 24) Int.MAX_VALUE else (maxWidth * 0.85f).toInt()
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var prevWidth = 0
        var prevEndsSentence = true
        fun flush() {
            if (sb.isNotEmpty()) {
                out += sb.toString()
                sb.setLength(0)
            }
        }
        for (raw in lines) {
            if (raw.isBlank()) {
                flush()
                prevEndsSentence = true
                prevWidth = 0
                continue
            }
            val indented = TxtParagraphs.hasLeadingIndent(raw)
            val body = raw.trim()
            if (body.isEmpty()) continue
            val merge = sb.isNotEmpty() && !indented && !prevEndsSentence && prevWidth >= wrapThreshold
            if (merge) sb.append(body) else {
                flush()
                sb.append(body)
            }
            prevWidth = TxtParagraphs.displayWidth(body)
            prevEndsSentence = TxtParagraphs.endsSentence(body)
        }
        flush()
        return out
    }
}
