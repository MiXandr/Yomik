package tachiyomi.domain.novel.content

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/**
 * P1-3「Big5 无法识别且没有手动编码覆盖」的检测器单测。
 *
 * 覆盖要求里的真实样本矩阵：GBK、GB18030、Big5、UTF-8、带 BOM / 不带 BOM、混合异常字节。
 *
 * 关键判据（这些用例存在的意义）：
 * 1. **Big5 能被识别成 Big5** —— 旧实现永远返回 GB18030，整本繁体书乱码；
 * 2. **简体 GBK 不会被改判成 Big5** —— 这是"加了候选反而更糟"的典型回归；
 * 3. `detect()` 的返回值必须落在 [TextEncodingDetector.AUTO_DETECTABLE] 里 ——
 *    防止再次出现"SUPPORTED 里有、detect 永远不返回"的脱节。
 */
class TextEncodingDetectorBig5Test {

    private val gb18030: Charset = Charset.forName("GB18030")
    private val gbk: Charset = Charset.forName("GBK")
    private val big5: Charset = Charset.forName("Big5")

    /** 足够长的繁体正文（Big5 书里最常见的行文风格）。 */
    private val traditionalSample = buildString {
        repeat(12) {
            append("第一章 風雪之夜\n")
            append("他站在窗前，看著外頭的雪靜靜落下，心裡卻想著那年夏天的事。\n")
            append("「你說過會回來的。」她輕聲說著，聲音裡有著說不出的疲憊與期待。\n")
            append("夜色漸深，遠處的燈火一盞盞熄滅，只剩下書房裡這一盞還亮著。\n")
        }
    }

    /** 同等长度的简体正文（GBK / GB18030）。 */
    private val simplifiedSample = buildString {
        repeat(12) {
            append("第一章 风雪之夜\n")
            append("他站在窗前，看着外头的雪静静落下，心里却想着那年夏天的事。\n")
            append("「你说过会回来的。」她轻声说着，声音里有着说不出的疲惫与期待。\n")
            append("夜色渐深，远处的灯火一盏盏熄灭，只剩下书房里这一盏还亮着。\n")
        }
    }

    @Test
    fun `big5 traditional text is detected as big5`() {
        val bytes = traditionalSample.toByteArray(big5)
        val detected = TextEncodingDetector.detect(bytes)
        detected shouldBe TextEncodingDetector.BIG5
        // 解码结果必须与原文一致（识别对了还必须解得对）。
        TextEncodingDetector.decode(bytes, detected) shouldBe traditionalSample
    }

    @Test
    fun `gbk simplified text is still detected as gb18030 and not misjudged as big5`() {
        val bytes = simplifiedSample.toByteArray(gbk)
        val detected = TextEncodingDetector.detect(bytes)
        detected shouldBe TextEncodingDetector.GB18030
        TextEncodingDetector.decode(bytes, detected) shouldBe simplifiedSample
    }

    @Test
    fun `gb18030 simplified text is detected as gb18030`() {
        val bytes = simplifiedSample.toByteArray(gb18030)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.GB18030
    }

    @Test
    fun `utf8 traditional text stays utf8`() {
        val bytes = traditionalSample.toByteArray(Charsets.UTF_8)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF8
    }

