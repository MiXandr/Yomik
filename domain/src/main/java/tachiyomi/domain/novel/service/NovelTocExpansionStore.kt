package tachiyomi.domain.novel.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 目录展开状态的**持久化**存储（跨进程/跨重启保留）。
 *
 * ## 为什么不是数据库
 *
 * 展开状态是纯 UI 偏好，不是业务数据：放 SQLDelight 需要新表 + 迁移，而本项目对新增迁移
 * 有严格限制。这里复用既有 [PreferenceStore]（`SharedPreferences`）的字符串集合，天然原子、
 * 去重，且不引入任何 schema 变更。
 *
 * ## 键的设计（防串扰）
 *
 * 每个条目都是 `"<novelId>|<nodePath>"`：
 * - **含 novelId** → 不同小说之间绝不串扰（需求二第 4 条）；
 * - `nodePath` 是目录树的层级路径（`"0"` / `"0.1"` / `"dbonly_3"`，见 [NovelTocNode.path]），
 *   它由**结构位置**决定而不是标题文本，因此目录重命名、文件移动后仍能对上；只有结构本身
 *   变化（增删节点导致路径错位）才会失配，此时该条被视为失效并丢弃。
 *
 * ## 默认收缩（首次）
 *
 * 需求明确：**首次进入全部收缩**，之后恢复用户保存的状态。因此这里的缺省值是 `emptySet()`
 * —— 也就是「一个都没展开」。绝不能反过来把「全部可展开路径」当作缺省，否则就变回全展开。
 */
class NovelTocExpansionStore(
    private val preferenceStore: PreferenceStore,
) {

    /** 所有小说的展开状态，条目形如 `"12|0.1"`。 */
    private val expanded: Preference<Set<String>> =
        preferenceStore.getStringSet("pref_novel_toc_expanded", emptySet())

    /**
     * 读取 [novelId] 的已展开路径。
     *
     * @param expandable 当前树里**确实可展开**的路径集合；传入时会把已失效的条目过滤掉
     *   （节点被删除/结构变化），保证不会残留无效状态（需求二第 6 条）。
     */
    fun expandedPaths(novelId: Long, expandable: Set<String>? = null): Set<String> {
        val prefix = "$novelId|"
        val stored = expanded.get().asSequence()
            .filter { it.startsWith(prefix) }
            .map { it.substring(prefix.length) }
            .toSet()
        return if (expandable == null) stored else stored intersect expandable
    }

    /**
     * 保存 [novelId] 的展开状态，同时丢弃该小说已失效的条目。
     *
     * 只重写这一个小说对应的条目，其它小说的记录原样保留（避免多书互相覆盖）。
     */
    fun setExpandedPaths(novelId: Long, paths: Set<String>, expandable: Set<String>? = null) {
        val prefix = "$novelId|"
        val kept = expanded.get().filterNot { it.startsWith(prefix) }
        val valid = if (expandable == null) paths else paths intersect expandable
        expanded.set(kept.toSet() + valid.map { prefix + it })
    }

    /** 小说被删除时清理其全部记录（需求二第 6 条）。 */
    fun clear(novelId: Long) {
        val prefix = "$novelId|"
        val kept = expanded.get().filterNot { it.startsWith(prefix) }
        expanded.set(kept.toSet().mapTo(HashSet()) { it })
    }
}
