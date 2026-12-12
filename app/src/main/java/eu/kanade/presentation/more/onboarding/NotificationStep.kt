package eu.kanade.presentation.more.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Onboarding step: **notification permission** (P0-6).
 *
 * `POST_NOTIFICATIONS` was declared in the manifest but never requested anywhere, so on Android 13+
 * every notification (library updates, backup results, foreground-service progress) was silently
 * dropped while the app still believed it had posted it. This step is the missing request.
 *
 * Behaviour required by the audit and implemented here:
 *  - asks once, with an explanation of what notifications are for;
 *  - **never re-prompts**: after the user answers, a preference records it, and a denied user is not
 *    asked again on later launches — the step immediately passes through;
 *  - offers a direct route to the system notification settings so a denied user can re-enable later;
 *  - works on older Androids (pre-13) where the permission does not exist: it simply completes;
 *  - denial never blocks onboarding — update and backup features must keep working, they just have
 *    no visible notifications, which the UI already tolerates.
 */
internal class NotificationStep(
    /** True when this device/OS actually has the runtime permission. */
    private val required: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    /** Ask-once bookkeeping; supplied by the caller so it survives process death. */
    private val hasAskedBefore: () -> Boolean = { false },
    private val markAsked: () -> Unit = {},
) : OnboardingStep {

    private var stepContext: Context? = null
    private var requestLauncher: ManagedActivityResultLauncher<String, Boolean>? = null
    private var acceptCallback: ((Boolean) -> Unit)? = null

    private var denied by mutableStateOf(false)

    override val isComplete: Boolean = true

    override val acceptText: StringResource?
        get() = if (denied) null else MR.strings.onboarding_permission_action_grant

    @Composable
    override fun Content() {
        val context = LocalContext.current
        stepContext = context

        requestLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            markAsked()
            denied = !granted
            // Denial does not block: the user continues, and the copy below tells them where to
            // re-enable later.
            acceptCallback?.invoke(true)
            acceptCallback = null
            if (!granted) {
                context.toast(MR.strings.onboarding_notifications_denied)
            }
        }

        if (!required || isGranted(context)) {
            denied = false
        }

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = stringResource(MR.strings.onboarding_permission_notifications),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(MR.strings.onboarding_permission_notifications_description),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Normal,
            )

            if (denied || (required && !isGranted(context) && hasAskedBefore())) {
                Text(
                    text = stringResource(MR.strings.onboarding_notifications_denied_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { openNotificationSettings(context) },
                ) {
                    Text(stringResource(MR.strings.onboarding_notifications_open_settings))
                }
            }
        }
    }

    override fun onAcceptClick(onResult: (Boolean) -> Unit) {
        val context = stepContext
        // Pre-13, already granted, or already asked once: never nag, just continue.
        if (!required || context == null || isGranted(context) || hasAskedBefore()) {
            markAsked()
            onResult(true)
            return
        }
        val launcher = requestLauncher
        if (launcher == null) {
            onResult(true)
            return
        }
        acceptCallback = onResult
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun isGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            // Pre-13 notifications can still be disabled at the OS level; treat that as "usable".
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    private fun openNotificationSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData("package:${context.packageName}".toUri())
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            // Some OEMs ship a settings activity without this action; fall back to app details.
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:${context.packageName}")),
                )
            }
        }
    }
}
