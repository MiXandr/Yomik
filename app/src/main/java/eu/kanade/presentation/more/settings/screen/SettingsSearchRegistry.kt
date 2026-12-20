package eu.kanade.presentation.more.settings.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import eu.kanade.presentation.more.settings.Preference
import tachiyomi.presentation.core.i18n.stringResource
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

/**
 * One searchable settings row. It is derived from the **live** `SearchableSettings.getPreferences()`
 * definitions, so a result always points at a real preference that exists on a real screen — there
 * is no separate hand-maintained list of setting names.
 */
data class SettingsSearchEntry(
    val id: String,
    val title: String,
    val screenTitle: String,
    val groupTitle: String?,
    val subtitle: String?,
    val aliases: List<String>,
    val route: VoyagerScreen,
    /** Title used by the existing `SearchableSettings.highlightKey` scroll/highlight mechanism. */
    val highlightKey: String,
    val icon: ImageVector,
)

/**
 * Settings search registry.
 *
 * The **index** comes from the real preference definitions; this object only adds:
 *  - the ordered list of screens that implement [SearchableSettings] (the same eight the
 *    settings UI exposes),
 *  - the screen icons (mirroring `SettingsMainScreen`),
 *  - curated alias/keyword data keyed by screen key + the exact preference title.
 *
 * Alias data is additive only: if a title is renamed or the app language changes, the live index
 * still finds the item by its real title/subtitle/group; only the alias shortcut is lost.
 */
object SettingsSearchRegistry {

    /** All screens exposing preferences, in the order of `SettingsMainScreen`. */
    val screens: List<SearchableSettings> = listOf(
        SettingsAppearanceScreen,
        SettingsLibraryScreen,
        SettingsReaderScreen,
        SettingsNovelReaderScreen,
        SettingsDataScreen,
        SettingsSecurityScreen,
        SettingsAdvancedScreen,
    )

    fun screenKey(screen: SearchableSettings): String = screen::class.simpleName ?: screen.toString()

    fun screenIcon(key: String): ImageVector = when (key) {
        "SettingsAppearanceScreen" -> Icons.Outlined.Palette
        "SettingsLibraryScreen" -> Icons.Outlined.CollectionsBookmark
        "SettingsReaderScreen" -> Icons.AutoMirrored.Outlined.ChromeReaderMode
        "SettingsNovelReaderScreen" -> Icons.Outlined.AutoStories
        "SettingsDataScreen" -> Icons.Outlined.Storage
        "SettingsSecurityScreen" -> Icons.Outlined.Security
        "SettingsAdvancedScreen" -> Icons.Outlined.Code
        else -> Icons.Outlined.CollectionsBookmark
    }

    fun aliasesFor(screenKey: String, title: String): List<String> = aliases[screenKey]?.get(title).orEmpty()

