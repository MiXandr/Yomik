package eu.kanade.tachiyomi.data.local

/** F08: pure, JVM-testable file naming and format rules for local imports. */
object LocalImportRules {

    val NOVEL_EXTENSIONS = setOf("txt", "epub")
    val COMIC_EXTENSIONS = setOf("zip", "cbz", "rar", "cbr", "7z", "cb7", "tar", "cbt")
    val FOLDER_CONTENT_EXTENSIONS = COMIC_EXTENSIONS + setOf(
        "epub", "jpg", "jpeg", "png", "webp", "gif", "bmp", "avif",
    )

    const val MAX_NAME_LENGTH = 180

    /**
     * Returns a safe single-segment file name, or null when the provider name is empty, a dot
     * entry, hidden/staging prefix, contains separators/control characters or is overlong.
     */
    fun sanitizeName(raw: String?): String? {
        val name = raw?.trim() ?: return null
        if (name.isEmpty() || name == "." || name == ".." || name.startsWith(".")) return null
        if (name.length > MAX_NAME_LENGTH) return null
        if (name.any { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7F }) return null
        return name
    }

    fun extensionOf(name: String): String? =
        name.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .takeIf { it.isNotEmpty() }

    fun isSupportedDocumentName(name: String, novel: Boolean): Boolean {
        val ext = extensionOf(name) ?: return false
        return ext in (if (novel) NOVEL_EXTENSIONS else COMIC_EXTENSIONS)
    }

    fun isSupportedFolderFileName(name: String?): Boolean =
        name?.let { extensionOf(it) }?.let { it in FOLDER_CONTENT_EXTENSIONS } == true
}
