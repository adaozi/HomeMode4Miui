/*
 * GraceLauncher（Jetpack Compose）宿主接桩 —— P0（PORTING_GraceLauncher.md B0.1）
 *
 * 背景：宿主 com.miui.home 进程没有 Compose 运行时，也没有 ComponentActivity。
 * ComposeView 正常工作需要三个 ViewTree Owner，全部由本类自实现并挂到视图树：
 *   - LifecycleOwner          → androidx.lifecycle.ViewTreeLifecycleOwner
 *   - ViewModelStoreOwner     → androidx.lifecycle.ViewTreeViewModelStoreOwner
 *   - SavedStateRegistryOwner → androidx.savedstate.ViewTreeSavedStateRegistryOwner
 *
 * 【崩溃循环根因（真机 5.39.40 已复现 18 次，见 LSPosed 日志 2026-10-08）】
 *   ComposeView 默认经 windowRecomposer() 创建 Recomposer，其 LifecycleAware 工厂
 *   从宿主【窗口根视图】(StrictFrameLayout) 向上找 ViewTreeLifecycleOwner —— 宿主
 *   没有，直接抛 IllegalStateException。而组合创建发生在 Launcher 首帧 traversal 的
 *   Choreographer 回调里（MIUI 延迟到 performTraversals 才 attach 整棵树），该异常在
 *   所有 hook 之外 → 进程死亡 → 模式仍开 → 重启再挂载 → 死循环。
 *   修复：本类自建 Recomposer 经 setParentCompositionContext 注入，
 *   resolveParentCompositionContext 命中后根本不会走 windowRecomposer()。
 *
 * 崩溃循环防护（两道铁律：桌面零崩溃）：
 *   1. 幂等：onHomeAttached 会被复用路径重复调用（HomeController.attach 的 existing
 *      分支，每次 Launcher.onResume 都进）→ 只装一份内容，不重复挂 ComposeView。
 *   2. 半死视图摘除：addView 内组合一旦失败，立即把 ComposeView 摘出视图树，
 *      残缺组合绝不进入宿主帧管线。
 *   3. 持久化熔断：挂载前在宿主 SP 落 pending，首帧【绘制完成后】心跳清除（GraceHomeRoot
 *      的 withFrameNanos 之后回调）。若进程在心跳前死亡（帧阶段异常无法捕获），
 *      pending 跨重启存活 → 失败计数，连续超过阈值永久降级为占位视图，桌面保可用。
 *      新版本 APK 安装后熔断自动清零重新放开。
 */
