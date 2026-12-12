package tachiyomi.domain.release.interactor

import tachiyomi.domain.release.model.AppRelease
import tachiyomi.domain.release.model.AppUpdateStatus
import tachiyomi.domain.release.model.AppVersion

/**
 * 把"GitHub 上的 release 列表 + 已安装版本 + 被跳过的版本"换算成 [AppUpdateStatus]。
 *
 * 这是一个**纯函数式**的 interactor：没有网络、没有 Android API，因此可以直接单测
 * （见 `GetAppUpdateStatusTest`）。真正的 HTTP 调用在
 * [tachiyomi.domain.release.service.AppUpdateService] 的实现里。
 *
 * ## 几条硬性规则
 *
 * 1. **草稿永不参与**：`draft == true` 的 release 不是已发布的版本。
 * 2. **优先稳定版**：只要候选里存在非预发布版本，就只在稳定版里挑最新；
 *    只有在仓库**全部**是预发布版时才退化为用预发布版判断（否则一个只有
 *    beta 的仓库会永远"没有更新"）。
 * 3. **版本号按语义比较**，不按字符串比较（见 [AppVersion]）。
 * 4. **无法解析 != 已是最新**：候选版本或已安装版本解析不出来时返回
 *    [AppUpdateStatus.Unrecognized]，绝不返回 [AppUpdateStatus.UpToDate]。
 * 5. **跳过只跳过那一个版本**：被跳过的版本仍留在历史里，出现更高版本时重新提示。
 */
class GetAppUpdateStatus {

    operator fun invoke(arguments: Arguments): AppUpdateStatus {
        val published = arguments.releases.filterNot { it.isDraft }
        if (published.isEmpty()) return AppUpdateStatus.NoReleases

        val installedVersion = AppVersion.parse(arguments.installedVersion)
            ?: return AppUpdateStatus.Unrecognized

        val stable = published.filterNot { it.isPrerelease }
            .mapNotNull { release -> release.parsedVersion?.let { release to it } }
        val candidates = stable.ifEmpty {
            published.mapNotNull { release -> release.parsedVersion?.let { release to it } }
        }
        if (candidates.isEmpty()) return AppUpdateStatus.Unrecognized

        val (newestRelease, newestVersion) = candidates.maxByOrNull { it.second }
            ?: return AppUpdateStatus.Unrecognized
        if (newestVersion <= installedVersion) return AppUpdateStatus.UpToDate

        val skippedVersion = arguments.skippedVersion
        val isSkipped = skippedVersion != null &&
            AppVersion.parse(skippedVersion)?.let { it == newestVersion } == true

        return if (isSkipped) {
            AppUpdateStatus.Skipped(newestRelease)
        } else {
            AppUpdateStatus.UpdateAvailable(newestRelease)
        }
    }

    data class Arguments(
        val releases: List<AppRelease>,
        val installedVersion: String,
        val skippedVersion: String? = null,
    )

    companion object {
        /**
         * 发布历史的展示顺序：**从新到旧**。
         *
         * 能解析出版本号的按语义版本降序（这才是"新"的正确含义）；
         * 解析不出的排在最后，按发布时间降序兜底 —— 它们仍然要显示出来，
         * 只是不能参与"谁最新"的判断。
         */
        fun sortForDisplay(releases: List<AppRelease>): List<AppRelease> {
            val (parseable, unparseable) = releases.partition { it.parsedVersion != null }
            return parseable.sortedByDescending { it.parsedVersion } +
                unparseable.sortedByDescending { it.publishedAt ?: 0L }
        }
    }
}
