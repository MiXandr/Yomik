package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.util.fastMap
import androidx.compose.runtime.collectAsState as flowCollectAsState
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import kotlinx.coroutines.launch
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.ResetCategoryFlags
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MARK_DUPLICATE_CHAPTER_READ_EXISTING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MARK_DUPLICATE_CHAPTER_READ_NEW
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsLibraryScreen : SearchableSettings {

    @Composable
    @ReadOnlyComposable
    override fun getTitleRes() = MR.strings.pref_category_library

    private enum class LibraryDialog {
        DEFAULT_CATEGORY,
        SWIPE_START,
        SWIPE_END,
        DUPLICATE_READ,
    }

    /**
     * 0.0.4-4: local-library settings now use the same dark neutral rounded-card layout as the
     * settings home. Every existing category/behaviour setting and its preference key is kept;
     * only the presentation changes (the old grouped PreferenceScaffold is still used by other
     * categories and remains the source of the live search index via [getPreferences]).
     */
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.current
        val getCategories = remember { Injekt.get<GetCategories>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val scope = rememberCoroutineScope()
        val allCategories by getCategories.subscribe().flowCollectAsState(initial = emptyList())

        val defaultCategory by libraryPreferences.defaultCategory.collectAsState()
        val categorizedDisplaySettings by libraryPreferences.categorizedDisplaySettings.collectAsState()
        val swipeStart by libraryPreferences.swipeToStartAction.collectAsState()
        val swipeEnd by libraryPreferences.swipeToEndAction.collectAsState()
        val duplicateRead by libraryPreferences.markDuplicateReadChapterAsRead.collectAsState()
        val hideMissingChapters by libraryPreferences.hideMissingChapters.collectAsState()
        val sameNameBookSwitch by libraryPreferences.sameNameBookSwitch.collectAsState()

        var dialog by remember { mutableStateOf<LibraryDialog?>(null) }

        val userCategoriesCount = allCategories.count { !it.isSystemCategory }
        val defaultIds = listOf(libraryPreferences.defaultCategory.defaultValue()) +
            allCategories.fastMap { it.id.toInt() }
        val defaultLabels = listOf(stringResource(MR.strings.default_category_summary)) +
            allCategories.fastMap { it.visualName }
        val defaultSelected = defaultIds.indexOf(defaultCategory).coerceAtLeast(0)

        val swipeActions = LibraryPreferences.ChapterSwipeAction.entries
        val swipeLabels = swipeActions.map {
            when (it) {
                LibraryPreferences.ChapterSwipeAction.Disabled -> stringResource(MR.strings.disabled)
                LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> stringResource(MR.strings.action_bookmark)
                LibraryPreferences.ChapterSwipeAction.ToggleRead -> stringResource(MR.strings.action_mark_as_read)
            }
        }

        val duplicateOptions = listOf(
            MARK_DUPLICATE_CHAPTER_READ_EXISTING,
            MARK_DUPLICATE_CHAPTER_READ_NEW,
        )
        val duplicateLabels = duplicateOptions.map {
            when (it) {
                MARK_DUPLICATE_CHAPTER_READ_EXISTING ->
                    stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_existing)
                else -> stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_new)
            }
        }
        val duplicateSummary = duplicateOptions.indices
            .filter { duplicateOptions[it] in duplicateRead }
            .joinToString(" · ") { duplicateLabels[it] }
            .ifEmpty { stringResource(MR.strings.none) }

        SettingsDetailScaffold(
            title = stringResource(MR.strings.pref_category_library),
            onBack = { backPress?.invoke() ?: navigator.pop() },
        ) {
            item {
                SettingsGroupCard(title = stringResource(MR.strings.categories)) {
                    SettingsActionRow(
                        title = stringResource(MR.strings.action_edit_categories),
                        subtitle = pluralStringResource(
                            MR.plurals.num_categories,
                            count = userCategoriesCount,
                            userCategoriesCount,
                        ),
                        onClick = { navigator.push(CategoryScreen()) },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        title = stringResource(MR.strings.default_category),
                        subtitle = defaultLabels.getOrNull(defaultSelected),
                        onClick = { dialog = LibraryDialog.DEFAULT_CATEGORY },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.categorized_display_settings),
                        checked = categorizedDisplaySettings,
                        onCheckedChange = { value ->
                            libraryPreferences.categorizedDisplaySettings.set(value)
                            if (!value) {
                                scope.launch { Injekt.get<ResetCategoryFlags>().await() }
                            }
                        },
                    )
                }
            }
            item {
                SettingsGroupCard(title = stringResource(MR.strings.pref_behavior)) {
                    SettingsActionRow(
                        title = stringResource(MR.strings.pref_chapter_swipe_start),
                        subtitle = swipeLabels[swipeActions.indexOf(swipeStart).coerceAtLeast(0)],
                        onClick = { dialog = LibraryDialog.SWIPE_START },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        title = stringResource(MR.strings.pref_chapter_swipe_end),
                        subtitle = swipeLabels[swipeActions.indexOf(swipeEnd).coerceAtLeast(0)],
                        onClick = { dialog = LibraryDialog.SWIPE_END },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        title = stringResource(MR.strings.pref_mark_duplicate_read_chapter_read),
                        subtitle = duplicateSummary,
                        onClick = { dialog = LibraryDialog.DUPLICATE_READ },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.pref_hide_missing_chapter_indicators),
                        checked = hideMissingChapters,
                        onCheckedChange = { libraryPreferences.hideMissingChapters.set(it) },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = stringResource(MR.strings.pref_same_name_book_switch),
                        checked = sameNameBookSwitch,
                        onCheckedChange = { libraryPreferences.sameNameBookSwitch.set(it) },
                    )
                }
            }
        }

        when (dialog) {
            LibraryDialog.DEFAULT_CATEGORY -> SettingsChoiceDialog(
                title = stringResource(MR.strings.default_category),
                options = defaultLabels,
                selectedIndex = defaultSelected,
                onSelect = { index ->
                    libraryPreferences.defaultCategory.set(defaultIds[index])
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
            LibraryDialog.SWIPE_START -> SettingsChoiceDialog(
                title = stringResource(MR.strings.pref_chapter_swipe_start),
                options = swipeLabels,
                selectedIndex = swipeActions.indexOf(swipeStart).coerceAtLeast(0),
                onSelect = { index ->
                    libraryPreferences.swipeToStartAction.set(swipeActions[index])
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
            LibraryDialog.SWIPE_END -> SettingsChoiceDialog(
                title = stringResource(MR.strings.pref_chapter_swipe_end),
                options = swipeLabels,
                selectedIndex = swipeActions.indexOf(swipeEnd).coerceAtLeast(0),
                onSelect = { index ->
                    libraryPreferences.swipeToEndAction.set(swipeActions[index])
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
            LibraryDialog.DUPLICATE_READ -> SettingsMultiChoiceDialog(
                title = stringResource(MR.strings.pref_mark_duplicate_read_chapter_read),
                options = duplicateOptions.mapIndexed { index, value ->
                    duplicateLabels[index] to (value in duplicateRead)
                },
                onToggle = { index, checked ->
                    val next = duplicateRead.toMutableSet()
                    val value = duplicateOptions[index]
                    if (checked) next.add(value) else next.remove(value)
                    libraryPreferences.markDuplicateReadChapterAsRead.set(next)
                },
                onDismiss = { dialog = null },
            )
            null -> Unit
        }
    }

    /**
     * Kept as the live search index for the settings search screen. The visual UI above is the
     * new card layout; both read/write the exact same preferences and category/behaviour groups.
     */
    @Composable
    override fun getPreferences(): List<Preference> {
        val getCategories = remember { Injekt.get<GetCategories>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val allCategories by getCategories.subscribe().flowCollectAsState(initial = emptyList())

        return listOf(
            getCategoriesGroup(LocalNavigator.currentOrThrow, allCategories, libraryPreferences),
            getBehaviorGroup(libraryPreferences),
        )
    }

    @Composable
    private fun getCategoriesGroup(
        navigator: Navigator,
        allCategories: List<Category>,
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val scope = rememberCoroutineScope()
        val userCategoriesCount = allCategories.filterNot(Category::isSystemCategory).size

        // For default category
        val ids = listOf(libraryPreferences.defaultCategory.defaultValue()) +
            allCategories.fastMap { it.id.toInt() }
        val labels = listOf(stringResource(MR.strings.default_category_summary)) +
            allCategories.fastMap { it.visualName }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.categories),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.action_edit_categories),
                    subtitle = pluralStringResource(
                        MR.plurals.num_categories,
                        count = userCategoriesCount,
                        userCategoriesCount,
                    ),
                    onClick = { navigator.push(CategoryScreen()) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.defaultCategory,
                    entries = ids.zip(labels).toMap(),
                    title = stringResource(MR.strings.default_category),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.categorizedDisplaySettings,
                    title = stringResource(MR.strings.categorized_display_settings),
                    onValueChanged = {
                        if (!it) {
                            scope.launch {
                                Injekt.get<ResetCategoryFlags>().await()
                            }
                        }
                        true
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getBehaviorGroup(
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_behavior),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.swipeToStartAction,
                    entries = mapOf(
                        LibraryPreferences.ChapterSwipeAction.Disabled to
                            stringResource(MR.strings.disabled),
                        LibraryPreferences.ChapterSwipeAction.ToggleBookmark to
                            stringResource(MR.strings.action_bookmark),
                        LibraryPreferences.ChapterSwipeAction.ToggleRead to
                            stringResource(MR.strings.action_mark_as_read),
                    ),
                    title = stringResource(MR.strings.pref_chapter_swipe_start),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.swipeToEndAction,
                    entries = mapOf(
                        LibraryPreferences.ChapterSwipeAction.Disabled to
                            stringResource(MR.strings.disabled),
                        LibraryPreferences.ChapterSwipeAction.ToggleBookmark to
                            stringResource(MR.strings.action_bookmark),
                        LibraryPreferences.ChapterSwipeAction.ToggleRead to
                            stringResource(MR.strings.action_mark_as_read),
                    ),
                    title = stringResource(MR.strings.pref_chapter_swipe_end),
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = libraryPreferences.markDuplicateReadChapterAsRead,
                    entries = mapOf(
                        MARK_DUPLICATE_CHAPTER_READ_EXISTING to
                            stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_existing),
                        MARK_DUPLICATE_CHAPTER_READ_NEW to
                            stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_new),
                    ),
                    title = stringResource(MR.strings.pref_mark_duplicate_read_chapter_read),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.hideMissingChapters,
                    title = stringResource(MR.strings.pref_hide_missing_chapter_indicators),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.sameNameBookSwitch,
                    title = stringResource(MR.strings.pref_same_name_book_switch),
                ),
            ),
        )
    }
}
