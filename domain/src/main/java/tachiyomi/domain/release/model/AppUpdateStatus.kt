package tachiyomi.domain.release.model

/**
 * 更新检查的判定结果（**纯数据**，不含网络、不含 UI）。
 *
 * 这些状态与"错误"是刻意分开的：任何无法确定的情况（网络失败、GitHub 限流、
 * 响应无法解析、版本号无法比较）都**不能**落到 [UpToDate] —— 那会把"没查到"
 * 谎报成"已经是最新版本"。
 */
sealed interface AppUpdateStatus {

    /** 仓库里还没有任何已发布的 release（既不是"最新"，也不是错误）。 */
    data object NoReleases : AppUpdateStatus

    /** 已安装版本不低于可用的最新版本。 */
    data object UpToDate : AppUpdateStatus

    /** 存在更新的版本，可以提示下载。 */
    data class UpdateAvailable(val release: AppRelease) : AppUpdateStatus

    /**
     * 存在更新的版本，但用户显式跳过了**这个**版本。
     *
     * 该 release 仍然留在发布历史里；等将来出现更高的版本时会重新进入
     * [UpdateAvailable]。
     */
    data class Skipped(val release: AppRelease) : AppUpdateStatus

    /**
     * 无法判定：所有 release 的版本号都无法解析，或已安装版本号无法解析。
     *
     * 与 [UpToDate] 严格区分 —— 这是"不知道"，不是"最新"。
     */
    data object Unrecognized : AppUpdateStatus
}