package com.homemode4miui.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.homemode4miui.ModePrefs
import com.homemode4miui.grace.GraceHomeRoot
import com.homemode4miui.grace.GraceHomeViewModel
import com.homemode4miui.util.ModLog
// ModuleResourceBridge 同包（com.homemode4miui.home），无需 import
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class GraceHomeView(launcher: Activity) :
    HomeView(launcher), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val hostViewModelStore = ViewModelStore()
    override val viewModelStore: ViewModelStore get() = hostViewModelStore

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var composeView: AbstractComposeView? = null
    private var fallbackView: PlaceholderHomeView? = null
    private var recomposerScope: CoroutineScope? = null
    /** P1：手动构造的 ViewModel（B1.3，绕过 viewModels() 委托）；生命周期随本视图 */
    private var homeViewModel: GraceHomeViewModel? = null
    /** onHomeAttached 幂等闸：复用路径（onResume）会重复进入，只装一份内容 */
    private var contentInstalled = false
    private var heartbeatReceived = false

    companion object {
        /**
         * perf2（冷启动专项）：宿主 versionCode 进程级缓存。getPackageInfo 是
         * 一次同步 binder 往返，挂在 Launcher.onCreate 主线程；versionCode 在
         * 进程生命周期内不变（APK 更新必换进程），缓存后复用路径（每次
         * Launcher.onResume 的 attach）零 binder 开销。
         */
        @Volatile private var sHostVersionCode: Int = -1

        /**
         * fuse-stamp-2：熔断清零键必须取【模块包】com.homemode4miui 的 versionCode +
         * lastUpdateTime —— 装新模块 APK 必变，才能触发 ModePrefs 清零分支。
         * 此前误取宿主包名（launcher.packageName），宿主这两个值装模块 APK 永不变化，
         * 熔断一旦置位永久无法自愈（装机实锤 2026-12-08）。
         */
        private const val MODULE_PACKAGE = "com.homemode4miui"
    }

    init {
        try {
            // 组合期按视图树向上解析三 Owner（CompositionLocals 从 ComposeView 向上查，命中本类）
            setViewTreeLifecycleOwner(this)
            setViewTreeViewModelStoreOwner(this)
            setViewTreeSavedStateRegistryOwner(this)
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView init failed", t)
        }
    }

    override fun onHomeAttached(launcher: Activity) {
        // blur-gap：insets 可能在上一次 dispatch 里给本视图塞过 padding，进来先清一次
        clearSystemBarPadding()        // ---- 复用路径幂等：只把生命周期推回 RESUMED，绝不重复挂内容 ----
        // perf3：复用分支同时承担"退后台恢复"—— Launcher.onResume 必经此处。
        // 此前只处理 STARTED→RESUMED；新增 CREATED（onHomePaused 推到 STOP 后）
        // 的 ON_START 补链。状态已 RESUMED 时两次 handleLifecycleEvent 均为 no-op。
        if (contentInstalled) {
            try {
                if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                }
                if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                }
                // notif-burst：回前台先把后台积压的桥快照一次性应用，再向模块进程拉全量 ——
                // 否则冻结期间逐条 deliver 的通知快照会在桌面首帧后继续回放历史。
                homeViewModel?.onHostResumed()
                // pin 快捷方式补同步：应用内"添加到主屏幕" → AddItemActivity 关闭 → 回桌面
                // 走本复用分支。MIUI 的 accept 链路不一定触发旁听 hook，这里按公开
                // FLAG_MATCH_PINNED 拉一次（幂等），保证快捷方式立刻出现在应用列表。
                homeViewModel?.syncPinnedShortcuts()
                // screen-rotation：复用路径补对齐一次宿主 orientation（MIUI 可能自复位），幂等
                homeViewModel?.applyScreenRotation(launcher)
            } catch (t: Throwable) {
                ModLog.e("GraceHomeView re-attach sync failed", t)
            }
            return
        }
        contentInstalled = true
        heartbeatReceived = false

        // ---- 持久化熔断检查（模块包版本/安装时间变更自动清零；连崩超阈值永久降级）----
        // hotfix（fuse-stamp）：清零键升级为 versionCode + lastUpdateTime 双键 ——
        // hotfix（fuse-stamp-2）：双键的取值包修正为【模块包】。旧实现取
        // launcher.packageName（宿主 com.miui.home），宿主 versionCode 与
        // lastUpdateTime 装模块 APK 永不变化 → 清零分支永不命中 → KEY_GRACE_DEAD
        // 一旦置位永久无法自愈（真机日志实锤 failures=3 恒定不归零）。
        // 本块仅在首次装内容时执行（复用路径提前 return），两次 getPackageInfo
        // binder 查询无性能顾虑。
        // 宿主包查询保留：sHostVersionCode 的宿主语义不变（见 companion 注释）。
        val hostStamp = runCatching {
            val info = launcher.packageManager.getPackageInfo(launcher.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
            sHostVersionCode = code
            code to info.lastUpdateTime
        }.getOrDefault(0 to 0L)
        val (versionCode, installStamp) = runCatching {
            val info = launcher.packageManager.getPackageInfo(MODULE_PACKAGE, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
            code to info.lastUpdateTime
        }.getOrElse { t ->
            // 查模块包信息失败（极罕见）：回落宿主原值，绝不让清零逻辑本身抛异常
            // （契约 M7 宿主零崩溃）。宿主值恒定 → 不会误触发清零，熔断保持。
            ModLog.e("GraceHomeView module package info failed -> fallback host stamp (fuse kept)", t)
            hostStamp
        }
        val failures = ModePrefs.onGraceComposeMountAttempt(launcher, versionCode, installStamp)
        if (ModePrefs.isGraceComposeDead(launcher) || failures > ModePrefs.GRACE_MAX_FAILURES) {
            ModLog.e("GraceHomeView degrade: compose mount failures=$failures"
                    + " -> permanent placeholder fallback (desktop safety first)", null)
            ModePrefs.markGraceComposeDead(launcher)
            installFallback(launcher)
            return
        }

        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            // 挂载前落 pending：进程若在心跳前死亡，此标记跨重启存活 → 熔断计数
            ModePrefs.markGraceComposePending(launcher)

            // P1（B1.3）：宿主 Activity 不是 ComponentActivity，viewModels() 委托不可用，
            // 手动构造并以参数传入 Composable；shutdown 在 onHomeDetached 显式调用。
            val viewModel = GraceHomeViewModel(launcher.applicationContext as android.app.Application)
            homeViewModel = viewModel
            // screen-rotation：设置流 → 宿主 Activity.requestedOrientation（VM 内部全 catch，M7）
            viewModel.bindScreenRotation(launcher)

            val view = FullBleedComposeView(ModuleResourceBridge.wrap(launcher)).apply {
                // 根因修复：自托管 Recomposer。绝不触发 windowRecomposer()
                // （其工厂从宿主窗口根视图找 LifecycleOwner，必抛）
                setParentCompositionContext(createRecomposer())
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                // setContent 扩展对 AbstractComposeView 同样可用（内部走 Content() 槽）
                content = { GraceHomeRoot(viewModel, onComposeAlive = { onHeartbeat(launcher) }, hostActivity = mLauncher) }
            }
            composeView = view
            try {
                addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            } catch (t: Throwable) {
                // 半死视图立即摘除：残缺组合进入宿主帧管线必杀进程
                try {
                    removeView(view)
                } catch (ignored: Throwable) {
                }
                composeView = null
                throw t
            }

            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            ModLog.i("GraceHomeView attached: Compose P0 skeleton live (self-hosted recomposer)")
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView onHomeAttached failed", t)
            onMountFailed(launcher)
        }
    }

    /**
     * 永远不接受 padding / insets 的 ComposeView（blur-gap 专修，语义见 clearSystemBarPadding）。
     * ComposeView 本身是 final → 落到它的开基类 AbstractComposeView（setContent 对它同样可用）。
     */
    private class FullBleedComposeView(context: Context) : AbstractComposeView(context) {
        var content: (@Composable () -> Unit)? = null

        @Composable
        override fun Content() {
            content?.invoke()
        }

        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
            if (left != 0 || top != 0 || right != 0 || bottom != 0) {
                ModLog.i("ComposeView setPadding blocked: $left,$top,$right,$bottom")
            }
            super.setPadding(0, 0, 0, 0)
        }

        override fun fitSystemWindows(insets: android.graphics.Rect?): Boolean = true
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        if (left != 0 || top != 0 || right != 0 || bottom != 0) {
            ModLog.i("GraceHomeView setPadding blocked: $left,$top,$right,$bottom")
        }
        super.setPadding(0, 0, 0, 0)
    }

    /**
     * blur-gap 根因闸门：宿主（DecorView/DragLayer）在模式切换后会把状态栏 insets
     * 往下 dispatch，View 默认实现是 `setPadding(top = statusBarHeight)` 并把可用高度
     * 减掉同样数值 —— Compose 根因此只有 2296 高（窗口 2400），桌面整块下移 104px，
     * 抽屉模糊壁纸/遮罩盖不住状态栏条带。
     * 这里消费掉 insets（不让它继续下发/生效），但绝不改 padding：
     * 系统栏排版由 Compose 侧按 safeDrawing 自行处理。
     */
    override fun fitSystemWindows(insets: android.graphics.Rect?): Boolean = true

    /** 清掉历史累积的 padding（本视图 + ComposeView），保证内容铺满整窗。 */
    override fun clearSystemBarPadding() {
        try {
            if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
                ModLog.i("GraceHomeView clear padding=" + paddingLeft + "," + paddingTop + "," +
                    paddingRight + "," + paddingBottom)
                setPadding(0, 0, 0, 0)
            }
            composeView?.let { v ->
                if (v.paddingLeft != 0 || v.paddingTop != 0 || v.paddingRight != 0 || v.paddingBottom != 0) {
                    ModLog.i("ComposeView clear padding=" + v.paddingLeft + "," + v.paddingTop + "," +
                        v.paddingRight + "," + v.paddingBottom)
                    v.setPadding(0, 0, 0, 0)
                }
            }
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView clearSystemBarPadding failed", t)
        }
    }

    /**
     * notif-burst：桌面可见性第二通道（不依赖 Launcher.onPause hook 命中）。
     *
     * hook 5b 在部分宿主版本上找不到目标方法（安全降级为"永不 onPause"），此时
     * 只靠 lifecycle 无法判断前后台，桥快照会在退后台期间继续逐条落 state。改为
     * 同时听 View 层的聚合可见性：窗口可见性由系统直接 dispatch，与宿主方法签名
     * 无关。两条通道都调用同一对方法（幂等），先到者生效。
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        try {
            if (isVisible) homeViewModel?.onHostResumed() else homeViewModel?.onHostPaused()
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView onVisibilityAggregated sync failed", t)
        }
    }

    /**
     * perf3（功耗专项）：Launcher.onPause 同步 —— 自定义桌面退后台。
     * 生命周期推到 STOPPED：HomeScreen / TimeText 的时钟循环（repeatOnLifecycle
     * STARTED 包裹）整体挂起、widget 宿主 stopListening（rememberWidgetHost 观察
     * ON_START/ON_STOP）—— 桌面在后台期间零周期唤醒。回桌面由 onResume 路径的
     * onHomeAttached 复用分支推回 RESUMED（CREATED 分支补 ON_START）。
     * hook 5b 未命中的宿主版本上本方法不会被调用，行为等同旧版（安全降级）。
     */
    override fun onHomePaused() {
        try {
            // notif-burst：先标记后台（桥快照只滚动不落 state），再推生命周期。
            homeViewModel?.onHostPaused()
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView onHomePaused failed", t)
        }
    }

    /**
     * 自托管 Recomposer：官方 windowRecomposer 同款 [AndroidUiDispatcher.CurrentThread]。
     *
     * 【scrub 残留根因（装机：快速滑字母条时其他字母应用行残留）】
     * 旧实现 `Dispatchers.Main + DefaultMonotonicFrameClock`：DefaultChoreographerFrameClock
     * 的帧回调经 CancellableContinuation.resume 被 Dispatchers.Main 排成 Handler 任务，
     * 在整帧 doFrame（含 measure/layout/draw）【之后】才执行 → 重组滞后一帧。
     * 而 LazyList 的 measure（requestScrollToItem 消费跳转 + 新窗口行组合）跑在当帧
     * traversal，用的是上一帧的"区段隐藏"组合结果（AppDrawerScreen.retainItemSpace 的
     * visible 是组合期闭包）→ 快速 scrub 时每帧都是"跳到新区段 + 按旧字母隐藏"，
     * 旧字母的行残留/新行缺失。
     * AndroidUiDispatcher 的 dispatchCallback 是 Choreographer.FrameCallback，帧回调内
     * trampoline 同步排空队列 → 重组在当帧 traversal 之前完成，跳转与隐藏同帧一致
     * （上游独立 Activity 走 windowRecomposer 天然无此问题，本类自托管必须对齐）。
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun createRecomposer(): Recomposer {
        val context = AndroidUiDispatcher.CurrentThread
        val scope = CoroutineScope(SupervisorJob() + context)
        val rec = Recomposer(context)
        scope.launch { rec.runRecomposeAndApplyChanges() }
        recomposerScope = scope
        return rec
    }

    /** 首帧绘制完成后的心跳（GraceHomeRoot 在 withFrameNanos 之后回调） */
    private fun onHeartbeat(launcher: Activity) {
        if (heartbeatReceived) return
        heartbeatReceived = true
        ModePrefs.onGraceComposeHeartbeat(launcher)
        ModLog.i("GraceHomeView heartbeat: first frame drawn OK, compose alive")
    }

    /** 挂载链路内任何失败：摘除 Compose 视图 + 计入熔断 + 降级占位视图 */
    private fun onMountFailed(launcher: Activity) {
        try {
            composeView?.let { v ->
                try {
                    removeView(v)
                } catch (ignored: Throwable) {
                }
            }
            composeView = null
            releaseRecomposer()
            homeViewModel?.shutdown()
            homeViewModel = null
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView cleanup after failure failed", t)
        }
        ModePrefs.onGraceComposeMountFailure(launcher)
        installFallback(launcher)
    }

    /** 降级兜底：原生占位视图（纯 View，零 Compose 依赖），保证桌面可用 */
    private fun installFallback(launcher: Activity) {
        if (fallbackView != null) return
        try {
            val fb = PlaceholderHomeView(launcher)
            fallbackView = fb
            addView(
                fb,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            fb.onHomeAttached(launcher)
            ModLog.i("GraceHomeView fallback placeholder installed")
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView installFallback failed", t)
        }
    }

    private fun releaseRecomposer() {
        recomposerScope?.cancel()
        recomposerScope = null
    }

    override fun onHomeDetached() {
        try {
            // 正常卸载（模式切换/桌面重建）清 pending，防止熔断误计
            if (!heartbeatReceived) {
                ModePrefs.clearGraceComposePending(mLauncher)
            }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            composeView?.disposeComposition()
            composeView = null
            releaseRecomposer()
            // P1：手动构造的 ViewModel 不走 onCleared()，receiver/协程在此显式回收
            homeViewModel?.shutdown()
            homeViewModel = null
            hostViewModelStore.clear()
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            ModLog.i("GraceHomeView detached: composition disposed, recomposer cancelled, store cleared")
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView onHomeDetached failed", t)
        }
    }

    /**
     * P2：Home 键回桌面（底座在 Launcher.onNewIntent 主意图时回调）——转发给
     * 路由层复位两态 UI（关抽屉/搜索），对齐原版 returnHomeRequests。
     * hotfix return-anim：Intent 原样透传给 VM → 路由 → LauncherAppTransitions
     * （返回动画需要 Quickstep 注入的 GestureNavContract extra；null = 已在桌面路径）。
     */
    override fun onHomeIntent(intent: Intent?) {
        try {
            homeViewModel?.onHomeIntent(intent)
        } catch (t: Throwable) {
            ModLog.e("GraceHomeView onHomeIntent failed", t)
        }
    }
}
