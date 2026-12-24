package eu.kanade.tachiyomi.ui.main

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat

/**
 * 0.0.4-5：桌面长按的「继续阅读 / 漫画书库 / 小说书架」三个快捷方式已按要求删除。
 *
 * 旧版本会用 `setDynamicShortcuts` 把它们注册进 Launcher，而且这是持久保存的；
 * 只删注册代码还不够，升级后旧条目仍可能留在长按菜单里。因此启动时主动清掉
 * 动态快捷方式。仪表盘与书库内部的「继续阅读」功能不受影响。
 */
object AppShortcuts {
    fun clearLegacyShortcuts(context: Context) {
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        }
    }
}