    /**
     * Curated aliases / related keywords. Keys are (screen key, exact preference title).
     * Never used for navigation — only as additional searchable text.
     */
    val aliases: Map<String, Map<String, List<String>>> = mapOf(
        "SettingsAppearanceScreen" to mapOf(
            "应用主题" to listOf("主题", "深色", "暗色", "浅色", "夜间", "配色", "颜色", "dark", "light", "theme"),
            "纯黑深色模式" to listOf("纯黑", "amoled", "黑色背景", "pure black"),
            "应用语言" to listOf("语言", "简体中文", "中文", "English", "language", "locale"),
            "平板界面" to listOf("平板", "平板模式", "双栏", "tablet", "tablet ui"),
            "日期格式" to listOf("日期", "时间格式", "date format"),
            "相对时间戳" to listOf("相对时间", "相对日期", "多久前", "relative time"),
            "在漫画注释中显示图片" to listOf("注释图片", "笔记图片"),
        ),
        "SettingsLibraryScreen" to mapOf(
            "编辑分类" to listOf("分类", "书架分类", "分类管理", "categories", "category"),
            "默认归入分类" to listOf("默认分类", "分类"),
            "单独设置各个分类的排序" to listOf("分类排序", "排序"),
            "向左滑动章节" to listOf("滑动章节", "滑动手势", "左滑", "swipe"),
            "向右滑动章节" to listOf("滑动章节", "滑动手势", "右滑", "swipe"),
            "将重复的已读章节都标记为已读" to listOf("重复章节", "已读同步", "标记已读"),
            "隐藏缺失章节提示符" to listOf("缺失章节", "章节提示"),
        ),
        "SettingsReaderScreen" to mapOf(
            "默认阅读模式" to listOf("阅读模式", "翻页模式", "阅读器类型", "webtoon", "条漫", "viewer"),
            "双击动画速度" to listOf("双击", "动画速度"),
            "阅读模式提示" to listOf("模式提示"),
            "点按区域提示" to listOf("点按区域", "区域提示"),
            "翻页动画" to listOf("翻页动画", "动画", "transition"),
            "默认屏幕方向" to listOf("屏幕方向", "横屏", "竖屏", "旋转", "orientation"),
            "背景颜色" to listOf("阅读背景", "背景色", "阅读器主题", "深色背景"),
            "全屏" to listOf("沉浸", "全屏模式", "fullscreen"),
            "在屏幕刘海区域显示内容" to listOf("刘海", "刘海屏", "cutout"),
            "保持屏幕常亮" to listOf("常亮", "屏幕常亮", "keep screen on"),
            "显示页码" to listOf("页码", "页数"),
            "翻页时闪烁" to listOf("墨水屏", "eink", "闪烁"),
            "闪烁时间" to listOf("墨水屏", "eink"),
            "闪烁时间间隔" to listOf("墨水屏", "eink"),
            "闪烁于" to listOf("墨水屏", "eink"),
            "跳过已读章节" to listOf("跳过已读", "已读"),
            "跳过筛选掉的章节" to listOf("跳过已过滤", "过滤章节"),
            "跳过重复章节" to listOf("跳过重复", "重复章节"),
            "始终显示章节间的过渡页面" to listOf("章节过渡", "过渡页面"),
            "点按区域" to listOf("点击区域", "点击翻页"),
            "反转点按区域" to listOf("反转点按", "反向点击"),
            "缩放模式" to listOf("缩放", "图片缩放"),
            "缩放位置" to listOf("缩放", "缩放起点"),
            "裁剪边缘" to listOf("裁剪", "裁边", "去除白边"),
            "自动放大横向图片" to listOf("横向图片", "自动放大", "landscape zoom"),
            "图片放大时先平移再翻页" to listOf("平移", "缩放"),
            "拆分双页" to listOf("双页", "双开页", "跨页", "双页拆分"),
            "拆分双页时交换顺序" to listOf("双页", "交换顺序"),
            "旋转横向图片" to listOf("旋转", "横图"),
            "旋转横向图片时反转方向" to listOf("旋转", "反转方向"),
            "侧边留白" to listOf("边距", "留白", "webtoon padding"),
            "滑动时隐藏菜单的灵敏度" to listOf("隐藏菜单", "灵敏度"),
            "双击放大" to listOf("双击缩放", "双击"),
            "禁用缩小" to listOf("缩小", "缩放"),
            "音量键翻页" to listOf("音量键", "翻页键"),
            "反转音量键" to listOf("音量键", "反转"),
            "使用垂直章节导航" to listOf("垂直导航", "章节导航"),
            "将垂直导航栏放在左侧" to listOf("垂直导航", "左侧"),
            "垂直导航栏高度" to listOf("垂直导航", "高度"),
            "长按显示操作菜单" to listOf("长按", "操作菜单"),
            "将图片保存到单独文件夹" to listOf("保存文件夹", "章节文件夹", "下载目录"),
        ),
        "SettingsNovelReaderScreen" to mapOf(
            "主题" to listOf("小说主题", "背景色", "深色", "夜间", "护眼", "novel theme"),
            "点击两侧翻页" to listOf("点击翻页", "点按翻页", "手势"),
            "屏幕常亮" to listOf("常亮", "保持常亮"),
            "全屏/沉浸式" to listOf("全屏", "沉浸", "沉浸式"),
            "字体大小" to listOf("字号", "字体", "大小", "font size"),
            "行距" to listOf("行高", "行间距", "line height"),
            "段落间距" to listOf("段距", "段间距"),
            "左右边距" to listOf("边距", "页边距", "留白"),
            "字体" to listOf("字型", "font", "font family"),
            "对齐方式" to listOf("对齐", "text align"),
            "首行缩进" to listOf("缩进", "首行"),
            "自动翻页" to listOf("自动阅读", "自动翻页"),
            "翻页间隔" to listOf("自动翻页间隔", "翻页速度"),
            "自动滚动" to listOf("自动滚屏", "自动滚动"),
            "滚动速度" to listOf("自动滚动速度", "滚屏速度"),
        ),
        "SettingsDataScreen" to mapOf(
            "存储位置" to listOf("存储路径", "文件夹", "目录", "storage", "storage location"),
            "存储占用" to listOf("存储使用", "空间", "占用", "storage usage"),
            "清除章节缓存" to listOf("清理缓存", "章节缓存", "cache"),
            "启动时清除章节缓存" to listOf("自动清理缓存", "缓存"),
            "书架列表" to listOf("导出书架", "CSV", "导出", "export"),
        ),
        "SettingsSecurityScreen" to mapOf(
            "应用锁" to listOf("应用锁定", "锁屏", "密码", "指纹", "生物识别", "biometric", "app lock"),
            "切后台时锁定" to listOf("后台锁定", "自动锁定", "空闲锁定"),
            "隐藏通知内容" to listOf("通知隐藏", "隐藏通知", "通知内容"),
            "隐私界面" to listOf("防截屏", "安全屏幕", "隐私屏幕", "secure screen", "FLAG_SECURE"),
            "发送崩溃日志" to listOf("崩溃日志", "崩溃报告", "crashlytics"),
            "数据分析" to listOf("匿名统计", "遥测", "analytics"),
        ),
        "SettingsAdvancedScreen" to mapOf(
            "导出崩溃日志" to listOf("崩溃日志", "日志", "log"),
            "详细日志记录" to listOf("详细日志", "调试日志", "verbose", "log"),
            "调试信息" to listOf("调试", "debug"),
            "首次启动引导" to listOf("引导", "欢迎页", "新手引导", "onboarding"),
            "通知管理" to listOf("通知", "notification"),
            "关闭电池优化" to listOf("电池优化", "后台运行", "保活", "battery optimization"),
            "清理数据库" to listOf("清空数据库", "清除数据库", "重置数据库", "clear database"),
            "重置各作品阅读器独立设置" to listOf("重置阅读设置", "重置阅读器", "独立设置"),
            "自定义硬件位图阈值" to listOf("硬件位图", "位图阈值", "内存"),
            "在长条阅读模式中使用旧版解码器" to listOf("长条阅读", "解码器", "旧版解码器"),
            "自定义校色文件" to listOf("校色", "色彩配置", "ICC", "display profile"),
        ),
    )
}

