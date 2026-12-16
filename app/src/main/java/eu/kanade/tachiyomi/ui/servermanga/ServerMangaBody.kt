package eu.kanade.tachiyomi.ui.servermanga

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerConfig
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.ui.remotemanga.RemoteBrowseContent
import eu.kanade.tachiyomi.ui.remotemanga.RemoteBrowseScreen
import eu.kanade.tachiyomi.ui.remotemanga.RemoteServerSettingsScreen
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.components.material.AppControlDefaults

/**
 * 服务器漫画书架（漫画页「服务器」一侧的**数据内容**）。
 *
 * ## 为什么只有内容、没有页面框架
 *
 * 用户要求：本地漫画书架与服务器漫画书架共享**同一个**页面框架，点「服务器」只替换书架的
 * 数据内容，页面顶部结构（标题、工具栏、状态栏区域、背景、底栏）一律不动。
 *
 * 所以这里只画主体，由漫画页共享框架（`ComicLibraryPage`）放进它唯一的 `Scaffold` 内容槽位，
 * 内边距由框架传入。它**不建** `Scaffold`、**不建** `TopAppBar`，也不再有第二套页面。
 *
 * 三种状态全部复用既有实现，没有重新实现任何连接/重试逻辑：
 *  - 无服务器 → [ServerEmptyState]（前往「服务器设置」）；
 *  - 恰好一台 → 直接内嵌 [RemoteBrowseContent]（缓存优先 + 后台同步 + 自动重试 +
 *    多书库选择 + 空库提示，全部在那一份实现里）；
 *  - 多台 → [ServerPicker]（点击即 push 到该服务器的独立浏览页，书库选择是一次正常导航）。
 *
 * 注意：多服务器时 push 的是 [RemoteBrowseScreen]（自带顶栏的独立页），因为"选完服务器再进入
 * 它自己的书库列表"是一次真正的页面跳转，返回即回到本页的选择列表 —— 这与"切换数据源不换页"
 * 不矛盾：切换数据源指的是顶部那个「本地 / 服务器」分段按钮。
 */
@Composable
fun ServerMangaBody(contentPadding: PaddingValues) {
    val navigator = LocalNavigator.currentOrThrow
    val store = remember { Injekt.get<RemoteServerStore>() }
    // version 每次保存/删除服务器都会自增：这里跟着重组，配置改动立刻反映到主体上。
    val version by store.version.collectAsStateWithLifecycle()
    val servers = remember(version) { store.getAll() }
    val single = servers.singleOrNull()

    when {
        servers.isEmpty() -> Box(Modifier.padding(contentPadding).fillMaxSize()) {
            ServerEmptyState(onGoSettings = { navigator.push(RemoteServerSettingsScreen) })
        }

        // 恰好一台服务器：直接内嵌书库浏览主体（没有中间落地页/中间卡片页）。
        // 内边距已由外层框架给出，这里不再套 Scaffold —— 顶部结构只属于漫画页那一份。
        single != null -> RemoteBrowseContent(
            serverId = single.id,
            contentPadding = contentPadding,
            embedded = true,
        )

        else -> Box(Modifier.padding(contentPadding).fillMaxSize()) {
            ServerPicker(
                servers = servers,
                onBrowse = { server -> navigator.push(RemoteBrowseScreen(server.id)) },
                onGoSettings = { navigator.push(RemoteServerSettingsScreen) },
            )
        }
    }
}

/** 多服务器：仅显示服务器选择列表（点击即浏览）；管理入口统一在「服务器设置」。 */
@Composable
private fun ServerPicker(
    servers: List<RemoteServerConfig>,
    onBrowse: (RemoteServerConfig) -> Unit,
    onGoSettings: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.medium,
            ),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            items(servers, key = { it.id }) { server ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onBrowse(server) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MaterialTheme.padding.medium),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Computer,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = MaterialTheme.padding.small),
                        ) {
                            Text(server.name, style = MaterialTheme.typography.titleMedium)
                            server.lan.takeIf { it.isNotBlank() }?.let { lan ->
                                Text(
                                    text = "${stringResource(MR.strings.remote_lan)} $lan",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            server.tailscale.takeIf { it.isNotBlank() }?.let { ts ->
                                Text(
                                    text = "${stringResource(MR.strings.remote_tailscale)} $ts",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            item {
                Button(
                    colors = AppControlDefaults.buttonColors(),
                    onClick = onGoSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.small),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Text(
                        stringResource(MR.strings.remote_server_settings),
                        modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
                    )
                }
            }
        }
    }
}

/** 无服务器：空状态 + 前往服务器设置（浏览与配置仍然分离）。 */
@Composable
private fun ServerEmptyState(onGoSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(MaterialTheme.padding.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Computer,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(MR.strings.remote_server_none),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = MaterialTheme.padding.medium),
        )
        Text(
            text = stringResource(MR.strings.remote_server_none_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = MaterialTheme.padding.small),
        )
        Button(
            colors = AppControlDefaults.buttonColors(),
            onClick = onGoSettings,
            modifier = Modifier.padding(top = MaterialTheme.padding.medium),
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null)
            Text(
                stringResource(MR.strings.remote_server_settings),
                modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
            )
        }
    }
}
