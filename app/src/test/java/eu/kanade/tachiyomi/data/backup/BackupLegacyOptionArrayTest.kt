package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Queued backup work items can survive an app upgrade as a raw boolean array. Older arrays still
 * have slots for the retired tracking / extension-store switches; those slots must be skipped,
 * never re-interpreted as a live option.
 */
class BackupLegacyOptionArrayTest {

    @Test
    fun `current backup options serialize to eight live slots`() {
        val options = BackupOptions(
            libraryEntries = true,
            categories = false,
            chapters = true,
            history = true,
            readEntries = false,
            appSettings = true,
            sourceSettings = true,
            privateSettings = false,
        )

        assertArrayEquals(
            booleanArrayOf(true, false, true, true, false, true, true, false),
            options.asBooleanArray(),
        )
    }

    @Test
    fun `legacy ten slot backup array keeps its settings after removed features`() {
        val old = booleanArrayOf(
            true, // library
            false, // categories
            true, // chapters
            false, // tracking (retired)
            true, // history
            false, // non-library read entries
            true, // app settings
            false, // extension store (retired)
            true, // source settings
            false, // private settings
        )

        val restored = BackupOptions.fromBooleanArray(old)

        assertTrue(restored.libraryEntries)
        assertFalse(restored.categories)
        assertTrue(restored.chapters)
        assertTrue(restored.history)
        assertFalse(restored.readEntries)
        assertTrue(restored.appSettings)
        assertTrue(restored.sourceSettings)
        assertFalse(restored.privateSettings)
    }

    @Test
    fun `legacy nine slot array still reads source and private settings at old positions`() {
        val old = booleanArrayOf(true, false, true, false, true, false, true, true, false)

        val restored = BackupOptions.fromBooleanArray(old)

        assertTrue(restored.history)
        assertFalse(restored.readEntries)
        assertTrue(restored.appSettings)
        assertTrue(restored.sourceSettings)
        assertFalse(restored.privateSettings)
    }

    @Test
    fun `restore option reader ignores legacy extension store slot`() {
        val old = booleanArrayOf(true, false, true, false, true)
        val restored = RestoreOptions.fromBooleanArray(old)

        assertTrue(restored.libraryEntries)
        assertFalse(restored.categories)
        assertTrue(restored.appSettings)
        assertTrue(restored.sourceSettings)
    }

    @Test
    fun `current four slot restore options stay readable`() {
        val restored = RestoreOptions.fromBooleanArray(booleanArrayOf(true, false, true, false))

        assertTrue(restored.libraryEntries)
        assertFalse(restored.categories)
        assertTrue(restored.appSettings)
        assertFalse(restored.sourceSettings)
    }
}