    @Test
    fun `utf8 with bom is stripped on decode`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            traditionalSample.toByteArray(Charsets.UTF_8)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF8
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF8) shouldBe traditionalSample
    }

    @Test
    fun `utf16le and utf16be with bom`() {
        val le = traditionalSample.toByteArray(Charsets.UTF_16LE)
        TextEncodingDetector.detect(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + le) shouldBe
            TextEncodingDetector.UTF16LE

        val be = traditionalSample.toByteArray(Charsets.UTF_16BE)
        TextEncodingDetector.detect(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + be) shouldBe
            TextEncodingDetector.UTF16BE

        // 无 BOM 的 UTF-16 只有靠"零字节启发式"识别，而纯中文的双字节都非零
        // （風 = U+98A8 → LE: A8 98），因此**无 BOM + 纯中文 UTF-16 无法可靠识别**。
        // 这是既有能力边界，不是本批引入的问题，也不应为了让测试好写而放宽检测
        // （放宽会把普通 GBK 文本误判成 UTF-16，代价是整本乱码）。
        // 既有的 `TextEncodingDetectorTest` 用 ASCII 为主的样本覆盖了该启发式能工作的场景。
        (TextEncodingDetector.detect(le) == TextEncodingDetector.UTF16LE) shouldBe false
    }

    @Test
    fun `utf16 without bom is detected for ascii heavy content`() {
        val ascii = "Chapter 1: The long night\nChapter 2: The snow\n".repeat(8)
        val le = ascii.toByteArray(Charsets.UTF_16LE)
        TextEncodingDetector.detect(le) shouldBe TextEncodingDetector.UTF16LE
        TextEncodingDetector.decode(le, TextEncodingDetector.UTF16LE) shouldBe ascii
    }

    @Test
    fun `mixed corrupt bytes never throw and always return a supported charset`() {
        // 混合异常字节：一半 GBK 正文 + 一半随机高字节，再加孤立的尾字节。
        val head = simplifiedSample.toByteArray(gbk)
        val garbage = ByteArray(64) { (it * 37 + 11).toByte() }
        val lone = byteArrayOf(0x81.toByte())
        val bytes = head + garbage + lone + head

        val detected = TextEncodingDetector.detect(bytes)
        // 关键：必须返回一个**自动检测体系里真实存在**的编码，不能返回个不认识的。
        TextEncodingDetector.AUTO_DETECTABLE shouldContain detected
        // 解码不得抛异常（REPLACE 策略）。
        TextEncodingDetector.decode(bytes, detected).isNotEmpty() shouldBe true
    }

    @Test
    fun `shift_jis is explicitly not part of auto detection`() {
        // 评估结论落地为断言：日文编码不在自动候选里（没有实际样本前不猜，避免中文误判）。
        val names = TextEncodingDetector.AUTO_DETECTABLE.map { it.name().uppercase() }
        names.any { it.contains("SHIFT") || it == "SJIS" || it == "MS932" } shouldBe false
    }

    @Test
    fun `auto detectable stays in sync with what detect can return`() {
        // 直接反证："SUPPORTED 里有、detect 永远不返回"正是 P1-3 的根因。
        TextEncodingDetector.AUTO_DETECTABLE shouldContain TextEncodingDetector.UTF8
        TextEncodingDetector.AUTO_DETECTABLE shouldContain TextEncodingDetector.GB18030
        TextEncodingDetector.AUTO_DETECTABLE shouldContain TextEncodingDetector.BIG5
    }

    @Test
    fun `very short samples keep the historical gb18030 fallback`() {
        // 极短样本的统计不可靠：宁可不改判（历史行为），也不要因为"猜 Big5"把短章变乱码。
        val short = "測試".toByteArray(big5)
        TextEncodingDetector.detect(short) shouldBe TextEncodingDetector.GB18030
    }

    @Test
    fun `english ascii text is utf8`() {
        val bytes = "Chapter 1\nThe quick brown fox jumps over the lazy dog.\n".toByteArray(Charsets.US_ASCII)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF8
    }

    @Test
    fun `manual override resolves charset names case insensitively`() {
        TextEncodingDetector.forName("big5")?.name() shouldBe TextEncodingDetector.BIG5?.name()
        TextEncodingDetector.forName("Big5") shouldBe TextEncodingDetector.BIG5
        TextEncodingDetector.forName("gb18030") shouldBe TextEncodingDetector.GB18030
        // 未知名称 → null（调用方必须回退自动检测，而不是静默按某种编码读）。
        TextEncodingDetector.forName("NOT-A-CHARSET") shouldBe null
        TextEncodingDetector.forName("") shouldBe null
        TextEncodingDetector.forName(null) shouldBe null
    }

    @Test
    fun `manual override decodes a big5 book correctly when auto detection is overridden`() {
        // 手动覆盖的核心语义：用户说 Big5，就必须按 Big5 解，即使检测器判成了别的。
        val bytes = traditionalSample.toByteArray(big5)
        val override = TextEncodingDetector.forName("Big5")
        override shouldNotBe null
        val text = TextEncodingDetector.decode(bytes, override!!)
        text shouldBe traditionalSample
        text shouldContain "風雪之夜"
    }

    @Test
    fun `supported charset list matches names offered to the menu`() {
        val names = TextEncodingDetector.supportedNames()
        names shouldContain "UTF-8"
        names shouldContain "Big5"
        // 手工列表里保留 GBK（用户认知里更常见），自动检测仍统一给 GB18030。
        names.any { it.equals("GBK", ignoreCase = true) } shouldBe true
    }

    @Test
    fun `gbk and gb18030 decode the same bytes identically for the common range`() {
        // 这解释了为什么自动检测可以只给 GB18030：两者在常用字区间逐字符相同。
        val bytes = simplifiedSample.toByteArray(gbk)
        TextEncodingDetector.decode(bytes, gbk) shouldBe TextEncodingDetector.decode(bytes, gb18030)
    }
}