/**
 * Builds the settings search entries from the live preference definitions.
 *
 * Flattens enabled groups/items, skips info rows (nothing to navigate to) and disabled items —
 * exactly the same visibility rules the settings screen itself uses.
 */
@Composable
fun rememberSettingsSearchEntries(): List<SettingsSearchEntry> {
    val entries = ArrayList<SettingsSearchEntry>(160)
    for (screen in SettingsSearchRegistry.screens) {
        val screenKey = SettingsSearchRegistry.screenKey(screen)
        val screenTitle = stringResource(screen.getTitleRes())
        val screenIcon = SettingsSearchRegistry.screenIcon(screenKey)
        var occurrence = 0

        fun add(groupTitle: String?, item: Preference.PreferenceItem<*, *>) {
            if (!item.enabled || item.title.isBlank()) return
            if (item is Preference.PreferenceItem.InfoPreference) return
            val title = item.title
            val subtitle = item.subtitle
                ?.takeIf { it.isNotBlank() && !it.contains('%') && it != title }
            val id = "setting:$screenKey:${occurrence++}:$title"
            entries += SettingsSearchEntry(
                id = id,
                title = title,
                screenTitle = screenTitle,
                groupTitle = groupTitle,
                subtitle = subtitle,
                aliases = SettingsSearchRegistry.aliasesFor(screenKey, title),
                route = screen,
                highlightKey = title,
                icon = item.icon ?: screenIcon,
            )
        }

        for (preference in screen.getPreferences()) {
            if (!preference.enabled || preference.title.isBlank()) continue
            when (preference) {
                is Preference.PreferenceGroup -> {
                    if (preference.enabled) {
                        for (item in preference.preferenceItems) add(preference.title, item)
                    }
                }
                is Preference.PreferenceItem<*, *> -> add(null, preference)
            }
        }
    }
    // Return a stable instance while the resolved content is unchanged: callers use the list as
    // a LaunchedEffect / produceState key and must not restart on every recomposition.
    val signature = buildString {
        for (e in entries) {
            append(e.id).append('\u0001').append(e.title).append('\u0001')
                .append(e.screenTitle).append('\u0001').append(e.groupTitle).append('\u0001')
                .append(e.subtitle).append('\u0001').append(e.highlightKey).append('\u0001')
                .append(e.aliases.joinToString("\u0002")).append('\u0003')
        }
    }
    return remember(signature) { entries }
}
