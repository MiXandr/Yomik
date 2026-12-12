package eu.kanade.tachiyomi.ui.novels.reader

/**
 * 「参数变化 → 在**屏幕外**把当前章重排好 → 排完后一次性换入并还原阅读位置」的状态机。
 *
 * ## 为什么需要它（P1-1 的根因）
 *
 * 旧实现是"原地重排 + 立刻还原"：
 *
 * ```
 * setContent(paramsChanged)
 *   ├─ startDocLayout(doc)        // beginBuild 立刻清空 segments，然后只排 1.5ms
 *   └─ restoreReadingAnchor(...)  // 立刻在**半成品**上找 segments[anchor.segmentIndex]
 * ```
 *
 * 半成品文档里锚点所在的那一段往往还没排到（`segments` 是逐块增长的），于是退化成
 * `offsetForFraction(oldFraction)`；而 `offsetForFraction` 又用半成品的 `contentHeight`
 * 换算 —— 落点既不是原来那一行，也不是原来的比例，用户看到的就是"调完字号，内容窜一屏"。
 *
 * 现在把"重排"和"还原"解耦：
 * 1. 参数变化时**不**动屏幕上那份完整文档，另建一份屏幕外文档按帧预算推进（不阻塞 UI，
 *    也不闪白：用户看到的仍然是完整版式）；
 * 2. 屏幕外文档排完（`buildComplete`）且排版指纹仍是当前参数 → 才换入，并在**完整几何**上
 *    还原一次阅读位置；
 * 3. 排版途中参数又变了 / 换章了 → 指纹失配 → 旧结果直接废弃，绝不换入过期版式。
 *
 * 该类是**纯逻辑**（不依赖 Android），因此"锚点只消费一次""指纹失配即作废"这两条性质由
 * JVM 单测直接锁定（见 `PendingRelayoutTest`）。
 */
internal class PendingRelayout {

    /** 待换入文档所属的章节索引；-1 表示没有待办。 */
    var index: Int = -1
        private set

    /** 该文档的排版指纹（`NovelPagedView.layoutTokenFor`）；`null` 表示没有待办。 */
    var token: String? = null
        private set

    private var armed: Boolean = false
    private var consumed: Boolean = false

    /** 被"参数再次变化 / 换章 / 尺寸变化"作废掉的排版的次数（诊断与测试用）。 */
    var supersededCount: Int = 0
        private set

    val isArmed: Boolean get() = armed

    /** 是否已经为「同一章 + 同一指纹」登记过待办（重复 setContent 时避免重复重排）。 */
    fun isArmedFor(index: Int, token: String): Boolean =
        armed && this.index == index && this.token == token

    /** 登记一次屏幕外重排。 */
    fun arm(index: Int, token: String) {
        this.index = index
        this.token = token
        armed = true
        consumed = false
    }

    /** 丢弃待办（换章 / 尺寸变化 / 排版指纹变化）。 */
    fun discard() {
        if (armed) supersededCount++
        index = -1
        token = null
        armed = false
        consumed = false
    }

    /**
     * 尝试消费一次。
     *
     * @param index 刚排完的文档所属章节
     * @param token 该文档的排版指纹
     * @param currentToken 当前（最新）参数算出的指纹
     * @return true 表示这是本轮唯一一次有效消费，调用方现在才可以还原阅读位置。
     */
    fun tryConsume(index: Int, token: String, currentToken: String): Boolean {
        if (!armed || consumed) return false
        if (index != this.index) return false
        // 指纹三方一致才算"仍然是当前版式"：排版途中参数又变过时这里会失配，
        // 该结果必须被丢弃（绝不用过期版式还原阅读位置）。
        if (token != this.token || token != currentToken) return false
        consumed = true
        armed = false
        this.index = -1
        this.token = null
        return true
    }
}
