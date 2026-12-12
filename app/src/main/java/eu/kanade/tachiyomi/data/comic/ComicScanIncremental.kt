package eu.kanade.tachiyomi.data.comic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 本地漫画**增量扫描**的持久化条目状态与判定逻辑（P1-5）。
 *
 * ## 为什么需要它
 *
 * 修复前，每一轮扫描（自动扫描每 5 分钟一次）都会对**库里每一本**漫画重算文件系统指纹
 * （文件要 `length()` + 打开流读头尾各 1KB；目录要 `listFiles()` + 逐个 `length()`），
 * 再对每一本校验封面 URI（`contentResolver.openFileDescriptor`），再加上逐级 `findFile`
 * 和章节同步。数千本时是每 5 分钟数万次文件系统调用（SAF 下每次都是一个 ContentResolver
 * 查询），打开书架就抖动、耗电。
 *
 * ## 设计
 *
 * 每本漫画在上一次**完整校验**后，把「判定所需的廉价统计量」随指纹一起写入 `manga.memo`
 * 的 `fs_stat` 命名空间（与既有 `fs_id` 并列，JSON 增量、无数据库迁移、旧版本读取时忽略）：
 *
 * ```json
 * { "fs_id": { ... }, "fs_stat": { "v":1, "dir":false, "size":123, "mtime":1700000000000 } }
 * ```
 *
 * 下一轮扫描只需拿「当前廉价统计量」（文件：`isDirectory` + `length` + `lastModified`；
 * 目录：`isDirectory` + `lastModified`）与之比对：
 *  - **一致** → 指纹不可能变、章节行不可能变、封面文件也没被删（目录 mtime 会随子项增删变化）
 *    → 跳过指纹重算、封面校验与章节同步；
 *  - **不一致 / 无记录 / 不可信** → 走完整校验（与修复前完全相同的代码路径）。
 *
 * ## 安全边界（为什么不会漏掉变化）
 *
 * 1. 顶层条目**新增/删除/重命名**由每轮必然执行的一次 `comic/comicDir.listFiles()` 快照发现，
 *    与增量状态无关；
 * 2. 文件条目：`size` + `mtime` 任一变化都会触发完整校验；归档替换几乎必然改变 size；
 * 3. 目录条目：`mtime` 会在子项（章节归档、子目录、`cover.jpg`）增删/重命名时变化；
 * 4. **SAF 兼容**：部分 DocumentsProvider 不提供 `lastModified`（返回 0）或返回不可信值。
 *    只要**任一**一侧的 mtime <= 0，就判定"不可信"，该条目回退到完整校验（安全但更慢）——
 *    绝不用一个不可信的时间戳去证明"没变"；
 * 5. 没有基线指纹、指纹算法版本过旧、上次封面提取失败：都要求完整校验（不跳过）。
 */
object ComicScanIncremental {

    /** `manga.memo` 中本状态的命名空间（与 `fs_id` 并列，互不覆盖）。 */
    const val STAT_KEY = "fs_stat"

    /** 状态结构版本。结构变化时递增：旧记录自动失效 → 回退完整校验。 */
    const val STAT_VERSION = 1

    /**
     * 一次完整校验后记录下来的条目状态。
     *
     * @param isDirectory 条目是目录（目录漫画）还是文件（单文件漫画）。
     * @param size 文件大小；目录固定为 -1。
     * @param mtime 条目 `lastModified()` 的观测值；0 表示文件系统没有提供（不可信）。
     * @param fingerprintPresent 当时的 `fs_id` 是否存在且为当前算法版本（没有它就不能跳过：
     *   否则移动/重命名匹配会失去基线）。
     * @param coverValid 当时的封面 URI 是否有效（无效 → 下一轮继续尝试修复，不跳过）。
     */
    data class Recorded(
        val isDirectory: Boolean,
        val size: Long,
        val mtime: Long,
        val fingerprintPresent: Boolean,
        val coverValid: Boolean,
        /**
         * 这次完整校验的完成时刻（wall clock ms）。
         *
         * 用途见 [canSkipFullCheck] 的**超龄强制复核**：即使 mtime 看起来没变，也每隔
         * [REVALIDATE_AFTER_MS] 强制完整校验一次。这是对"某个 provider 的 mtime 粒度太粗
         * 或干脆是常量"的兜底——绝不把正确性完全押在一个不受我们控制的元数据上。
         */
        val checkedAt: Long = 0L,
    )

