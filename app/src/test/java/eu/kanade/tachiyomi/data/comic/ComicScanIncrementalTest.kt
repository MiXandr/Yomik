package eu.kanade.tachiyomi.data.comic

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

/**
 * P1-5：本地漫画扫描的**增量判定**纯逻辑测试（JVM，无 Android）。
 *
 * 这组测试锁死的是「什么情况下可以跳过完整校验」这条安全边界：
 *  - 统计量一致 → 跳过（性能收益的来源）；
 *  - 任何不确定（无记录、类型变化、无指纹基线、封面失效、mtime 不可信或变化、
 *    文件大小变化）→ **必须**完整校验（不允许为了省 IO 漏掉变化）；
 *  - SAF 不提供 lastModified（返回 0）→ 安全回退，绝不猜。
 */
class ComicScanIncrementalTest {

    private fun rec(
        isDirectory: Boolean = false,
        size: Long = 100L,
        mtime: Long = 1_700_000_000_000L,
        fingerprintPresent: Boolean = true,
        coverValid: Boolean = true,
        checkedAt: Long = 1_700_000_000_000L,
    ) = ComicScanIncremental.Recorded(isDirectory, size, mtime, fingerprintPresent, coverValid, checkedAt)

    /** 与 [rec] 的 checkedAt 对应的"现在"（刚校验完）。 */
    private val justChecked = 1_700_000_000_000L

    // ---------- 可以跳过 ----------

    @Test
    fun `unchanged file can skip full check`() {
        ComicScanIncremental.canSkipFullCheck(rec(), false, 100L, 1_700_000_000_000L, now = justChecked)
            .shouldBeTrue()
    }

    @Test
    fun `unchanged directory can skip full check`() {
        // 目录的 size 固定 -1，只有 mtime 参与比较。
        ComicScanIncremental.canSkipFullCheck(
            rec(isDirectory = true, size = -1L),
            true,
            -1L,
            1_700_000_000_000L,
            now = justChecked,
        ).shouldBeTrue()
    }

    // ---------- 超龄强制复核 ----------

    @Test
    fun `state older than the revalidation window forces a full check`() {
        // 不把正确性完全押在 provider 的 mtime 语义上：即使 mtime 一致，超龄也复核。
        ComicScanIncremental.canSkipFullCheck(
            rec(),
            false,
            100L,
            1_700_000_000_000L,
            now = justChecked + ComicScanIncremental.REVALIDATE_AFTER_MS + 1,
        ).shouldBeFalse()
    }

    @Test
    fun `state within the revalidation window still skips`() {
        ComicScanIncremental.canSkipFullCheck(
            rec(),
            false,
            100L,
            1_700_000_000_000L,
            now = justChecked + ComicScanIncremental.REVALIDATE_AFTER_MS - 1,
        ).shouldBeTrue()
    }

    @Test
    fun `missing checkedAt is treated as stale and forces a full check`() {
        // 本字段引入前的旧记录（at 缺失 → 0）：下一轮强制复核一次，然后写入 at。
        ComicScanIncremental.canSkipFullCheck(rec(checkedAt = 0L), false, 100L, 1_700_000_000_000L)
            .shouldBeFalse()
    }

    // ---------- 必须完整校验 ----------

    @Test
    fun `no recorded state forces full check`() {
        ComicScanIncremental.canSkipFullCheck(null, false, 100L, 1_700_000_000_000L).shouldBeFalse()
    }

    @Test
    fun `forceFull always forces full check`() {
        ComicScanIncremental.canSkipFullCheck(
            rec(),
            false,
            100L,
            1_700_000_000_000L,
            forceFull = true,
            now = justChecked,
        ).shouldBeFalse()
    }

    @Test
    fun `entry type change forces full check`() {
        // 同名条目从文件变成目录（被替换成文件夹漫画）：内容语义全变。
        ComicScanIncremental.canSkipFullCheck(
            rec(isDirectory = false),
            true,
            -1L,
            1_700_000_000_000L,
            now = justChecked,
        )
            .shouldBeFalse()
        ComicScanIncremental.canSkipFullCheck(
            rec(isDirectory = true, size = -1L),
            false,
            100L,
            1_700_000_000_000L,
            now = justChecked,
        ).shouldBeFalse()
    }

    @Test
    fun `missing fingerprint baseline forces full check`() {
        // 升级前入库、memo 里没有 fs_id：必须先完整校验一次回填指纹，
        // 否则移动/重命名匹配永远失去基线（丢进度）。
        ComicScanIncremental.canSkipFullCheck(
            rec(fingerprintPresent = false),
            false,
            100L,
            1_700_000_000_000L,
            now = justChecked,
        ).shouldBeFalse()
    }

    @Test
    fun `previously invalid cover forces recheck`() {
        // 上次封面提取失败：不能静默放弃，要继续尝试修复（保持修复前行为）。
        ComicScanIncremental.canSkipFullCheck(
            rec(coverValid = false),
            false,
            100L,
            1_700_000_000_000L,
            now = justChecked,
        ).shouldBeFalse()
    }

    @Test
    fun `mtime change forces full check`() {
        ComicScanIncremental.canSkipFullCheck(rec(), false, 100L, 1_700_000_000_001L, now = justChecked)
            .shouldBeFalse()
    }

