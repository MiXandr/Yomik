package mihon.core.migration.migrations

import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext

/**
 * 历史迁移：注册自动备份周期任务。
 *
 * ## 为什么现在是空实现（而不是删除整个迁移）
 *
 * 「数据与储存」页已按用户要求移除自动备份与还原入口（含「备份间隔」设置）。
 * 如果这里继续无条件调用 `BackupCreateJob.setupTask(context)`，就会出现
 * **界面上无法关闭、后台却按 `backup_interval` 默认值 12 小时持续写备份文件** 的隐性行为 ——
 * 用户既看不到这个功能，也没有任何开关能停掉它。因此必须在这里停掉调度。
 *
 * 但迁移本身**不能删除**：
 *  - `Migration` 的版本水位是持久化的（`Migrator` 记录已执行版本）。删掉一条
 *    `ALWAYS` 迁移不会让水位回退，但会让"曾经执行过的迁移集合"与代码不一致，
 *    后续 `ALWAYS` 迁移的语义容易再次被误读；
 *  - 更实际的原因：用户若回退到旧版本，旧版本仍会自己注册任务，本迁移留着也不会造成
 *    重复注册（`enqueueUniquePeriodicWork` + `UPDATE` 策略本来就是幂等的）。
 *
 * 因此保留迁移条目、清空其副作用，是**最小且可逆**的改法。
 */
class SetupBackupCreateMigration : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        // 自动备份已随「数据与储存」入口一并下线：此处刻意不再注册周期任务。
        // 已有的周期任务由 `App` 启动时按当前策略取消（见 `BackupCreateJob.cancelAutoBackup`）。
        return true
    }
}
