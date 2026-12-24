package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.service.NovelConversionMode

class NovelTextDecorationsTest {

    @Test
    fun `phrase-aware pinyin keeps standard tone marks and context readings`() {
        val text = "重庆银行行长说：“音乐很快乐。”"
        val readings = NovelPinyin.annotate(text).shouldNotBeNull()

        readings.filterNotNull() shouldContainExactly listOf(
            "chóng", "qìng", "yín", "háng", "háng", "zhǎng", "shuō",
            "yīn", "yuè", "hěn", "kuài", "lè",
        )
        readings.size shouldBe text.length
    }

    @Test
    fun `common polyphones use contextual readings rather than character defaults`() {
        val readings = NovelPinyin.annotate("他长大了，觉得角色很重要，去银行归还钱。")
            .shouldNotBeNull().filterNotNull()

        readings.take(3) shouldContainExactly listOf("tā", "zhǎng", "dà")
        readings.drop(4).take(2) shouldContainExactly listOf("jué", "de")
        readings.drop(6).take(2) shouldContainExactly listOf("jué", "sè")
        readings.drop(11).take(4) shouldContainExactly listOf("qù", "yín", "háng", "guī")
        readings.last() shouldBe "qián"
        // 归还 is hái? No: the phrase override must keep huán, and the text explicitly asserts it.
        NovelPinyin.annotate("归还").shouldNotBeNull().filterNotNull() shouldContainExactly
            listOf("guī", "huán")
    }

    @Test
    fun `neutral tones and special finals use the standard spelling`() {
        NovelPinyin.annotate("觉得看着便宜绿色女孩略微")
            .shouldNotBeNull().filterNotNull() shouldContainExactly listOf(
            "jué", "de", "kàn", "zhe", "pián", "yi",
            "lǜ", "sè", "nǚ", "hái", "lüè", "wēi",
        )
    }

    @Test
    fun `all lexicon entries have one tone-marked syllable per character`() {
        NovelPinyinOverrides.phrases.forEach { (phrase, syllables) ->
            syllables.size shouldBe phrase.length
            syllables.forEach { token ->
                token.any { it.isDigit() } shouldBe false
                token.contains('v') shouldBe false
                token.contains(':') shouldBe false
                token shouldBe NovelPinyin.normalizeToken(token)
            }
        }
    }

    @Test
    fun `normalisation converts breve and ASCII finals and removes tone digits`() {
        NovelPinyin.normalizeToken("zhăng") shouldBe "zhǎng"
        NovelPinyin.normalizeToken("lv4") shouldBe "lǜ"
        NovelPinyin.normalizeToken("nu:3") shouldBe "nǚ"
        NovelPinyin.normalizeToken("ni3") shouldBe "nǐ"
    }

    @Test
    fun `explicit conversion modes always produce the chosen script regardless of source`() {
        val traditional = "我愛閱讀，重慶銀行。"
        val simplified = "我爱阅读，重庆银行。"

        NovelChineseConversion.convert(simplified, NovelConversionMode.TRADITIONAL) shouldBe traditional
        NovelChineseConversion.convert(traditional, NovelConversionMode.TRADITIONAL) shouldBe traditional
        NovelChineseConversion.convert(traditional, NovelConversionMode.SIMPLIFIED) shouldBe simplified
        NovelChineseConversion.convert(simplified, NovelConversionMode.SIMPLIFIED) shouldBe simplified
        NovelChineseConversion.convert(traditional, NovelConversionMode.ORIGINAL) shouldBe traditional
        NovelChineseConversion.convert(simplified, NovelConversionMode.ORIGINAL) shouldBe simplified
    }

    @Test
    fun `conversion is phrase-aware instead of character-by-character`() {
        val traditional = NovelChineseConversion.convert(
            "头发很长，后面有皇后；干杯，干净，干活。一只台风复辟与复习。",
            NovelConversionMode.TRADITIONAL,
        )
        traditional shouldBe "頭髮很長，後面有皇后；乾杯，乾淨，幹活。一隻颱風復辟與複習。"
        traditional.length shouldBe "头发很长，后面有皇后；干杯，干净，干活。一只台风复辟与复习。".length

        val simplified = NovelChineseConversion.convert(traditional, NovelConversionMode.SIMPLIFIED)
        simplified shouldBe "头发很长，后面有皇后；干杯，干净，干活。一只台风复辟与复习。"
        simplified.length shouldBe traditional.length
    }

