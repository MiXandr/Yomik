package tachiyomi.domain.release.model

/**
 * 语义化版本号（semver 2.0.0）及其比较规则。
 *
 * ## 为什么不能直接比字符串
 *
 * 字符串比较会把 `"0.10.0"` 判定为**小于** `"0.9.0"`（`'1' < '9'`），于是"0.9.0 已是最新"
 * 会在 0.10.0 发布之后继续成立 —— 更新检查彻底失效。所以必须按段（major / minor / patch）
 * 逐段做**数值**比较，并按 semver 规则处理预发布后缀。
 *
 * ## 支持的输入
 *
 * - 可选前缀 `v` / `V`（GitHub tag 的常见写法，例如 `v0.1.2`）；
 * - 1～3 段数字（`1.2` 等价于 `1.2.0`，便于兼容只打两段的 tag）；
 * - 可选预发布后缀（`-beta.1`），按 semver 规则比较：**预发布低于正式版**，
 *   数字标识符低于字母标识符，标识符数量少的更低；
 * - 可选构建元数据（`+build.5`），按 semver 规定**忽略**，不参与比较。
 *
 * 其它输入（空串、`abc`、`r1234`、`1.2.3.4`、`-1.0.0`、段超过 9 位数字等）一律视为
 * **无法解析**，返回 `null`。调用方必须把 `null` 当作"无法判断"，而不是"相等"或"最新"：
 * 更新检查**绝不能**因为一个解析不了的 tag 就报告"已是最新版本"。
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<AppVersion> {

    val isPreRelease: Boolean
        get() = preRelease != null

    override fun compareTo(other: AppVersion): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        return comparePreRelease(preRelease, other.preRelease)
    }

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        preRelease?.let { append('-').append(it) }
    }

    companion object {

        /**
         * 段最多 9 位数字：既挡住 `Int` 溢出，也挡住把时间戳之类的东西当成版本号。
         */
        private val PATTERN = Regex(
            "^[vV]?(\\d{1,9})(?:\\.(\\d{1,9}))?(?:\\.(\\d{1,9}))?" +
                "(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$",
        )

        /**
         * 解析版本号；无法解析时返回 `null`（**不要**把它当成 0.0.0）。
         */
        fun parse(raw: String?): AppVersion? {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty()) return null
            val match = PATTERN.matchEntire(value) ?: return null
            val groups = match.groupValues
            return AppVersion(
                major = groups[1].toInt(),
                minor = groups[2].ifEmpty { "0" }.toInt(),
                patch = groups[3].ifEmpty { "0" }.toInt(),
                preRelease = groups[4].ifEmpty { null },
            )
        }

        /**
         * [candidate] 是否严格新于 [current]。
         *
         * 任一侧无法解析时返回 `false`：无法判断时**不做**任何"有更新"的断言。
         */
        fun isNewer(candidate: String?, current: String?): Boolean {
            val candidateVersion = parse(candidate) ?: return false
            val currentVersion = parse(current) ?: return false
            return candidateVersion > currentVersion
        }

        /**
         * 两个版本号是否**可判定地不同**（任一无法解析时退化为字符串不相等）。
         *
         * 仅用于"最新发布记录 != 已安装版本"这类展示判断，不用于"是否有更新"。
         */
        fun isDifferent(left: String?, right: String?): Boolean {
            val leftVersion = parse(left)
            val rightVersion = parse(right)
            return if (leftVersion != null && rightVersion != null) {
                leftVersion != rightVersion
            } else {
                left?.trim() != right?.trim()
            }
        }

        private fun comparePreRelease(left: String?, right: String?): Int {
            // 正式版 > 预发布版
            if (left == null && right == null) return 0
            if (left == null) return 1
            if (right == null) return -1

            val leftIdentifiers = left.split('.')
            val rightIdentifiers = right.split('.')
            for (index in 0 until maxOf(leftIdentifiers.size, rightIdentifiers.size)) {
                // 前缀全部相等时，标识符更少的一方优先级更低
                val leftIdentifier = leftIdentifiers.getOrNull(index) ?: return -1
                val rightIdentifier = rightIdentifiers.getOrNull(index) ?: return 1
                val result = compareIdentifier(leftIdentifier, rightIdentifier)
                if (result != 0) return result
            }
            return 0
        }

        private fun compareIdentifier(left: String, right: String): Int {
            val leftNumber = left.toIntOrNull()
            val rightNumber = right.toIntOrNull()
            return when {
                leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                // 数字标识符优先级低于字母数字标识符
                leftNumber != null -> -1
                rightNumber != null -> 1
                else -> left.compareTo(right)
            }
        }
    }
}
