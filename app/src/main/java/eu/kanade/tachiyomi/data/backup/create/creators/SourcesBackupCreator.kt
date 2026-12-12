package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.source.Source
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SourcesBackupCreator(
    private val sourceManager: SourceManager = Injekt.get(),
) {

    /**
     * 按 **source id 集合**生成备份里的来源清单。
     *
     * 改为接收 id 集合（而不是整份 `List<BackupManga>`）：备份创建已改为流式逐条写出，
     * 写完后不再持有全部条目对象。调用方在写每条时顺手累积 source id 即可。
     *
     * A-03：必须用 suspend 版本 —— 备份文件里写的是 `source.name`，用非阻塞版本会在
     * 缓存未命中时把**空名字**写进备份（该版本已不再阻塞等待解析），造成备份元数据损坏。
     * 本函数本身已运行在备份的 IO 协程里，不需要再额外挂主线程。
     */
    suspend operator fun invoke(sourceIds: Set<Long>): List<BackupSource> {
        return sourceIds
            .map { sourceManager.getOrStubSuspend(it) }
            .map { it.toBackupSource() }
    }
}

private fun Source.toBackupSource() =
    BackupSource(
        name = this.name,
        sourceId = this.id,
    )
