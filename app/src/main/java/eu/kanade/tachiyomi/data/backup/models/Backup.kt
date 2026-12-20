package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class Backup(
    @ProtoNumber(1) val backupManga: List<BackupManga>,
    @ProtoNumber(2) var backupCategories: List<BackupCategory> = emptyList(),
    // @ProtoNumber(100) var backupBrokenSources, legacy source model with non-compliant proto number,
    @ProtoNumber(101) var backupSources: List<BackupSource> = emptyList(),
    @ProtoNumber(104) var backupPreferences: List<BackupPreference> = emptyList(),
    @ProtoNumber(105) var backupSourcePreferences: List<BackupSourcePreferences> = emptyList(),
    // Proto field 106 was retired together with extension repositories. Unknown fields in old
    // backups are ignored; new backups never write it.
    /**
     * P0-3a: the novel stack. Previously absent from the format entirely, so a reinstall lost the
     * novel shelf, every reading position and all reading time.
     *
     * New proto numbers are ignored by older builds (`ignoreUnknownKeys`), so new backups stay
     * readable by them; older backups simply deserialize these as empty lists.
     */
    @ProtoNumber(107) var backupNovels: List<BackupNovel> = emptyList(),
    @ProtoNumber(108) var backupReadingSessions: List<BackupReadingSession> = emptyList(),
)
