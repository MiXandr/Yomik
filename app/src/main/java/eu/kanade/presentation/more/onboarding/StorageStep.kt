package eu.kanade.presentation.more.onboarding

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * 迎新「漫画文件夹」步骤。
 *
 * 首次安装默认使用公共可见目录：主共享外部存储根 / Yomik（由 FolderProvider 解析，
 * 代码不硬编码 /storage/emulated/0/Yomik）。默认目录只在用户点击「继续」确认后才会真正创建
 * （延迟创建）；此前仅展示，不产生任何目录。
 *
 * - Android 11+：直接创建公共目录需要 All Files Access（MANAGE_EXTERNAL_STORAGE），
 *   缺失时进入系统授权页，授权失败不假设成功并给出错误 + 允许更换文件夹（SAF）。
 * - Android 8-10：使用 WRITE_EXTERNAL_STORAGE 运行时权限 + File API 创建。
 * - 用户可点击「更换文件夹」走现有 SAF 目录选择器（保留原能力）。
 * - 重走迎新（ADB 覆盖安装）：已有配置优先于默认值，只验证、不创建、不重置。
 */
internal class StorageStep : OnboardingStep {

    private val storagePreferences: StoragePreferences = Injekt.get()

    private val storagePref
        get() = storagePreferences.baseStorageDirectory

    // 组合期间注入的运行时句柄（步骤实例在 remember 中存活，字段可安全持有）。
    private var stepContext: Context? = null
    private var stepScope: CoroutineScope? = null
    private var changeFolderLauncher: ManagedActivityResultLauncher<Uri?, Uri?>? = null
    private var manageStorageLauncher: ManagedActivityResultLauncher<Intent, ActivityResult>? = null
    private var writeStorageLauncher: ManagedActivityResultLauncher<String, Boolean>? = null

    private var acceptCallback: ((Boolean) -> Unit)? = null

    private var busy by mutableStateOf(false)
    private var errorRes by mutableStateOf<StringResource?>(null)
    private var errorArg by mutableStateOf<String?>(null)

    override val isComplete: Boolean = true

    override val acceptText: StringResource?
        get() = MR.strings.onboarding_storage_action_continue

