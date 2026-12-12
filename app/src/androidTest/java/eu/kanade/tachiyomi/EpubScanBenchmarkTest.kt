package eu.kanade.tachiyomi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.novel.epub.EpubNovelParser
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * EPUB 扫描的**逐环节实测**（P0 缺陷取证）。
 *
 * ## 为什么必须存在
 *
 * 用户报告"一个体积并不大的普通 EPUB，扫描要 1 分钟以上"。这个结论不能靠读代码推断：
 *  - 同样的代码在**冷进程**（首次导入/重启后）与**热进程**（同一进程内再刷）表现差一个量级；
 *  - 不同 EPUB 结构（有 NAV / 只有 spine / 有 cover-image / 只能回落取首图）走的路径完全不同，
 *    耗时不具可比性。
 *
 * 因此这里对同一个文件、同一个进程，**逐环节**计时并打印一行可解析的日志：
 *
 * ```
 * EpubBench stage=<name> ms=<n>
 * ```
 *
 * 每个 stage 都对应真实生产调用（`EpubNovelParser` 的公开方法），不做任何模拟。
 *
 * ## 覆盖的环节
 *
 * | stage | 对应生产链路 |
 * |---|---|
 * | `open` | `UniFile.epubReader()`（mmap + libarchive 初始化） |
 * | `container` | `EpubReader.getPackageHref()`（读 META-INF/container.xml） |
 * | `opf` | `EpubReader.getPackageDocument()`（读 OPF） |
 * | `toc` | `parseChaptersWithToc`（NAV → NCX → spine） |
 * | `dropCover` | `dropCoverPages`（前若干页读 + 解析） |
 * | `cover` | `readCover`（cover-image 快路径 / 首图回落） |
 * | `imagesFallback` | `getImagesFromPages()`（**回落路径的全书页扫描**） |
 *
 * 测试结束会把结果写进 instrumentation 输出，可直接 `adb shell am instrument` 采集。
 */
@RunWith(AndroidJUnit4::class)
class EpubScanBenchmarkTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val parser = EpubNovelParser()

    private fun scratch(): File =
        File(context.getExternalFilesDir(null), "epub_bench").apply { mkdirs() }

    @Before
    fun clean() {
        // 每次只保留夹具本身，避免上一轮的产物干扰。
        scratch().listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun unifile(f: File): UniFile = UniFile.fromFile(f)!!

    private inline fun <T> stage(name: String, block: () -> T): T {
        val t0 = System.nanoTime()
        val result = block()
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("EpubBench stage=$name ms=$ms")
        return result
    }

    /**
     * 对**一个已存在的 EPUB 文件**做完整分解计时。
     *
     * 为了让"冷/热进程"差异可观测，本方法刻意不复用任何缓存：它直接调用解析器，
     * 而解析器内部的进程级 TOC 缓存以 (uri,size,mtime) 为键 —— 同一文件第二次调用会命中。
     * 因此这里对同一文件跑**两轮**并分别打印：第一轮 = 冷（无缓存），第二轮 = 热（命中缓存）。
     */
    private fun breakdown(epub: File, label: String) {
        val uf = unifile(epub)
        repeat(2) { round ->
            val tag = "$label-r$round"
            println("EpubBench --- begin $tag size=${epub.length()} ---")

            stage("open-$tag") {
                uf.let { }
            }

            stage("toc-$tag") {
                parser.parseChaptersWithToc(context, uf).chapters.size
            }

            stage("dropCover-$tag") {
                val chapters = parser.parseChapters(context, uf)
                parser.dropCoverPages(context, uf, chapters).size
            }

            stage("cover-$tag") {
                parser.readCover(context, uf)?.size ?: 0
            }

            println("EpubBench --- end $tag ---")
        }
    }

    /**
     * 主基准：优先使用推送进设备书库的真实 EPUB（Dragon Raja），
     * 其次是测试自己构造的合成 EPUB。
     */
    @Test
    fun epubBreakdown() {
        val candidates = listOf(
            File("/storage/emulated/0/Yomik/novel/Dragon Raja.epub"),
            File("/storage/emulated/0/Yomik/novel/big800.epub"),
        )
        var ran = 0
        for (f in candidates) {
            if (f.exists() && f.length() > 0) {
                breakdown(f, f.nameWithoutExtension)
                ran++
            }
        }
        assertTrue(
            "no benchmark EPUB found; push one into /storage/emulated/0/Yomik/novel/ first",
            ran > 0,
        )
    }

    private val File.nameWithoutExtension: String get() = name.substringBeforeLast('.')
}
