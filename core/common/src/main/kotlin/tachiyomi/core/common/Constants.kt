package tachiyomi.core.common

object Constants {
    const val URL_HELP = "https://github.com/MiXandr/Yomik/blob/main/docs/HELP.md#getting-help"
    const val URL_HELP_UPCOMING = "https://github.com/MiXandr/Yomik/blob/main/docs/HELP.md#upcoming"
    const val URL_DONATE_PATREON = "https://patreon.com/mihon/membership"
    const val URL_DONATE_OPENCOLLECTIVE = "https://opencollective.com/mihon/contribute"
    const val URL_DISCORD = "https://discord.gg/mihon"

    const val MANGA_EXTRA = "manga"

    const val MAIN_ACTIVITY = "eu.kanade.tachiyomi.ui.main.MainActivity"

    // Shortcut actions
    const val SHORTCUT_LIBRARY = "eu.kanade.tachiyomi.SHOW_LIBRARY"
    const val SHORTCUT_MANGA = "eu.kanade.tachiyomi.SHOW_MANGA"
    const val SHORTCUT_UPDATES = "eu.kanade.tachiyomi.SHOW_RECENTLY_UPDATED"
    const val SHORTCUT_HISTORY = "eu.kanade.tachiyomi.SHOW_RECENTLY_READ"
    const val SHORTCUT_SOURCES = "eu.kanade.tachiyomi.SHOW_CATALOGUES"
    const val SHORTCUT_EXTENSIONS = "eu.kanade.tachiyomi.EXTENSIONS"

    /**
     * 桌面长按快捷方式（App Shortcuts）：继续阅读。
     *
     * 打开用户**上一次阅读**的内容（漫画直达阅读器并恢复位置，小说直达阅读器并恢复位置）。
     * 复用仪表盘「继续阅读」的同一套解析逻辑，不新建独立的阅读记录。
     */
    const val SHORTCUT_CONTINUE_READING = "eu.kanade.tachiyomi.SHOW_CONTINUE_READING"

    /** 桌面长按快捷方式：漫画书架（直接进入漫画书架，不经过仪表盘）。 */
    const val SHORTCUT_COMIC_SHELF = "eu.kanade.tachiyomi.SHOW_COMIC_SHELF"

    /** 桌面长按快捷方式：小说书架（直接进入小说书架，不经过仪表盘）。 */
    const val SHORTCUT_NOVEL_SHELF = "eu.kanade.tachiyomi.SHOW_NOVEL_SHELF"
}
