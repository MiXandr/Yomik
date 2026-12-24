package eu.kanade.tachiyomi.ui.novels.reader

import com.github.stuxuhai.jpinyin.PinyinException
import com.github.stuxuhai.jpinyin.PinyinFormat
import com.github.stuxuhai.jpinyin.PinyinHelper
import tachiyomi.domain.novel.service.NovelConversionMode
import java.util.Locale

/**
 * Reading-display transformations for novel body text.
 *
 * Nothing in this file changes a chapter, a chapter cache or a book file.  All results are
 * derived from the original text and live only in a [TextSegment].
 */

/**
 * Display-only, phrase-aware Simplified/Traditional conversion using the official OpenCC
 * dictionaries (Apache-2.0, bundled under `resources/opencc/`).
 *
 * The old implementation mapped one character at a time with JPinyin's character table. That
 * turns 头发 into 頭發 (wrong: should be 頭髮) and 干净/干活/干杯 all into 干…, because the
 * choice depends on the word. OpenCC's STPhrases/TSPhrases tables supply the word context; the
 * STCharacters/TSCharacters tables cover characters outside any phrase. We apply the longest
 * phrase match first, then a single-character fallback, in one linear pass.
 *
 * Layout, selection, links, pinyin and reading anchors all address the laid-out CharSequence by
 * UTF-16 offset, so [convert] returns the converted text only when it has exactly the same
 * length. All four official OpenCC tables are length-preserving (verified offline: 0 length
 * changes in 49,312 ST phrases / 498 TS phrases; 5.34M-character 神秘复苏 corpus: 0 changes).
 * We never write converted text back to a chapter cache or to the book file.
 */
object NovelChineseConversion {

    private class TrieNode {
        var children: HashMap<Char, TrieNode>? = null
        var value: String? = null
    }

    private class OpenCcTable(
        private val chars: HashMap<Char, Char>,
        private val root: TrieNode,
    ) {
        fun convert(text: String): String {
            if (text.isEmpty()) return text
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                var node: TrieNode? = root
                var j = i
                var bestEnd = -1
                var bestValue: String? = null
                while (j < text.length) {
                    val next = node?.children?.get(text[j]) ?: break
                    j++
                    if (next.value != null) {
                        bestEnd = j
                        bestValue = next.value
                    }
                    node = next
                }
                if (bestValue != null) {
                    out.append(bestValue)
                    i = bestEnd
                } else {
                    val c = text[i]
                    out.append(chars[c] ?: c)
                    i++
                }
            }
            return out.toString()
        }
    }

    private fun readResource(name: String): List<String> {
        val path = "opencc/$name"
        val loader = NovelChineseConversion::class.java.classLoader
        val stream = loader?.getResourceAsStream(path)
            ?: NovelChineseConversion::class.java.getResourceAsStream("/$path")
            ?: error("Missing bundled OpenCC resource $path")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
    }

    private fun loadTable(prefix: String): OpenCcTable {
        val chars = HashMap<Char, Char>(5000)
        for (raw in readResource("${prefix}Characters.txt")) {
            if (raw.isEmpty() || raw[0] == '#') continue
            val tab = raw.indexOf('\t')
            if (tab != 1) continue
            val target = raw.substring(tab + 1).substringBefore(' ')
            if (target.length == 1) chars[raw[0]] = target[0]
        }
        val root = TrieNode()
        for (raw in readResource("${prefix}Phrases.txt")) {
            if (raw.isEmpty() || raw[0] == '#') continue
            val tab = raw.indexOf('\t')
            if (tab <= 0) continue
            val key = raw.substring(0, tab)
            val value = raw.substring(tab + 1).substringBefore(' ')
            if (key.length < 2 || key.length != value.length) continue
            var node = root
            for (c in key) {
                val map = node.children ?: HashMap<Char, TrieNode>(2).also { node.children = it }
                node = map.getOrPut(c) { TrieNode() }
            }
            node.value = value
        }
        return OpenCcTable(chars, root)
    }

    // Official OpenCC configs: s2t = STPhrases + STCharacters; t2s = TSPhrases + TSCharacters.
    private val simplifiedToTraditional: OpenCcTable by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        loadTable("ST")
    }
    private val traditionalToSimplified: OpenCcTable by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        loadTable("TS")
    }

    /** Loads the OpenCC phrase tables on a worker before the reader first needs them. */
    fun warmUp() {
        runCatching {
            simplifiedToTraditional
            traditionalToSimplified
        }
    }

    /**
     * Converts traditional display text to simplified for pinyin lookup. Phrase-aware so words
     * such as 銀行/行長 read as yín háng / háng zhǎng. Returns the input if a conversion ever
     * changes its UTF-16 length, because the pinyin array is indexed by the original offsets.
     */
    fun toSimplified(text: String): String {
        if (text.isEmpty()) return text
        val converted = runCatching { traditionalToSimplified.convert(text) }.getOrDefault(text)
        return if (converted.length == text.length) converted else text
    }

    /**
     * Converts one paragraph/display block according to the explicit user choice. Simplified
     * always converts to simplified (even if the source was already simplified), Traditional
     * always converts to traditional; Original never touches the text. Phrase matching stays
     * inside the paragraph so punctuation and paragraph structure are untouched.
     */
    fun convert(text: String, mode: NovelConversionMode): String {
        if (text.isEmpty()) return text
        val converted = when (mode) {
            NovelConversionMode.ORIGINAL -> return text
            NovelConversionMode.SIMPLIFIED -> runCatching {
                traditionalToSimplified.convert(text)
            }.getOrDefault(text)
            NovelConversionMode.TRADITIONAL -> runCatching {
                simplifiedToTraditional.convert(text)
            }.getOrDefault(text)
        }
        return if (converted.length == text.length) converted else text
    }

    // Do NOT reintroduce JPinyin ChineseHelper's String conversion here: its char overload is
    // O(dictionary) per character and caused main-thread ANRs on real chapters.
}

