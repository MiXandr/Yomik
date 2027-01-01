package eu.kanade.tachiyomi.data.local

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LocalImportRulesTest {

    @Test
    fun `novel formats are txt and epub case-insensitively`() {
        LocalImportRules.isSupportedDocumentName("book.TXT", novel = true) shouldBe true
        LocalImportRules.isSupportedDocumentName("book.EpUb", novel = true) shouldBe true
        LocalImportRules.isSupportedDocumentName("book.cbz", novel = true) shouldBe false
        LocalImportRules.isSupportedDocumentName("book.mobi", novel = true) shouldBe false
        LocalImportRules.isSupportedDocumentName("noext", novel = true) shouldBe false
    }

    @Test
    fun `comic archive extensions match supported formats and exclude loose images`() {
        listOf("zip", "cbz", "rar", "cbr", "7z", "cb7", "tar", "cbt").forEach { ext ->
            LocalImportRules.isSupportedDocumentName("comic.$ext", novel = false) shouldBe true
            LocalImportRules.isSupportedDocumentName("comic.${ext.uppercase()}", novel = false) shouldBe true
        }
        LocalImportRules.isSupportedDocumentName("page001.jpg", novel = false) shouldBe false
        LocalImportRules.isSupportedDocumentName("book.epub", novel = false) shouldBe false
    }

    @Test
    fun `malicious or provider-staging names are rejected`() {
        LocalImportRules.sanitizeName("normal 小说.txt") shouldBe "normal 小说.txt"
        LocalImportRules.sanitizeName("  padded.cbz  ") shouldBe "padded.cbz"
        LocalImportRules.sanitizeName("../evil.txt") shouldBe null
        LocalImportRules.sanitizeName("a/b.txt") shouldBe null
        LocalImportRules.sanitizeName("a\\b.txt") shouldBe null
        LocalImportRules.sanitizeName(".") shouldBe null
        LocalImportRules.sanitizeName("..") shouldBe null
        LocalImportRules.sanitizeName(".yomik-import-123.part") shouldBe null
        LocalImportRules.sanitizeName("") shouldBe null
        LocalImportRules.sanitizeName("bad\nname.txt") shouldBe null
        LocalImportRules.sanitizeName("a".repeat(181) + ".txt") shouldBe null
    }

    @Test
    fun `folder content detection includes images and archives but not plain text`() {
        LocalImportRules.isSupportedFolderFileName("001.jpg") shouldBe true
        LocalImportRules.isSupportedFolderFileName("part.cbz") shouldBe true
        LocalImportRules.isSupportedFolderFileName("readme.txt") shouldBe false
        LocalImportRules.isSupportedFolderFileName(null) shouldBe false
    }
}
