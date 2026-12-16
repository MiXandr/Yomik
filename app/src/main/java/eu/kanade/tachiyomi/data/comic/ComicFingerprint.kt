package eu.kanade.tachiyomi.data.comic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.Base64

/**
 * 本地漫画 Stable ID 的 fingerprint 工具（Phase 3-C-2）。
 *
 * 目标：识别「同一个实际文件对象」在文件系统中的移动/重命名，从而保留 manga._id 与
 * 阅读进度，而不是把移动当成「删旧建新」。
 *
 * - 单文件漫画（zip/cbz/rar/7z 等，含 Multi-Dir ZIP）：`size + 头 1KB hash + 尾 1KB hash`。
 *   只采样头尾各 1KB（O(2KB)），不解压、不读全量；zip/rar/7z 的 central directory 在文件
 *   尾部，尾 hash 对内容替换/追加/截断敏感，头 hash 覆盖前缀变化。
 * - 文件夹漫画（图片目录 / Multi-ZIP 文件夹）：子项（子目录/归档文件名 + size）稳定摘要，
 *   整体移动/重命名时摘要不变。
 *
 * 指纹持久化在 manga.memo JSON 的 `fs_id` 命名空间（`{"fs_id":{...}}`），零 DB migration；
 * 旧行无 fs_id、memo 非预期格式均视为无指纹（安全降级，不误合并）。
 */
object ComicFingerprint {

    const val FINGERPRINT_KEY = "fs_id"

    /** 文件头/尾采样字节数。 */
    const val SAMPLE_BYTES = 1024

    /**
     * 指纹算法版本。算法定义变化（如目录 children 排除 App 自产 cover 文件）时递增；
     * 扫描回填阶段对「无版本字段或版本过旧」的既有指纹重新计算，保证库内指纹与磁盘一致。
     */
    const val FINGERPRINT_VERSION = 1

    /** App 提取封面时写入目录的封面文件名（可重建缓存，非内容身份一部分，目录指纹排除）。 */
    private val COVER_ART_NAMES = setOf(
        "cover.jpg",
        "cover.jpeg",
        "cover.png",
        "cover.webp",
        "cover.gif",
        "cover.avif",
        "cover.jxl",
    )

    /** 是否为 App 自产封面文件名（大小写不敏感，仅匹配一级子项）。 */
    fun isCoverArtName(name: String): Boolean = name.substringAfterLast('/').lowercase() in COVER_ART_NAMES

    /** 单文件指纹：size + 头尾采样 SHA-256（Base64）。 */
    fun fileFsId(size: Long, head: ByteArray, tail: ByteArray): JsonObject = JsonObject(
        mapOf(
            "kind" to JsonPrimitive("file"),
            "v" to JsonPrimitive(FINGERPRINT_VERSION),
            "size" to JsonPrimitive(size),
            "head" to JsonPrimitive(sha256(head)),
            "tail" to JsonPrimitive(sha256(tail)),
        ),
    )

    /** 文件夹指纹：子项摘要（排序后的 `名字=size`/`名字=dir` 拼接后 SHA-256）。 */
    fun folderFsId(children: List<String>): JsonObject = JsonObject(
        mapOf(
            "kind" to JsonPrimitive("folder"),
            "v" to JsonPrimitive(FINGERPRINT_VERSION),
            "children" to JsonPrimitive(sha256(children.sorted().joinToString(";"))),
        ),
    )

    /** 指纹是否为当前算法版本（旧版/无版本字段返回 false，触发扫描期重算回填）。 */
    fun isCurrentVersion(fsId: JsonObject): Boolean =
        (fsId["v"] as? JsonPrimitive)?.content == FINGERPRINT_VERSION.toString()

    fun sha256(data: ByteArray): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(data),
    )

    fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

    /** 在既有 memo 上写入/替换 fs_id 命名空间，保留其他字段（不粗暴覆盖整个 memo）。 */
    fun withFsId(memo: JsonObject, fsId: JsonObject): JsonObject = JsonObject(
        memo + (FINGERPRINT_KEY to fsId),
    )

    /** 读取既有 fs_id；缺失或非对象返回 null（视为无指纹）。 */
    fun readFsId(memo: JsonObject): JsonObject? = memo[FINGERPRINT_KEY] as? JsonObject
}
