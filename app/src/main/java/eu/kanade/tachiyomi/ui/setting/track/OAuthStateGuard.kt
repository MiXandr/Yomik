package eu.kanade.tachiyomi.ui.setting.track

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * P2-27：OAuth `state` 的生成、保存与**一次性**校验。
 *
 * ## 这一层解决什么
 *
 * 登录流程是"App 打开浏览器 → 用户在站点授权 → 站点跳回 `mihon://xxx-auth`"。
 * 没有 `state` 时，任何能构造这个 deeplink 的应用/网页都能把自己的授权码
 * 塞给受害者 App（登录 CSRF），受害者的书架就会绑定到攻击者的账号。
 *
 * `state` 是一个**必须与本次登录会话绑定、且只能用一次**的随机值：
 *
 * 1. 点击登录 → [issue] 生成 32 字节 CSPRNG 随机串并落盘（键 = tracker）；
 * 2. 站点把 `state` 原样回传；
 * 3. 回调 → [consume] 比对：缺失 / 不匹配 / 已用过 / 过期，一律返回 false。
 *
 * ## 为什么落盘而不是放内存
 *
 * 跳转浏览器期间系统可能在低内存下杀掉本进程。若把 `state` 只放 companion object，
 * 用户授权回来后进程重建、内存里的值消失 → 合法登录也必然失败（这是比没有校验更糟的回归）。
 * 因此 `state` 存在偏好存储里，跨进程存活。
 *
 * ## 一次性是如何保证的
 *
 * [consume] **先删除再返回结果**：无论比对成功还是失败，这条记录都不再存在。
 * 因此同一个 `state` 第二次到达时必然走"未找到"分支 → 拒绝。重放攻击因此失效。
 *
 * ## 过期
 *
 * 超过 [maxAgeMillis]（默认 10 分钟）视为失效：用户把授权页开着去吃饭，
 * 回来再点"允许"不应该仍然有效。过期同时会清理记录，避免陈旧值长期占用存储。
 *
 * 本类不依赖 Android，可直接在 JVM 单测里验证全部状态机。
 */
class OAuthStateGuard(
    private val storage: OAuthStateStorage,
    private val random: SecureRandom = SecureRandom(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMillis: Long = DEFAULT_MAX_AGE_MILLIS,
) {

    /**
     * 生成本次登录的 `state` 并保存，返回可放进授权 URL 的值。
     *
     * 同一 tracker 的旧值会被覆盖 —— 这正确处理了"用户连点两次登录"：
     * 只有最后打开的那次浏览器流程能成功，先前那个标签页回来会被判失效。
     */
    fun issue(trackerId: String): String {
        val state = newState()
        storage.write(keyFor(trackerId), "${state}$SEPARATOR${clock()}")
        return state
    }

    /**
     * 校验回调里的 `state`，并**立即作废**该 tracker 的待处理值。
     *
     * @return true 仅当：`state` 非空、与保存值相等（常量时间比较）、未过期。
     *   任何其它情况返回 false，且记录已被删除。
     */
    fun consume(trackerId: String, received: String?): Boolean {
        val stored = storage.read(keyFor(trackerId))
        // 无论结果如何，先让这条记录失效（一次性语义）
        storage.remove(keyFor(trackerId))

        if (stored == null) return false
        if (received.isNullOrEmpty()) return false

        val separator = stored.lastIndexOf(SEPARATOR)
        if (separator <= 0) return false

        val expected = stored.substring(0, separator)
        val issuedAt = stored.substring(separator + 1).toLongOrNull() ?: return false

        if (!constantTimeEquals(expected, received)) return false

        val age = clock() - issuedAt
        // 负数（时钟回拨）也按失效处理，不猜
        if (age < 0 || age > maxAgeMillis) return false

        return true
    }

    /** 主动放弃某次登录（例如用户取消了授权页）：清理待处理值。 */
    fun discard(trackerId: String) {
        storage.remove(keyFor(trackerId))
    }

    /** 是否有待处理的登录（用于诊断与测试）。 */
    fun hasPending(trackerId: String): Boolean = storage.read(keyFor(trackerId)) != null

    private fun newState(): String {
        val bytes = ByteArray(STATE_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * 常量时间比较：避免按字节提前返回泄露"前缀匹配了多少位"。
     * `state` 本身是高熵随机值，这个风险很低，但成本只是一个循环，没有理由不做。
     */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private fun keyFor(trackerId: String): String = "oauth_state_$trackerId"

    companion object {
        /** 32 字节熵 → base64url 43 字符，远超 RFC 6749 对 `state` 的防猜测要求。 */
        const val STATE_BYTES = 32

        const val DEFAULT_MAX_AGE_MILLIS = 10 * 60 * 1000L

        private const val SEPARATOR = '|'
    }
}

/**
 * `state` 的持久化抽象。
 *
 * 生产实现见 `PreferenceOAuthStateStorage`（走 `Preference.appStateKey`，
 * 因此不会进备份文件）。测试用内存实现。
 */
interface OAuthStateStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}