    @Composable
    override fun Content() {
        val context = LocalContext.current

        stepContext = context
        stepScope = rememberCoroutineScope()

        // 更换文件夹：复用现有 SAF 目录选择器（OpenDocumentTree + 持久授权 + 写入 storage_dir）。
        changeFolderLauncher = SettingsDataScreen.storageLocationPicker(storagePref)

        // Android 11+：All Files Access 授权页返回后复查。
        manageStorageLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            // Do not depend on state captured before the picker opened: the Activity may have
            // been recreated while the system settings screen was in front.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
                continueDefaultCreation()
            } else {
                denyAndFinish()
            }
        }

        // Android 8-10：WRITE_EXTERNAL_STORAGE 运行时授权。
        writeStorageLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) continueDefaultCreation() else denyAndFinish()
        }

        // 展示当前（或默认）漫画文件夹；collectAsState 保证 SAF 选择后立即刷新。
        val storageDir by storagePref.collectAsState()

        val isConfigured = storagePref.isSet()
        val shownPath = remember(storageDir) {
            val uri = if (isConfigured) storageDir else storagePref.defaultValue()
            UniFile.fromUri(context, uri.toUri())?.displayablePath ?: uri
        }

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = stringResource(MR.strings.onboarding_storage_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(MR.strings.onboarding_storage_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ---- 文件夹选择框（需求 9）------------------------------------------
            //
            // 旧实现把「当前/默认路径」直接铺在页面背景上，下面跟一个 `OutlinedButton`。
            // `OutlinedButton` 的描边是 `outline` 色、形状是全圆角药丸，而本页的容器背景
            // 已经是 `surfaceVariant`（见 OnboardingScreen）—— 两者亮度非常接近，
            // 结果就是用户看到"只有一个与背景颜色接近的圆形边框，辨识度不足"。
            //
            // 原版 Mihon 的观感是：一块**有明确边界**的区域 + 一块**实心填充**的主按钮。
            // 这里照此恢复，但不引入任何新文案/新设置项：
            //  - 选择区域用 `Surface` + `tonalElevation` + `outline` 描边，与 `surfaceVariant`
            //    背景形成清晰的层次（深色主题下描边也够亮）；
            //  - 主操作用**实心 `Button`**（primary 容器 + onPrimary 文字），与「下一步」
            //    同属一类主操作，未选中/已选中状态靠路径文字与描边颜色区分。
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                border = BorderStroke(
                    width = 1.dp,
                    // 已配置（用户已选定目录）用 primary 描边强调"这就是当前选择"；
                    // 未配置时用 outline，仍然明显可见，只是不抢主按钮的视觉权重。
                    color = if (isConfigured) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                ) {
                    Text(
                        text = stringResource(
                            if (isConfigured) {
                                MR.strings.onboarding_storage_current_label
                            } else {
                                MR.strings.onboarding_storage_default_label
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = shownPath,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            // 主操作：实心按钮（原版风格），不再是低对比度的描边药丸。
            Button(
                colors = AppControlDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                onClick = {
                    errorRes = null
                    try {
                        changeFolderLauncher?.launch(null)
                    } catch (e: ActivityNotFoundException) {
                        context.toast(MR.strings.file_picker_error)
                    }
                },
            ) {
                Text(stringResource(MR.strings.onboarding_storage_action_change))
            }

            // P0-6b: the default public folder needs All Files Access on Android 11+, which is a
            // high-risk permission. It is offered only here, with its purpose spelled out, and the
            // SAF picker above remains a fully supported alternative — refusing this never blocks
            // importing, scanning or reading.
            if (!hasStorageAccess(context) && canRequestDefaultFolderAccess(context)) {
                Text(
                    text = stringResource(MR.strings.onboarding_storage_all_files_explanation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // 次要操作保持描边样式，与上方实心主按钮形成明确的主次关系。
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    onClick = {
                        errorRes = null
                        launchPermissionRequest()
                    },
                ) {
                    Text(stringResource(MR.strings.onboarding_storage_action_grant_all_files))
                }
            }

            errorRes?.let { res ->
                Text(
                    text = stringResource(res, errorArg ?: ""),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (busy) {
                Text(
                    text = stringResource(MR.strings.onboarding_storage_processing),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    override fun onAcceptClick(onResult: (Boolean) -> Unit) {
        if (busy) return
        acceptCallback = onResult
        busy = true
        errorRes = null
        errorArg = null

        val context = stepContext ?: return finishAccept(false)
        val scope = stepScope ?: return finishAccept(false)

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { resolveTarget(context) }
                when (result) {
                    is Target.Ready -> withContext(Dispatchers.Main) {
                        // 全新安装：用户确认后才把默认目录写入存储配置（延迟创建 + 延迟保存）。
                        if (result.saveUri != null) {
                            storagePref.set(result.saveUri)
                        }
                        finishAccept(true)
                    }
                    Target.NeedPermission -> {
                        launchPermissionRequest()
                    }
                    is Target.Failed -> withContext(Dispatchers.Main) {
                        errorRes = result.messageRes
                        errorArg = result.arg
                        finishAccept(false)
                    }
                }
            } catch (e: CancellationException) {
                finishAccept(false)
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    errorRes = MR.strings.onboarding_storage_error_create_failed
                    errorArg = null
                    finishAccept(false)
                }
            }
        }
    }

    /** 授权（All Files Access / WRITE_EXTERNAL_STORAGE）通过后，继续完成默认目录创建。 */
    private fun continueDefaultCreation() {
        val context = stepContext ?: return finishAccept(false)
        val scope = stepScope ?: return finishAccept(false)

        scope.launch {
            try {
                val defaultUri = storagePref.defaultValue()
                val defaultFile = File(defaultUri.toUri().path.orEmpty())
                val result = withContext(Dispatchers.IO) { createDefaultFolder(defaultFile, defaultUri) }
                when (result) {
                    is Target.Ready -> withContext(Dispatchers.Main) {
                        storagePref.set(result.saveUri ?: defaultUri)
                        finishAccept(true)
                    }
                    is Target.Failed -> withContext(Dispatchers.Main) {
                        errorRes = result.messageRes
                        errorArg = result.arg
                        finishAccept(false)
                    }
                    Target.NeedPermission -> withContext(Dispatchers.Main) {
                        // 授权仍缺失：不前进，提示用户。
                        denyAndFinish()
                    }
                }
            } catch (e: CancellationException) {
                finishAccept(false)
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    errorRes = MR.strings.onboarding_storage_error_create_failed
                    errorArg = null
                    finishAccept(false)
                }
            }
        }
    }

    /**
     * 解析目标目录：
     * - 已有用户配置（自定义 SAF 目录或此前确认过的目录）：只验证可用性，绝不创建/重置；
     * - 全新安装：默认候选 = 主共享外部存储根 / Yomik；无存储权限则先请求权限。
     *
     * P0-6b：**不再无条件索取 All Files Access**。
     *
     * 需求是「不要为了减少权限而破坏用户原有文件管理功能」，同时 All Files Access 属于 Play
     * 高风险权限，因此这里改为**先检测、后按需请求**：
     *  - 用户已经通过 SAF 选过目录 → 直接可用，永不请求全盘权限；
     *  - 应用已有全盘权限（旧版本升级上来的用户）→ 继续用公共目录，不打扰；
     *  - 全新安装且没有任何授权 → 返回 [Target.NeedPermission]，由 UI **明确说明用途**后让用户
     *    自己选择「授权公共目录」或「改用 SAF 选目录」。用户拒绝时不再反复索取，功能通过 SAF
     *    继续可用（导入/扫描/读取全部走 UniFile，两种来源都支持）。
     */
    private fun resolveTarget(context: Context): Target {
        val isConfigured = storagePref.isSet()

        if (isConfigured) {
            val uri = storagePref.get()
            val exists = runCatching {
                UniFile.fromUri(context, uri.toUri())?.exists() == true
            }.getOrDefault(false)
            return if (exists) {
                Target.Ready(saveUri = null)
            } else {
                Target.Failed(MR.strings.onboarding_storage_error_missing)
            }
        }

        // 全新安装：默认目录（FolderProvider 已解析出 外部存储根/Yomik）。
        val defaultUri = storagePref.defaultValue()
        if (!hasStorageAccess(context)) {
            return if (canRequestDefaultFolderAccess(context)) {
                Target.NeedPermission
            } else {
                Target.Failed(MR.strings.onboarding_storage_error_choose_folder)
            }
        }
        return createDefaultFolder(File(defaultUri.toUri().path.orEmpty()), defaultUri)
    }

    /**
     * FOSS removes MANAGE_EXTERNAL_STORAGE from the manifest. Do not offer a system settings page
     * that can never grant this build access; the SAF folder picker remains the supported path.
     */
    @Suppress("DEPRECATION")
    private fun canRequestDefaultFolderAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        val requested = runCatching {
            context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions
        }.getOrNull().orEmpty()
        return OnboardingStoragePolicy.canOfferDefaultAllFilesAccess(
            sdkInt = Build.VERSION.SDK_INT,
            declaresManageExternalStorage = Manifest.permission.MANAGE_EXTERNAL_STORAGE in requested,
        )
    }

    private fun hasStorageAccess(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            Environment.isExternalStorageManager()
        else ->
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
    }

    /**
     * 幂等创建：
     * - 不存在 → 创建；
     * - 已存在且是目录 → 直接使用（不报错）；
     * - 已存在但是文件 → 明确报错（不允许覆盖），允许更换文件夹；
     * - 创建失败 → 明确报错，允许重试/更换。
     */
    private fun createDefaultFolder(defaultFile: File, defaultUri: String): Target = when {
        defaultFile.exists() && defaultFile.isDirectory -> Target.Ready(saveUri = defaultUri)
        defaultFile.exists() -> Target.Failed(
            MR.strings.onboarding_storage_error_file_conflict,
            defaultFile.name,
        )
        defaultFile.mkdirs() -> Target.Ready(saveUri = defaultUri)
        else -> Target.Failed(MR.strings.onboarding_storage_error_create_failed)
    }

    private fun launchPermissionRequest() {
        val context = stepContext ?: return denyAndFinish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !canRequestDefaultFolderAccess(context)) {
            return denyAndFinish(useFolderMessage = true)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
                val launcher = manageStorageLauncher
                if (launcher == null) return denyAndFinish()
                launcher.launch(intent)
            } else {
                val launcher = writeStorageLauncher
                if (launcher == null) return denyAndFinish()
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        } catch (e: Exception) {
            // 个别 ROM 不支持包名式意图：退回系统级 All Files Access 页；再失败则明确报错。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val launcher = manageStorageLauncher
                    if (launcher == null) return denyAndFinish()
                    launcher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (e2: Exception) {
                    denyAndFinish()
                }
            } else {
                denyAndFinish()
            }
        }
    }

    private fun denyAndFinish(useFolderMessage: Boolean = false) {
        errorRes = if (useFolderMessage) {
            MR.strings.onboarding_storage_error_choose_folder
        } else {
            MR.strings.onboarding_storage_error_permission_denied
        }
        errorArg = null
        finishAccept(false)
    }

    private fun finishAccept(ok: Boolean) {
        busy = false
        acceptCallback?.invoke(ok)
        acceptCallback = null
    }

    private sealed interface Target {
        /** 可用；saveUri 非空表示需要把该 URI 写入存储配置（仅全新安装默认目录）。 */
        data class Ready(val saveUri: String?) : Target

        /** 需要先请求存储权限。 */
        data object NeedPermission : Target

        /** 不可用；携带错误文案。 */
        data class Failed(val messageRes: StringResource, val arg: String? = null) : Target
    }
}
