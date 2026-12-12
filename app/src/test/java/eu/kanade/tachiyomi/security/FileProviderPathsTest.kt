package eu.kanade.tachiyomi.security

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * P2-26：FileProvider 暴露范围的**源码级回归测试**。
 *
 * ## 为什么用 XML 解析而不是运行时 `FileProvider.getUriForFile`
 *
 * `getUriForFile` 需要真实 `Context` 与已安装的 provider，JVM 单测里跑不了
 * （本项目没有 Robolectric，见 `gradle/libs.versions.toml` 无该依赖）。
 * 但这条缺陷的本质是**`provider_paths.xml` 里写了过宽的根**，
 * 而这份文件是纯 XML —— 直接解析它来断言"没有过宽映射"既准确又不会退化。
 *
 * ## 断言的是"语义"而不是"某一行"
 *
 * 关键判据：**不允许出现能把整个共享存储暴露出去的映射**。
 * 具体包括：
 * - 任何 `root-path` / `external-path` 的 `path="/"` 或 `path="."`
 *   （等价于整个外部存储根）；
 * - 任何 `path` 以 `/storage` 开头且指向 `/storage` 本身或其上级；
 * - `root-path` 指向 `/storage/`（历史缺陷正是这一条）。
 *
 * 同时保留"必需目录仍然存在"的正向断言，防止有人为了过检查把功能目录一起删掉
 * （任务明确要求：不得直接删除 FileProvider 功能）。
 */
class FileProviderPathsTest {

    private fun providerPathsFile(): File {
        val relative = "src/main/res/xml/provider_paths.xml"
        val direct = File(relative)
        if (direct.exists()) return direct

        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/$relative")
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("找不到 provider_paths.xml（工作目录=${File(".").absolutePath}）")
    }

    private data class Entry(val tag: String, val name: String?, val path: String?)

    private fun entries(): List<Entry> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(providerPathsFile())
        val root = doc.documentElement
        val nodes = root.childNodes
        val out = mutableListOf<Entry>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
            val el = node as org.w3c.dom.Element
            out += Entry(
                tag = el.tagName,
                name = el.getAttribute("name").ifBlank { null },
                path = el.getAttribute("path").ifBlank { null },
            )
        }
        return out
    }

    // ---------------- 核心：不得暴露整个共享存储 ----------------

    @Test
    fun `no entry exposes the whole shared storage root`() {
        val offenders = entries().filter { entry ->
            val path = entry.path?.trim() ?: return@filter false
            when (entry.tag) {
                // root-path 是绝对路径；"/" 或 "/storage" 或 "/storage/" 都是全盘
                "root-path" -> path == "/" || path.trimEnd('/') == "/storage"
                // external-path 是相对于主外部存储根；"." 或 "" 就是根本身
                "external-path" -> path == "." || path == "/"
                // external-files-path 相对本应用私有目录，"." 是允许的
                // （它是 /Android/data/<pkg>/files，不含其他应用数据）
                else -> false
            }
        }

        offenders.shouldBeEmpty()
    }

    @Test
    fun `the historical storage-wide root-path is gone`() {
        // 证据行：旧 provider_paths.xml:12-14 的 <root-path name="ext_storage" path="/storage/" />
        val hasStorageRoot = entries().any {
            it.tag == "root-path" && it.path?.trimEnd('/') == "/storage"
        }
        hasStorageRoot shouldBe false
    }

    @Test
    fun `no external-path maps the entire primary external storage`() {
        entries().filter { it.tag == "external-path" }.forEach { entry ->
            (entry.path == ".") shouldBe false
            (entry.path == "/") shouldBe false
        }
    }

    // ---------------- 功能不能被删掉 ----------------

    @Test
    fun `the directories that are actually shared are still exposed`() {
        val tags = entries().map { it.tag }.toSet()
        // 崩溃日志 / 更新错误日志 / 恢复错误日志 / 扩展 APK / 分享的漫画页图片
        (tags.contains("cache-path")) shouldBe true
        // 下载完成后用于安装的 update.apk（externalCacheDir）
        (tags.contains("external-cache-path")) shouldBe true
    }

    @Test
    fun `the public pictures directory stays reachable for pre-Q image saving`() {
        // ImageSaver 在 SDK < Q 时把图片写进公开 Pictures 目录，随后立即
        // getUriCompat()。若这里删掉，Android 9 及以下分享/保存图片会抛
        // IllegalArgumentException("Failed to find configured root")。
        val pictures = entries().any {
            it.tag == "external-path" && it.path?.trimEnd('/')?.endsWith("Pictures") == true
        }
        pictures shouldBe true
    }

    // ---------------- 结构约束 ----------------

    @Test
    fun `every entry has a name and a path`() {
        entries().forEach { entry ->
            requireNotNull(entry.name) { "provider_paths 条目缺少 name：$entry" }
            requireNotNull(entry.path) { "provider_paths 条目缺少 path：$entry" }
        }
    }

    @Test
    fun `entry names are unique`() {
        val names = entries().mapNotNull { it.name }
        names.distinct().size shouldBe names.size
    }

    @Test
    fun `no entry points at another application's private directory`() {
        // /storage/emulated/0/Android/data/<其他包名>/ 属于其他应用
        entries().forEach { entry ->
            val path = entry.path.orEmpty()
            if (path.contains("/Android/data/") || path.contains("/Android/obb/")) {
                error("provider_paths 不应指向其他应用的私有目录：$entry")
            }
        }
    }

    @Test
    fun `root-path entries are limited to an explicit narrow directory`() {
        entries().filter { it.tag == "root-path" }.forEach { entry ->
            val path = entry.path.orEmpty()
            // root-path 只允许指向具体目录（本轮允许 /storage/emulated/0/Pictures），
            // 不允许指向卷根或更上级。
            val trimmed = path.trimEnd('/')
            (trimmed == "/storage" || trimmed == "/storage/emulated" || trimmed == "/storage/emulated/0") shouldBe false
        }
    }

    @Test
    fun `the manifest still declares a grantable file provider`() {
        // 不得为了"修复暴露面"而直接把 provider 删掉（任务明确禁止）。
        val manifest = providerPathsFile().parentFile.parentFile.parentFile.resolve("AndroidManifest.xml")
        val resolved = if (manifest.exists()) {
            manifest
        } else {
            var dir: File? = File(".").absoluteFile
            var found: File? = null
            while (dir != null) {
                val candidate = File(dir, "app/src/main/AndroidManifest.xml")
                if (candidate.exists()) {
                    found = candidate
                    break
                }
                dir = dir.parentFile
            }
            requireNotNull(found) { "找不到 AndroidManifest.xml" }
        }

        val text = resolved.readText()
        text shouldContain "androidx.core.content.FileProvider"
        text shouldContain "grantUriPermissions=\"true\""
        text shouldContain "@xml/provider_paths"
    }

    @Test
    fun `the provider is not exported`() {
        var dir: File? = File(".").absoluteFile
        var found: File? = null
        while (dir != null) {
            val candidate = File(dir, "app/src/main/AndroidManifest.xml")
            if (candidate.exists()) {
                found = candidate
                break
            }
            dir = dir.parentFile
        }
        val text = requireNotNull(found) { "找不到 AndroidManifest.xml" }.readText()
        val idx = text.indexOf("androidx.core.content.FileProvider")
        require(idx >= 0) { "清单里没有 FileProvider" }
        // 在 provider 声明块内必须有 exported="false"
        val block = text.substring(idx, minOf(text.length, idx + 500))
        block shouldContain "android:exported=\"false\""
    }
}
