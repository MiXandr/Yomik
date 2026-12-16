package eu.kanade.tachiyomi.data.comic

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mihon.core.common.extensions.EMPTY
import org.junit.jupiter.api.Test

/**
 * Phase 3-C-2：ComicFingerprint（Stable ID 移动/重命名匹配所用的 memo 指纹）纯 JVM 单测。
 *
 * 覆盖 Phase 3-B 定稿设计：
 *  - 文件指纹 = size + 头尾各 1KB 采样 SHA-256（不解压、O(2KB)）；
 *  - 文件夹指纹 = 一级子项（目录/归档名 + size）稳定摘要（顺序无关）；
 *  - memo 只读写 fs_id 键，保留其他既有字段；
 *  - 旧行无指纹 / memo 非预期格式 → readFsId 返回 null（安全降级，不参与匹配）。
 */
class ComicFingerprintTest {

    private val head = ByteArray(ComicFingerprint.SAMPLE_BYTES) { (it % 251).toByte() }
    private val tail = ByteArray(ComicFingerprint.SAMPLE_BYTES) { ((it * 7) % 251).toByte() }

    // ---------- 文件指纹 ----------

    @Test
    fun `file fingerprint carries size kind and hashes`() {
        val fp = ComicFingerprint.fileFsId(4_000_000L, head, tail)
        fp["kind"] shouldBe JsonPrimitive("file")
        fp["size"] shouldBe JsonPrimitive(4_000_000L)
        fp["head"].shouldNotBeNull()
        fp["tail"].shouldNotBeNull()
    }

    @Test
    fun `fingerprints carry current algorithm version`() {
        ComicFingerprint.fileFsId(4_000_000L, head, tail)["v"] shouldBe
            JsonPrimitive(ComicFingerprint.FINGERPRINT_VERSION)
        ComicFingerprint.folderFsId(listOf("001.zip=100"))["v"] shouldBe
            JsonPrimitive(ComicFingerprint.FINGERPRINT_VERSION)
    }

    @Test
    fun `isCurrentVersion accepts current and rejects old or missing version`() {
        ComicFingerprint.isCurrentVersion(ComicFingerprint.fileFsId(1L, head, tail)) shouldBe true
        // 旧版指纹（0.20.4.37 写入，无 v 字段）→ 需重算回填。
        ComicFingerprint.isCurrentVersion(
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("folder"),
                    "children" to JsonPrimitive("x"),
                ),
            ),
        )
            .shouldBeFalse()
        ComicFingerprint.isCurrentVersion(JsonObject(mapOf("kind" to JsonPrimitive("file"), "v" to JsonPrimitive(0))))
            .shouldBeFalse()
    }

    @Test
    fun `isCoverArtName matches app generated cover files case insensitively`() {
        ComicFingerprint.isCoverArtName("cover.jpg") shouldBe true
        ComicFingerprint.isCoverArtName("COVER.PNG") shouldBe true
        ComicFingerprint.isCoverArtName("cover.webp") shouldBe true
        ComicFingerprint.isCoverArtName("sub/cover.jpg") shouldBe true
        ComicFingerprint.isCoverArtName("001.png").shouldBeFalse()
        ComicFingerprint.isCoverArtName("cover.txt").shouldBeFalse()
        ComicFingerprint.isCoverArtName("cover.zip").shouldBeFalse()
    }

    @Test
    fun `same content produces identical fingerprint`() {
        val a = ComicFingerprint.fileFsId(100L, head, tail)
        val b = ComicFingerprint.fileFsId(100L, head.copyOf(), tail.copyOf())
        a shouldBe b
    }

    @Test
    fun `different head produces different fingerprint`() {
        val other = ByteArray(ComicFingerprint.SAMPLE_BYTES) { 0 }
        ComicFingerprint.fileFsId(100L, head, tail) shouldNotBe ComicFingerprint.fileFsId(100L, other, tail)
    }

    @Test
    fun `different tail produces different fingerprint`() {
        val other = ByteArray(ComicFingerprint.SAMPLE_BYTES) { 1 }
        ComicFingerprint.fileFsId(100L, head, tail) shouldNotBe ComicFingerprint.fileFsId(100L, head, other)
    }

    @Test
    fun `different size produces different fingerprint`() {
        ComicFingerprint.fileFsId(100L, head, tail) shouldNotBe ComicFingerprint.fileFsId(101L, head, tail)
    }

    // ---------- 文件夹指纹 ----------

    @Test
    fun `folder fingerprint is order independent`() {
        val a = ComicFingerprint.folderFsId(listOf("001.zip=100", "002.zip=200", "sub=dir"))
        val b = ComicFingerprint.folderFsId(listOf("002.zip=200", "sub=dir", "001.zip=100"))
        a shouldBe b
    }

    @Test
    fun `folder fingerprint changes when children change`() {
        ComicFingerprint.folderFsId(listOf("001.zip=100", "002.zip=200"))
            .shouldNotBe(ComicFingerprint.folderFsId(listOf("001.zip=101", "002.zip=200")))
    }

    // ---------- memo 读写（不覆盖既有字段、兼容异常格式） ----------

    @Test
    fun `withFsId preserves existing memo fields`() {
        val original = JsonObject(mapOf("reader" to JsonPrimitive("favorite")))
        val fp = ComicFingerprint.fileFsId(1L, head, tail)
        val memo = ComicFingerprint.withFsId(original, fp)
        memo["reader"] shouldBe JsonPrimitive("favorite")
        memo[ComicFingerprint.FINGERPRINT_KEY] shouldBe fp
    }

    @Test
    fun `readFsId extracts fs_id when present`() {
        val fp = ComicFingerprint.fileFsId(1L, head, tail)
        val memo = ComicFingerprint.withFsId(JsonObject(mapOf("a" to JsonPrimitive("b"))), fp)
        ComicFingerprint.readFsId(memo).shouldNotBeNull() shouldBe fp
    }

    @Test
    fun `readFsId returns null for empty or incompatible memo`() {
        ComicFingerprint.readFsId(JsonObject.EMPTY).shouldBeNull()
        ComicFingerprint.readFsId(JsonObject(mapOf(ComicFingerprint.FINGERPRINT_KEY to JsonPrimitive("not-an-object"))))
            .shouldBeNull()
        ComicFingerprint.readFsId(JsonObject(mapOf(ComicFingerprint.FINGERPRINT_KEY to JsonPrimitive(1))))
            .shouldBeNull()
    }

    // ---------- 哈希稳定性 ----------

    @Test
    fun `sha256 is stable base64 and input sensitive`() {
        ComicFingerprint.sha256("hello") shouldBe ComicFingerprint.sha256("hello")
        ComicFingerprint.sha256("a") shouldNotBe ComicFingerprint.sha256("b")
    }
}
