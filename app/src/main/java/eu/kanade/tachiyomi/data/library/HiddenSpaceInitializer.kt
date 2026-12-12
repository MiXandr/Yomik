package eu.kanade.tachiyomi.data.library

import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.category.repository.CategoryRepository

/**
 * 隐藏空间的**启动自愈**。
 *
 * ## 为什么需要它
 *
 * 隐藏空间是软件**自带**的系统空间，不是用户创建的分类。因此它必须"总是存在"：
 *  - 全新安装：由 `categories.sq` 的 `INSERT OR IGNORE` 建表语句创建（schema 创建时执行）；
 *  - 版本升级：由迁移 `18.sqm` 的 `INSERT OR IGNORE` 补建；
 *  - **万一**上面两条路径都没生效（例如用户从更早的定制版升级、或数据库被外部工具
 *    改过、或该行曾被误删），用户就会看到"分类管理里没有隐藏空间"。
 *
 * 本类在每次应用启动时做一次**幂等**补齐：缺失则插入，已存在则什么都不做。
 * 它是最后一道保险，不替代 schema/迁移，也不会产生重复行（id 是固定的负数主键）。
 *
 * ## 安全约束
 *
 *  - 只用 `INSERT OR IGNORE`（永不覆盖、永不删除）；
 *  - 只补两个固定 id（-10 漫画 / -20 小说），不碰任何用户分类；
 *  - 不修改书籍、不修改分类关联、不改阅读进度；
 *  - 失败只记日志，绝不让启动崩溃。
 */
class HiddenSpaceInitializer(
    private val categoryRepository: CategoryRepository,
) {

    /**
     * 确保两个隐藏空间存在。[CategoryRepository.insert] 内部使用 `INSERT OR IGNORE` 语义的
     * 主键插入，因此重复调用安全。这里先查一次再补，避免无谓写入。
     */
    suspend fun ensureInitialized() {
        try {
            ensureOne(
                id = Category.COMIC_HIDDEN_SPACE_ID,
                order = Category.COMIC_HIDDEN_SPACE_ORDER,
                kind = CategoryKind.COMIC,
            )
            ensureOne(
                id = Category.NOVEL_HIDDEN_SPACE_ID,
                order = Category.NOVEL_HIDDEN_SPACE_ORDER,
                kind = CategoryKind.NOVEL,
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "HiddenSpaceInitializer: failed to ensure hidden space categories" }
        }
    }

    private suspend fun ensureOne(id: Long, order: Long, kind: CategoryKind) {
        // 已存在（正常情况）：直接返回，不做任何写入。
        if (categoryRepository.get(id) != null) return

        categoryRepository.insertSystemCategory(
            Category(
                id = id,
                // 名字留空：由 UI 按 id 本地化（与默认分类同一套做法）。
                name = "",
                order = order,
                flags = 0,
                kind = kind,
            ),
        )
        logcat(LogPriority.INFO) { "HiddenSpaceInitializer: created missing hidden space category id=$id kind=$kind" }
    }
}