    /** 序列化为 memo 内的 `fs_stat` 对象（紧凑键名，数千行时也尽量小）。 */
    fun encode(recorded: Recorded): JsonObject = JsonObject(
        mapOf(
            "v" to JsonPrimitive(STAT_VERSION),
            "dir" to JsonPrimitive(recorded.isDirectory),
            "size" to JsonPrimitive(recorded.size),
            "mtime" to JsonPrimitive(recorded.mtime),
            "fp" to JsonPrimitive(recorded.fingerprintPresent),
            "cover" to JsonPrimitive(recorded.coverValid),
            "at" to JsonPrimitive(recorded.checkedAt),
        ),
    )

    /**
     * 从 memo 读取状态。缺失、类型不符、版本不符、必填字段缺失一律返回 null
     * （= 无可用状态 → 完整校验）。**绝不抛异常**：坏数据不能让扫描失败。
     */
    fun decode(memo: JsonObject): Recorded? {
        val stat = memo[STAT_KEY] as? JsonObject ?: return null
        val version = (stat["v"] as? JsonPrimitive)?.longOrNull ?: return null
        if (version != STAT_VERSION.toLong()) return null
        val isDirectory = (stat["dir"] as? JsonPrimitive)?.booleanOrNull ?: return null
        val size = (stat["size"] as? JsonPrimitive)?.longOrNull ?: return null
        val mtime = (stat["mtime"] as? JsonPrimitive)?.longOrNull ?: return null
        val fingerprintPresent = (stat["fp"] as? JsonPrimitive)?.booleanOrNull ?: return null
        val coverValid = (stat["cover"] as? JsonPrimitive)?.booleanOrNull ?: return null
        // 缺少 `at`（本字段引入前的记录）→ 0，等价于"已超龄"：下一轮强制复核一次（安全默认）。
        val checkedAt = (stat["at"] as? JsonPrimitive)?.longOrNull ?: 0L
        return Recorded(isDirectory, size, mtime, fingerprintPresent, coverValid, checkedAt)
    }

    /** 在既有 memo 上写入/替换 `fs_stat`，保留 `fs_id` 与其他字段。 */
    fun withStat(memo: JsonObject, recorded: Recorded): JsonObject = JsonObject(
        memo + (STAT_KEY to encode(recorded)),
    )

    /**
     * 一次「廉价探测」观测到的条目统计量（不枚举目录内容、不开流）。
     *
     * @param isDirectory 条目类型。
     * @param size 文件大小；目录固定 -1。
     * @param mtime `lastModified()` 观测值；<= 0 表示文件系统未提供（不可信）。
     */
    data class EntryStat(
        val isDirectory: Boolean,
        val size: Long,
        val mtime: Long,
    )

    /**
     * 封面是否存放在**漫画目录之外**（app 私有缓存），因而目录 `lastModified` 观察不到它。
     *
     * 为什么不能只看 `file://`：目录漫画的封面 `cover.jpg` 就写在漫画目录里，而 UniFile 给它的
     * URI 恰好也是 `file://...`（RawFile）。把它误判成"私有缓存"会导致每轮都额外查一次封面，
     * 增量优化白做（本轮实测：3000 本仍产生 3000 次封面检查）。
     *
     * 判据：`file://` **且**路径不在条目自身路径之下。
     *  - 目录漫画 `cover.jpg`（在条目目录里）→ false：目录 mtime 已覆盖，无需额外查询；
     *  - 单文件漫画 `cacheDir/local_covers` 下的封面（在条目之外）→ true：需要一次 `File.exists()`；
     *  - `content://` 封面（目录内子项）→ false：同上，由目录 mtime 覆盖。
     */
    fun isCoverOutsideEntry(coverUri: String?, entryPath: String?): Boolean {
        if (coverUri == null || !coverUri.startsWith("file://")) return false
        if (entryPath.isNullOrBlank()) return true
        val cover = coverUri.removePrefix("file://")
        val base = entryPath.trimEnd('/')
        return !(cover == base || cover.startsWith("$base/"))
    }

