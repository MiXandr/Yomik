package eu.kanade.tachiyomi.data.novel

import java.util.concurrent.atomic.AtomicLong

/**
 * 小说扫描的**逐环节耗时**与文件系统调用计数（P0「EPUB 扫描一分多钟」的可测量证据）。
 *
 * ## 为什么需要它
 *
 * 「扫描慢」这个结论必须能被测量，而不是靠读代码推断：同一条代码路径在
 * 冷进程（首次导入）与热进程（再次刷新）差一个量级，不同 EPUB 结构
 * （有 NAV / 只有 spine / 有 cover-image / 只能回落取首图）走的路径也完全不同。
 *
 * 每个环节对应真实生产调用，扫描结束由 [dump] 输出**一行稳定格式**的日志：
 *
 * ```
 * NovelScanMetrics[scan] discover=xxms sync=xxms open=xxms toc=xxms cover=xxms txtIndex=xxms
 *   entries=n txtParsed=n txtCached=n epubTocParsed=n epubTocCached=n coverExtracted=n coverCached=n
 *   listFiles=n stat=n openStream=n
 * ```
 *
 * 计数口径与真实开销一一对应：
 *  - [listFiles]：目录枚举；
 *  - [stat]：`isDirectory` / `length` / `lastModified`；
 *  - [openStream]：打开文件内容（索引、封面、章节标题读取）；
 *  - [tocParsed] / [tocCached]：EPUB TOC 真正解析次数 / 命中缓存次数；
 *  - [coverExtracted] / [coverCached]：封面真正提取次数 / 命中缓存次数。
 *
 * 与 `ComicScanMetrics` 同一套约定：默认开启（每次自增只是一个非竞争 AtomicLong 加法，
 * 相比它所要统计的一次真实文件/zip 调用可忽略），诊断时读日志即可定位瓶颈。
 */
object NovelScanMetrics {

    /** 是否记录。默认开启：代价可忽略，换来线上也能看到每轮扫描的真实开销分布。 */
    @Volatile
    var enabled: Boolean = true

    // --- 文件系统调用计数 -------------------------------------------------
    val listFiles = AtomicLong()
    val stat = AtomicLong()
    val openStream = AtomicLong()

    // --- 解析/缓存命中计数 -------------------------------------------------
    val txtParsed = AtomicLong()
    val txtCached = AtomicLong()
    val epubTocParsed = AtomicLong()
    val epubTocCached = AtomicLong()
    val coverExtracted = AtomicLong()
    val coverCached = AtomicLong()

    /** 本轮**复用 DB 既有章节行**（文件 size+mtime 未变）而完全跳过解析的条数。 */
    val reusedChapters = AtomicLong()

    // --- 分环节耗时（毫秒）------------------------------------------------
    val openMs = AtomicLong()
    val tocMs = AtomicLong()
    val coverMs = AtomicLong()
    val txtIndexMs = AtomicLong()

    /** 本轮扫描的顶层条目数（不含隐藏项）。 */
    val entries = AtomicLong()

    fun reset() {
        listFiles.set(0)
        stat.set(0)
        openStream.set(0)
        txtParsed.set(0)
        txtCached.set(0)
        epubTocParsed.set(0)
        epubTocCached.set(0)
        coverExtracted.set(0)
        coverCached.set(0)
        openMs.set(0)
        tocMs.set(0)
        coverMs.set(0)
        txtIndexMs.set(0)
        entries.set(0)
    }

    inline fun count(counter: AtomicLong) {
        if (enabled) counter.incrementAndGet()
    }

    inline fun add(counter: AtomicLong, ms: Long) {
        if (enabled && ms > 0) counter.addAndGet(ms)
    }

    fun listFilesCall() = count(listFiles)
    fun statCall() = count(stat)
    fun openStreamCall() = count(openStream)

    fun txtParseCall() = count(txtParsed)
    fun txtCacheHit() = count(txtCached)
    fun epubTocParseCall() = count(epubTocParsed)
    fun epubTocCacheHit() = count(epubTocCached)
    fun coverExtractCall() = count(coverExtracted)
    fun coverCacheHit() = count(coverCached)
    fun chapterReuse() = count(reusedChapters)

    /** 计时一段代码并把它累加到 [counter]；返回被计时代码的返回值。 */
    inline fun <T> timed(counter: AtomicLong, block: () -> T): T {
        if (!enabled) return block()
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            add(counter, (System.nanoTime() - start) / 1_000_000)
        }
    }

    /** 一行稳定格式，便于 `adb logcat | grep NovelScanMetrics` 与脚本解析。 */
    fun dump(label: String): String =
        "NovelScanMetrics[$label] " +
            "openMs=${openMs.get()} tocMs=${tocMs.get()} coverMs=${coverMs.get()} " +
            "txtIndexMs=${txtIndexMs.get()} " +
            "entries=${entries.get()} " +
            "txtParsed=${txtParsed.get()} txtCached=${txtCached.get()} " +
            "epubTocParsed=${epubTocParsed.get()} epubTocCached=${epubTocCached.get()} " +
            "coverExtracted=${coverExtracted.get()} coverCached=${coverCached.get()} " +
            "reusedChapters=${reusedChapters.get()} " +
            "listFiles=${listFiles.get()} stat=${stat.get()} openStream=${openStream.get()}"
}