    @Test
    fun `file size change forces full check even if mtime is identical`() {
        // 有些文件系统 mtime 精度只到秒：同一秒内替换内容时靠 size 兜住。
        ComicScanIncremental.canSkipFullCheck(rec(), false, 101L, 1_700_000_000_000L, now = justChecked)
            .shouldBeFalse()
    }

    // ---------- SAF：lastModified 不可信 ----------

    @Test
    fun `provider without lastModified never skips`() {
        // 部分 DocumentsProvider 的 lastModified() 返回 0：不可信 → 完整校验（安全但更慢）。
        ComicScanIncremental.canSkipFullCheck(rec(mtime = 0L), false, 100L, 0L, now = justChecked).shouldBeFalse()
        ComicScanIncremental.canSkipFullCheck(rec(mtime = 0L), false, 100L, 1L, now = justChecked).shouldBeFalse()
        ComicScanIncremental.canSkipFullCheck(rec(mtime = 5L), false, 100L, 0L, now = justChecked).shouldBeFalse()
    }

    // ---------- 持久化（memo 内 fs_stat 命名空间） ----------

    @Test
    fun `stat round trips through memo`() {
        val original = JsonObject(mapOf("reader" to JsonPrimitive("keep-me")))
        val memo = ComicScanIncremental.withStat(original, rec())
        ComicScanIncremental.decode(memo).shouldNotBeNull() shouldBe rec()
        // 既有字段必须保留（与 fs_id 一样是增量命名空间）。
        memo["reader"] shouldBe JsonPrimitive("keep-me")
    }

    @Test
    fun `stat does not disturb existing fingerprint namespace`() {
        val fp = ComicFingerprint.fileFsId(100L, ByteArray(4), ByteArray(4))
        val memo = ComicFingerprint.withFsId(JsonObject(emptyMap()), fp)
        val withStat = ComicScanIncremental.withStat(memo, rec())
        ComicFingerprint.readFsId(withStat) shouldBe fp
        ComicScanIncremental.decode(withStat) shouldBe rec()
    }

    @Test
    fun `decode rejects missing or incompatible state`() {
        ComicScanIncremental.decode(JsonObject(emptyMap())).shouldBeNull()
        // 版本过旧：结构变了 → 失效重算，不冒险沿用。
        val oldVersion = JsonObject(
            mapOf(
                ComicScanIncremental.STAT_KEY to JsonObject(
                    mapOf(
                        "v" to JsonPrimitive(0),
                        "dir" to JsonPrimitive(false),
                        "size" to JsonPrimitive(1),
                        "mtime" to JsonPrimitive(1),
                        "fp" to JsonPrimitive(true),
                        "cover" to JsonPrimitive(true),
                    ),
                ),
            ),
        )
        ComicScanIncremental.decode(oldVersion).shouldBeNull()
        // 非对象 / 字段缺失 / 类型不符：安全降级为"无状态"。
        ComicScanIncremental.decode(
            JsonObject(mapOf(ComicScanIncremental.STAT_KEY to JsonPrimitive("junk"))),
        ).shouldBeNull()
        ComicScanIncremental.decode(
            JsonObject(mapOf(ComicScanIncremental.STAT_KEY to JsonObject(mapOf("v" to JsonPrimitive(1))))),
        ).shouldBeNull()
        ComicScanIncremental.decode(
            JsonObject(
                mapOf(
                    ComicScanIncremental.STAT_KEY to JsonObject(
                        mapOf(
                            "v" to JsonPrimitive(1),
                            "dir" to JsonPrimitive("not-a-bool"),
                            "size" to JsonPrimitive(1),
                            "mtime" to JsonPrimitive(1),
                            "fp" to JsonPrimitive(true),
                            "cover" to JsonPrimitive(true),
                        ),
                    ),
                ),
            ),
        ).shouldBeNull()
    }

    @Test
    fun `cover outside the entry is detected by path not by uri scheme`() {
        val entryDir = "/storage/emulated/0/Android/data/app/files/comic/comic_00000"
        // 单文件漫画：封面在 app 私有 cacheDir（条目之外）→ 需要一次 File.exists() 兜底。
        ComicScanIncremental.isCoverOutsideEntry(
            "file:///data/user/0/app/cache/local_covers/abc.jpg",
            "/storage/emulated/0/Android/data/app/files/comic/single.cbz",
        ).shouldBeTrue()
        // 目录漫画：cover.jpg 就在条目目录内，**哪怕 URI 是 file://** 也不算外部
        // （这是本轮实测踩到的误判：把目录内封面当私有缓存 → 每轮多一次查询）。
        ComicScanIncremental.isCoverOutsideEntry("file://$entryDir/cover.jpg", entryDir).shouldBeFalse()
        // content:// 封面是目录内子项：由目录 mtime 覆盖，无需额外查询。
        ComicScanIncremental.isCoverOutsideEntry(
            "content://com.android.externalstorage.documents/tree/x/document/y",
            entryDir,
        ).shouldBeFalse()
        ComicScanIncremental.isCoverOutsideEntry(null, entryDir).shouldBeFalse()
        ComicScanIncremental.isCoverOutsideEntry("", entryDir).shouldBeFalse()
    }
}
