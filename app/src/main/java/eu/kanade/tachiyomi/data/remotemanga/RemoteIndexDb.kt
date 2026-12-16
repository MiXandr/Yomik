package eu.kanade.tachiyomi.data.remotemanga

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * 电脑漫画本地 SQLite 索引（缓存优先 + 后台增量同步）：
 *  打开浏览页先显示本地缓存，后台请求 YACReader /v2 并按 remote id 增量 upsert。
 *
 * 独立数据库 `remotemanga.db`，不触碰工程既有 SQLDelight schema（无 migration 风险）。
 * 注意：库必须是单例使用（内部用单写锁防并发写）。
 */
class RemoteIndexDb(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val writeLock = Any()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE servers(
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                server_id TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL DEFAULT '',
                lan TEXT NOT NULL DEFAULT '',
                tailscale TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE libraries(
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                server_id TEXT NOT NULL,
                remote_id INTEGER NOT NULL,
                uuid TEXT NOT NULL DEFAULT '',
                name TEXT NOT NULL DEFAULT '',
                synced_at INTEGER NOT NULL,
                UNIQUE(server_id, remote_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE folders(
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                server_id TEXT NOT NULL,
                library_id INTEGER NOT NULL,
                parent_id INTEGER NOT NULL,
                remote_id INTEGER NOT NULL,
                name TEXT NOT NULL DEFAULT '',
                num_children INTEGER NOT NULL DEFAULT 0,
                first_comic_hash TEXT NOT NULL DEFAULT '',
                synced_at INTEGER NOT NULL,
                UNIQUE(server_id, library_id, remote_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE comics(
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                server_id TEXT NOT NULL,
                library_id INTEGER NOT NULL,
                folder_id INTEGER NOT NULL,
                remote_id INTEGER NOT NULL,
                file_name TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL DEFAULT '',
                hash TEXT NOT NULL DEFAULT '',
                num_pages INTEGER NOT NULL DEFAULT 0,
                current_page INTEGER NOT NULL DEFAULT 0,
                read INTEGER NOT NULL DEFAULT 0,
                synced_at INTEGER NOT NULL,
                UNIQUE(server_id, library_id, remote_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_comics_folder ON comics(server_id, library_id, folder_id)")
        // 浏览每个文件夹都会按 (server_id, library_id, parent_id) 过滤子文件夹；
        // 原实现只有 comics 的索引，folders 侧对大库是全表扫描（越深越慢）。
        db.execSQL("CREATE INDEX idx_folders_parent ON folders(server_id, library_id, parent_id)")
    }

    /**
     * 打开数据库时补齐**缺失的索引**（幂等）。
     *
     * 为什么不用 onUpgrade 升版本：本类的 onUpgrade 是"整库 DROP + 重建"，一旦升
     * DB_VERSION 就会清空本地索引与**阅读进度镜像**，属于不可接受的数据风险。
     * 索引是纯粹的性能结构，缺失可以安全地事后补建，因此走 onOpen 幂等补建。
     */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        try {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_folders_parent ON folders(server_id, library_id, parent_id)")
        } catch (e: Exception) {
            // 补建失败（例如旧库结构与预期不符）不应影响使用：只损失性能，不损失数据。
            logcat(LogPriority.WARN) { "Remote: failed to ensure folders index: ${e::class.simpleName}" }
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 第一版；后续版本升版本号时在此逐版迁移。
        db.execSQL("DROP TABLE IF EXISTS comics")
        db.execSQL("DROP TABLE IF EXISTS folders")
        db.execSQL("DROP TABLE IF EXISTS libraries")
        db.execSQL("DROP TABLE IF EXISTS servers")
        onCreate(db)
    }

    // ---- 服务器 ----

    fun upsertServer(serverId: String, name: String, lan: String, tailscale: String) {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("server_id", serverId)
            put("name", name)
            put("lan", lan)
            put("tailscale", tailscale)
            put("created_at", now)
        }
        synchronized(writeLock) {
            writableDatabase.insertWithOnConflict("servers", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun deleteServer(serverId: String) {
        synchronized(writeLock) {
            val db = writableDatabase
            db.delete("comics", "server_id=?", arrayOf(serverId))
            db.delete("folders", "server_id=?", arrayOf(serverId))
            db.delete("libraries", "server_id=?", arrayOf(serverId))
            db.delete("servers", "server_id=?", arrayOf(serverId))
        }
    }

    // ---- Libraries ----

    fun getLibraries(serverId: String): List<LibraryRow> {
        return readableDatabase.query(
            "libraries",
            null,
            "server_id=?",
            arrayOf(serverId),
            null,
            null,
            "name COLLATE NOCASE",
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        LibraryRow(
                            remoteId = c.getInt(c.getColumnIndexOrThrow("remote_id")),
                            uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
                            name = c.getString(c.getColumnIndexOrThrow("name")),
                        ),
                    )
                }
            }
        }
    }

    fun upsertLibraries(serverId: String, rows: List<LibraryRow>, syncedAt: Long) {
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (row in rows) {
                    val values = ContentValues().apply {
                        put("server_id", serverId)
                        put("remote_id", row.remoteId)
                        put("uuid", row.uuid)
                        put("name", row.name)
                        put("synced_at", syncedAt)
                    }
                    db.insertWithOnConflict("libraries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                // 删除服务器上已不存在的库（增量删）
                val placeholder = if (rows.isEmpty()) "-1" else rows.joinToString(",") { it.remoteId.toString() }
                db.delete("libraries", "server_id=? AND remote_id NOT IN ($placeholder)", arrayOf(serverId))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /**
     * 库 id 漂移迁移：服务器重建书库后同一 uuid 的库 id 可能变化（如 3→2）。
     * 把 folders/comics 中旧 library_id 的行迁移到新 id，保留本地索引与阅读进度，
     * 避免自愈后旧行成为孤儿（进度丢失）。libraries 表由 upsertLibraries 全量替换处理。
     */
    fun migrateLibraryId(serverId: String, fromId: Int, toId: Int) {
        if (fromId == toId) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.execSQL(
                "UPDATE folders SET library_id=$toId WHERE server_id=? AND library_id=$fromId",
                arrayOf(serverId),
            )
            db.execSQL(
                "UPDATE comics SET library_id=$toId WHERE server_id=? AND library_id=$fromId",
                arrayOf(serverId),
            )
        }
    }

    // ---- Folders ----

    fun getFolders(serverId: String, libraryId: Int): List<FolderRow> = queryFolders(
        serverId,
        libraryId,
        parentId = null,
    )

    /**
     * 只取某个父目录下的子文件夹。
     *
     * 原实现是 `getFolders(...).filter { it.parentId == folderId }`：把**整个库**的
     * 文件夹全读出来再在 Kotlin 里过滤。深层大库浏览每个目录都要付一次全库成本
     * （O(全库文件夹) × 每次进入目录），现在下推到 SQL（配合 idx_folders_parent 索引）。
     */
    fun getChildFolders(serverId: String, libraryId: Int, parentId: Int): List<FolderRow> =
        queryFolders(serverId, libraryId, parentId)

    private fun queryFolders(serverId: String, libraryId: Int, parentId: Int?): List<FolderRow> {
        // 与服务端 natural sort 一致（数字按数值比较，修复 1,10,2）：SQL 无自然序能力，
        // 因此不加 ORDER BY，取回后在 Kotlin 侧排序。
        val (selection, args) = if (parentId == null) {
            "server_id=? AND library_id=?" to arrayOf(serverId, libraryId.toString())
        } else {
            "server_id=? AND library_id=? AND parent_id=?" to
                arrayOf(serverId, libraryId.toString(), parentId.toString())
        }
        return readableDatabase.query("folders", null, selection, args, null, null, null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        FolderRow(
                            remoteId = c.getInt(c.getColumnIndexOrThrow("remote_id")),
                            parentId = c.getInt(c.getColumnIndexOrThrow("parent_id")),
                            name = c.getString(c.getColumnIndexOrThrow("name")),
                            numChildren = c.getInt(c.getColumnIndexOrThrow("num_children")),
                            firstComicHash = c.getString(c.getColumnIndexOrThrow("first_comic_hash")),
                        ),
                    )
                }
            }.sortedWith { a, b -> naturalCompare(a.name, b.name) }
        }
    }

    // ---- Comics ----

    /** upsert 指定父目录下的子文件夹，并清理该父目录下服务器已不存在的子文件夹（增量删）。
     *  [preserveMissing]=true 时**跳过清理**：服务端扫描中间态下 folder content 可能部分/为空，
     *  此时删除会造成"概率性没有漫画"+进度丢失（见 YacReaderApi.isLibraryUpdating 说明）。 */
    fun upsertFolders(
        serverId: String,
        libraryId: Int,
        parentId: Int,
        rows: List<FolderRow>,
        syncedAt: Long,
        preserveMissing: Boolean = false,
    ) {
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (row in rows) {
                    val values = ContentValues().apply {
                        put("server_id", serverId)
                        put("library_id", libraryId)
                        put("parent_id", parentId)
                        put("remote_id", row.remoteId)
                        put("name", row.name)
                        put("num_children", row.numChildren)
                        put("first_comic_hash", row.firstComicHash)
                        put("synced_at", syncedAt)
                    }
                    db.insertWithOnConflict("folders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                if (!preserveMissing) {
                    val placeholder = if (rows.isEmpty()) "-1" else rows.joinToString(",") { it.remoteId.toString() }
                    db.delete(
                        "folders",
                        "server_id=? AND library_id=? AND parent_id=? AND remote_id NOT IN ($placeholder)",
                        arrayOf(serverId, libraryId.toString(), parentId.toString()),
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun getComics(serverId: String, libraryId: Int, folderId: Int): List<ComicRow> {
        // 与服务端 natural sort 一致（数字按数值比较，修复 1,10,2）：SQL 无自然序能力，
        // 因此去掉 ORDER BY，取回后在 Kotlin 侧排序。
        return readableDatabase.query(
            "comics",
            null,
            "server_id=? AND library_id=? AND folder_id=?",
            arrayOf(serverId, libraryId.toString(), folderId.toString()),
            null,
            null,
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ComicRow(
                            remoteId = c.getInt(c.getColumnIndexOrThrow("remote_id")),
                            fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
                            title = c.getString(c.getColumnIndexOrThrow("title")),
                            hash = c.getString(c.getColumnIndexOrThrow("hash")),
                            numPages = c.getInt(c.getColumnIndexOrThrow("num_pages")),
                            currentPage = c.getInt(c.getColumnIndexOrThrow("current_page")),
                            read = c.getInt(c.getColumnIndexOrThrow("read")) == 1,
                        ),
                    )
                }
            }.sortedWith { a, b -> naturalCompare(a.fileName, b.fileName) }
        }
    }

    fun getComic(serverId: String, libraryId: Int, remoteId: Int): ComicRow? {
        return readableDatabase.query(
            "comics",
            null,
            "server_id=? AND library_id=? AND remote_id=?",
            arrayOf(serverId, libraryId.toString(), remoteId.toString()),
            null,
            null,
            null,
        ).use { c ->
            if (c.moveToFirst()) {
                ComicRow(
                    remoteId = c.getInt(c.getColumnIndexOrThrow("remote_id")),
                    fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
                    title = c.getString(c.getColumnIndexOrThrow("title")),
                    hash = c.getString(c.getColumnIndexOrThrow("hash")),
                    numPages = c.getInt(c.getColumnIndexOrThrow("num_pages")),
                    currentPage = c.getInt(c.getColumnIndexOrThrow("current_page")),
                    read = c.getInt(c.getColumnIndexOrThrow("read")) == 1,
                )
            } else {
                null
            }
        }
    }

    /** [preserveMissing]=true 时跳过 NOT IN 清理（服务端扫描中间态，防"概率性没有漫画"+进度丢失）。 */
    fun upsertFolderComics(
        serverId: String,
        libraryId: Int,
        folderId: Int,
        rows: List<ComicRow>,
        syncedAt: Long,
        preserveMissing: Boolean = false,
    ) {
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (row in rows) {
                    // 进度合并：本地已记录的更大进度优先（server 进度可能落后于本地阅读）。
                    val existingProgress = db.query(
                        "comics",
                        arrayOf("current_page", "read"),
                        "server_id=? AND library_id=? AND remote_id=?",
                        arrayOf(serverId, libraryId.toString(), row.remoteId.toString()),
                        null,
                        null,
                        null,
                    ).use { c -> if (c.moveToFirst()) c.getInt(0) else null }
                    val effectiveProgress = if (existingProgress != null && row.currentPage < existingProgress) {
                        existingProgress
                    } else {
                        row.currentPage
                    }
                    val values = ContentValues().apply {
                        put("server_id", serverId)
                        put("library_id", libraryId)
                        put("folder_id", folderId)
                        put("remote_id", row.remoteId)
                        put("file_name", row.fileName)
                        put("title", row.title)
                        put("hash", row.hash)
                        put("num_pages", row.numPages)
                        put("current_page", effectiveProgress)
                        // 「读到末页即已读」的推导只在**页数已知**时成立。
                        // numPages 为 0 表示服务端尚未算出页数（扫描中间态/未解压），
                        // 此时 `effectiveProgress >= 0` 恒真，会把刚打开第 1 页的漫画
                        // 误标成已读（数据正确性缺陷）。页数未知时只信服务端 read 标志。
                        val reachedEnd = row.numPages > 0 && effectiveProgress >= row.numPages
                        put("read", if (row.read || (existingProgress != null && reachedEnd)) 1 else 0)
                        put("synced_at", syncedAt)
                    }
                    db.insertWithOnConflict("comics", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                if (!preserveMissing) {
                    val placeholder = if (rows.isEmpty()) "-1" else rows.joinToString(",") { it.remoteId.toString() }
                    db.delete(
                        "comics",
                        "server_id=? AND library_id=? AND folder_id=? AND remote_id NOT IN ($placeholder)",
                        arrayOf(serverId, libraryId.toString(), folderId.toString()),
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /** 更新单本漫画的本地阅读进度。 */
    fun updateComicProgress(serverId: String, libraryId: Int, remoteId: Int, currentPage: Int, read: Boolean) {
        synchronized(writeLock) {
            val values = ContentValues().apply {
                put("current_page", currentPage)
                put("read", if (read) 1 else 0)
            }
            writableDatabase.update(
                "comics",
                values,
                "server_id=? AND library_id=? AND remote_id=?",
                arrayOf(serverId, libraryId.toString(), remoteId.toString()),
            )
        }
    }

    /**
     * 用服务端 openComic 回写的 numpages 刷新本地页数缓存。
     * [numPages]<=0 不写（0 可能是服务端扫描中间态，不覆盖有效值）。
     */
    fun updateComicNumPages(serverId: String, libraryId: Int, remoteId: Int, numPages: Int) {
        if (numPages <= 0) return
        synchronized(writeLock) {
            val values = ContentValues().apply { put("num_pages", numPages) }
            writableDatabase.update(
                "comics",
                values,
                "server_id=? AND library_id=? AND remote_id=?",
                arrayOf(serverId, libraryId.toString(), remoteId.toString()),
            )
        }
    }

    /** 删除单本漫画的本地索引行（服务器删除成功后调用；随后触发同步让两端一致）。 */
    fun deleteComicRow(serverId: String, libraryId: Int, remoteId: Int) {
        synchronized(writeLock) {
            writableDatabase.delete(
                "comics",
                "server_id=? AND library_id=? AND remote_id=?",
                arrayOf(serverId, libraryId.toString(), remoteId.toString()),
            )
        }
    }

    /**
     * 跨库反查某本漫画所属的 **库 UUID**（P3 的 UUID 锚点）。
     *
     * 为什么需要：阅读器里的 `manga.url` 固化的是**旧 libraryId**。库被重建后该 id 在
     * 本地 `libraries` 表里可能已不存在（`upsertLibraries` 会删掉消失的行），于是
     * "按当前 id 查 uuid"查不到。此时按漫画行（`server_id + remote_id`）反查它所属的
     * 任一 library_id，再用该 id 去 `libraries` 表取 uuid —— 只要该漫画行还在，
     * UUID 锚点就仍然可得，避免退化成按名称猜测（会串库）。
     *
     * 歧义处理：若同一 `remote_id` 命中**多个不同 uuid**（理论上不该发生，因为服务端
     * comic 行唯一），说明本地索引存在脏数据 —— 返回 null 让调用方保持现状而非乱猜。
     */
    fun findComicLibraryUuid(serverId: String, remoteId: Int): LibraryRow? {
        val libraryIds = readableDatabase.query(
            "comics",
            arrayOf("library_id"),
            "server_id=? AND remote_id=?",
            arrayOf(serverId, remoteId.toString()),
            null,
            null,
            null,
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getInt(0)) }.distinct()
        }
        if (libraryIds.isEmpty()) return null
        val libs = getLibraries(serverId)
        val matches = libs.filter { it.remoteId in libraryIds && it.uuid.isNotBlank() }
        return matches.distinctBy { it.uuid }.singleOrNull()
    }

    /** 删除单个子文件夹的本地索引行（服务器删除成功后调用；其下条目由下次同步 NOT IN 清理）。 */
    fun deleteFolderRow(serverId: String, libraryId: Int, remoteId: Int) {
        synchronized(writeLock) {
            writableDatabase.delete(
                "folders",
                "server_id=? AND library_id=? AND remote_id=?",
                arrayOf(serverId, libraryId.toString(), remoteId.toString()),
            )
        }
    }

    data class LibraryRow(val remoteId: Int, val uuid: String, val name: String)

    data class FolderRow(
        val remoteId: Int,
        val parentId: Int,
        val name: String,
        val numChildren: Int,
        val firstComicHash: String,
    )

    data class ComicRow(
        val remoteId: Int,
        val fileName: String,
        val title: String,
        val hash: String,
        val numPages: Int,
        val currentPage: Int,
        val read: Boolean,
    )

    private companion object {
        const val DB_NAME = "remotemanga.db"
        const val DB_VERSION = 1
    }
}

/**
 * 自然排序比较（纯函数，可单测）：与服务端 `naturalSortLessThanCI`（qnaturalsorting.h）
 * 的数字语义一致 —— 数字片段按**数值**比较（"2" < "10"），其余字符按大小写不敏感比较。
 * 用于修复客户端 SQLite `ORDER BY file_name COLLATE NOCASE` 的 "1,10,2" 字节序问题。
 *
 * 规则：逐字符扫描；两串同时处于数字片段时按数值（去前导零后按长度/逐位）比较；
 * 其余按 lowercase 字符比较；先到尾部者小；完全相等时返回 0（保持稳定）。
 */
internal fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    val aLen = a.length
    val bLen = b.length
    while (i < aLen && j < bLen) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            // 跳过前导零（"007" == "7"）
            var iStart = i
            var jStart = j
            while (iStart < aLen && a[iStart] == '0') iStart++
            while (jStart < bLen && b[jStart] == '0') jStart++
            var iEnd = iStart
            while (iEnd < aLen && a[iEnd].isDigit()) iEnd++
            var jEnd = jStart
            while (jEnd < bLen && b[jEnd].isDigit()) jEnd++
            val iLen = iEnd - iStart
            val jLen = jEnd - jStart
            if (iLen != jLen) return if (iLen < jLen) -1 else 1
            for (k in 0 until iLen) {
                val d1 = a[iStart + k]
                val d2 = b[jStart + k]
                if (d1 != d2) return if (d1 < d2) -1 else 1
            }
            i = iEnd
            j = jEnd
        } else {
            val lcA = ca.lowercaseChar()
            val lcB = cb.lowercaseChar()
            if (lcA != lcB) return if (lcA < lcB) -1 else 1
            i++
            j++
        }
    }
    val aRem = aLen - i
    val bRem = bLen - j
    return when {
        aRem < bRem -> -1
        aRem > bRem -> 1
        else -> 0
    }
}