/**
 * Curated phrase disambiguation for common polyphonic words. The bundled JPinyin phrase table
 * already handles many words (重庆、音乐、了解、传记 ...), but its remaining single-character
 * fallbacks are not reliable for common modern readings (银行、角色、觉得、兴奋 ...). These
 * overrides are intentionally small and only cover widely agreed standard readings.
 *
 * Kept public inside the module so JVM tests can validate every entry (syllable count == phrase
 * length, no tone digits) without loading Android classes.
 */
object NovelPinyinOverrides {
    val phrases: Map<String, List<String>> = mapOf(
        "银行" to "yín háng",
        "行长" to "háng zhǎng",
        "行业" to "háng yè",
        "长大" to "zhǎng dà",
        "成长" to "chéng zhǎng",
        "家长" to "jiā zhǎng",
        "校长" to "xiào zhǎng",
        "生长" to "shēng zhǎng",
        "长江" to "cháng jiāng",
        "长城" to "cháng chéng",
        "长处" to "cháng chù",
        "长短" to "cháng duǎn",
        "重新" to "chóng xīn",
        "重复" to "chóng fù",
        "重庆" to "chóng qìng",
        "音乐" to "yīn yuè",
        "乐器" to "yuè qì",
        "快乐" to "kuài lè",
        "睡觉" to "shuì jiào",
        "觉得" to "jué de",
        "角色" to "jué sè",
        "主角" to "zhǔ jué",
        "分数" to "fēn shù",
        "分外" to "fèn wài",
        "供应" to "gōng yìng",
        "供品" to "gòng pǐn",
        "提供" to "tí gōng",
        "兴奋" to "xīng fèn",
        "高兴" to "gāo xìng",
        "相貌" to "xiàng mào",
        "相信" to "xiāng xìn",
        "数量" to "shù liàng",
        "数字" to "shù zì",
        "数一数" to "shǔ yī shǔ",
        "数不清" to "shǔ bù qīng",
        "测量" to "cè liáng",
        "将领" to "jiàng lǐng",
        "将来" to "jiāng lái",
        "空闲" to "kòng xián",
        "空气" to "kōng qì",
        "灾难" to "zāi nàn",
        "困难" to "kùn nán",
        "劳累" to "láo lèi",
        "累积" to "lěi jī",
        "累赘" to "léi zhuì",
        "尽管" to "jǐn guǎn",
        "尽力" to "jìn lì",
        "上当" to "shàng dàng",
        "当心" to "dāng xīn",
        "倒水" to "dào shuǐ",
        "倒下" to "dǎo xià",
        "倒是" to "dào shì",
        "出差" to "chū chāi",
        "参差" to "cēn cī",
        "人参" to "rén shēn",
        "差劲" to "chà jìn",
        "差别" to "chā bié",
        "归还" to "guī huán",
        "还书" to "huán shū",
        "还是" to "hái shì",
        "还有" to "hái yǒu",
        "着急" to "zháo jí",
        "着凉" to "zháo liáng",
        "看着" to "kàn zhe",
        "便宜" to "pián yi",
        "大夫" to "dài fu",
        "大王" to "dà wáng",
        "一宿" to "yī xiǔ",
        "拾级" to "shè jí",
        "标识" to "biāo zhì",
        "倔强" to "jué jiàng",
        "勉强" to "miǎn qiǎng",
        "目的" to "mù dì",
        "的确" to "dí què",
        "了解" to "liǎo jiě",
        "为了" to "wèi le",
        "因为" to "yīn wèi",
        "成为" to "chéng wéi",
        "认为" to "rèn wéi",
        "旋转" to "xuán zhuǎn",
        "转动" to "zhuàn dòng",
        "转身" to "zhuǎn shēn",
        "卷子" to "juàn zi",
        "卷起" to "juǎn qǐ",
        "朝气" to "zhāo qì",
        "朝代" to "cháo dài",
        "宝藏" to "bǎo zàng",
        "隐藏" to "yǐn cáng",
        "曾经" to "céng jīng",
        "姓曾" to "xìng zēng",
        "单于" to "chán yú",
        "关系" to "guān xì",
        "系鞋带" to "jì xié dài",
        "给予" to "jǐ yǔ",
        "给钱" to "gěi qián",
        "更加" to "gèng jiā",
        "更换" to "gēng huàn",
        "三更" to "sān gēng",
        "称心" to "chèn xīn",
        "称呼" to "chēng hu",
        "屏气" to "bǐng qì",
        "屏幕" to "píng mù",
        "模样" to "mú yàng",
        "和面" to "huó miàn",
        "暖和" to "nuǎn huo",
        "露面" to "lòu miàn",
        "露出" to "lù chū",
        "落枕" to "lào zhěn",
        "丢三落四" to "diū sān là sì",
        "恶心" to "ě xīn",
        "厌恶" to "yàn wù",
        "适当" to "shì dàng",
    ).mapValues { (_, value) -> value.split(' ') }

