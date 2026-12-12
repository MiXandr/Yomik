package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupNovelCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupNovelChapter
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.novelToBackup
import tachiyomi.data.Database
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.novel.repository.NovelRepository
import uy.kohesive.injekt.Injekt
import app.cash.sqldelight.async.coroutines.awaitAsList
import kotlinx.coroutines.flow.first
import uy.kohesive.injekt.api.get

/**
 * P0-3a: includes the novel library in backups.
 *
 * Before this, `data/backup` had **no novel support at all** (grep for "novel" returned nothing), so
 * a reinstall or device change permanently lost the novel shelf, every reading position and all
 * reading time. This creator emits, per novel:
 *
 *  - the novel row itself (title/path/author/progress/status/timestamps/on-shelf flag);
 *  - its category memberships (by name + kind, resolved on restore);
 *  - per-chapter read state, when [BackupOptions.chapters] is enabled.
 *
 * **Book files are not embedded.** A TXT/EPUB can be hundreds of MB; embedding them would make the
 * backup unusable. The backup stores `relativePath`, which is the stable identity the scanner
 * re-links against once the user puts the files back — and restoring a row whose file is missing
 * keeps the row (with its progress) rather than discarding it. This is stated in the restore path
 * so the behaviour is explicit rather than a silent limitation.
 */
class NovelBackupCreator(
    private val database: Database = Injekt.get(),
    private val novelRepository: NovelRepository = Injekt.get(),
    private val categoryRepository: CategoryRepository = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
) {

    /** All novels (shelf and off-shelf) with their categories and per-chapter state. */
    suspend operator fun invoke(options: BackupOptions): List<BackupNovel> {
        val novels = novelRepository.getAllNovels()
        if (novels.isEmpty()) return emptyList()

        // One query for the whole library's memberships instead of N per-book queries.
        val categoryById = getCategories.await().associateBy { it.id }
        val linksByNovel = HashMap<Long, MutableList<BackupNovelCategoryLink>>()
        runCatching {
            val pairs = database.novels_categoriesQueries
                .getAllNovelCategoryPairs { novelId, categoryId ->
                    novelId to categoryId
                }
                .awaitAsList()
            pairs.forEach { (novelId, categoryId) ->
                val category = categoryById[categoryId] ?: return@forEach
                linksByNovel.getOrPut(novelId) { mutableListOf() } +=
                    BackupNovelCategoryLink(name = category.name, kind = category.kind.value)
            }
        }

        return novels.map { novel ->
            val chapters = if (options.chapters) {
                runCatching {
                    novelRepository.getChaptersAsFlow(novel.id).first().map { ch ->
                        BackupNovelChapter(
                            relativePath = ch.relativePath,
                            title = ch.title,
                            read = ch.read,
                            position = ch.position,
                        )
                    }
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            novelToBackup(
                novel = novel,
                categories = linksByNovel[novel.id].orEmpty(),
                chapters = chapters,
            )
        }
    }

    /**
     * Reading sessions for the statistics screen.
     *
     * Exported for every module (comic and novel); the restorer maps ids back.
     */
    suspend fun readingSessions(): List<BackupReadingSession> = runCatching {
        database.reading_sessionsQueries
            .getAllSessions { module, entryId, chapterId, startedAt, endedAt, durationMs, day, completed ->
                BackupReadingSession(
                    module = module,
                    entryId = entryId,
                    chapterId = chapterId,
                    startedAt = startedAt,
                    endedAt = endedAt,
                    durationMs = durationMs,
                    day = day,
                    chaptersCompleted = completed.toInt(),
                )
            }
            .awaitAsList()
    }.getOrDefault(emptyList())
}
