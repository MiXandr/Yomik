package eu.kanade.presentation.util

import android.content.Context
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.ui.reader.loader.RemotePageException
import eu.kanade.tachiyomi.ui.reader.loader.RemoteSourceException
import eu.kanade.tachiyomi.util.system.isOnline
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.data.source.NoResultsException
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.i18n.MR
import java.net.UnknownHostException

context(context: Context)
val Throwable.formattedMessage: String
    get() {
        when (this) {
            is HttpException -> return context.stringResource(MR.strings.exception_http, code)
            is UnknownHostException -> {
                return if (!context.isOnline()) {
                    context.stringResource(MR.strings.exception_offline)
                } else {
                    context.stringResource(MR.strings.exception_unknown_host, message ?: "")
                }
            }

            is NoResultsException -> return context.stringResource(MR.strings.no_results_found)
            is SourceNotInstalledException -> return context.stringResource(MR.strings.loader_not_implemented_error)
            // 远程漫画（电脑漫画）失败：按**根因分类**给出可操作提示，不再一律显示
            // "服务器离线或漫画被删除"（该文案会把路径/格式问题误导成网络问题）。
            is RemotePageException -> return context.stringResource(
                when (this) {
                    is RemotePageException.Network -> MR.strings.remote_page_error_network
                    is RemotePageException.NotFound -> MR.strings.remote_page_error_not_found
                    is RemotePageException.PageOutOfRange -> MR.strings.remote_page_error_out_of_range
                    is RemotePageException.LibraryChanged -> MR.strings.remote_page_error_library_changed
                    is RemotePageException.SessionLost -> MR.strings.remote_page_error_session
                    is RemotePageException.StillPreparing -> MR.strings.remote_page_error_preparing
                    // P1-19：预算耗尽必须给"已停止等待"的明确文案，否则用户以为还会自动显示。
                    is RemotePageException.PreparingTimedOut -> MR.strings.remote_page_error_preparing_timeout
                    is RemotePageException.NotAnImage -> MR.strings.remote_page_error_not_image
                    is RemotePageException.EmptyPage -> MR.strings.remote_page_error_empty
                },
            )
            // 历史类型（保留兼容）：文案与 NotFound 相同。
            is RemoteSourceException -> return context.stringResource(MR.strings.remote_page_error_not_found)
        }
        return when (val className = this::class.simpleName) {
            "Exception", "IOException" -> message ?: className
            else -> "$className: $message"
        }
    }