    @Test
    fun `decorator keeps layout length and prefix unchanged while adding readings`() {
        val prefix = "　　"
        val original = "他去了银行。"
        val display = prefix + original

        val off = NovelTextDecorator.decorate(
            display, prefix.length, NovelConversionMode.ORIGINAL, pinyinEnabled = false,
            pinyinSizePx = 20f,
        )
        off.text.toString() shouldBe display
        off.pinyin.shouldBeNull()
        off.pinyinLineExtraPx shouldBe 0f

        val on = NovelTextDecorator.decorate(
            display, prefix.length, NovelConversionMode.ORIGINAL, pinyinEnabled = true,
            pinyinSizePx = 20f,
        )
        on.text.length shouldBe display.length
        on.pinyin.shouldNotBeNull()
        on.pinyin!!.size shouldBe display.length
        on.pinyin!![0].shouldBeNull()
        on.pinyin!![prefix.length + 2] shouldBe "le"
        on.pinyin!![prefix.length + 3] shouldBe "yín"
        on.pinyin!![prefix.length + 4] shouldBe "háng"
        on.pinyinLineExtraPx shouldBe 26f
    }

    @Test
    fun `convert plus pinyin stays aligned and attached to converted glyphs`() {
        val display = "　　" + "他去了银行。"
        val decorated = NovelTextDecorator.decorate(
            display = display,
            prefixLen = 2,
            mode = NovelConversionMode.TRADITIONAL,
            pinyinEnabled = true,
            pinyinSizePx = 18f,
        )

        decorated.text.toString() shouldBe "　　他去了銀行。"
        decorated.text.length shouldBe display.length
        decorated.pinyin.shouldNotBeNull()
        decorated.pinyin!![5] shouldBe "yín"
        decorated.pinyin!![6] shouldBe "háng"
        decorated.text.toString() shouldNotBe display
    }

    @Test
    fun `repeated chapter paragraphs hit the annotation cache and stay fast`() {
        val text = "重庆银行行长说：“音乐很快乐，觉得角色很重要，去银行归还钱。”".repeat(80)
        val firstStart = System.nanoTime()
        val first = NovelPinyin.annotate(text).shouldNotBeNull()
        val firstMs = (System.nanoTime() - firstStart) / 1_000_000.0

        val secondStart = System.nanoTime()
        val second = NovelPinyin.annotate(text).shouldNotBeNull()
        val cachedMs = (System.nanoTime() - secondStart) / 1_000_000.0

        assertTrue(firstMs < 5_000.0, "first annotation took ${firstMs}ms for ${text.length} chars")
        assertTrue(cachedMs < 200.0, "cached annotation took ${cachedMs}ms for ${text.length} chars")
        second.toList() shouldBe first.toList()
        println("NovelPinyin: chars=${text.length} first=${"%.2f".format(firstMs)}ms cached=${"%.2f".format(cachedMs)}ms")
    }

    @Test
    fun `large simplified chapter conversion stays linear and length preserving`() {
        // Regression for JPinyin 1.1.8 ChineseHelper.convertToTraditionalChinese(String): it
        // scanned the whole ~2.5k dictionary per character. A ~110k-char chapter took seconds on
        // JVM and tens of seconds on a debug phone (MIUI ANR). Our dictionary-backed map is O(n).
        val paragraph = "杨间在银行遇见长大后的自己，觉得音乐很快乐。"
        val text = paragraph.repeat(5_000)
        val start = System.nanoTime()
        val converted = NovelChineseConversion.convert(text, NovelConversionMode.TRADITIONAL)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000.0

        converted.length shouldBe text.length
        converted[0] shouldBe '楊'
        converted.contains("銀行") shouldBe true
        assertTrue(elapsedMs < 1_000.0, "110k-char conversion took ${elapsedMs}ms")
        println("NovelChineseConversion: chars=${text.length} elapsed=${"%.2f".format(elapsedMs)}ms")
    }

    @Test
    fun `every Han character in a mixed sentence gets a reading`() {
        val text = "歸途漫漫，木葉的燈火在遠處亮起。"
        val readings = NovelPinyin.annotate(text).shouldNotBeNull()
        readings.forEachIndexed { i, reading ->
            val han = text[i].code in 0x3400..0x4DBF || text[i].code in 0x4E00..0x9FFF
            if (han) {
                assertTrue(!reading.isNullOrBlank(), "missing reading at $i ${text[i]}")
            } else {
                assertTrue(reading == null, "unexpected reading at punctuation $i")
            }
        }
        println("NovelPinyin sentence: " + readings.joinToString("|") { it ?: "·" })
    }
}
