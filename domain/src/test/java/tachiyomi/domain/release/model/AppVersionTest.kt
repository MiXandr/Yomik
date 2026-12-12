package tachiyomi.domain.release.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * 语义化版本比较的单元测试。
 *
 * 这些用例锁定的是**行为契约**，不是实现细节：字符串比较会把 `0.10.0` 判成小于
 * `0.9.0`，把 `v1.2.3` 判成不等于 `1.2.3`，把 `1.0.0-beta` 判成大于 `1.0.0` ——
 * 每一条都会让更新检查给出错误结论，所以逐条覆盖。
 */
@Execution(ExecutionMode.CONCURRENT)
class AppVersionTest {

    @Test
    fun `newer patch is greater`() {
        AppVersion.isNewer("0.0.2", "0.0.1") shouldBe true
        AppVersion.isNewer("0.0.1", "0.0.2") shouldBe false
    }

    @Test
    fun `newer minor is greater`() {
        AppVersion.isNewer("0.1.0", "0.0.9") shouldBe true
        AppVersion.isNewer("0.9.0", "0.10.0") shouldBe false
    }

    @Test
    fun `double digit segments are compared numerically not lexicographically`() {
        // 字符串比较会得到 "0.10.0" < "0.9.0"，这正是本用例要挡住的回归
        AppVersion.isNewer("0.10.0", "0.9.0") shouldBe true
        AppVersion.isNewer("1.10.0", "1.9.0") shouldBe true
        AppVersion.isNewer("0.0.10", "0.0.9") shouldBe true
        AppVersion.isNewer("10.0.0", "9.9.9") shouldBe true
    }

    @Test
    fun `equal versions are not newer`() {
        AppVersion.isNewer("1.2.3", "1.2.3") shouldBe false
        AppVersion.parse("1.2.3") shouldBe AppVersion.parse("1.2.3")
        AppVersion.parse("1.2.3")!!.compareTo(AppVersion.parse("1.2.3")!!) shouldBe 0
    }

    @Test
    fun `older installed version is newer when release is higher`() {
        // 已安装 0.0.1、远端 0.0.2 -> 有更新
        AppVersion.isNewer("0.0.2", "0.0.1") shouldBe true
        // 已安装 2.0.0、远端 1.9.9 -> 没有更新
        AppVersion.isNewer("1.9.9", "2.0.0") shouldBe false
    }

    @Test
    fun `leading v prefix is ignored`() {
        AppVersion.parse("v1.2.3") shouldBe AppVersion.parse("1.2.3")
        AppVersion.parse("V1.2.3") shouldBe AppVersion.parse("1.2.3")
        AppVersion.isNewer("v1.2.4", "1.2.3") shouldBe true
        AppVersion.isNewer("v1.2.3", "1.2.3") shouldBe false
        AppVersion.isNewer("1.2.4", "v1.2.3") shouldBe true
    }

    @Test
    fun `prerelease suffix sorts below the matching stable release`() {
        AppVersion.isNewer("1.0.0-beta", "1.0.0") shouldBe false
        AppVersion.isNewer("1.0.0", "1.0.0-beta") shouldBe true
        AppVersion.isNewer("1.0.0-beta.2", "1.0.0-beta.1") shouldBe true
        AppVersion.isNewer("1.0.0-alpha", "1.0.0-beta") shouldBe false
        AppVersion.isNewer("1.0.0-rc.1", "0.9.0") shouldBe true
    }

    @Test
    fun `numeric prerelease identifiers sort below alphanumeric ones`() {
        AppVersion.isNewer("1.0.0-alpha", "1.0.0-1") shouldBe true
        AppVersion.isNewer("1.0.0-1", "1.0.0-alpha") shouldBe false
        AppVersion.isNewer("1.0.0-alpha.10", "1.0.0-alpha.9") shouldBe true
    }

    @Test
    fun `build metadata is ignored`() {
        AppVersion.parse("1.2.3+build.5") shouldBe AppVersion.parse("1.2.3")
        AppVersion.isNewer("1.2.3+build.5", "1.2.3") shouldBe false
    }

    @Test
    fun `two segment versions are treated as zero patch`() {
        AppVersion.parse("1.2") shouldBe AppVersion.parse("1.2.0")
        AppVersion.isNewer("1.2", "1.1.9") shouldBe true
    }

    @Test
    fun `malformed input does not parse and never reports an update`() {
        listOf(
            "",
            " ",
            "abc",
            "r1234",
            "v",
            "1.2.3.4",
            "-1.0.0",
            "1..2",
            "1.2.x",
            "1.2.3-",
            "1.2.3+",
            "9999999999.0.0",
        ).forEach { raw ->
            AppVersion.parse(raw) shouldBe null
            // 关键：无法解析时**不能**报告有更新，也不能把它当成相等
            AppVersion.isNewer(raw, "1.0.0") shouldBe false
            AppVersion.isNewer("2.0.0", raw) shouldBe false
        }
    }

    @Test
    fun `null input does not parse`() {
        AppVersion.parse(null) shouldBe null
        AppVersion.isNewer(null, "1.0.0") shouldBe false
        AppVersion.isNewer("1.0.0", null) shouldBe false
    }

    @Test
    fun `isDifferent distinguishes versions without claiming newer`() {
        AppVersion.isDifferent("0.0.1", "0.0.2") shouldBe true
        AppVersion.isDifferent("v0.0.1", "0.0.1") shouldBe false
        AppVersion.isDifferent("0.0.1", "0.0.1") shouldBe false
        // 解析失败时退化为字符串比较，只用于展示判断
        AppVersion.isDifferent("garbage", "1.0.0") shouldBe true
    }
}
