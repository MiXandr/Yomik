package tachiyomi.domain.storage.service

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn

class StorageManager(
    private val context: Context,
    storagePreferences: StoragePreferences,
    private val localLibraryRoot: LocalLibraryRoot,
) {

    private val scope = CoroutineScope(Dispatchers.IO)

    private var baseDir: UniFile? = getBaseDir(storagePreferences.baseStorageDirectory.get())

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .shareIn(scope, SharingStarted.Lazily, 1)

    init {
        storagePreferences.baseStorageDirectory.changes()
            .drop(1)
            .distinctUntilChanged()
            .onEach { uri ->
                baseDir = getBaseDir(uri)
                baseDir?.let { parent ->
                    parent.createDirectory(AUTOMATIC_BACKUPS_PATH)
                    // 旧版行为：在 默认存储位置下维护 local/。现在本地漫画已迁移到「本地阅读库」
                    // 的 comic 目录；只有尚未配置统一 root 时才保留旧 local 自动创建，避免
                    // 老用户（依赖 baseDir/local）在升级后丢失访问入口。
                    if (localLibraryRoot.isRootSet()) {
                        parent.findFile(LOCAL_SOURCE_PATH)
                    } else {
                        parent.createDirectory(LOCAL_SOURCE_PATH)
                    }
                }
                _changes.send(Unit)
            }
            .launchIn(scope)
    }

    private fun getBaseDir(uri: String): UniFile? {
        return UniFile.fromUri(context, uri.toUri())
            .takeIf { it?.exists() == true }
    }

    fun getAutomaticBackupsDirectory(): UniFile? {
        return baseDir?.createDirectory(AUTOMATIC_BACKUPS_PATH)
    }

    /**
     * 本地漫画源（LocalSource）的根目录：
     *  - 已配置统一「本地阅读库」root 时返回 `root/comic`（不存在返回 null，自动创建由
     *    LocalLibraryRoot.ensureDirectories 负责）；
     *  - 尚未配置时回退到 旧版 `baseDir/local`，保证老用户数据立即可读。
     */
    fun getLocalSourceDirectory(): UniFile? {
        if (localLibraryRoot.isRootSet()) {
            return localLibraryRoot.getComicDirectory()
        }
        return baseDir?.createDirectory(LOCAL_SOURCE_PATH)
    }
}

private const val AUTOMATIC_BACKUPS_PATH = "autobackup"
private const val LOCAL_SOURCE_PATH = "local"
