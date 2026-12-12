package eu.kanade.tachiyomi.data.comic

import java.util.concurrent.atomic.AtomicLong

/**
 * 本地漫画扫描的**文件系统调用计数**（P1-5 的可测量证据）。
 *
 * 为什么需要它：审计结论是"每 5 分钟对数千本重算指纹/校验封面 → 数万次文件系统调用"。
 * 这个结论必须能被**测量**，而不是靠读代码推断。计数器只在扫描器自身的廉价路径上自增
 * （每次 +1，代价可忽略），扫描结束由 [dump] 输出一行稳定的日志；诊断/基准时打开
 * [enabled]，正常使用不输出额外日志。
 *
 * 计数口径（与 SAF 上真实开销一一对应）：
 *  - [listFiles]：目录枚举（SAF 下是一次 `queryChildDocuments`）；
 *  - [stat]：`isDirectory` / `length` / `lastModified` 三类元数据读取（SAF 下各是一次
 *    `query`，`lastModified` 在部分 provider 上直接返回 0）；
 *  - [openStream]：打开文件内容流（指纹采样 / 封面提取）；
 *  - [coverCheck]：封面 URI 校验（content:// 是一次 `openFileDescriptor`）；
 *  - [findFile]：按名查找（SAF 非 ExternalStorage 路径下会枚举整层）；
 *  - [fingerprint]：完整指纹计算次数（= 目录 listFiles 或文件开流的**重活**入口）。
 */
object ComicScanMetrics {

    /**
     * 是否记录。默认开启：每次自增只是一个非竞争 `AtomicLong` 加法，相比它所要统计的
     * 一次真实文件系统/ContentResolver 调用（微秒~毫秒级）可忽略；换来的是**线上也能**
     * 看到每轮扫描的真实调用量（性能问题不再只能靠读代码推断）。
     */
    @Volatile
    var enabled: Boolean = true

    val listFiles = AtomicLong()
    val stat = AtomicLong()
    val openStream = AtomicLong()
    val coverCheck = AtomicLong()
    val findFile = AtomicLong()
    val fingerprint = AtomicLong()

    /** 本轮因增量状态命中而跳过完整校验的条目数（观测用）。 */
    val skippedFull = AtomicLong()

    /** 本轮走了完整校验的条目数（观测用）。 */
    val fullChecked = AtomicLong()

    fun reset() {
        listFiles.set(0)
        stat.set(0)
        openStream.set(0)
        coverCheck.set(0)
        findFile.set(0)
        fingerprint.set(0)
        skippedFull.set(0)
        fullChecked.set(0)
    }

    /** 一行稳定格式，便于 `adb logcat | grep ComicScanMetrics` 与脚本解析。 */
    fun dump(label: String): String =
        "ComicScanMetrics[$label] " +
            "listFiles=${listFiles.get()} stat=${stat.get()} openStream=${openStream.get()} " +
            "coverCheck=${coverCheck.get()} findFile=${findFile.get()} fingerprint=${fingerprint.get()} " +
            "skipFull=${skippedFull.get()} fullChecked=${fullChecked.get()}"

    /** 记录一次的便捷包装（关闭时零开销）。 */
    inline fun count(counter: AtomicLong) {
        if (enabled) counter.incrementAndGet()
    }

    fun listFilesCall() = count(listFiles)
    fun statCall() = count(stat)
    fun openStreamCall() = count(openStream)
    fun coverCheckCall() = count(coverCheck)
    fun findFileCall() = count(findFile)
    fun fingerprintCall() = count(fingerprint)

    /** 记录一次"因增量状态命中而跳过完整校验"。 */
    fun skippedFullCheck() {
        if (enabled) skippedFull.incrementAndGet()
    }

    /** 记录一次"走了完整校验"。 */
    fun fullCheck() {
        if (enabled) fullChecked.incrementAndGet()
    }
}