    val maxPhraseLength: Int = phrases.keys.maxOf { it.length }
}

/** Tone-marked pinyin for reading display. All returned syllables use precomposed tone marks. */
object NovelPinyin {
    private const val CACHE_LIMIT = 192
    private val cache = object : LinkedHashMap<String, Array<String?>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Array<String?>>?): Boolean =
            size > CACHE_LIMIT
    }

    /** Load the phrase table on a worker while the reader opens, so the first toggle does not. */
    fun warmUp() {
        NovelChineseConversion.warmUp()
        runCatching { annotate("银行行长长大了， Chongqing 音乐。") }
    }

    /**
     * Returns one reading per UTF-16 char (null for non-Han), or null when the text has no
     * annotatable Han character. The returned array is owned by the caller.
     */
    fun annotate(text: String): Array<String?>? {
        if (text.isEmpty()) return null
        synchronized(cache) { cache[text]?.let { return it.copyOf() } }

        // Read traditional display text through its simplified equivalent so the phrase table
        // (written in simplified characters) still resolves polyphones such as 銀行/行長. The
        // mapping is one-for-one, so the readings stay aligned with the original UTF-16 indices.
        val analysisText = NovelChineseConversion.toSimplified(text)
        val result = arrayOfNulls<String>(text.length)
        var hasHan = false
        var i = 0
        while (i < analysisText.length) {
            if (!isBmpHan(analysisText[i])) {
                i++
                continue
            }
            val start = i
            while (i < analysisText.length && isBmpHan(analysisText[i])) i++
            val run = analysisText.substring(start, i)
            val readings = readingsForRun(run)
            for (k in readings.indices) result[start + k] = readings[k]
            hasHan = true
        }
        if (!hasHan) return null
        synchronized(cache) { cache[text] = result.copyOf() }
        return result
    }

    private fun readingsForRun(run: String): List<String> {
        val base = try {
            val converted = PinyinHelper.convertToPinyinString(run, " ", PinyinFormat.WITH_TONE_MARK)
            val parts = converted.split(' ')
            if (parts.size == run.length) {
                parts.map(::normalizeToken).toMutableList()
            } else {
                fallbackPerChar(run)
            }
        } catch (_: PinyinException) {
            fallbackPerChar(run)
        } catch (_: Throwable) {
            fallbackPerChar(run)
        }

        // Apply the curated phrase table after the library result, longest phrase first.
        var pos = 0
        while (pos < run.length) {
            var matched = 0
            val max = minOf(NovelPinyinOverrides.maxPhraseLength, run.length - pos)
            for (len in max downTo 2) {
                val override = NovelPinyinOverrides.phrases[run.substring(pos, pos + len)]
                if (override != null) {
                    for (k in 0 until len) base[pos + k] = override[k]
                    matched = len
                    break
                }
            }
            pos += if (matched > 0) matched else 1
        }
        return base
    }

    private fun fallbackPerChar(run: String): MutableList<String> =
        run.map { c ->
            val reading = runCatching {
                PinyinHelper.convertToPinyinArray(c, PinyinFormat.WITH_TONE_MARK)?.firstOrNull()
            }.getOrNull()
            normalizeToken(reading ?: c.toString())
        }.toMutableList()

    /** Normalises library spellings; the UI never shows tone numbers or ASCII "v"/"u:". */
    fun normalizeToken(raw: String): String {
        val lowered = raw.lowercase(Locale.ROOT)
            .replace("u:", "ü")
            .replace("v", "ü")
        if (lowered.any { it in '0'..'5' }) return numberedToToneMarked(lowered)
        return buildString(lowered.length) {
            for (c in lowered) {
                append(
                    when (c) {
                        'ă' -> 'ǎ'
                        'ĕ' -> 'ě'
                        'ĭ' -> 'ǐ'
                        'ŏ' -> 'ǒ'
                        'ŭ' -> 'ǔ'
                        else -> c
                    },
                )
            }
        }
    }

    /** Fallback for libraries configured with numbers: `ni3` -> `nǐ`, `nu:3` -> `nǚ`. */
    private fun numberedToToneMarked(value: String): String {
        val tone = value.firstOrNull { it in '1'..'4' }?.digitToInt() ?: return value.filterNot { it.isDigit() }
        val syllable = value.filterNot { it.isDigit() }
        // Standard placement: a or e wins; "ou" marks o; otherwise the last vowel gets the mark
        // (which also handles iu -> ù and ui -> ì correctly).
        val at = syllable.indexOf('a').takeIf { it >= 0 }
            ?: syllable.indexOf('e').takeIf { it >= 0 }
            ?: syllable.indexOf('o').takeIf { it >= 0 }
            ?: syllable.indexOfLast { it == 'i' || it == 'u' || it == 'ü' }
        if (at < 0) return syllable
        val marked = when (syllable[at]) {
            'a' -> "āáǎà"
            'e' -> "ēéěè"
            'i' -> "īíǐì"
            'o' -> "ōóǒò"
            'u' -> "ūúǔù"
            'ü' -> "ǖǘǚǜ"
            else -> return syllable
        }[tone - 1]
        return syllable.substring(0, at) + marked + syllable.substring(at + 1)
    }

    private fun isBmpHan(c: Char): Boolean {
        val code = c.code
        return code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF || code in 0xF900..0xFAFF
    }
}

