package eu.kanade.tachiyomi.ui.remotemanga

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager
import eu.kanade.tachiyomi.data.remotemanga.RemoteCredential
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerConfig
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.padding
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.i18n.stringResource as stringRes

/**
 * 电脑漫画服务器配置页：名称 + LAN 地址 + Tailscale 地址 + 分别测试连接 + 保存。
 * 用户只需填写 `host:port`，`/v2` 由 App 自动拼接到 base URL。
 */
class ServerConfigScreen(private val serverId: String?) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val store = remember { Injekt.get<RemoteServerStore>() }
        val conn = remember { Injekt.get<RemoteConnectionManager>() }
        val scope = rememberCoroutineScope()

        val existing = remember(serverId) { serverId?.let { store.get(it) } }

        var name by remember { mutableStateOf(existing?.name ?: "") }
        var lan by remember { mutableStateOf(existing?.lan ?: "") }
        var tailscale by remember { mutableStateOf(existing?.tailscale ?: "") }
        // F-01：访问令牌（共享密钥）。默认值来自已有配置；新建服务器默认空 = 未配置。
        var accessToken by remember { mutableStateOf(existing?.credential?.token ?: "") }
        // P0-3：传输层。默认沿用已保存值；新服务器默认明文（YACReader 接口默认就是 HTTP）。
        var useHttps by remember { mutableStateOf(existing?.https == true) }
        var allowPlaintextDeletion by remember { mutableStateOf(existing?.allowPlaintextDeletion == true) }
        var allowPlaintextToken by remember { mutableStateOf(existing?.allowPlaintextToken == true) }
        val plaintextTokenAllowed = allowPlaintextToken || allowPlaintextDeletion
        var testing by remember { mutableStateOf(false) }
        var lanOk by remember { mutableStateOf<Boolean?>(null) }
        var tsOk by remember { mutableStateOf<Boolean?>(null) }

        fun runTest() {
            if (testing) return
            if (accessToken.isNotBlank() && !useHttps && !plaintextTokenAllowed) {
                context.toast(MR.strings.remote_access_token_requires_https)
                return
            }
            testing = true
            lanOk = null
            tsOk = null
            scope.launch {
                // 用表单当前值（含访问令牌与 HTTPS 开关）测试，而不是已保存的旧配置：
                // 启用认证的服务器对不带 Authorization 的探测也返回 401，旧写法会把
                // "令牌正确"误报成连接失败。
                val candidate = RemoteServerConfig(
                    id = existing?.id ?: "",
                    name = name.trim(),
                    lan = lan.trim(),
                    tailscale = tailscale.trim(),
                    credential = RemoteCredential(token = accessToken.trim()),
                    https = useHttps,
                    allowPlaintextDeletion = allowPlaintextDeletion,
                    allowPlaintextToken = plaintextTokenAllowed,
                )
                lanOk = if (lan.isBlank()) null else conn.testEndpoint(lan.trim(), candidate)
                tsOk = if (tailscale.isBlank()) null else conn.testEndpoint(tailscale.trim(), candidate)
                testing = false
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            stringRes(
                                if (serverId ==
                                    null
                                ) {
                                    MR.strings.remote_add_server
                                } else {
                                    MR.strings.remote_edit_server
                                },
                            ),
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringRes(MR.strings.action_back),
                            )
                        }
                    },
                )
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MaterialTheme.padding.medium),
            ) {
                Text(
                    text = stringRes(MR.strings.remote_server_name_label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MaterialTheme.padding.medium),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text(stringRes(MR.strings.remote_server_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringRes(MR.strings.remote_server_lan_label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MaterialTheme.padding.medium),
                )
                OutlinedTextField(
                    value = lan,
                    onValueChange = { lan = it },
                    placeholder = { Text("192.168.1.100:8080") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringRes(MR.strings.remote_server_tailscale_label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MaterialTheme.padding.medium),
                )
                OutlinedTextField(
                    value = tailscale,
                    onValueChange = { tailscale = it },
                    placeholder = { Text("100.x.x.x:8080") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringRes(MR.strings.remote_server_address_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MaterialTheme.padding.small),
                )

                // P0-3：传输层安全。
                //
                // 访问令牌可以授权删除服务器磁盘上的真实文件，而明文 HTTP 会让同一网络上的任何
                // 设备被动截获它。因此：可以显式启用 HTTPS（服务器侧需支持）；继续用 HTTP 时给出
                // 明确警告，并要求单独确认才允许在明文连接上执行删除。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.medium),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringRes(MR.strings.remote_https_label),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringRes(MR.strings.remote_https_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = useHttps, onCheckedChange = {
                        useHttps = it
                    }, colors = AppControlDefaults.switchColors())
                }

                if (!useHttps) {
                    Text(
                        text = stringRes(MR.strings.remote_plaintext_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MaterialTheme.padding.small),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringRes(MR.strings.remote_allow_plaintext_token_label),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringRes(MR.strings.remote_allow_plaintext_token_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = plaintextTokenAllowed,
                            onCheckedChange = {
                                allowPlaintextToken = it
                                if (!it) allowPlaintextDeletion = false
                            },
                            colors = AppControlDefaults.switchColors(),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MaterialTheme.padding.small),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringRes(MR.strings.remote_allow_plaintext_delete_label),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringRes(MR.strings.remote_allow_plaintext_delete_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = allowPlaintextDeletion,
                            onCheckedChange = { allowPlaintextDeletion = it },
                            colors = AppControlDefaults.switchColors(),
                        )
                    }
                }

                // F-01：访问令牌。这是**唯一**真正的认证凭据；x-request-id 只是会话标识，
                // 任何设备都能自造，因此不再被当作凭据使用。
                Text(
                    text = stringRes(MR.strings.remote_access_token_label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MaterialTheme.padding.medium),
                )
                OutlinedTextField(
                    value = accessToken,
                    onValueChange = { accessToken = it },
                    placeholder = { Text(stringRes(MR.strings.remote_access_token_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                ) {
                    OutlinedButton(
                        onClick = { accessToken = RemoteCredential.generate().token },
                    ) {
                        Text(stringRes(MR.strings.remote_access_token_generate))
                    }
                    Text(
                        text = stringRes(MR.strings.remote_access_token_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = MaterialTheme.padding.small),
                    )
                }

                OutlinedButton(
                    onClick = { runTest() },
                    enabled = !testing && (lan.isNotBlank() || tailscale.isNotBlank()),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.medium),
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            stringRes(MR.strings.remote_test_connecting),
                            modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
                        )
                    } else {
                        Text(stringRes(MR.strings.remote_test_connection))
                    }
                }

                ConnectionResultRow(stringRes(MR.strings.remote_lan), lan, lanOk, failureReasonFor(conn, lan))
                ConnectionResultRow(
                    stringRes(MR.strings.remote_tailscale),
                    tailscale,
                    tsOk,
                    failureReasonFor(conn, tailscale),
                )

                // 任一地址测试失败时给出针对性引导：最常发生的是端口与电脑端服务器
                // 实际端口不一致（YACReader 端口可能因被占用而自动变化），或防火墙未放行。
                if (lanOk == false || tsOk == false) {
                    Text(
                        text = stringRes(MR.strings.remote_port_must_match),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = MaterialTheme.padding.small),
                    )
                }

                Button(
                    colors = AppControlDefaults.buttonColors(),
                    onClick = {
                        val cleanName = name.trim().ifBlank {
                            lan.substringBefore(':').ifBlank { tailscale.substringBefore(':') }
                        }
                        if (cleanName.isBlank()) {
                            context.toast(MR.strings.remote_server_name_required)
                            return@Button
                        }
                        if (lan.isBlank() && tailscale.isBlank()) {
                            context.toast(MR.strings.remote_address_required)
                            return@Button
                        }
                        // F-01：校验令牌格式（太短 / 看起来像会话 ID 都拒绝）。
                        // 留空是允许的 —— 服务端未启用鉴权时仍可浏览；但破坏性操作会被
                        // 客户端 gurad 拒绝（见 RemoteAuthorizationGuard）。
                        val tokenError = accessToken.trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let { RemoteCredential.validate(it) }
                        if (tokenError != null) {
                            context.toast(
                                when (tokenError) {
                                    "too-short" -> MR.strings.remote_access_token_invalid_too_short
                                    "looks-like-session-id" -> MR.strings.remote_access_token_invalid_session_id
                                    else -> MR.strings.remote_access_token_invalid_empty
                                },
                            )
                            return@Button
                        }
                        if (accessToken.isNotBlank() && !useHttps && !plaintextTokenAllowed) {
                            context.toast(MR.strings.remote_access_token_requires_https)
                            return@Button
                        }
                        store.save(
                            RemoteServerConfig(
                                id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                                name = cleanName,
                                lan = lan.trim(),
                                tailscale = tailscale.trim(),
                                // 保留上次成功端点记忆：编辑保存不得抹掉 markGood 记录
                                // （否则每次改配置都退回冷启动全探测，且丢失端口自动更新成果）。
                                lastGoodEndpoint = existing?.lastGoodEndpoint ?: "",
                                // F-01：保存凭据；空串 = 未配置（沿用默认 version）。
                                credential = existing?.credential?.copy(token = accessToken.trim())
                                    ?: RemoteCredential(token = accessToken.trim()),
                                // P0-3：传输层设置随配置持久化。
                                https = useHttps,
                                allowPlaintextDeletion = allowPlaintextDeletion,
                                allowPlaintextToken = plaintextTokenAllowed,
                            ),
                        )
                        // 配置已变更：立即失效当前活跃端点，确保下一次浏览按新配置重新探测，
                        // 旧端点（可能指向旧地址/端口）不会继续覆盖新配置。
                        conn.markFailed()
                        navigator.pop()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.medium, bottom = MaterialTheme.padding.large),
                ) {
                    Text(stringRes(MR.strings.action_save))
                }
            }
        }
    }

    /** 从连接管理器的失败快照里取指定端点的失败原因（供测试结果行展示）。 */
    private fun failureReasonFor(conn: RemoteConnectionManager, endpoint: String): String? {
        if (endpoint.isBlank()) return null
        return conn.lastProbeFailures.firstOrNull { it.endpoint == endpoint.trim() }?.reason
    }

    @Composable
    private fun ConnectionResultRow(label: String, address: String, result: Boolean?, failureReason: String?) {
        if (address.isBlank() || result == null) return
        val reasonText = if (!result && failureReason != null) {
            " — ${stringRes(
                when {
                    failureReason == "refused" -> MR.strings.remote_probe_refused
                    failureReason == "timeout" -> MR.strings.remote_probe_timeout
                    failureReason == "dns" -> MR.strings.remote_probe_dns
                    failureReason == "unreachable" -> MR.strings.remote_probe_unreachable
                    failureReason == "invalid" -> MR.strings.remote_probe_invalid
                    failureReason == "insecure-token" -> MR.strings.remote_probe_insecure_token
                    else -> MR.strings.remote_probe_io
                },
            )}"
        } else {
            ""
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
        ) {
            Icon(
                imageVector = if (result) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel,
                contentDescription = null,
                tint = if (result) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "$label: $address — ${
                    stringRes(if (result) MR.strings.remote_connection_ok else MR.strings.remote_connection_failed)
                }$reasonText",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
            )
        }
    }
}
