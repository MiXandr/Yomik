package eu.kanade.tachiyomi.ui.remotemanga

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionState
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerConfig
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 设置 →「服务器」。
 *
 * 只承担电脑端连接配置管理（查看/添加/编辑/删除/测试连接/诊断信息），
 * 不是浏览漫画的必经步骤；浏览入口在「电脑漫画」Tab（点击即进入连接流程）。
 * 诊断信息直接来自 [RemoteConnectionManager] 单例（活动端点/连接状态/最近失败明细），
 * 与浏览入口共用同一套连接逻辑，不复制第二套实现。
 */
object RemoteServerSettingsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val store = remember { Injekt.get<RemoteServerStore>() }
        val db = remember { Injekt.get<RemoteIndexDb>() }
        val conn = remember { Injekt.get<RemoteConnectionManager>() }
        val scope = rememberCoroutineScope()
        val version by store.version.collectAsStateWithLifecycle()
        val servers = remember(version) { store.getAll() }

        // 导航栏显示开关：复用现有偏好系统，持久化保存，改动后立即生效（无需重启）。
        // 关闭只隐藏导航入口，服务器功能、已保存的地址与索引数据都不受影响。
        val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
        val showInNavigation by sourcePreferences.showServerMangaInNavigation.collectAsState()

        var pendingDelete by remember { mutableStateOf<RemoteServerConfig?>(null) }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(MR.strings.pref_category_remote_server)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(MR.strings.action_back),
                            )
                        }
                    },
                )
            },
        ) { contentPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                contentPadding = PaddingValues(MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                // ---- 导航栏显示开关 ----
                item(key = "navVisibility") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { sourcePreferences.showServerMangaInNavigation.set(!showInNavigation) }
                            .padding(vertical = MaterialTheme.padding.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(MR.strings.pref_show_server_manga_in_navigation),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(MR.strings.pref_show_server_manga_in_navigation_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = showInNavigation,
                            onCheckedChange = {
                                sourcePreferences.showServerMangaInNavigation.set(it)
                            },
                            colors = AppControlDefaults.switchColors(),
                        )
                    }
                }
                item(key = "navVisibilityDivider") {
                    HorizontalDivider(Modifier.padding(bottom = MaterialTheme.padding.small))
                }
                item(key = "progressUploadNotice") {
                    Text(
                        text = stringResource(MR.strings.remote_progress_upload_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = MaterialTheme.padding.small),
                    )
                }

                // ---- 诊断区：当前活动端点 / 最近连接结果 / 失败明细（只读，来自连接管理器单例） ----
                item(key = "diagTitle") {
                    Text(
                        text = stringResource(MR.strings.remote_diagnostics),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                    )
                }
                item(key = "diagEndpoint") {
                    Text(
                        text = stringResource(
                            MR.strings.remote_active_endpoint,
                            conn.activeEndpoint ?: stringResource(MR.strings.remote_no_active_endpoint),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item(key = "diagState") {
                    val stateText = when (conn.state) {
                        RemoteConnectionState.CONNECTING -> stringResource(MR.strings.remote_connecting)
                        RemoteConnectionState.LAN -> stringResource(MR.strings.remote_lan)
                        RemoteConnectionState.TAILSCALE -> stringResource(MR.strings.remote_tailscale)
                        RemoteConnectionState.OFFLINE -> stringResource(MR.strings.remote_offline)
                    }
                    Text(
                        text = stringResource(MR.strings.remote_connection_state, stateText),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (conn.lastProbeFailures.isNotEmpty()) {
                    item(key = "diagFailuresTitle") {
                        Text(
                            text = stringResource(MR.strings.remote_last_failures),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = MaterialTheme.padding.small),
                        )
                    }
                    items(conn.lastProbeFailures, key = { "${it.endpoint}#${it.reason}" }) { failure ->
                        Text(
                            text = probeFailureText(failure),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                item(key = "diagDivider") {
                    HorizontalDivider(Modifier.padding(vertical = MaterialTheme.padding.small))
                }

                // ---- 服务器列表：点击编辑，删除走确认对话框 ----
                if (servers.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = stringResource(MR.strings.remote_server_none_message),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = MaterialTheme.padding.medium),
                        )
                    }
                } else {
                    items(servers, key = { it.id }) { server ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { navigator.push(ServerConfigScreen(server.id)) },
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
                                    if (server.needsPlaintextCredentialConsent) {
                                        Text(
                                            text = stringResource(MR.strings.remote_token_http_blocked),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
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
                                    server.lastGoodEndpoint.takeIf { it.isNotBlank() }?.let { lastGood ->
                                        Text(
                                            text = "${stringResource(MR.strings.remote_last_good)} $lastGood",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(onClick = { navigator.push(ServerConfigScreen(server.id)) }) {
                                    Icon(
                                        Icons.Outlined.Edit,
                                        contentDescription = stringResource(MR.strings.action_settings),
                                    )
                                }
                                IconButton(onClick = { pendingDelete = server }) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = stringResource(MR.strings.action_delete),
                                    )
                                }
                            }
                        }
                    }
                }

                // ---- 添加服务器 ----
                item(key = "add") {
                    Button(
                        colors = AppControlDefaults.buttonColors(),
                        onClick = { navigator.push(ServerConfigScreen(null)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MaterialTheme.padding.small),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Text(
                            stringResource(MR.strings.remote_add_server),
                            modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
                        )
                    }
                }
            }
        }

        pendingDelete?.let { server ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text(stringResource(MR.strings.remote_delete_server_title)) },
                text = { Text(stringResource(MR.strings.remote_delete_server_message, server.name)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    store.delete(server.id)
                                    db.deleteServer(server.id)
                                }
                                pendingDelete = null
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }
}
