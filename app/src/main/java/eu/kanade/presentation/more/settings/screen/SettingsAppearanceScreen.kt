package eu.kanade.presentation.more.settings.screen

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.TabletUiMode
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.AppThemeModePreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppThemePreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toLocalDateTime
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Clock

object SettingsAppearanceScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_appearance

    /**
     * 0.0.4-4: the appearance category uses the same dark neutral card language as the settings
     * home instead of the legacy grouped PreferenceScaffold. All valid appearance settings are
     * kept; only the App language entry is gone (the app follows the system language).
     */
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.current
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val context = LocalContext.current

        val themeMode by uiPreferences.themeMode.collectAsState()
        val appTheme by uiPreferences.appTheme.collectAsState()
        val amoled by uiPreferences.themeDarkAmoled.collectAsState()
        val tabletUiMode by uiPreferences.tabletUiMode.collectAsState()
        val dateFormat by uiPreferences.dateFormat.collectAsState()
        val relativeTime by uiPreferences.relativeTime.collectAsState()
        val imagesInDescription by uiPreferences.imagesInDescription.collectAsState()

        var showTabletDialog by remember { mutableStateOf(false) }
        var showDateFormatDialog by remember { mutableStateOf(false) }

        val now = remember {
            Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).toJavaLocalDateTime()
        }
        val formattedNow = remember(dateFormat) {
            UiPreferences.dateFormat(dateFormat).format(now)
        }
        val tabletOptions = TabletUiMode.entries.map { stringResource(it.titleRes) }
        val dateOptions = DateFormats.map { format ->
            "${format.ifEmpty { stringResource(MR.strings.label_default) }} (${
                UiPreferences.dateFormat(format).format(now)
            })"
        }

        SettingsDetailScaffold(
            title = stringResource(MR.strings.pref_category_appearance),
            onBack = { backPress?.invoke() ?: navigator.pop() },
        ) {
            item {
                SettingsGroupCard(title = stringResource(MR.strings.pref_category_theme)) {
                    AppThemeModePreferenceWidget(
                        value = themeMode,
                        onItemClick = {
                            uiPreferences.themeMode.set(it)
                            setAppCompatDelegateThemeMode(it)
                        },
                    )
                    AppThemePreferenceWidget(
                        value = appTheme,
                        amoled = amoled,
                        onItemClick = { uiPreferences.appTheme.set(it) },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.pref_dark_theme_pure_black),
                        checked = amoled,
                        enabled = themeMode != ThemeMode.LIGHT,
                        onCheckedChange = { value ->
                            uiPreferences.themeDarkAmoled.set(value)
                            (context as? Activity)?.let { ActivityCompat.recreate(it) }
                        },
                    )
                }
            }
            item {
                SettingsGroupCard(title = stringResource(MR.strings.pref_category_display)) {
                    SettingsActionRow(
                        title = stringResource(MR.strings.pref_tablet_ui_mode),
                        subtitle = stringResource(tabletUiMode.titleRes),
                        onClick = { showTabletDialog = true },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        title = stringResource(MR.strings.pref_date_format),
                        subtitle = "${dateFormat.ifEmpty { stringResource(MR.strings.label_default) }} ($formattedNow)",
                        onClick = { showDateFormatDialog = true },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.pref_relative_format),
                        checked = relativeTime,
                        onCheckedChange = { uiPreferences.relativeTime.set(it) },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.pref_display_images_description),
                        checked = imagesInDescription,
                        onCheckedChange = { uiPreferences.imagesInDescription.set(it) },
                    )
                }
            }
        }

        if (showTabletDialog) {
            SettingsChoiceDialog(
                title = stringResource(MR.strings.pref_tablet_ui_mode),
                options = tabletOptions,
                selectedIndex = TabletUiMode.entries.indexOf(tabletUiMode),
                onSelect = { index ->
                    uiPreferences.tabletUiMode.set(TabletUiMode.entries[index])
                    showTabletDialog = false
                    context.toast(MR.strings.requires_app_restart)
                },
                onDismiss = { showTabletDialog = false },
            )
        }
        if (showDateFormatDialog) {
            SettingsChoiceDialog(
                title = stringResource(MR.strings.pref_date_format),
                options = dateOptions,
                selectedIndex = DateFormats.indexOf(dateFormat).coerceAtLeast(0),
                onSelect = { index ->
                    uiPreferences.dateFormat.set(DateFormats[index])
                    showDateFormatDialog = false
                },
                onDismiss = { showDateFormatDialog = false },
            )
        }
    }

    /**
     * Kept as the live search index for the settings search screen. The visual UI above is the
     * new card layout; both read/write the exact same preferences. The App language row is
     * intentionally absent from both.
     */
    @Composable
    override fun getPreferences(): List<Preference> {
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        return listOf(
            getThemeGroup(uiPreferences = uiPreferences),
            getDisplayGroup(uiPreferences = uiPreferences),
        )
    }

    @Composable
    private fun getThemeGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val themeModePref = uiPreferences.themeMode
        val themeMode by themeModePref.collectAsState()

        val appThemePref = uiPreferences.appTheme
        val appTheme by appThemePref.collectAsState()

        val amoledPref = uiPreferences.themeDarkAmoled
        val amoled by amoledPref.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_theme),
            preferenceItems = listOf(
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(MR.strings.pref_app_theme),
                ) {
                    Column {
                        AppThemeModePreferenceWidget(
                            value = themeMode,
                            onItemClick = {
                                themeModePref.set(it)
                                setAppCompatDelegateThemeMode(it)
                            },
                        )

                        AppThemePreferenceWidget(
                            value = appTheme,
                            amoled = amoled,
                            onItemClick = { appThemePref.set(it) },
                        )
                    }
                },
                Preference.PreferenceItem.SwitchPreference(
                    preference = amoledPref,
                    title = stringResource(MR.strings.pref_dark_theme_pure_black),
                    enabled = themeMode != ThemeMode.LIGHT,
                    onValueChanged = {
                        (context as? Activity)?.let { ActivityCompat.recreate(it) }
                        true
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val now = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).toJavaLocalDateTime() }

        val dateFormat by uiPreferences.dateFormat.collectAsState()
        val formattedNow = remember(dateFormat) {
            UiPreferences.dateFormat(dateFormat).format(now)
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.tabletUiMode,
                    entries = TabletUiMode.entries
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.pref_tablet_ui_mode),
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.dateFormat,
                    entries = DateFormats
                        .associateWith {
                            val formattedDate = UiPreferences.dateFormat(it).format(now)
                            "${it.ifEmpty { stringResource(MR.strings.label_default) }} ($formattedDate)"
                        },
                    title = stringResource(MR.strings.pref_date_format),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.relativeTime,
                    title = stringResource(MR.strings.pref_relative_format),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.imagesInDescription,
                    title = stringResource(MR.strings.pref_display_images_description),
                ),
            ),
        )
    }
}

private val DateFormats = listOf(
    "", // Default
    "MM/dd/yy",
    "dd/MM/yy",
    "yyyy-MM-dd",
    "dd MMM yyyy",
    "MMM dd, yyyy",
)
