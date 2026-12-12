package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.URLDecoder

/**
 * 「删除范围」判定的回归测试。
 *
 * 背景（真机 bug）：用户在设置里选过文件夹后，库根是 **SAF tree uri**：
 * `content://com.android.externalstorage.documents/tree/primary%3AYomik`
 * 子项 URI 里的目录分隔符被编码成 `%2F`，于是旧的
 * `targetUri.startsWith(libraryUri + "/")` 恒为 false，
 * 每次「删除文件」都被判成越界 → 「已拒绝删除，无法确认该文件属于这本书」。
 *
 * 这里用纯 JVM 测试锁住新的**按 docId 路径段比对**逻辑（不依赖设备/真实 SAF）。
 */
class LocalFileRemoverUriScopeTest {

    /**
     * 复刻 [LocalFileRemover.entryPathOf] 中 SAF 分支的解码逻辑。
     *
     * 说明：`entryPathOf` 是 private 且入参是 UniFile（Android 类型，JVM 单测里构造不了），
     * 所以这里把**同一段纯逻辑**抽出来验证。若实现里的解码规则变了，本测试必须同步更新，
     * 这也起到"提醒不要随手改坏"的作用。
     */
    private fun safDocIdPathOf(uri: String): String? {
        val marker = "/document/"
        val idx = uri.lastIndexOf(marker)
        if (idx < 0) return null
        val docId = uri.substring(idx + marker.length)
        val clean = docId.substringBefore('?').substringBefore('#')
        return URLDecoder.decode(clean, "UTF-8").trimEnd('/')
    }

    private fun filePathOf(uri: String): String? {
        // 复刻 file:// 分支：取 scheme 之后、query/fragment 之前的路径段。
        // 不用 android.net.Uri（纯 JVM 单测里没有 Android 运行时）。
        val prefix = "file://"
        if (!uri.startsWith(prefix)) return null
        return uri.removePrefix(prefix).substringBefore('?').substringBefore('#').trimEnd('/')
    }

    private fun inside(targetPath: String?, libraryPath: String?): Boolean {
        if (targetPath == null || libraryPath == null) return false
        if (targetPath == libraryPath) return false
        return targetPath.startsWith(libraryPath.trimEnd('/') + "/")
    }

    // ---- SAF（真机形态）-----------------------------------------------

    private val treeBase =
        "content://com.android.externalstorage.documents/tree/primary%3AYomik"

    private fun safDoc(docIdEncoded: String) =
        "$treeBase/document/$docIdEncoded"

    @Test
    fun `SAF child of comic directory is inside`() {
        val lib = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic"))
        val target = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic%2Fwrongpw.7z"))
        assertEquals("primary:Yomik/comic", lib)
        assertEquals("primary:Yomik/comic/wrongpw.7z", target)
        assertTrue(inside(target, lib), "SAF 下 comic 目录的子项必须被判为库内（旧实现这里恒为 false）")
    }

    @Test
    fun `SAF nested child is inside`() {
        val lib = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic"))
        val target = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic%2Fauthor%2Fvol1"))
        assertEquals("primary:Yomik/comic/author/vol1", target)
        assertTrue(inside(target, lib))
    }

    @Test
    fun `SAF sibling directory is outside`() {
        val lib = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic"))
        val target = safDocIdPathOf(safDoc("primary%3AYomik%2Fnovel%2Fbook.txt"))
        assertFalse(inside(target, lib), "novel 目录不属于 comic 库，必须拒绝")
    }

    @Test
    fun `SAF library directory itself is not inside`() {
        val lib = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic"))
        assertFalse(inside(lib, lib), "库目录自身不允许被当作删除目标")
    }

    @Test
    fun `SAF path with hash and spaces decodes correctly`() {
        // 真机上确实存在带 '#' 与空格的漫画文件名
        val lib = safDocIdPathOf(safDoc("primary%3AYomik%2Fcomic"))
        val target = safDocIdPathOf(
            safDoc("primary%3AYomik%2Fcomic%2F%5BGSUS%5DOshi%20No%20Ko%20BEHIND%20THE%20STAGE%20%232.zip"),
        )
        assertEquals("primary:Yomik/comic/[GSUS]Oshi No Ko BEHIND THE STAGE #2.zip", target)
        assertTrue(inside(target, lib))
    }

    @Test
    fun `SAF uri without document segment is unparseable`() {
        assertNull(safDocIdPathOf("content://com.android.externalstorage.documents/tree/primary%3AYomik"))
    }

    // ---- 普通文件路径（模拟器 / 默认存储位置）--------------------------

    @Test
    fun `file uri child is inside`() {
        val lib = filePathOf("file:///storage/emulated/0/Yomik/comic")
        val target = filePathOf("file:///storage/emulated/0/Yomik/comic/plain_single.7z")
        assertEquals("/storage/emulated/0/Yomik/comic", lib)
        assertEquals("/storage/emulated/0/Yomik/comic/plain_single.7z", target)
        assertTrue(inside(target, lib))
    }

    @Test
    fun `file uri sibling is outside`() {
        val lib = filePathOf("file:///storage/emulated/0/Yomik/comic")
        val target = filePathOf("file:///storage/emulated/0/Yomik/novel/a.txt")
        assertFalse(inside(target, lib))
    }

    @Test
    fun `file uri parent is outside`() {
        val lib = filePathOf("file:///storage/emulated/0/Yomik/comic")
        val root = filePathOf("file:///storage/emulated/0/Yomik")
        assertFalse(inside(root, lib), "父目录（库根）必须拒绝")
    }
}
