package eu.kanade.tachiyomi.data.library

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * 隐藏空间的**进程级锁定兜底**（P1-17）。
 *
 * ## 为什么需要它
 *
 * `HiddenSpaceSession.lockAll()` 此前**全仓零调用**：解锁态只由各书架自己的返回键
 * （`lockComic` / `lockNovel`）与退出按钮收回。于是出现了两个真实缺口：
 *
 *  1. **切后台不锁**：在隐藏空间里按 Home 回到桌面、再切回来，解锁态仍在。
 *     手机递人/被旁人看到时，隐藏内容就是明文可见的。
 *  2. **两个隐藏空间互不联动**：在小说隐藏空间里切到漫画书架，小说侧仍是解锁态
 *     （它的 ViewModel 还活着，页面重组后又会显示隐藏内容）。
 *
 * ## 为什么挂在 `ProcessLifecycleOwner` 而不是每个 Activity
 *
 * 阅读器（`ReaderActivity`）、详情页等是非书架页面；真正"用户离开应用"的语义只有
 * 进程前台/后台能表达。`App` 已经在 `ProcessLifecycleOwner` 上注册了自己
 * （`SecureActivityDelegate` 的锁屏遮罩也走这里），因此复用同一个生命周期源，
 * 不新增第二条"应用前后台"判定链路。
 *
 * ## 不做过度反应
 *
 * 只看 `ON_STOP`（应用整体进入后台）。**不**监听 Activity 的 `onPause`：
 * 打开对话框、切到系统选择器、短暂弹窗都会触发 pause，若在那里锁定，
 * 用户正常操作时会被反复踢出隐藏空间。
 */
class HiddenSpaceLifecycleObserver(
    private val session: HiddenSpaceSession,
) : DefaultLifecycleObserver {

    override fun onStop(owner: LifecycleOwner) {
        val targets = HiddenSpacePrivacyPolicy.lockTargetsForBackground(
            novelUnlocked = session.novelUnlocked.value,
            comicUnlocked = session.comicUnlocked.value,
        )
        // 幂等：未解锁时什么都不做（不会误伤普通书架）。
        if (!targets.any) return
        logcat(LogPriority.INFO) { "HiddenSpace: process backgrounded, locking hidden spaces" }
        session.lockAll()
    }
}

/**
 * 进程范围注册一次（在 `App.onCreate` 调用）。
 *
 * 抽出这个函数是为了让注册点集中、可读：`App` 只负责调用一次，
 * 不把生命周期细节散落在 Application 里。
 */
fun registerHiddenSpaceLocking(
    session: HiddenSpaceSession,
    lifecycleOwner: LifecycleOwner,
) {
    lifecycleOwner.lifecycle.addObserver(HiddenSpaceLifecycleObserver(session))
}
