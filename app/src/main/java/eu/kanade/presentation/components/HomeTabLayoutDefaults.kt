package eu.kanade.presentation.components

import androidx.compose.ui.unit.dp

/**
 * 首页三个板块共用的纵向布局锚点。
 *
 * 仪表盘、漫画书库、小说书库使用同一高度的一级标题区和二级控制区：
 *  - 一级：64dp，与 Material3 TopAppBar 一致；仪表盘标题行也固定为该高度。
 *  - 二级：48dp，容纳漫画的本地/服务器切换、小说的分类页签；没有内容的页面保留同一
 *    高度的布局槽位。内容（漫画/小说首行卡片、仪表盘首张统计卡）统一从
 *    `statusBar + 64dp + 48dp + 8dp` 开始，切换板块时标题区、内容起点和底栏都不移动。
 *
 * 这些常量只约束“标题/控制区”的高度，不拉伸列表卡片，也不改变书库内容视口：
 * 列表和空态/加载态始终由 HomeScreen 的满屏页面容器承载。
 */
object HomeTabLayoutDefaults {
    val PrimaryHeaderHeight = 64.dp
    val SecondaryHeaderHeight = 48.dp
    val ContentStartGap = 8.dp
}