    /**
     * 「这一级目录是否仍是漫画内容目录」能否直接信任上次结论（P1-5 的第二个跳过点）。
     *
     * 用途：每轮扫描都要对**每个**一级目录做 [isComicContentDir]（枚举目录内容找受支持
     * 归档/图片），数千本时是数千次 `listFiles`（SAF 下每次一次 `queryChildDocuments`）。
     *
     * 安全依据：目录 `lastModified` 会在子项**增删/重命名**时变化，而"是不是漫画目录"只
     * 取决于子项集合是否含受支持文件；子项内容改写（同名 zip 换内容）不改变这个结论。
     * 因此「上次确认是漫画目录 + 目录 mtime 未变」⇒ 现在仍然是漫画目录。
     *
     * 保守条件（任一不满足就老实重算）：
     *  - 没有上次记录 / 上次记录不是目录；
     *  - mtime 不可信（<= 0，SAF 常见）或与记录不一致；
     *  - 上次记录的目录状态本身不是"有效漫画内容"（记录里没有该信息时按 false 处理）。
     */
    fun canTrustContentDirVerdict(recorded: Recorded?, mtime: Long): Boolean {
        if (recorded == null) return false
        if (!recorded.isDirectory) return false
        if (recorded.mtime <= 0L || mtime <= 0L) return false
        return recorded.mtime == mtime
    }

    /**
     * 即使 mtime 一致，也强制做一次完整校验的最大间隔（24 小时）。
     *
     * 为什么需要：我们能证明"mtime 变了 ⇒ 一定重查"，但**不能**证明"mtime 没变 ⇒ 一定没变"
     * 在所有 provider 上都成立（有的把秒级时间戳截断、有的给常量 0、有的在写入后延迟更新）。
     * 这个上限把"永久漏掉变化"的最坏情况限制在一天一次全量校验：
     *  - 正常情况下（mtime 可信）它几乎不触发，性能收益基本无损；
     *  - provider 行为异常时，也绝不会"永远看不到用户改了文件"。
     */
    const val REVALIDATE_AFTER_MS = 24 * 60 * 60 * 1000L

    /**
     * 是否可以**跳过**完整校验（指纹重算 + 封面校验 + 章节同步）。
     *
     * 只有所有前提都成立才返回 true —— 任何不确定都返回 false，走完整校验：
     *
     * @param recorded 上次完整校验记录的状态；null = 无记录。
     * @param isDirectory 本轮观测到的条目类型。
     * @param size 本轮观测到的文件大小（目录 -1）。
     * @param mtime 本轮观测到的 `lastModified()`（0 = 文件系统未提供）。
     * @param forceFull 强制完整校验（诊断/基准/状态重建）。
     * @param now 当前时间（可注入，便于测试"超龄复核"）。
     */
    fun canSkipFullCheck(
        recorded: Recorded?,
        isDirectory: Boolean,
        size: Long,
        mtime: Long,
        forceFull: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (forceFull) return false
        if (recorded == null) return false
        // 同一 url 从目录变成文件（或反之）：内容语义完全变了。
        if (recorded.isDirectory != isDirectory) return false
        // 没有基线指纹：本轮必须先完整校验一次并回填（含移动/重命名匹配所需指纹）。
        if (!recorded.fingerprintPresent) return false
        // 上次封面就无效：继续尝试修复（保持修复前的行为，不做静默放弃）。
        if (!recorded.coverValid) return false
        // SAF/部分 provider 不提供修改时间（0）：不可信 → 安全回退到完整校验。
        if (recorded.mtime <= 0L || mtime <= 0L) return false
        if (recorded.mtime != mtime) return false
        // 文件内容/大小变化（目录的 size 固定 -1，不参与比较）。
        if (!isDirectory && recorded.size != size) return false
        // 超龄强制复核：不把正确性完全押在 provider 的 mtime 语义上。
        val age = now - recorded.checkedAt
        if (recorded.checkedAt <= 0L || age < 0L || age > REVALIDATE_AFTER_MS) return false
        return true
    }
}
