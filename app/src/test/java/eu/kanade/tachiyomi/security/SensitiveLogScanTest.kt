package eu.kanade.tachiyomi.security

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * P2-30 的**源码级回归闸门**：防止敏感日志被重新引入。
 *
 * ## 为什么用源码扫描而不是运行时断言
 *
 * `logcat {}` 的 lambda 只有在日志级别被放行时才会求值，JVM 单测里既没有 Android
 * logcat，也不会真的去连服务器。但这条缺陷的本质是"**源码里把敏感变量拼进了日志串**"，
 * 所以最可靠、最不会退化的判据就是扫描生产源码本身 —— 和 `NovelReaderSettingsPanelI18nTest`
 * 采用的是同一套思路（那一条已被证明有效）。
 *
 * ## 规则（宁可窄，也要零误报）
 *
 * 只检查 `logcat(...) { "..." }` 里**以字符串模板插值**出现的敏感表达式：
 * 服务器地址（`$endpoint` / `$apiUrl` / `...requestUrl`）、本地路径
 * （`manga.url` / `relativePath` / `file.absolutePath`）、以及任何凭据名。
 *
 * 允许的写法是显式经过 `SensitiveLog.xxx(...)` 或既有的 `redactEndpoint(...)` 包装。
 */
class SensitiveLogScanTest {

    /** 需要扫描的生产源码根目录（单测工作目录是 `app/`）。 */
    private val roots = listOf(
        File("src/main/java"),
        File("../core/common/src/main/kotlin"),
        File("../core/archive/src/main/kotlin"),
        File("../data/src/main/java"),
        File("../domain/src/main/java"),
        File("../source-local/src/main/kotlin"),
        File("../presentation-core/src/main/java"),
    )

    /** 插值里一旦出现这些表达式，就判定为"敏感且未脱敏"。 */
    private val sensitiveInterpolations = listOf(
        // 服务器地址
        "\$endpoint",
        "\$apiUrl",
        "\$baseUrl",
        "\$requestUrl",
        "\$hostPort",
        "\$serverUrl",
        // 本地路径
        "\${manga.url}",
        "\${chapter.url}",
        "\$relativePath",
        "\${novel.relativePath}",
        "\${file.absolutePath}",
        "\$absolutePath",
        // 凭据
        "\$accessToken",
        "\$refreshToken",
        "\$apiKey",
        "\$token",
        "\$secret",
        "\$password",
        "\$cookie",
    )

    /** 这些包装出现在同一行时，视为已脱敏（白名单）。 */
    private val redactionWrappers = listOf(
        "SensitiveLog.",
        "redactEndpoint(",
    )

    private fun kotlinFiles(): List<File> {
        val files = roots.mapNotNull { root -> root.takeIf { it.isDirectory } }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        // 兜底：不同 Gradle 版本的工作目录可能不是模块目录
        if (files.isEmpty()) {
            var dir: File? = File(".").absoluteFile
            while (dir != null) {
                val candidate = File(dir, "app/src/main/java")
                if (candidate.isDirectory) {
                    return candidate.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
                }
                dir = dir.parentFile
            }
        }
        return files
    }

