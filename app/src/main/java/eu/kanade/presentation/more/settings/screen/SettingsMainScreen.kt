package eu.kanade.presentation.more.settings.screen

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.remotemanga.RemoteServerSettingsScreen
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

/**
 * Settings home, restyled with a deep neutral palette and independent rounded cards.
 *
 * Only the settings navigation surface changes here: every destination still pushes the same
 * pre-existing Voyager screen, preserving all settings and their persistence. 0.0.4-4 removes
 * the broad section labels (Appearance & reading / Content & data / System & about) so the home
 * directly lists concrete categories; there is no extra grouping level to scroll past.
 */
object SettingsMainScreen : Screen() {

    @Composable
    override fun Content() {
        Content(twoPane = false)
    }

    @Composable
    fun Content(twoPane: Boolean) {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.currentOrThrow
        val context = LocalContext.current
        val view = LocalView.current
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val layoutDirection = LocalLayoutDirection.current

        // The settings shell is deliberately dark regardless of the app theme so its card
        // hierarchy stays consistent with the reference visual language. Navigation-bar icons
        // are switched to light for the duration of this screen and restored on exit.
        DisposableEffect(view) {
            val activity = context as? Activity
            val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
            val oldStatus = controller?.isAppearanceLightStatusBars
            val oldNav = controller?.isAppearanceLightNavigationBars
            controller?.isAppearanceLightStatusBars = false
            controller?.isAppearanceLightNavigationBars = false
            onDispose {
                if (oldStatus != null) controller.isAppearanceLightStatusBars = oldStatus
                if (oldNav != null) controller.isAppearanceLightNavigationBars = oldNav
            }
        }

        val currentScreen = navigator.items.firstOrNull()
        val selectedItemIndex = if (twoPane && currentScreen != null) {
            items.indexOfFirst { it.screen::class == currentScreen::class }
        } else {
            -1
        }
        LaunchedEffect(twoPane, selectedItemIndex) {
            if (twoPane && selectedItemIndex >= 0) {
                listState.animateScrollToItem(selectedItemIndex)
            }
        }

        val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomNavClearance = maxOf(LocalBottomNavContentPadding.current, navBarInset)
        val showBackToTop by remember {
            derivedStateOf { listState.firstVisibleItemIndex > 1 }
        }

        Scaffold(
            containerColor = SettingsPalette.Background,
            contentColor = SettingsPalette.Text,
            contentWindowInsets = WindowInsets(0),
            topBar = {
                SettingsTopBar(
                    title = stringResource(MR.strings.label_settings),
                    navigateUp = backPress::invoke,
                    onSearch = { navigator.navigate(SettingsSearchScreen(), twoPane) },
                )
            },
        ) { contentPadding ->
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection) + 16.dp,
                        end = contentPadding.calculateEndPadding(layoutDirection) + 16.dp,
                        top = contentPadding.calculateTopPadding() + 6.dp,
                        // Room for the scroll-to-top button and any floating bottom navigation.
                        bottom = bottomNavClearance + 96.dp,
                    ),
                ) {
                    items.forEachIndexed { index, item ->
                        item(key = "settings-${item.screen.hashCode()}", contentType = "card") {
                            SettingsLinkCard(
                                title = stringResource(item.titleRes),
                                description = item.formatSubtitle(),
                                icon = item.icon,
                                selected = index == selectedItemIndex,
                                onClick = { navigator.navigate(item.screen, twoPane) },
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showBackToTop,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(
                            end = 20.dp,
                            bottom = bottomNavClearance + 16.dp,
                        ),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            // animateScrollToItem is safe while the list is idle or still settling;
                            // it cancels the previous scroll and lands cleanly at the intro.
                            scope.launch { listState.animateScrollToItem(0) }
                        },
                        containerColor = SettingsPalette.IconContainer,
                        contentColor = SettingsPalette.Text,
                        shape = RoundedCornerShape(16.dp),
                        elevation = FloatingActionButtonDefaults.elevation(
                            defaultElevation = 4.dp,
                            pressedElevation = 2.dp,
                            focusedElevation = 4.dp,
                            hoveredElevation = 4.dp,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowUp,
                            contentDescription = stringResource(MR.strings.action_back_to_top),
                        )
                    }
                }
            }
        }
    }

    private fun Navigator.navigate(screen: VoyagerScreen, twoPane: Boolean) {
        if (twoPane) replaceAll(screen) else push(screen)
    }

    private data class HomeItem(
        val titleRes: StringResource,
        val subtitleRes: StringResource? = null,
        val formatSubtitle: @Composable () -> String? = { subtitleRes?.let { stringResource(it) } },
        val icon: ImageVector,
        val screen: VoyagerScreen,
    )

    /**
     * All existing Yomik settings destinations, directly listed as concrete categories.
     * No server-only or upstream feature was added merely to mirror the visual reference.
     */
    private val items = listOf(
        HomeItem(
            titleRes = MR.strings.pref_category_appearance,
            subtitleRes = MR.strings.pref_appearance_summary,
            icon = Icons.Outlined.Palette,
            screen = SettingsAppearanceScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_library,
            subtitleRes = MR.strings.pref_library_summary,
            icon = Icons.Outlined.CollectionsBookmark,
            screen = SettingsLibraryScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_reader,
            subtitleRes = MR.strings.pref_reader_summary,
            icon = Icons.AutoMirrored.Outlined.ChromeReaderMode,
            screen = SettingsReaderScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_novel_reader,
            subtitleRes = MR.strings.pref_novel_reader_summary,
            icon = Icons.Outlined.AutoStories,
            screen = SettingsNovelReaderScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_remote_server,
            subtitleRes = MR.strings.pref_remote_server_summary,
            icon = Icons.Outlined.Computer,
            screen = RemoteServerSettingsScreen,
        ),
        HomeItem(
            titleRes = MR.strings.label_data_storage,
            subtitleRes = MR.strings.pref_backup_summary,
            icon = Icons.Outlined.Storage,
            screen = SettingsDataScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_security,
            subtitleRes = MR.strings.pref_security_summary,
            icon = Icons.Outlined.Security,
            screen = SettingsSecurityScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_advanced,
            subtitleRes = MR.strings.pref_advanced_summary,
            icon = Icons.Outlined.Code,
            screen = SettingsAdvancedScreen,
        ),
        HomeItem(
            titleRes = MR.strings.pref_category_about,
            formatSubtitle = {
                "${stringResource(MR.strings.app_name)} ${AboutScreen.getVersionName(withBuildDate = false)}"
            },
            icon = Icons.Outlined.Info,
            screen = AboutScreen,
        ),
    )
}

