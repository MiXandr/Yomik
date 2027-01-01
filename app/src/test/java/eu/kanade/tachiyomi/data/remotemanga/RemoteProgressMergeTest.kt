package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RemoteProgressMergeTest {

    @Test
    fun `server progress seeds a comic that has no local cache`() {
        mergeRemoteProgress(
            localPage = null,
            localRead = false,
            serverPage = 7,
            serverRead = false,
            numPages = 20,
        ) shouldBe RemoteProgressState(page = 7, read = false)
    }

    @Test
    fun `a newer server page advances the cache`() {
        mergeRemoteProgress(
            localPage = 4,
            localRead = false,
            serverPage = 9,
            serverRead = false,
            numPages = 20,
        ) shouldBe RemoteProgressState(page = 9, read = false)
    }

    @Test
    fun `an older server page never moves local progress backwards`() {
        mergeRemoteProgress(
            localPage = 12,
            localRead = false,
            serverPage = 3,
            serverRead = false,
            numPages = 20,
        ) shouldBe RemoteProgressState(page = 12, read = false)
    }

    @Test
    fun `a locally completed comic stays completed when the server says unread`() {
        mergeRemoteProgress(
            localPage = 20,
            localRead = true,
            serverPage = 20,
            serverRead = false,
            numPages = 20,
        ) shouldBe RemoteProgressState(page = 20, read = true)
    }

    @Test
    fun `server read flag is preserved even when page count is unknown`() {
        mergeRemoteProgress(
            localPage = 2,
            localRead = false,
            serverPage = 2,
            serverRead = true,
            numPages = 0,
        ) shouldBe RemoteProgressState(page = 2, read = true)
    }

    @Test
    fun `unknown page count does not infer completed from the page number`() {
        mergeRemoteProgress(
            localPage = 2,
            localRead = false,
            serverPage = 2,
            serverRead = false,
            numPages = 0,
        ) shouldBe RemoteProgressState(page = 2, read = false)
    }

    @Test
    fun `upload line is the write only YACReader format`() {
        remoteProgressUploadLine(
            libraryUuid = "lib-uuid",
            comicId = 42,
            hash = "abc123",
            remotePage = 5,
            read = true,
            timestampMs = 1_700_000_000_000L,
        ) shouldBe "u\tlib-uuid\t42\tabc123\t5\t0\t1700000000000\t1\t1"
    }
}
