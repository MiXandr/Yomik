package eu.kanade.tachiyomi

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-level contracts for the product-consistency fixes. These complement the JVM behavior
 * tests; they do not replace an on-device UI pass.
 */
class ProductIntegrityContractTest {

    private fun source(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("Cannot find $rel")
    }

    @Test
    fun `data and storage exposes both manual backup actions through SAF`() {
        val data = source(
            "app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt",
        )
        data shouldContain "getBackupGroup()"
        data shouldContain "CreateBackupScreen"
        data shouldContain "RestoreBackupScreen"
        data shouldContain "ActivityResultContracts.OpenDocument()"
        data shouldContain "takePersistableUriPermission"
        val creator = source(
            "app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt",
        )
        creator shouldContain "if (isAutoBackup) file?.delete()"
    }

    @Test
    fun `donation request and Mihon-linked payment targets are gone`() {
        val main = source("app/src/main/java/eu/kanade/tachiyomi/ui/main/MainActivity.kt")
        main shouldNotContain "SupportUsScreen"
        main shouldNotContain "ShowDonationCampaign"
        main shouldNotContain "donationCampaign"
        val constants = source("core/common/src/main/kotlin/tachiyomi/core/common/Constants.kt")
        constants shouldNotContain "URL_DONATE"
        constants shouldNotContain "patreon.com/mihon"
        constants shouldNotContain "opencollective.com/mihon"
        constants shouldNotContain "discord.gg/mihon"
    }

    @Test
    fun `settings home and detail screens use the app theme instead of a private dark palette`() {
        val home = source(
            "app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsMainScreen.kt",
        )
        val cards = source(
            "app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsCardUi.kt",
        )
        listOf(home, cards).forEach {
            it shouldContain "MaterialTheme.colorScheme"
            it shouldNotContain "SettingsPalette"
            it shouldNotContain "SettingsDetailColorScheme"
            it shouldNotContain "Color(0xFF"
        }
        cards shouldNotContain "darkColorScheme"
    }

    @Test
    fun `hidden shelf says what it does not protect`() {
        val base = source("i18n/src/commonMain/moko-resources/base/strings.xml")
        val zh = source("i18n/src/commonMain/moko-resources/zh-rCN/strings.xml")
        base shouldContain "<string name=\"hidden_space\">Hidden shelf</string>"
        zh shouldContain "<string name=\"hidden_space\">隐藏书架</string>"
        base shouldContain "Files are not encrypted or moved"
        base shouldContain "no password"
        base shouldContain "Backups can still include hidden items"
    }

    @Test
    fun `remote progress naming and explanation describe a one-way upload`() {
        val loader = source(
            "app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/RemotePageLoader.kt",
        )
        loader shouldContain "uploadProgress"
        loader shouldNotContain "syncProgress"
        val serverSettings = source(
            "app/src/main/java/eu/kanade/tachiyomi/ui/remotemanga/RemoteServerSettingsScreen.kt",
        )
        serverSettings shouldContain "remote_progress_upload_note"
        val api = source(
            "app/src/main/java/eu/kanade/tachiyomi/data/remotemanga/YacReaderApi.kt",
        )
        api shouldContain "does not read or return server progress"
    }

    @Test
    fun `underline is decorative while highlights notes and bookmarks are persistent`() {
        val base = source("i18n/src/commonMain/moko-resources/base/strings.xml")
        val zh = source("i18n/src/commonMain/moko-resources/zh-rCN/strings.xml")
        base shouldContain "<string name=\"novel_underline_style\">Decorative underline</string>"
        zh shouldContain "<string name=\"novel_underline_style\">装饰性下划线</string>"
        val readme = source("README.md")
        readme shouldNotContain "does not save highlights"
        readme shouldContain "highlights"
        val build = source("app/build.gradle.kts")
        build shouldNotContain "libs.jpinyin"
        build shouldNotContain "libs.pinyin4j"
    }

    @Test
    fun `FOSS identity and migration are documented without merging application IDs`() {
        val build = source("app/build.gradle.kts")
        build shouldContain "applicationIdSuffix = \".foss\""
        build shouldContain "versionNameSuffix = \"-foss\""
        val readme = source("README.md")
        readme shouldContain "app.yomik.foss"
        readme shouldContain "Move from the main build to FOSS"
        readme shouldContain "cannot replace it"
        val help = source("meta/HELP.md")
        help shouldNotContain "More →"
        help shouldNotContain "Tracking"
        help shouldNotContain "Upcoming"
    }
}
