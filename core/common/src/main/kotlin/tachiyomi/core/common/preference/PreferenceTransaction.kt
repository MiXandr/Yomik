package tachiyomi.core.common.preference

/**
 * 一组需要**一起生效**的偏好改动（要么全写、要么全不写）。
 *
 * ## 为什么需要它（D-02 / C-02，数据丢失）
 *
 * 有两个偏好共同决定"下一轮扫描允不允许删除旧记录"：
 *  - `novel_library_last_scanned_root`（上次可信的库根）；
 *  - `novel_library_deletion_paused_root`（删除暂停标记）。
 *
 * 它们必须**同时**更新。若分开写、恰好在两次写之间进程被杀，盘上会留下
 * "root 已推进成新值 + 暂停位没落盘"的组合 —— 下次启动时 `rootChanged=false`
 * 且没有暂停保护，旧书库的全部记录会被当成"已删除"级联清除（进度/收藏/时长一起没）。
 *
 * ## 实现方式
 *
 * 不改 [PreferenceStore] 接口（它有多个实现与测试替身），而是增加一个可选能力
 * [BatchWritablePreferenceStore]：Android 实现用它做**单次** SharedPreferences
 * 提交，其它实现退化为一组顺序写 —— 语义相同，只是测试环境不保证崩溃原子性。
 */
interface PreferenceBatch {
    /** 在本次提交里写入 [preference] = [value]。 */
    fun <T> put(preference: Preference<T>, value: T)

    /** 在本次提交里删除 [preference]（删除 ≠ 写入空值，见 [Preference.isSet]）。 */
    fun remove(preference: Preference<*>)
}

/**
 * 支持把多个偏好改动合并成一次提交的 [PreferenceStore]。
 *
 * 只有能真正保证"一次事务"的实现才应实现它（Android 用单个 `Editor`）。
 */
interface BatchWritablePreferenceStore : PreferenceStore {

    /**
     * 在**一次**提交里应用 [block] 里的全部改动。
     *
     * 实现必须保证：这些改动要么全部生效，要么全部不生效（进程在提交前被杀时，
     * 下一个进程看不到任何一半的状态）。
     */
    fun commitBatch(block: (PreferenceBatch) -> Unit)
}

/**
 * 把 [block] 里的多个偏好改动作为一次提交执行。
 *
 * - [BatchWritablePreferenceStore] → 真正的原子批量提交；
 * - 其它实现 → 退化为顺序写（结果一致；测试环境不需要崩溃原子性）。
 */
fun PreferenceStore.commitAtomically(block: (PreferenceBatch) -> Unit) {
    if (this is BatchWritablePreferenceStore) {
        commitBatch(block)
    } else {
        block(
            object : PreferenceBatch {
                override fun <T> put(preference: Preference<T>, value: T) {
                    preference.set(value)
                }
                override fun remove(preference: Preference<*>) {
                    preference.delete()
                }
            },
        )
    }
}
