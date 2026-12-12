package eu.kanade.tachiyomi.source.remote

/**
 * 远程漫画的稳定身份（Phase 3 统一身份模型）。
 *
 * 身份由 YACReader 侧稳定标识组成，**不依赖任何数据库自增 ID**：
 *  - [serverId]：app 内为每台电脑生成的 UUID（RemoteServerStore 持久化，稳定）；
 *  - [libraryId] / [folderId] / [comicId]：YACReader 服务端 id（/v2 返回，稳定）。
 *
 * 服务器地址（LAN/Tailscale）**不参与身份**——用户改地址后身份不变，运行时由
 * RemoteServerStore 按 [serverId] 现查。
 *
 * URL 编码（写入 应用数据库 的 manga.url / chapter.url）：
 *  - manga.url = `server:{serverId}/lib:{libraryId}/folder:{folderId}`
 *  - chapter.url = `comic:{comicId}`（挂在对应 manga 下，组合即可唯一定位）
 */
data class RemoteComicIdentity(
    val serverId: String,
    val libraryId: Int,
    val folderId: Int,
    val comicId: Int,
) {
    /** Mihon Manga 的稳定 url（folder → manga 镜像）。 */
    fun mangaUrl(): String = "server:$serverId/lib:$libraryId/folder:$folderId"

    /** Mihon Chapter 的稳定 url（comic → chapter 镜像）。 */
    fun chapterUrl(): String = "comic:$comicId"

    override fun toString(): String = "server:$serverId/lib:$libraryId/folder:$folderId/comic:$comicId"

    companion object {
        private const val PREFIX_MANGA = "server:"
        private const val PREFIX_LIB = "/lib:"
        private const val PREFIX_FOLDER = "/folder:"
        private const val PREFIX_COMIC = "comic:"

        /**
         * 从 folder 维度（无 comicId）构建身份 —— 用于 manga url 解析或整 folder 同步。
         */
        fun folderOf(serverId: String, libraryId: Int, folderId: Int): RemoteComicIdentity {
            return RemoteComicIdentity(serverId, libraryId, folderId, comicId = -1)
        }

        /**
         * 解析 folder manga url → folder 身份（comicId = -1 表示未知）。
         *
         * 格式：`server:{uuid}/lib:{libId}/folder:{folderId}`。
         * 返回 null 表示格式不合法（不是远程 manga 身份）。
         */
        fun parseMangaUrl(url: String): RemoteComicIdentity? {
            if (!url.startsWith(PREFIX_MANGA)) return null
            val serverEnd = url.indexOf(PREFIX_LIB)
            val libEnd = url.indexOf(PREFIX_FOLDER)
            if (serverEnd <= 0 || libEnd <= serverEnd + PREFIX_LIB.length) return null
            val serverId = url.substring(PREFIX_MANGA.length, serverEnd)
            val libraryId = url.substring(serverEnd + PREFIX_LIB.length, libEnd).toIntOrNull() ?: return null
            val folderId = url.substring(libEnd + PREFIX_FOLDER.length).toIntOrNull() ?: return null
            if (serverId.isBlank()) return null
            return RemoteComicIdentity(serverId, libraryId, folderId, comicId = -1)
        }

        /**
         * 解析 comic chapter url → comicId。
         *
         * 格式：`comic:{comicId}`。返回 null 表示格式不合法。
         */
        fun parseChapterUrl(url: String): Int? {
            if (!url.startsWith(PREFIX_COMIC)) return null
            return url.substring(PREFIX_COMIC.length).toIntOrNull()
        }
    }
}
