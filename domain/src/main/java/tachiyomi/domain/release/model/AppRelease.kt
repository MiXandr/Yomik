package tachiyomi.domain.release.model

/**
 * 一条 GitHub Release 记录（**只承载数据，不做网络请求**）。
 *
 * 所有字段都直接来自 GitHub Releases API 的响应，没有任何本地伪造/拼接的"更新日志"：
 * 版本号来自 `tag_name`，更新日志来自 `body`，发布时间来自 `published_at`，
 * 下载地址来自 `assets[].browser_download_url`。仓库没有发布过 release 时，
 * 列表就是空的（而不是造一条假记录）。
 */
data class AppRelease(
    /** GitHub `tag_name`，例如 `v0.1.2`。展示与比较都用它。 */
    val version: String,
    /** GitHub `name`（可选的发布标题）。 */
    val title: String? = null,
    /** GitHub `body`（该版本的更新日志，可能为空）。 */
    val changelog: String = "",
    /** `published_at` 解析出的 epoch 毫秒；解析失败为 `null`。 */
    val publishedAt: Long? = null,
    /** `html_url`：该 release 的网页地址。 */
    val releaseUrl: String? = null,
    /** `prerelease`。 */
    val isPrerelease: Boolean = false,
    /** `draft`（草稿不应该出现在历史里）。 */
    val isDraft: Boolean = false,
    /** 选中的 APK 资产下载地址（该 release 没有 APK 资产时为 `null`）。 */
    val apkUrl: String? = null,
    /** 选中 APK 资产的字节数（GitHub 未提供时为 `null`）。 */
    val apkSize: Long? = null,
    /** 选中 APK 资产的 sha256（GitHub 未提供时为 `null`）。 */
    val apkSha256: String? = null,
) {

    /** 解析后的版本号；无法解析时为 `null`（调用方必须容忍）。 */
    val parsedVersion: AppVersion?
        get() = AppVersion.parse(version)
}
