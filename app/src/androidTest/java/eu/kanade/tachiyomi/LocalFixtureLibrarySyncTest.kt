package eu.kanade.tachiyomi

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.comic.ComicLibraryScanner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 在模拟器真实本地库上跑一次 ComicLibraryScanner 全量同步，确认四种存储结构对应的测试夹具全部正确入架并同步章节数。
 */
@RunWith(AndroidJUnit4::class)
class LocalFixtureLibrarySyncTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun syncFourStorageFixturesIntoLocalLibrary() = runBlocking<Unit> {
        val scanner = Injekt.get<ComicLibraryScanner>()
        val t0 = System.nanoTime()
        scanner.scan(silent = false, forceFull = true)
        val ms = (System.nanoTime() - t0) / 1_000_000
        Log.i("FIXTURE_SYNC", "library_scan_ms=$ms")

        val mangaRepo = Injekt.get<MangaRepository>()
        val allLocal = mangaRepo.getAllMangaBySource(LocalSource.ID).first()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val expected = mapOf(
            "zz_compat_plain_dir" to 1,
            "zz_compat_subdirs" to 3,
            "zz_compat_single.zip" to 1,
            "zz_compat_multi3.zip" to 4,
            "zz_perf_huge_multidir.zip" to 400,
        )
        for ((url, count) in expected) {
            val m = allLocal.firstOrNull { it.url == url } ?: error("manga not synced to shelf: $url (all=${allLocal.map { it.url }})")
            assertTrue("not favorite: $url", m.favorite)
            val chs = getChapters.await(m.id)
            assertEquals("chapter count mismatch for $url", count, chs.size)
            Log.i("FIXTURE_SYNC", "synced $url chapters=${chs.size} ids=${chs.take(2).map { it.id }}")
        }
        Unit
    }
}
