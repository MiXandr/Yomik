package eu.kanade.tachiyomi.di

import android.app.Application
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.setting.track.OAuthStateGuard
import eu.kanade.tachiyomi.ui.setting.track.PreferenceOAuthStateStorage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.novel.service.NovelLibraryPreferences
import tachiyomi.domain.novel.service.NovelReaderPreferences
import tachiyomi.domain.novel.service.NovelEncodingOverrideStore
import tachiyomi.domain.novel.service.NovelTocExpansionStore
import tachiyomi.domain.release.service.AppUpdatePreferences
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.upcoming.service.UpcomingPreferences
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get

class PreferenceModule(val app: Application) : InjektModule {

    override fun InjektRegistrar.registerInjectables() {
        addSingletonFactory<PreferenceStore> {
            AndroidPreferenceStore(app)
        }
        addSingletonFactory {
            NetworkPreferences(
                preferenceStore = get(),
                verboseLoggingDefault = isDebugBuildType,
            )
        }
        addSingletonFactory {
            SourcePreferences(get())
        }
        addSingletonFactory {
            SecurityPreferences(get())
        }
        addSingletonFactory {
            PrivacyPreferences(get())
        }
        // P2-27：OAuth state 的一次性校验器（进程级单例，存储走 app-state 前缀，
        // 不进备份）。跳浏览器期间进程可能被杀，所以 state 必须落盘而不是放内存。
        addSingletonFactory {
            OAuthStateGuard(PreferenceOAuthStateStorage(get()))
        }
        addSingletonFactory {
            LibraryPreferences(get())
        }
        // 应用更新检查的本地状态（目前只有"被跳过的版本号"）。
        // 键走 app-state 前缀，因此不会进入备份/恢复。
        addSingletonFactory {
            AppUpdatePreferences(get())
        }
        addSingletonFactory {
            UpcomingPreferences(get())
        }
        addSingletonFactory {
            UpdatesPreferences(get())
        }
        addSingletonFactory {
            ReaderPreferences(get())
        }
        addSingletonFactory {
            TrackPreferences(get())
        }
        addSingletonFactory {
            BackupPreferences(get())
        }
        addSingletonFactory {
            StoragePreferences(
                folderProvider = get<AndroidStorageFolderProvider>(),
                preferenceStore = get(),
            )
        }
        addSingletonFactory {
            UiPreferences(get())
        }
        addSingletonFactory {
            NovelLibraryPreferences(get())
        }
        addSingletonFactory {
            NovelReaderPreferences(get())
        }
        addSingletonFactory {
            NovelTocExpansionStore(get())
        }
        addSingletonFactory {
            NovelEncodingOverrideStore(get())
        }
        addSingletonFactory {
            BasePreferences(app, get())
        }
    }
}
