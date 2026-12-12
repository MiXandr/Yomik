package tachiyomi.domain.novel.content

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/**
 * P1-3 的**集成层**回归测试：Big5 书必须能通过 `StreamingTxtIndexer` 正常切章。
 *
 * ## 为什么单独有这个用例（这是本轮实测抓到的第二个根因）
 *
 * `TextEncodingDetector.detect()` 修好之后，Real-Big5 在**整文件**输入上已经判对；
 * 但生产路径并不直接把整个文件交给它：
 *
 * - 单文件 TXT ≥ 4MB → `indexStreaming()`；
 * - 扫描器（`NovelLibraryScanner`）→ 同样走 `indexStreaming()`；
 * - 而 `StreamingTxtIndexer.detectCharset()` 只读**头部 64KB**，并且为了绕开
 *   "UTF-8 字符被切断"这个假象，会把样本尾部裁掉 0..3 字节重试 —— 但旧实现
 *   只在 `detected == UTF8` 时提前接受，Big5 的"被截断"（尾字节落在
 *   0x40–0x7E/0xA1–0xFE 之外）不在豁免范围内，于是 Big5 候选被误淘汰，
 *   回退 GB18030 → 整本乱码 + 只切出 1 章。
 *
 * 实测证据：19,080 字节的繁体 Big5 样本，修前 `charset=GB18030 chapters=1`，
 * 修后 `charset=Big5 chapters=120` 且章名正确。
 */
class StreamingTxtIndexerBig5Test {

    private val big5: Charset = Charset.forName("Big5")

    /** 内存版 [SeekableByteSource]（生产是 UniFile，测试不依赖 Android）。 */
    private class BytesSource(private val bytes: ByteArray) : SeekableByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readRange(start: Long, length: Long): ByteArray {
            val from = start.toInt().coerceAtLeast(0)
            val to = (from + length.toInt()).coerceAtMost(bytes.size)
            if (from >= to) return ByteArray(0)
            return bytes.copyOfRange(from, to)
        }
    }

    /** 构造繁体正文：每章 3 段，重复 [chapters] 次，章标题带编号。 */
    private fun traditionalBook(chapters: Int): String = buildString {
        repeat(chapters) { i ->
            append("第${i + 1}章 風雪之夜\n\n")
            append("他站在窗前，看著外頭的雪靜靜落下，心裡卻想著那年夏天的事。\n\n")
            append("「你說過會回來的。」她輕聲說著，聲音裡有著說不出的疲憊與期待。\n\n")
            append("夜色漸深，遠處的燈火一盞盞熄滅，只剩下書房裡這一盞還亮著。\n\n")
        }
    }

    @Test
    fun `big5 book is indexed with big5 and produces one chapter per heading`() {
        val text = traditionalBook(chapters = 6)
        val bytes = text.toByteArray(big5)

        val index = StreamingTxtIndexer.index(BytesSource(bytes))

        index.charset shouldBe TextEncodingDetector.BIG5
        // 6 个 "第N章" 标题 → 6 章（前面没有前言）。
        index.chapters shouldHaveSize 6
        index.chapters.first().title shouldContain "第1章"
        index.chapters.last().title shouldContain "第6章"
    }

    @Test
    fun `big5 indexing works even when the head is read in tiny blocks`() {
        // 强制多次块边界：尾字节被切断的概率大幅提高，检测仍必须稳定为 Big5。
        val bytes = traditionalBook(chapters = 8).toByteArray(big5)
        val index = StreamingTxtIndexer.index(BytesSource(bytes), blockSize = 97)
        index.charset shouldBe TextEncodingDetector.BIG5
        index.chapters shouldHaveSize 8
    }

    @Test
    fun `a head cut inside a big5 character still indexes the book as big5`() {
        // 直接构造"头部正好切在双字节字符中间"的情形：取一个以 Big5 **首字节**
        // （0xA1–0xFE，单独出现即"被切断"）结尾的前缀，再让索引器读这个文件。
        // 旧实现会把这个尾字节当成"Big5 非法"，于是整本退化成 GB18030（乱码 + 只切 1 章）。
        val full = traditionalBook(chapters = 4).toByteArray(big5)
        val cut = (full.size / 2 until full.size).first { (full[it].toInt() and 0xFF) >= 0xA1 } + 1
        val truncated = full.copyOfRange(0, cut)

        val index = StreamingTxtIndexer.index(BytesSource(truncated))
        index.charset shouldBe TextEncodingDetector.BIG5
        // 文件被截断，能切出几章取决于切点；关键是**不再退化成 GB18030**（那只会切出 1 章
        // "正文"且章名是乱码）。
        (index.chapters.size >= 2) shouldBe true
        index.chapters.first().title shouldContain "第1章"
    }

    @Test
    fun `manual big5 override indexes a big5 book correctly`() {
        // 用户手动指定 Big5 时，索引也必须按 Big5 切章（覆盖作用于"切章 + 解码"两条路径）。
        val bytes = traditionalBook(chapters = 5).toByteArray(big5)
        val index = StreamingTxtIndexer.index(BytesSource(bytes), charset = TextEncodingDetector.BIG5)
        index.charset shouldBe TextEncodingDetector.BIG5
        index.chapters shouldHaveSize 5
    }

    @Test
    fun `utf8 book is unaffected by the big5 candidate`() {
        val bytes = traditionalBook(chapters = 5).toByteArray(Charsets.UTF_8)
        val index = StreamingTxtIndexer.index(BytesSource(bytes))
        index.charset shouldBe TextEncodingDetector.UTF8
        index.chapters shouldHaveSize 5
    }

    @Test
    fun `gb18030 book is unaffected by the big5 candidate`() {
        val simplified = buildString {
            repeat(5) { i ->
                append("第${i + 1}章 风雪之夜\n\n")
                append("他站在窗前，看着外头的雪静静落下，心里却想着那年夏天的事。\n\n")
            }
        }
        val bytes = simplified.toByteArray(Charset.forName("GB18030"))
        val index = StreamingTxtIndexer.index(BytesSource(bytes))
        index.charset shouldBe TextEncodingDetector.GB18030
        index.chapters shouldHaveSize 5
    }
}
