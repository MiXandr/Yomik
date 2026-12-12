package eu.kanade.tachiyomi.ui.main

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.icerock.moko.resources.StringResource
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR

/**
 * 桌面长按快捷方式的**动态**注册。
 *
 * ## 为什么从静态 `shortcuts.xml` 改成动态注册
 *
 * 静态 `shortcuts.xml` 里的 `<intent>` **无法携带 flags**。而这一轮的三个入口都是
 * "回到应用里的某个页面"，必须带 `FLAG_ACTIVITY_CLEAR_TOP` 语义，否则会出现真实的缺陷
 * （已实测，不是推测）：
 *
 *  - 用户正在阅读器里（`ReaderActivity` 位于 `MainActivity` 之上），此时点桌面快捷方式；
 *  - Launcher 用 `FLAG_ACTIVITY_NEW_TASK`（+ `RESET_TASK_IF_NEEDED`）拉起 `MainActivity`；
 *  - `MainActivity.onCreate()` 里有 `if (!isTaskRoot) { finish(); return }`
 *    （这是防止 Launcher 生成重复 Activity 的标准写法，不能删）；
 *  - 于是新实例**立刻 finish**，`onNewIntent` 根本不会走到我们的 action 分支，
 *    阅读器仍然停在前台 —— 快捷方式完全没反应。
 *
 * 实测对照（同一台设备、同一状态）：
 *  - `flg=0x10200000`（NEW_TASK|RESET_TASK_IF_NEEDED，Launcher 的默认行为）→
 *    `topResumedActivity` 仍是 `ReaderActivity`，**失败**；
 *  - `flg=0x34000000`（含 `FLAG_ACTIVITY_CLEAR_TOP`）→
 *    `topResumedActivity` 变成 `MainActivity`，落到目标书架，**成功**。
 *
 * 因此改用 `ShortcutManagerCompat.setDynamicShortcuts()`：它接受
 * `ShortcutInfoCompat.Builder().setIntent(...)`，我们可以直接在 intent 上
 * `addFlags(FLAG_ACTIVITY_CLEAR_TOP)`。
 *
 * ## 动态快捷方式的两个注意点（需求第 6 条）
 *
 * 1. **持久化**：动态快捷方式由系统 `ShortcutManager` 持久保存，进程被杀、重启、
 *    甚至应用被 Force Stop 后再打开都还在（静态的自然是永久，动态的也只需注册一次）。
 * 2. **Launcher 缓存**：Launcher 会缓存图标与标签。`setDynamicShortcuts` 覆盖同 id 的条目，
 *    并以**新的** label/icon 刷新；为规避部分 Launcher 的图标缓存，这里给每条快捷方式
 *    带上 `setLongLived(true)` 并按 `setRank` 固定顺序。
 *
 * ## 为什么在 Activity 启动时注册（而不是只在首装时）
 *
 * 需求要求"名称、图标和功能一一对应"。标签会随系统语言变化（中/英），而用户可能在
 * 安装后才切换系统语言。每次启动重新 `setDynamicShortcuts` 是官方推荐的幂等做法：
 * 同 id 覆盖，不会重复累积；顺带把旧的三个静态快捷方式彻底替换掉。
 *
 * 另外 `maxShortcutCountPerActivity` 在部分设备上可能小于 3，这里按实际容量截断，
 * 避免 `IllegalArgumentException`。
 */
object AppShortcuts {

    /** 与 `shortcuts.xml` 里旧的 id 不同：用新的 id，确保升级后旧条目被彻底替换。 */
    private const val ID_CONTINUE_READING = "continue_reading"
    private const val ID_COMIC_SHELF = "comic_shelf"
    private const val ID_NOVEL_SHELF = "novel_shelf"

    /**
     * 注册（覆盖）三个快捷方式。可安全重复调用。
     *
     * 失败时静默降级：某些 Launcher 不支持动态快捷方式（`isRequestPinShortcutSupported`
     * 为 false 的定制 ROM），这时不应影响应用启动。
     */
    fun register(context: Context) {
        runCatching {
            val maxCount = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
            if (maxCount <= 0) return

            val shortcuts = listOfNotNull(
                shortcut(
                    context = context,
                    id = ID_CONTINUE_READING,
                    action = Constants.SHORTCUT_CONTINUE_READING,
                    labelRes = MR.strings.shortcut_continue_reading,
                    iconRes = eu.kanade.tachiyomi.R.drawable.sc_continue_reading_48dp,
                    rank = 0,
                ),
                shortcut(
                    context = context,
                    id = ID_COMIC_SHELF,
                    action = Constants.SHORTCUT_COMIC_SHELF,
                    labelRes = MR.strings.shortcut_comic_shelf,
                    iconRes = eu.kanade.tachiyomi.R.drawable.sc_comic_shelf_48dp,
                    rank = 1,
                ),
                shortcut(
                    context = context,
                    id = ID_NOVEL_SHELF,
                    action = Constants.SHORTCUT_NOVEL_SHELF,
                    labelRes = MR.strings.shortcut_novel_shelf,
                    iconRes = eu.kanade.tachiyomi.R.drawable.sc_novel_shelf_48dp,
                    rank = 2,
                ),
            ).take(maxCount)

            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }

    private fun shortcut(
        context: Context,
        id: String,
        action: String,
        labelRes: StringResource,
        iconRes: Int,
        rank: Int,
    ): ShortcutInfoCompat {
        // 关键：CLEAR_TOP 把已存在的 MainActivity 弹回栈顶（而不是新建一个随后被 finish 掉的
        // 实例），这样 onNewIntent 才会收到 action 并跳转到目标页面。见类注释里的实测对照。
        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(context.stringResource(labelRes))
            .setLongLabel(context.stringResource(labelRes))
            .setIcon(IconCompat.createWithResource(context, iconRes))
            .setIntent(intent)
            .setRank(rank)
            // long-lived：允许系统把该快捷方式缓存到 Launcher（避免每次重建都重新绑定图标）。
            .setLongLived(true)
            .build()
    }
}