@Composable
private fun SettingsTopBar(
    title: String,
    navigateUp: () -> Unit,
    onSearch: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SettingsPalette.Background)
            .statusBarsPadding()
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = navigateUp) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(MR.strings.action_back),
                tint = SettingsPalette.Text,
            )
        }
        Text(
            text = title,
            color = SettingsPalette.Text,
            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onSearch) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = stringResource(MR.strings.action_search),
                tint = SettingsPalette.Text,
            )
        }
    }
}

@Composable
private fun SettingsLinkCard(
    title: String,
    description: String?,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) SettingsPalette.CardSelected else SettingsPalette.Card)
            .border(1.dp, if (selected) SettingsPalette.CardSelectedBorder else SettingsPalette.CardBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SettingsPalette.IconContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SettingsPalette.Icon,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp, end = 8.dp),
        ) {
            Text(
                text = title,
                color = SettingsPalette.Text,
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = description,
                    color = SettingsPalette.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = SettingsPalette.Arrow,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** Neutral, non-blue/non-purple tokens for the settings-only dark surface. */
internal object SettingsPalette {
    val Background = Color(0xFF0C0C0C)
    val Card = Color(0xFF191919)
    val CardSelected = Color(0xFF222222)
    val CardBorder = Color(0xFF292929)
    val CardSelectedBorder = Color(0xFF4A4A48)
    val IconContainer = Color(0xFF262626)
    val Icon = Color(0xFFE4E4E0)
    val Text = Color(0xFFF1F1EE)
    val Muted = Color(0xFF989894)
    val Arrow = Color(0xFF777773)
}
