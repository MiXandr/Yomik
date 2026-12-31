package tachiyomi.domain.library.model

import java.text.Normalizer
import java.util.Locale

/**
 * 「同名小说 / 漫画」关联匹配的**唯一规则**（快速切换用）。
 *
 * 只比较文件名（路径最后一段），并做以下规范化后再比较：
 *  - 去掉已知的书籍/漫画扩展名（`.txt` / `.epub` / `.cbz` / `.cbr` / `.zip` …）；
 *  - Unicode NFKC（全角字母/数字/空格 → 半角）；
 *  - 去掉所有空白字符（首尾空格、中间空格、「作品 A」与「作品A」视为同名）；
 *  - 小写化（大小写不敏感）。
 *
 * 规范化后为空、或原始名称不带任何有效字符的，一律不匹配，避免把两个空名/纯符号名错误
 * 关联在一起。不同扩展名的同名文件（如 `作品A.txt` 与 `作品A.cbz`）会匹配到同一个键。
 */
object SameNameBookMatcher {

    private val KNOWN_EXTENSIONS = setOf(
        // 小说
        "txt", "epub", "pdf", "mobi", "azw3", "umd",
        // 漫画
        "cbz", "cbr", "cb7", "cbt", "zip", "rar", "7z",
    )

    /** 路径最后一段的文件名（去掉目录前缀）。 */
    fun fileName(path: String): String = path.substringAfterLast('/').substringAfterLast('\\')

    /**
     * 用于比较的规范化键；无效名称返回 `null`。
     *
     * @param path 书库内相对路径或文件名（可含目录、可带扩展名）。
     */
    fun keyOf(path: String): String? {
        val name = fileName(path).trim()
        if (name.isEmpty()) return null
        val base = stripKnownExtension(name)
        val normalized = Normalizer.normalize(base, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .filterNot { it.isWhitespace() }
        return normalized.takeIf { it.isNotEmpty() }
    }

    /**
     * 两个名称是否可视为同一作品的两种内容类型。
     * 任一无法规范化时返回 `false`（宁可不显示切换按钮，也绝不错误匹配）。
     */
    fun sameName(a: String, b: String): Boolean {
        val ka = keyOf(a) ?: return false
        val kb = keyOf(b) ?: return false
        return ka == kb
    }

    /**
     * 在候选集合里找与 [sourcePath] 同名的候选项。
     *
     * 多个候选项同名时优先「规范化前文件名完全相同」的一个（大小写/空格完全一致），
     * 其次保持输入顺序的第一个；都不会匹配到不同名字的作品。
     */
    fun <T> findMatch(sourcePath: String, candidates: Iterable<T>, pathOf: (T) -> String): T? {
        val key = keyOf(sourcePath) ?: return null
        return candidates
            .filter { keyOf(pathOf(it)) == key }
            .let { matches ->
                val rawSource = stripKnownExtension(fileName(sourcePath).trim())
                matches.firstOrNull { stripKnownExtension(fileName(pathOf(it)).trim()) == rawSource }
                    ?: matches.firstOrNull()
            }
    }

    private fun stripKnownExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.lastIndex) return name
        // dot == 0：形如 ".txt"（没有主文件名）—— 不是可比较的作品名，返回空串由调用方判空。
        if (dot == 0) return ""
        val ext = name.substring(dot + 1).lowercase(Locale.ROOT)
        return if (ext in KNOWN_EXTENSIONS) name.substring(0, dot) else name
    }
}
