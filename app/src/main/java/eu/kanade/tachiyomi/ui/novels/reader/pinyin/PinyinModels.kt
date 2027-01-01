package eu.kanade.tachiyomi.ui.novels.reader.pinyin

/**
 * One code-point-aligned token from a pinyin lookup.
 *
 * [startUtf16] and [endUtf16] are UTF-16 offsets relative to the queried `text`
 * (0-based inside `text`, never inside `contextBefore`). [text] is the original
 * (unconverted) substring `text.substring(startUtf16, endUtf16)` so callers can
 * render or highlight it directly. For supplementary-plane Han characters
 * [endUtf16] - [startUtf16] == 2 and both surrogate halves stay together.
 *
 * Non-Han code points have `isHan == false` and `syllable == null`. Han code points
 * that cannot be resolved also keep `syllable == null`.
 */
data class PinyinToken(
    val text: String,
    val startUtf16: Int,
    val endUtf16: Int,
    val syllable: String?,
    val isHan: Boolean,
)

/**
 * Result of [NovelPinyinEngine.lookupPinyin].
 *
 * [displayPinyin] joins all non-null token syllables with single spaces; syllables
 * are NFC precomposed tone-marked pinyin (neutral tones carry no mark, ü is kept).
 * [hasHan] reports whether the queried `text` itself contains Han characters.
 * [truncated] is true when `maxHanTokens` cut off Han tokens inside `text`.
 */
data class PinyinResult(
    val tokens: List<PinyinToken>,
    val displayPinyin: String,
    val hasHan: Boolean,
    val truncated: Boolean,
)
