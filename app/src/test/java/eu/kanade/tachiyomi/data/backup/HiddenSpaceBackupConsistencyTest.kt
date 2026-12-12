package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.novelToBackup
import io.kotest.matchers.shouldBe
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus

/**
 * P0-2: a hidden comic must survive a backup/restore round trip.
 *
 * ## The defect
 *
 * `BackupNovel` carried `hidden`, `BackupManga` did not. The category creator deliberately drops
 * system categories, so the hidden-space link could not be rebuilt from the category list either.
 * Net effect: **a hidden comic came back on the ordinary shelf** after a restore. That is a privacy
 * regression on the one feature whose entire purpose is "this book must not appear".
 *
 * ## What is pinned here
 *
 * 1. both entity types carry the flag;
 * 2. the flag is actually serialised (not just a Kotlin default), so it round-trips through protobuf;
 * 3. a backup written **before** the field existed still decodes (defaults to "not hidden"), because
 *    inventing hidden state for old backups would hide books the user never hid.
 */
class HiddenSpaceBackupConsistencyTest {

    @Test
    fun `comic backup carries the hidden flag`() {
        val fields = BackupManga::class.java.declaredFields.map { it.name }
        fields.contains("hidden") shouldBe true
    }

    @Test
    fun `novel and comic agree on what the flag means`() {
        // Both must default to false so absent data reads as "visible", never "hidden".
        BackupManga(source = 1, url = "u").hidden shouldBe false
        BackupNovel(title = "t", relativePath = "r", type = "SINGLE_FILE", format = "TXT").hidden shouldBe false
    }

    @Test
    fun `hidden survives a protobuf round trip`() {
        val original = BackupManga(source = 1, url = "https://example.test/comic", title = "hidden comic")
            .also { it.hidden = true }

        val encoded = ProtoBuf.encodeToByteArray(BackupManga.serializer(), original)
        val decoded = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), encoded)

        decoded.hidden shouldBe true
        decoded.url shouldBe original.url
    }

    @Test
    fun `a backup without the field decodes as not hidden`() {
        // Simulates an old backup: encode a payload that simply does not contain the hidden field.
        val visible = BackupManga(source = 1, url = "u", title = "t")
        val encoded = ProtoBuf.encodeToByteArray(BackupManga.serializer(), visible)

        val decoded = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), encoded)
        decoded.hidden shouldBe false
    }

    @Test
    fun `novel to backup mapping forwards the hidden flag`() {
        val novel = Novel(
            id = 1,
            title = "shelf",
            author = null,
            type = NovelType.SINGLE_FILE,
            format = NovelFormat.TXT,
            relativePath = "book.txt",
            coverPath = null,
            fileSize = 0,
            chapterCount = 0,
            dateAdded = 0,
            dateModified = 0,
            lastReadAt = null,
            currentChapterPath = null,
            currentChapterPosition = 0.0,
            readingProgress = 0.0,
            favorite = false,
            readingStatus = ReadingStatus.UNREAD,
            metadataStatus = MetadataStatus.PENDING,
            lastOpenedAt = null,
            completedAt = null,
            totalReadingTime = 0,
            onShelf = true,
            hidden = true,
        )

        novelToBackup(novel).hidden shouldBe true
    }

    @Test
    fun `hidden space ids stay distinct from ordinary category ids`() {
        // The restore re-adds the hidden-space link by id; if either id ever collided with a user
        // category, a restore would silently merge an ordinary category with the hidden shelf.
        (Category.COMIC_HIDDEN_SPACE_ID < Category.SYSTEM_ID_THRESHOLD) shouldBe true
        (Category.NOVEL_HIDDEN_SPACE_ID < Category.SYSTEM_ID_THRESHOLD) shouldBe true
        (Category.COMIC_HIDDEN_SPACE_ID == Category.NOVEL_HIDDEN_SPACE_ID) shouldBe false
    }

    @Test
    fun `proto numbers used by the hidden flag do not collide`() {
        // A collision would silently overwrite another field on the wire.
        val numbers = BackupManga::class.java.declaredFields
            .mapNotNull { field ->
                field.getAnnotation(ProtoNumber::class.java)?.number
            }
        numbers.distinct().size shouldBe numbers.size
    }
}
