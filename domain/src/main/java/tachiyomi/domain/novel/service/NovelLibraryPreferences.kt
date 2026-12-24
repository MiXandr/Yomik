package tachiyomi.domain.novel.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.getEnum
import tachiyomi.domain.novel.model.NovelDisplayMode
import tachiyomi.domain.novel.model.NovelSort

class NovelLibraryPreferences(
    /**
     * 暴露给 [tachiyomi.domain.storage.service.LocalLibraryRoot.recordScanOutcome]：
     * 暂停位与 lastScannedRootUri 必须在**同一次**提交里写入（D-02 / C-02），
     * 因此调用方需要拿到底层 store 做批量提交。
     */
    val preferenceStore: PreferenceStore,
) {

    /**
     * SAF tree URI of the user-selected "local reading library" root directory, e.g.
     * `content://com.android.externalstorage.documents/tree/...`.
     *
     * When empty (default), the app uses the Mihon storage location (usually
     * `/storage/emulated/0/Yomik`) as the library root:
     *  - novels are read from `root/novel/`;
     *  - local comics are read from `root/comic/`.
     * Both directories are created automatically by the app — the user never has to create
     * `local`/`novel` or understand them. Empty string means no custom root has been selected.
     */
    val novelLibraryRoot: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("novel_library_root"),
        "",
    )

    /**
     * The library root that was in effect before the user switched to the current one.
     * Used by the one-time migration flow to locate legacy data (`旧root/novel`) without
     * touching any user files. Empty when the root has never been switched.
     */
    val legacyLibraryRoot: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("novel_library_legacy_root"),
        "",
    )

    /**
     * 上次实际扫描所用的 library root（持久化，跨进程重启保留）。用于精确判定「root 是否真正
     * 被用户切换」（重启进程不误判为切换），从而只在真正切换时启用删除暂停保护。
     */
    val lastScannedRootUri: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("novel_library_last_scanned_root"),
        "",
    )

    /**
     * 删除暂停状态（持久化，D-02 / C-02）。
     *
     * ## 为什么必须持久化
     *
     * 旧实现是进程内 `@Volatile var deletionPaused`：root 切换后第一轮扫描把它置 true，
     * 但 `lastScannedRootUri` **当轮就被推进**成新 root。于是进程被杀/重启后：
     *  - 内存里的暂停位丢失；
     *  - 持久化的上次 root 已经是新 root → `rootChanged = false`；
     *  - 旧书库的记录被当成"已删除"，全部级联清除（进度/收藏/时长一起没）。
     *
     * 现在暂停位与 `lastScannedRootUri` 一起持久化、**一起原子更新**（见
     * [tachiyomi.domain.storage.service.LocalLibraryRoot.recordScanOutcome]），
     * 重启后依然能正确判定"旧库尚未清理，禁止删除"。
     *
     * 值语义：
     *  - `""`（默认）：未暂停，正常增量删除语义；
     *  - 任意非空字符串：暂停中。值本身记录**触发暂停时的 root**，便于排查"卡在哪个库"。
     */
    val deletionPausedForRoot: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("novel_library_deletion_paused_root"),
        "",
    )

    val displayMode: Preference<NovelDisplayMode> = preferenceStore.getEnum(
        "pref_novel_display_mode",
        NovelDisplayMode.GRID,
    )

    val sortMode: Preference<NovelSort> = preferenceStore.getEnum(
        "pref_novel_sort_mode",
        NovelSort.TITLE,
    )

    /**
     * 用户显式切换过的排序方向（"true"/"false"）；空串=从未显式切换，方向跟随 sortMode 默认值。
     * 重启后保留用户上一次的选择（漫画端 LibrarySort.isAscending 按分类持久化的同等待遇）。
     */
    val sortAscendingOverride: Preference<String> = preferenceStore.getString(
        "pref_novel_sort_ascending_override",
        "",
    )

    /**
     * 筛选：与漫画书库同一套三态语义（不过滤 / 只保留命中 / 排除命中），可同时组合。
     * 旧实现是单选的 NovelLibraryCategory 会话状态，这里替换为持久化的独立筛选维度。
     */
    val filterFavorites: Preference<TriState> = preferenceStore.getEnum(
        "pref_filter_novel_favorites",
        TriState.DISABLED,
    )

    val filterUnread: Preference<TriState> = preferenceStore.getEnum(
        "pref_filter_novel_unread",
        TriState.DISABLED,
    )

    val filterReading: Preference<TriState> = preferenceStore.getEnum(
        "pref_filter_novel_reading",
        TriState.DISABLED,
    )

    val filterCompleted: Preference<TriState> = preferenceStore.getEnum(
        "pref_filter_novel_completed",
        TriState.DISABLED,
    )

    /**
     * 书架网格列数（0 = 自适应，按 128dp 最小列宽排布）。
     *
     * 与漫画端 `LibraryPreferences.portraitColumns/landscapeColumns` 同一语义与同一默认值（0），
     * 使两侧"每行几本书"由同一套规则决定 —— 这是 UI 统一的一部分，不是新的偏好设计。
     */
    val portraitColumns: Preference<Int> = preferenceStore.getInt("pref_novel_columns_portrait", 0)

    val landscapeColumns: Preference<Int> = preferenceStore.getInt("pref_novel_columns_landscape", 0)
}
