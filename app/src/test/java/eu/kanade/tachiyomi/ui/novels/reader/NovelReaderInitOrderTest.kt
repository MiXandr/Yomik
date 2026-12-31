package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 0.0.5-3 TXT 快速打开空引用（`NovelEncodingOverrideStore.overrideOf(long)` on a null object
 * reference）的源码级回归约束。
 *
 * 根因：ViewModel 源码中位于字段初始化**之前**的 init 块用 `viewModelScope.launch`（默认
 * `Dispatchers.Main.immediate`）启动 `initialize()`。主线程构造时协程体会同步执行到首个挂起，
 * 而同步 SQLite 驱动下 `awaitAsOneOrNull()` 可以不挂起，`loadChapters()` 的 IO 块因此可能在
 * 构造函数尾部字段（`encodingOverrides` 等）赋值之前读取到 null。重试时对象已构造完所以成功。
 *
 * 这里锁定修复的两个条件，防止以后把 init 块挪回前面或改回 immediate 启动：
 *  1. 启动 `initialize()` 的 init 块位于 `encodingOverrides` / `largeCache` / `epubParser` /
 *     `_encodingOverride` / `_effectiveEncoding` 等字段**之后**；
 *  2. 该 init 块用非 immediate 的 `Dispatchers.Main` 延迟投递，构造函数一定先完成。
 */
class NovelReaderInitOrderTest {

    private fun readerSource(): String {
        val relative = "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderScreen.kt"
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relative")
    }

    /** 只取 `NovelReaderViewModel` 的类体（到 `companion object` 前）。 */
    private fun viewModelBody(src: String): String {
        val start = src.indexOf("class NovelReaderViewModel(")
        require(start >= 0) { "找不到 NovelReaderViewModel" }
        val end = src.indexOf("companion object {", start)
        require(end > start) { "找不到 NovelReaderViewModel 的 companion object" }
        return src.substring(start, end)
    }

    @Test
    fun `initialize is started from an init block placed after every field it depends on`() {
        val body = viewModelBody(readerSource())

        val initTrigger = body.lastIndexOf("viewModelScope.launch(Dispatchers.Main) { initialize() }")
        require(initTrigger >= 0) { "找不到放在类末尾的 initialize() 启动" }

        // 这些字段都在 initialize()/loadChapters() 的同步路径或紧随其后的 IO 块里被读取，
        // 它们的赋值必须发生在启动 initialize() 的 init 块之前。
        listOf(
            "private val largeCache: LargeTxtIndexCache = Injekt.get()",
            "private val encodingOverrides: NovelEncodingOverrideStore = Injekt.get()",
            "private val _encodingOverride = MutableStateFlow<String?>(null)",
            "private val _effectiveEncoding = MutableStateFlow<String?>(null)",
            "private val epubParser = EpubNovelParser()",
        ).forEach { declaration ->
            val fieldIndex = body.indexOf(declaration)
            require(fieldIndex >= 0) { "找不到字段声明：$declaration" }
            (fieldIndex < initTrigger) shouldBe true
        }
    }

    @Test
    fun `no earlier init block starts initialize eagerly`() {
        val body = viewModelBody(readerSource())

        // 逐个抓 init 块（到匹配的右花括号），确认除类末尾那一个之外没有任何 init 块启动 initialize。
        val initStarts = Regex("""\binit\s*\{""").findAll(body).map { it.range.first }.toList()
        require(initStarts.isNotEmpty()) { "ViewModel 应该至少有一个 init 块" }
        var triggerBlocks = 0
        for (start in initStarts) {
            val block = extractBraceBlock(body, body.indexOf('{', start))
            if ("initialize()" in block) {
                triggerBlocks++
                block shouldContain "viewModelScope.launch(Dispatchers.Main) { initialize() }"
                // 旧的 immediate/默认启动：`viewModelScope.launch { initialize() }` 不允许出现在 init 块中。
                block shouldNotContain "viewModelScope.launch { initialize() }"
                // init 块内不应再包含任何字段赋值（它必须是类体最后一个初始化阶段）。
                val after = body.substring(body.indexOf('{', start) + block.length + 1)
                val laterFields = Regex("""^\s{4}private (val|var) \w+.*=.*""", RegexOption.MULTILINE)
                    .findAll(after).count()
                laterFields shouldBe 0
            }
        }
        triggerBlocks shouldBe 1
    }

    private fun extractBraceBlock(text: String, openBraceIndex: Int): String {
        require(text.getOrNull(openBraceIndex) == '{')
        var depth = 0
        for (i in openBraceIndex until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(openBraceIndex + 1, i)
                }
            }
        }
        error("init 块花括号不平衡")
    }
}
