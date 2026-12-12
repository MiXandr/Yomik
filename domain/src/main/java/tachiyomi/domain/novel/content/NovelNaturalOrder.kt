package tachiyomi.domain.novel.content

/**
 * Natural ordering for novel/chapter titles that also understands Chinese numerals, so
 * `1, 2, 10` and `第一章, 第二章, 第十章` sort correctly.
 */
object NovelNaturalOrder {

    fun compare(a: String, b: String): Int {
        val ta = tokenize(a)
        val tb = tokenize(b)
        val n = minOf(ta.size, tb.size)
        for (i in 0 until n) {
            val x = ta[i]
            val y = tb[i]
            val cmp = when {
                x is Number && y is Number -> x.value.compareTo(y.value)
                x is Number -> -1
                y is Number -> 1
                else -> (x as Text).value.compareTo((y as Text).value, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return ta.size.compareTo(tb.size)
    }

    /** Parses a Chinese numeral (零一二三…十百千万) into its numeric value, or null if invalid. */
    fun chineseToNumber(s: String): Long? {
        if (s.isEmpty()) return null
        var result = 0L
        var current = 0L
        var valid = false
        for (c in s) {
            when {
                c in CHINESE_DIGITS -> {
                    current = CHINESE_DIGITS.getValue(c)
                    valid = true
                }
                c in CHINESE_UNITS -> {
                    val unit = CHINESE_UNITS.getValue(c)
                    result += (if (current == 0L) 1L else current) * unit
                    current = 0L
                    valid = true
                }
                else -> return null
            }
        }
        result += current
        return if (valid) result else null
    }

    private sealed interface Token
    private data class Number(val value: Long) : Token
    private data class Text(val value: String) : Token

    private fun tokenize(s: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val sb = StringBuilder()
        var mode = MODE_TEXT

        fun flush() {
            if (sb.isEmpty()) return
            val value = sb.toString()
            when (mode) {
                MODE_ASCII -> {
                    val num = value.toLongOrNull()
                    if (num != null) tokens.add(Number(num)) else tokens.add(Text(value))
                }
                MODE_CHINESE -> {
                    val num = chineseToNumber(value)
                    if (num != null) tokens.add(Number(num)) else tokens.add(Text(value))
                }
                else -> tokens.add(Text(value))
            }
            sb.clear()
        }

        for (c in s) {
            val newMode = when {
                c.isDigit() -> MODE_ASCII
                c in CHINESE_DIGITS || c in CHINESE_UNITS -> MODE_CHINESE
                else -> MODE_TEXT
            }
            if (newMode != mode) {
                flush()
                mode = newMode
            }
            sb.append(c)
        }
        flush()
        return tokens
    }

    private const val MODE_TEXT = 0
    private const val MODE_ASCII = 1
    private const val MODE_CHINESE = 2

    private val CHINESE_DIGITS = mapOf(
        '零' to 0L, '〇' to 0L, '一' to 1L, '二' to 2L, '三' to 3L, '四' to 4L,
        '五' to 5L, '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L, '两' to 2L,
    )
    private val CHINESE_UNITS = mapOf('十' to 10L, '百' to 100L, '千' to 1000L, '万' to 10000L)
}
