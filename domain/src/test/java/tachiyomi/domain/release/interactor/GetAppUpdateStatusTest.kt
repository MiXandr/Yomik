package tachiyomi.domain.release.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.release.model.AppRelease
import tachiyomi.domain.release.model.AppUpdateStatus

/**
 * 更新判定逻辑的单元测试。
 *
 * 重点覆盖**不能被误判为"已是最新"**的那几条路径：仓库为空、版本号无法解析、
 * 只有草稿。以及"跳过某个版本"必须只影响那一个版本。
 */
@Execution(ExecutionMode.CONCURRENT)
class GetAppUpdateStatusTest {

    private val getAppUpdateStatus = GetAppUpdateStatus()

    private fun release(
        version: String,
        isPrerelease: Boolean = false,
        isDraft: Boolean = false,
    ) = AppRelease(
        version = version,
        changelog = "changelog for $version",
        publishedAt = 0L,
        isPrerelease = isPrerelease,
        isDraft = isDraft,
        apkUrl = "https://example.com/$version.apk",
    )

    @Test
    fun `empty release list is no releases not up to date`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = emptyList(), installedVersion = "0.0.1"),
        ) shouldBe AppUpdateStatus.NoReleases
    }

    @Test
    fun `only drafts count as no releases`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(release("9.9.9", isDraft = true)),
                installedVersion = "0.0.1",
            ),
        ) shouldBe AppUpdateStatus.NoReleases
    }

    @Test
    fun `newer release is an available update`() {
        val newer = release("0.0.2")
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = listOf(newer), installedVersion = "0.0.1"),
        ) shouldBe AppUpdateStatus.UpdateAvailable(newer)
    }

    @Test
    fun `equal release is up to date`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = listOf(release("0.0.1")), installedVersion = "0.0.1"),
        ) shouldBe AppUpdateStatus.UpToDate
    }

    @Test
    fun `older release is up to date`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = listOf(release("0.0.1")), installedVersion = "0.0.2"),
        ) shouldBe AppUpdateStatus.UpToDate
    }

    @Test
    fun `unparseable releases are unrecognized not up to date`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(release("nightly"), release("r1234")),
                installedVersion = "0.0.1",
            ),
        ) shouldBe AppUpdateStatus.Unrecognized
    }

    @Test
    fun `unparseable installed version is unrecognized not up to date`() {
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = listOf(release("0.0.2")), installedVersion = "dev"),
        ) shouldBe AppUpdateStatus.Unrecognized
    }

    @Test
    fun `stable release is preferred over a higher prerelease`() {
        val stable = release("0.1.0")
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(release("0.2.0-rc.1", isPrerelease = true), stable),
                installedVersion = "0.0.1",
            ),
        ) shouldBe AppUpdateStatus.UpdateAvailable(stable)
    }

    @Test
    fun `prerelease is used when every release is a prerelease`() {
        val beta = release("0.1.0-beta.1", isPrerelease = true)
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(releases = listOf(beta), installedVersion = "0.0.1"),
        ) shouldBe AppUpdateStatus.UpdateAvailable(beta)
    }

    @Test
    fun `skipped version is reported as skipped`() {
        val newer = release("0.0.2")
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(newer),
                installedVersion = "0.0.1",
                skippedVersion = "0.0.2",
            ),
        ) shouldBe AppUpdateStatus.Skipped(newer)
    }

    @Test
    fun `a newer version than the skipped one prompts again`() {
        val newer = release("0.0.3")
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(newer, release("0.0.2")),
                installedVersion = "0.0.1",
                skippedVersion = "0.0.2",
            ),
        ) shouldBe AppUpdateStatus.UpdateAvailable(newer)
    }

    @Test
    fun `newest is picked by semantic version not by list order`() {
        val newest = release("0.10.0")
        getAppUpdateStatus(
            GetAppUpdateStatus.Arguments(
                releases = listOf(release("0.9.0"), newest, release("0.1.0")),
                installedVersion = "0.9.0",
            ),
        ) shouldBe AppUpdateStatus.UpdateAvailable(newest)
    }

    @Test
    fun `sort for display is newest first`() {
        GetAppUpdateStatus.sortForDisplay(
            listOf(release("0.1.0"), release("0.10.0"), release("0.2.0")),
        ).map { it.version } shouldBe listOf("0.10.0", "0.2.0", "0.1.0")
    }

    @Test
    fun `sort for display keeps unparseable releases at the end`() {
        GetAppUpdateStatus.sortForDisplay(
            listOf(release("nightly"), release("0.1.0")),
        ).map { it.version } shouldBe listOf("0.1.0", "nightly")
    }
}
