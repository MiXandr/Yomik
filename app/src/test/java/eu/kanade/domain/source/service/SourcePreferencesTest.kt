package eu.kanade.domain.source.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

class SourcePreferencesTest {

    private fun pref(value: Boolean? = null) = InMemoryPreference(
        SourcePreferences.SHOW_SERVER_MANGA_IN_NAVIGATION_KEY,
        value,
        false,
    )

    @Test
    fun `fresh install persists server navigation off`() {
        val visible = pref()
        SourcePreferences.migrateNavigationVisibility(visible, previousVersion = 0, currentVersion = 403)

        visible.get() shouldBe false
        visible.isSet() shouldBe true
    }

    @Test
    fun `upgrade without saved value preserves legacy visible default`() {
        val visible = pref()
        SourcePreferences.migrateNavigationVisibility(visible, previousVersion = 402, currentVersion = 403)

        visible.get() shouldBe true
        visible.isSet() shouldBe true
    }

    @Test
    fun `explicitly saved false is never overwritten on upgrade`() {
        val visible = pref(false)
        SourcePreferences.migrateNavigationVisibility(visible, previousVersion = 402, currentVersion = 403)

        visible.get() shouldBe false
        visible.isSet() shouldBe true
    }

    @Test
    fun `explicitly saved true is never overwritten on fresh install or upgrade`() {
        val upgraded = pref(true)
        SourcePreferences.migrateNavigationVisibility(upgraded, previousVersion = 402, currentVersion = 403)
        upgraded.get() shouldBe true

        val restored = pref(true)
        SourcePreferences.migrateNavigationVisibility(restored, previousVersion = 0, currentVersion = 403)
        restored.get() shouldBe true
    }

    @Test
    fun `same version launch does not write the preference`() {
        val visible = pref()
        SourcePreferences.migrateNavigationVisibility(visible, previousVersion = 403, currentVersion = 403)

        visible.get() shouldBe false
        visible.isSet() shouldBe false
    }
}