    /** 去掉注释，避免把工程说明里的示例当成真实日志。 */
    private fun codeWithoutComments(source: String): String = buildString {
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    while (i < source.length && source[i] != '\n') i++
                }
                c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) i++
                    i += 2
                }
                else -> {
                    append(c)
                    i++
                }
            }
        }
    }

    @Test
    fun `no sensitive value is interpolated into a log line without redaction`() {
        val violations = mutableListOf<String>()

        kotlinFiles().forEach { file ->
            val raw = file.readText()
            if (!raw.contains("logcat")) return@forEach

            val code = codeWithoutComments(raw)
            extractLogStatements(code).forEach { (lineNumber, statement) ->
                if (redactionWrappers.any { statement.contains(it) }) return@forEach

                sensitiveInterpolations.forEach { needle ->
                    if (statement.contains(needle)) {
                        violations += "$file:$lineNumber: $needle -> ${statement.lineSequence().first().trim()}"
                    }
                }
            }
        }

        violations.shouldBeEmpty()
    }

    /**
     * 抽取**真正的日志语句**，而不是"任何含 logcat 字样的行"。
     *
     * 为什么要这么做：`CrashLogUtil` 里有一条
     * `Runtime.getRuntime().exec("logcat *:E -d ... -f ${file.absolutePath}")` ——
     * 这里的 `logcat` 是**外部命令名**，`${file.absolutePath}` 是日志文件的
     * **输出目标**，不是被打印的内容。按"含 logcat 的行"匹配会把它误判为泄露
     * （第一版实现就误报了）。
     *
     * 判据收紧为：只认 Kotlin 调用形态 `logcat(` 或 `logcat {`，
     * 然后用括号/花括号配平截取整条语句，从而支持跨行的多行日志。
     */
    private fun extractLogStatements(code: String): List<Pair<Int, String>> {
        val statements = mutableListOf<Pair<Int, String>>()

        fun lineOf(index: Int): Int = code.take(index).count { it == '\n' } + 1

        var i = 0
        while (i < code.length) {
            val marker = code.indexOf("logcat", i)
            if (marker < 0) break

            // 只认调用形态：logcat( 或 logcat {
            var j = marker + "logcat".length
            while (j < code.length && code[j] == ' ') j++
            val isCall = j < code.length && (code[j] == '(' || code[j] == '{')

            // 且不能是标识符的一部分（如 MyLogcat）
            val prev = if (marker > 0) code[marker - 1] else ' '
            val isIdentifierPart = prev.isLetterOrDigit() || prev == '_'

            if (!isCall || isIdentifierPart) {
                i = marker + 1
                continue
            }

            // 从第一个括号开始配平。注意日志调用形如
            //     logcat(LogPriority.WARN) { "..." }
            // 括号先配平到 0，随后**还有**一个 lambda 块，必须一起吃掉，
            // 否则只截到 `logcat(LogPriority.WARN)`，永远看不到消息内容
            // （第一版就是这样，反证用例当场失败）。
            var depth = 0
            var k = j
            var started = false
            while (k < code.length) {
                when (code[k]) {
                    '(', '{', '[' -> {
                        depth++
                        started = true
                    }
                    ')', '}', ']' -> depth--
                }
                if (started && depth <= 0) {
                    // 括号已配平；若紧跟着一个括号外的 lambda 块，继续延展
                    var next = k + 1
                    while (next < code.length && code[next].isWhitespace()) next++
                    if (next < code.length && code[next] == '{') {
                        k = next
                        continue
                    }
                    break
                }
                k++
            }

            statements += lineOf(marker) to code.substring(marker, (k + 1).coerceAtMost(code.length))
            i = marker + 1
        }
        return statements
    }

    @Test
    fun `the scanner can actually detect a planted regression`() {
        // 反证：证明上面的断言不是因为"什么都没扫到"而通过。
        val planted = """logcat(LogPriority.WARN) { "Remote: probe ${'$'}endpoint failed" }"""
        val statements = extractLogStatements(planted)
        statements.size shouldBe 1
        statements.first().second shouldContain "\$endpoint"

        // 经过 SensitiveLog 包装的同一句必须被放行
        val redacted = """logcat(LogPriority.WARN) { "Remote: probe ${'$'}{SensitiveLog.endpoint(endpoint)}" }"""
        extractLogStatements(redacted).first().second shouldContain "SensitiveLog."

        // 外部命令里的 logcat 不是日志语句，必须**不**被误报
        val command = """Runtime.getRuntime().exec("logcat *:E -d -f ${'$'}{file.absolutePath}")"""
        extractLogStatements(command).shouldBeEmpty()
    }

    @Test
    fun `release log threshold is INFO so warn and error lines ship`() {
        // 这条钉住"为什么必须脱敏"：Release 阈值是 INFO，WARN/ERROR 会真的输出。
        val appSource = kotlinFiles().firstOrNull { it.name == "App.kt" && it.path.contains("tachiyomi") }
        requireNotNull(appSource) { "找不到 App.kt" }
        val code = codeWithoutComments(appSource.readText())
        code shouldContain "LogPriority.INFO"
        code shouldContain "SensitiveLog.debugBuild = BuildConfig.DEBUG"
    }

    @Test
    fun `the sensitive log utility is the single redaction entry point`() {
        val util = roots.map { File(it, "tachiyomi/core/common/util/system/SensitiveLog.kt") }
            .firstOrNull { it.exists() }
            ?: File("../core/common/src/main/kotlin/tachiyomi/core/common/util/system/SensitiveLog.kt")
        require(util.exists()) { "找不到 SensitiveLog.kt" }
        val code = util.readText()
        code shouldContain "fun endpoint("
        code shouldContain "fun url("
        code shouldContain "fun path("
        code shouldContain "fun credential("
        // 默认必须是 Release 语义，避免"忘了初始化就泄露"
        code shouldContain "var debugBuild: Boolean = false"
    }
}
