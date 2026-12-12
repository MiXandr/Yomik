package eu.kanade.tachiyomi.source.remote

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

/**
 * 远程漫画稳定身份（manga/chapter url 编码与解析）测试。
 *
 * 核心要求：身份只依赖 YACReader 侧稳定标识（serverUuid / libraryId / folderId / comicId），
 * 不依赖数据库自增 id；服务器地址变化不影响身份。
 */
class RemoteComicIdentityTest {

    @Test
    fun `folder manga url round-trips`() {
        val id = RemoteComicIdentity(serverId = "abc-123", libraryId = 4, folderId = 7, comicId = -1)
        val url = id.mangaUrl()
        url shouldBe "server:abc-123/lib:4/folder:7"

        val parsed = RemoteComicIdentity.parseMangaUrl(url)
        parsed shouldNotBe null
        parsed!!.serverId shouldBe "abc-123"
        parsed.libraryId shouldBe 4
        parsed.folderId shouldBe 7
        parsed.comicId shouldBe -1
    }

    @Test
    fun `comic chapter url round-trips`() {
        val id = RemoteComicIdentity(serverId = "s", libraryId = 1, folderId = 2, comicId = 99)
        id.chapterUrl() shouldBe "comic:99"
        RemoteComicIdentity.parseChapterUrl("comic:99") shouldBe 99
    }

    @Test
    fun `identity is stable across instances with same remote ids`() {
        val a = RemoteComicIdentity("uuid-a", 3, 5, 8)
        val b = RemoteComicIdentity("uuid-a", 3, 5, 8)
        a.mangaUrl() shouldBe b.mangaUrl()
        a.chapterUrl() shouldBe b.chapterUrl()
    }

    @Test
    fun `non remote manga urls are rejected`() {
        RemoteComicIdentity.parseMangaUrl("") shouldBe null
        RemoteComicIdentity.parseMangaUrl("Ri/0.zip") shouldBe null
        RemoteComicIdentity.parseMangaUrl("comic:1") shouldBe null
        // 缺 folder 段
        RemoteComicIdentity.parseMangaUrl("server:uuid/lib:4") shouldBe null
        // 非数字 id
        RemoteComicIdentity.parseMangaUrl("server:uuid/lib:x/folder:7") shouldBe null
        RemoteComicIdentity.parseMangaUrl("server:uuid/lib:4/folder:x") shouldBe null
        // 空 server uuid
        RemoteComicIdentity.parseMangaUrl("server:/lib:4/folder:7") shouldBe null
    }

    @Test
    fun `non comic chapter urls are rejected`() {
        RemoteComicIdentity.parseChapterUrl("") shouldBe null
        RemoteComicIdentity.parseChapterUrl("Ri/0.zip") shouldBe null
        RemoteComicIdentity.parseChapterUrl("comic:") shouldBe null
        RemoteComicIdentity.parseChapterUrl("comic:x") shouldBe null
    }

    @Test
    fun `folder identity helper builds folder-level identity`() {
        val id = RemoteComicIdentity.folderOf("uuid", 2, 9)
        id.comicId shouldBe -1
        id.mangaUrl() shouldBe "server:uuid/lib:2/folder:9"
    }
}