data class NovelDecoratedText(
    val text: CharSequence,
    val pinyin: Array<String?>?,
    val pinyinSizePx: Float,
    val pinyinLineExtraPx: Float,
)

object NovelTextDecorator {

    /**
     * Produces the laid-out text plus optional per-character readings. Only the body (after the
     * list marker/indent prefix) is converted; the prefix remains a layout artefact.
     */
    fun decorate(
        display: CharSequence,
        prefixLen: Int,
        mode: NovelConversionMode,
        pinyinEnabled: Boolean,
        pinyinSizePx: Float,
    ): NovelDecoratedText {
        val safePrefix = prefixLen.coerceIn(0, display.length)
        val body = display.subSequence(safePrefix, display.length).toString()
        val converted = NovelChineseConversion.convert(body, mode)
        val annotated = if (pinyinEnabled) NovelPinyin.annotate(converted) else null
        val text = if (converted == body && safePrefix == 0) {
            display
        } else {
            buildString(display.length) {
                append(display, 0, safePrefix)
                append(converted)
            }
        }
        val shifted = if (annotated == null) {
            null
        } else {
            arrayOfNulls<String>(safePrefix + annotated.size).also {
                for (i in annotated.indices) it[safePrefix + i] = annotated[i]
            }
        }
        return NovelDecoratedText(
            text = text,
            pinyin = shifted,
            pinyinSizePx = pinyinSizePx,
            // A pinyin band lives above every line *after the first*; 1.3× the annotation
            // size leaves room for tone marks without inflating line pitch more than needed.
            // The first line keeps its original baseline (see LineGeometry).
            pinyinLineExtraPx = if (shifted != null) pinyinSizePx * 1.3f else 0f,
        )
    }
}
