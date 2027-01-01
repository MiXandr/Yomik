package eu.kanade.tachiyomi.ui.novels.reader

import eu.kanade.tachiyomi.data.novel.epub.BlockType
import tachiyomi.domain.novel.annotation.AnchorBlock
import tachiyomi.domain.novel.annotation.ResolvedRawRange
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType

/** Pure helpers shared by the five reader selection features (unit-testable on the JVM). */
object ReaderAnnotationUiLogic {

    val highlightPresets: List<Int> = listOf(
        0xFFFFE066.toInt(),
        0xFF8CE99A.toInt(),
        0xFF74C0FC.toInt(),
        0xFFFAA2C1.toInt(),
        0xFFD0BFFF.toInt(),
    )

    val extendedPalette: List<Int> = listOf(
        0xFFFFE066.toInt(), 0xFFFFD43B.toInt(), 0xFFFAB005.toInt(), 0xFFFD7E14.toInt(),
        0xFFFF8787.toInt(), 0xFFF783AC.toInt(), 0xFFDA77F2.toInt(), 0xFFB197FC.toInt(),
        0xFF9775FA.toInt(), 0xFF748FFC.toInt(), 0xFF74C0FC.toInt(), 0xFF3BC9DB.toInt(),
        0xFF66D9E8.toInt(), 0xFF63E6BE.toInt(), 0xFF8CE99A.toInt(), 0xFFA9E34B.toInt(),
        0xFFC0EB75.toInt(), 0xFFE9FAC8.toInt(), 0xFFFFE8CC.toInt(), 0xFFFCC2D7.toInt(),
        0xFFE5DBFF.toInt(), 0xFFD0EBFF.toInt(), 0xFFC5F6FA.toInt(), 0xFFD8F5A2.toInt(),
    )

    fun parseHexColor(raw: String): Int? {
        val clean = raw.trim().removePrefix("#")
        if (clean.length != 6 || clean.any { it.digitToIntOrNull(16) == null }) return null
        val rgb = clean.toLong(16).toInt()
        return rgb or 0xFF000000.toInt()
    }

    fun formatHexColor(argb: Int): String = "#%06X".format(argb and 0x00FFFFFF)

    fun chapterKeyFor(
        format: NovelFormat,
        type: NovelType,
        internalHref: String?,
        filePath: String,
        byteStart: Int,
        fallbackIndex: Int,
    ): String = when {
        format == NovelFormat.EPUB -> "epub:${internalHref ?: filePath}"
        type == NovelType.SINGLE_FILE -> "txt-b:${byteStart.toLong()}"
        else -> "file:${filePath.ifBlank { fallbackIndex.toString() }}"
    }

    fun contentRefFor(internalHref: String?): String? = internalHref?.substringBefore('#')?.takeIf { it.isNotBlank() }

    /**
     * Returns text-segment ordinals identical to ChapterDoc.segments:
     * excludes BlockSpec.Hr, images, and BlockSpec.Text with BlockType.SPACE;
     * includes absorbed heading placeholders (they remain zero-height segments in the View).
     */
    fun anchorBlocksForSpec(spec: ChapterSpec?): List<AnchorBlock> {
        if (spec == null) return emptyList()
        val result = ArrayList<AnchorBlock>()
        var ordinal = 0
        for (block in spec.blocks) {
            if (block is ChapterSpec.BlockSpec.Text && block.blockType != BlockType.SPACE) {
                result += AnchorBlock(
                    ordinal = ordinal,
                    rawText = block.text.toString(),
                    elementIds = block.anchors,
                    selectable = true,
                )
                ordinal++
            }
        }
        return result
    }

    fun toViewRanges(ranges: List<ResolvedRawRange>, colorArgb: Int, markId: String = ""): List<SegmentRawRange> =
        ranges.filter { it.rawEnd > it.rawStart }.map {
            SegmentRawRange(
                segmentIndex = it.block,
                rawStart = it.rawStart,
                rawEnd = it.rawEnd,
                colorArgb = colorArgb,
                markId = markId,
            )
        }

    /** Locates candidate chapter index for an anchor; exact text verification still happens afterwards. */
    fun candidateChapterIndex(
        anchor: TextAnchorV1,
        novelFormat: NovelFormat,
        novelType: NovelType,
        chapters: List<ReaderChapter>,
    ): Int {
        if (chapters.isEmpty()) return -1
        val exactKey = chapters.withIndex().firstOrNull { (i, ch) ->
            chapterKeyFor(novelFormat, novelType, ch.internalHref, ch.filePath, ch.startOffset, i) == anchor.chapterKey
        }?.index ?: -1
        if (exactKey >= 0) return exactKey
        if (!anchor.contentRef.isNullOrBlank()) {
            val byContent = chapters.indexOfFirst { it.internalHref?.substringBefore('#') == anchor.contentRef }
            if (byContent >= 0) return byContent
        }
        if (anchor.chapterKey.startsWith("txt-b:")) {
            val byteOffset = anchor.chapterKey.removePrefix("txt-b:").toLongOrNull()
            if (byteOffset != null) {
                val exact = chapters.indexOfFirst { it.startOffset.toLong() == byteOffset }
                if (exact >= 0) return exact
                val before = chapters.indexOfLast { it.startOffset.toLong() <= byteOffset && it.startOffset >= 0 }
                if (before >= 0) return before
            }
        }
        return anchor.chapterIndexHint.takeIf { it in chapters.indices } ?: -1
    }
}
