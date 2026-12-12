package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * `LocalFileRemover` 的路径安全规则测试。
 *
 * 覆盖需求第二部分的「删除范围」硬约束：只删条目自身、不越界、不扩大到无关文件。
 * 这些是**纯逻辑**断言，不需要 Android 设备或真实文件系统。
 */
class LocalFileRemoverSanitizeTest {

    private fun sanitize(path: String): String? = LocalFileRemover.sanitizeRelativePath(path)

    @Test
    fun `plain file name is accepted`() {
        assertEquals("book.zip", sanitize("book.zip"))
    }

    @Test
    fun `nested path is accepted and normalized`() {
        assertEquals("author/volume1", sanitize("author/volume1"))
    }

    @Test
    fun `trailing separator is stripped`() {
        assertEquals("book.txt", sanitize("book.txt/"))
    }

    @Test
    fun `leading separator is rejected because it means an absolute path`() {
        // 以 `/` 开头一律视为绝对路径并拒绝——这是删除安全的关键一步：
        // 绝不允许删库目录之外的任何东西，即使调用方误传了绝对路径。
        assertNull(sanitize("/book.txt"))
        assertNull(sanitize("/book.txt/"))
    }

    @Test
    fun `empty path is rejected`() {
        assertNull(sanitize(""))
        assertNull(sanitize("   "))
    }

    @Test
    fun `separator-only path is rejected`() {
        assertNull(sanitize("/"))
        assertNull(sanitize("///"))
    }

    @Test
    fun `parent traversal is rejected`() {
        assertNull(sanitize(".."))
        assertNull(sanitize("../outside"))
        assertNull(sanitize("author/../../etc"))
        assertNull(sanitize("a/.."))
    }

    @Test
    fun `absolute paths are rejected`() {
        assertNull(sanitize("/sdcard/DCIM/photo.jpg"))
        assertNull(sanitize("\\Windows\\system32"))
    }

    @Test
    fun `uri-like paths are rejected`() {
        assertNull(sanitize("content://com.android.externalstorage/document/1"))
        assertNull(sanitize("file:///sdcard/a.txt"))
    }

    @Test
    fun `current-directory segments are dropped`() {
        assertEquals("a/b", sanitize("./a/./b"))
    }
}
