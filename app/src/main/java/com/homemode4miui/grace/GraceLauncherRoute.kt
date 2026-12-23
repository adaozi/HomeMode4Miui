/*
 * P4 路由 —— 升级自 P2 两态路由，裁剪自 GraceLauncher v1.1.4（GPL-3.0，
 * https://github.com/Galaxy-rio/GraceLauncher），参考 ui/LauncherScreen.kt（LauncherScreen）。
 *
 * P4 新增（PORTING_GraceLauncher.md B4.1–B4.3）：
 *   - rememberWidgetHost() + LocalWidgetHost provides（widget 生命周期随自托管
 *     LifecycleOwner：ON_START startListening / ON_STOP stopListening）
 *   - LauncherOverlay 弹层编排（ShortcutPopup reveal morph + HomeWidgetPanel），
 *     同窗口实现（见 HomeSheets.kt 替换说明），hotfix2 的 Popup 窗口规则不适用
 *   - AppRowGestures 接线：onPrepare 预取快捷方式 / onDrag 拖拽 reveal / onLaunchAt
 *     图标位启动（P5 前等同 onLaunchApp）
 *   - editingHome 编辑态（时钟长按菜单 → Move widget 进入；FAB 变完成键退出）；
 *     HomeScreen 接 onTopOffsetChange/onWidgetHeightChange 落 Room homeLayout
 *   - WidgetPicker 全屏浮层（原版 WidgetSetupActivity 裁剪，见 WidgetPicker.kt 头注）
 *   - Home 键回桌面复位扩展至 overlay/editingHome/picker
 *
 * 仍裁剪（对齐原版 LauncherScreen）：BackHandler/PredictiveBackHandler（宿主非
 *   ComponentActivity）；WallpaperBlur/dim/homeScrim（设置项随 C 组）；graceButton
 *   配置化（FAB 固定搜索/编辑完成双态）；LauncherActions 全家 → GracePopupActions。
 */
package com.homemode4miui.grace

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import android.app.Activity
import androidx.compose.ui.geometry.Rect
import android.widget.Toast
import androidx.core.graphics.drawable.toBitmap
import com.homemode4miui.R
import com.homemode4miui.bridge.GraceBridge
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance
import com.homemode4miui.grace.GraceButtonTransitionState
import com.homemode4miui.grace.WallpaperEffectLayers
import com.homemode4miui.grace.rememberResolvedWallpaperTint
import com.homemode4miui.grace.rememberWallpaperBlurBitmap
import com.homemode4miui.grace.WindowWallpaperBlurEffect
import com.homemode4miui.util.ModLog
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherShortcut
import com.galaxyrio.gracelauncher.data.weather.WeatherStatus
import com.galaxyrio.gracelauncher.platform.AppLaunchTransition
import com.galaxyrio.gracelauncher.platform.LauncherAppTransitions
import com.galaxyrio.gracelauncher.ui.GracePopupActions
import com.galaxyrio.gracelauncher.ui.components.AlphabetRail
import com.galaxyrio.gracelauncher.ui.components.AppRowGestures
import com.galaxyrio.gracelauncher.ui.components.LauncherLayout
import com.galaxyrio.gracelauncher.ui.components.LocalAppTransitions
import com.galaxyrio.gracelauncher.ui.components.LocalHomeAnimationTarget
import com.galaxyrio.gracelauncher.ui.components.rememberLauncherSystemBars
import com.galaxyrio.gracelauncher.ui.components.stableStatusBarInset
import com.galaxyrio.gracelauncher.ui.components.statusBarContentFade
import com.galaxyrio.gracelauncher.ui.drawer.AppDrawerScreen
import com.galaxyrio.gracelauncher.ui.drawer.AppListModel
import com.galaxyrio.gracelauncher.ui.home.HomeScreen
import com.galaxyrio.gracelauncher.ui.home.rememberMediaAlbumContainerColor
import com.galaxyrio.gracelauncher.data.IconDesign
import com.galaxyrio.gracelauncher.ui.overlays.AgendaIntents
import com.galaxyrio.gracelauncher.ui.overlays.AgendaSheet
import com.galaxyrio.gracelauncher.ui.overlays.FavoritesScreen
import com.galaxyrio.gracelauncher.ui.overlays.FolderPopup
import com.galaxyrio.gracelauncher.ui.overlays.IconPackPanel
import com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlay
import com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlays
import com.galaxyrio.gracelauncher.ui.overlays.openGraceSettingsInModule
import com.galaxyrio.gracelauncher.ui.overlays.PopupEntry
import com.galaxyrio.gracelauncher.ui.overlays.ShortcutRevealState
import com.galaxyrio.gracelauncher.ui.overlays.WidgetToggle
import com.galaxyrio.gracelauncher.ui.search.AppSearchScreen
import com.galaxyrio.gracelauncher.ui.theme.wallpaperTint
import com.galaxyrio.gracelauncher.ui.theme.rememberWallpaperBlurAvailable
import com.galaxyrio.gracelauncher.ui.widgets.LocalWidgetHost
import com.galaxyrio.gracelauncher.ui.widgets.WidgetPicker
import com.galaxyrio.gracelauncher.ui.widgets.rememberWidgetHost
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun GraceLauncherRoute(viewModel: GraceHomeViewModel, hostActivity: Activity? = null) {
    // hotfix9：activity-compose 1.13 的 BackHandler 组合期硬校验 ——
    // LocalNavigationEventDispatcherOwner / LocalOnBackPressedDispatcherOwner 双缺省
    // 直接 IllegalStateException（P2"宿主非 ComponentActivity BackHandler 不可用"的
    // 字节码级根因）。provide no-op owner 保证 BackHandler 可组合；宿主返回语义 =
    // Home 键复位，不经 dispatcher，注册的回调永不触发（见 HostBackPressedDispatcherOwner）。
    val hostLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val backDispatcherOwner = remember(hostLifecycleOwner) {
        HostBackPressedDispatcherOwner(hostLifecycleOwner.lifecycle)
    }
    // 上游同步 v1.1.8：LocalListAppearance 全局提供（行标签字号/字体/颜色、名字可见性；
    // 对齐上游 LauncherScreen 根 provider 位置）。
    // 2026-11-15 perf：只订阅 settings 子流并去重 —— 原实现 collectAsState 整个 uiState，
    // 通知/媒体/时钟等高频字段每次变化都会让根 Composable 重组，且 provider 值被判为
    // 「已变化」→ 所有读 LocalListAppearance/LocalFontLibrary 的组件跟着重组。
    val settingsState = remember(viewModel) {
        viewModel.uiState.map { it.settings }.distinctUntilChanged()
    }.collectAsState(initial = viewModel.uiState.value.settings)
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides backDispatcherOwner,
        com.galaxyrio.gracelauncher.ui.components.LocalListAppearance provides settingsState.value.listAppearance,
        // 上游同步 v1.1.8 S5：字体库全局提供（桌面文本回退链 + 设置页预览共用）
        com.galaxyrio.gracelauncher.ui.theme.LocalFontLibrary provides settingsState.value.fontLibrary,
        // 装机实测（2026-12-08）：设置页关掉「允许触感反馈」桌面仍震。
        // 写入侧早已齐（ProductivitySettings 的 allow_haptics 开关 → updateSettings →
        // 桥 allowHapticFeedback 增量 → 宿主 Room → 本处读值），但**消费侧
        // 多数直接取 LocalHapticFeedback.current**，绕过了 allowHapticFeedback：
        //   · ui/components/AlphabetRail.kt:137（抽屉字母条 scrub）
        //   · ui/components/GraceButton.kt:80（按钮手势）
        //   · ui/home/HomeScreen.kt:319 blockHaptics（长按）
        //   · ui/overlays/ShortcutPopup.kt:245 / ItemSelectionScreen.kt:200（弹层）
        // 这些文件分属禁改区/多批已改文件，逐个改签名要同步调用点、风险高。
        // 改为在路由根部整体覆写 LocalHapticFeedback —— 上游 ui/theme/LauncherHaptics.kt
        // 的 rememberLauncherHaptics(enabled) 正是为此存在（"launcher 可禁用，但绝不覆盖
        // 系统选择"）。它在**外层作用域**求值（读的是平台默认 HapticFeedback，不会自引用），
        // 子树内所有 LocalHapticFeedback.current 一次性全部受 allowHapticFeedback 门禁；
        // 已显式传 hapticsEnabled 的调用点（widget 拖拽等）双重门禁无副作用。
        androidx.compose.ui.platform.LocalHapticFeedback provides
            com.galaxyrio.gracelauncher.ui.theme.rememberLauncherHaptics(settingsState.value.allowHapticFeedback)
    ) {
        GraceLauncherRouteContent(viewModel, hostActivity)
    }
}

@Composable
private fun GraceLauncherRouteContent(viewModel: GraceHomeViewModel, hostActivity: Activity?) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val launchView = LocalView.current
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    /** v2.9.141：待确认移除的快捷方式（长按抽屉里的快捷方式项）。 */
    var shortcutToRemove by remember { mutableStateOf<LauncherApp?>(null) }
    // scrubfix：保留原始 MutableState —— AppDrawerScreen 的 placement 块要实时读它
    // （retainItemSpace liveVisible），重组滞后一帧也能当帧隐藏/显示。
    val selectedLetterState = remember { mutableStateOf<String?>(null) }
    var selectedLetter by selectedLetterState
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var overlay by remember { mutableStateOf<LauncherOverlay?>(null) }
    // 上游同步 v1.1.8 S4：Grace Button 过渡状态机（原版 LauncherScreen.kt:519-606）
    // S4 上游同步：GraceButton 过渡状态机收编 holder（v2.9.45-refactor3，语义见该类头注）
    val buttonState = remember { GraceButtonTransitionState() }
    var editingHome by rememberSaveable { mutableStateOf(false) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    // folders 阶段（hotfix folders2）：非 null = 设置页 ADD_POPUP_WIDGET 请求的弹层 widget
    // picker（WidgetPicker 复用，onSelect 落 app_popups 而非 homeLayout）
    var popupPickerOwner by rememberSaveable { mutableStateOf<String?>(null) }
    // hotfix folders3：弹层 widget 添加成功后的回弹语义（原版同进程：WidgetSetupActivity
    // 结束后弹层仍开着、新 widget 即时可见）。popupWidgetReturn = 待回弹的 ownerKey；
    // lastFolderAnchor = 最近一次打开文件夹弹层的锚点（reveal morph 复位用）。
    var popupWidgetReturn by rememberSaveable { mutableStateOf<String?>(null) }
    var lastFolderAnchor by rememberSaveable { mutableStateOf<Rect?>(null) }
    val searchQuery = rememberTextFieldState()
    // P4：收藏增删弹层附加行（label 主树预解析；ShortcutPopup 为同窗口实现，
    // stringResource 本身安全，统一预解析保持与 P1/P2 文案注入同构）
    val removeFromFavoritesLabel = stringResource(R.string.remove_from_favorites)
    val addToFavoritesLabel = stringResource(R.string.add_to_favorites)
    val editFavoritesLabel = stringResource(R.string.edit_favorites)
    // P6（B6.3）：通知附加行文案（主树预解析）
    val notificationOpenLabel = stringResource(R.string.notification_open)
    val notificationDismissLabel = stringResource(R.string.notification_dismiss)

    // hotfix7：抽屉字母列表 = appListApps（原版 LauncherViewModel 语义：隐藏应用只
    // 影响字母列表，favorites/其余表面用全量 apps）
    // 上游同步 v1.1.8 S8a：工作资料文件夹进抽屉（无 managed profile 时恒 null，抽屉零变化）
    var workExpanded by rememberSaveable { mutableStateOf(false) }
    // 2026-11-15 perf：appListApps / workFolder / workApps 都是 UiState 上的 get() 计算属性，
    // 每次**访问**都会全量重算（appListApps 内含 O(savedShortcuts×apps) 查找 + 两次全量过滤）。
    // 原 remember 的 key 里直接写了 state.appListApps，块内又读一次 —— 每次重组至少算 3 次；
    // 桌面每秒有多次重组（时钟/媒体/通知），这是可测量的主线程开销。
    // 改为：key 只用源字段（全是引用读取），派生值只在源变化时算一次。
    val appListApps = remember(
        state.apps, state.savedShortcutApps, state.shownShortcutKeys, state.shortcutIcons,
        state.folders, state.hiddenAppKeys, state.settings.workProfile, state.workProfiles,
        state.appLoadFailed,
    ) { state.appListApps }
    // ---- G-3 / G-10 / G-16（2026-12-20）：抽屉完整模型（对齐上游 1.3.1 LauncherScreen:712-755）----
    // 类别区（headphones + 当前分钟/星期门控）、最近安装文件夹（Grace 区，showRecentlyInstalled 门控）、
    // 私密空间文件夹（supported + user 存在才显示；成员数据模块暂缺 → 空文件夹行）、
    // AppListLayout 区块顺序（showGraceLauncher 已含在 orderedKeys）、usageRanking 排序。
    val modelTick = com.galaxyrio.gracelauncher.ui.components.rememberMinuteTick()
    val modelTime = remember(modelTick) { modelTick.atZone(java.time.ZoneId.systemDefault()) }
    val modelHeadphones = com.galaxyrio.gracelauncher.ui.home.rememberHeadphonesConnected().value
    val privateSpaceController = remember(context) {
        runCatching { com.galaxyrio.gracelauncher.platform.PrivateSpaceController.get(context) }
            .onFailure { ModLog.e("GraceLauncherRoute: PrivateSpaceController unavailable", it) }.getOrNull()
    }
    val fallbackPrivateSpaceState = remember {
        kotlinx.coroutines.flow.MutableStateFlow(com.galaxyrio.gracelauncher.platform.PrivateSpaceState())
    }
    val privateSpaceState = (privateSpaceController?.state ?: fallbackPrivateSpaceState).collectAsState().value
    val recentFolderName = stringResource(R.string.recently_installed)
    val model = remember(
        appListApps, state.folders, state.settings, state.apps, state.favoriteOrder,
        state.savedShortcutApps, state.shownShortcutKeys, state.notifications,
        state.hiddenAppKeys, state.workProfiles, state.workProfileApps, state.usage,
        workExpanded, privateSpaceState, modelHeadphones, modelTime, recentFolderName,
    ) {
        // 上游同步 v1.1.9（LauncherScreen.workApps 对齐）：工作资料行同样排除 effective 隐藏
        val workApps = state.workProfileAppsOrdered.filterNot { it.key in state.effectiveHiddenAppKeys }
        val launcher = state.toLauncherUiState()
        val privateFolder = launcher.privateFolder.takeIf {
            state.settings.privateSpace.enabled &&
                state.settings.privateSpace.display != com.galaxyrio.gracelauncher.data.PrivateSpaceDisplay.NormalApp &&
                privateSpaceState.supported && privateSpaceState.user != null
        }
        val recentFolder = launcher.recentlyInstalledFolder(recentFolderName)
            .takeIf { state.settings.listAppearance.showRecentlyInstalled }
        val usageRanking = state.usage.ranking.takeIf {
            state.settings.digitalWellbeing.enabled && state.settings.digitalWellbeing.sortApps && state.usage.hasAccess
        }.orEmpty()
        val categories = launcher.appCategories
        val categoryMembers = categories.associate { category ->
            category.key to launcher.categoryItems(category).mapNotNull(launcher::findItem)
        }
        AppListModel(
            appListApps, state.folders,
            privateFolder = privateFolder, privateExpanded = false, privateApps = emptyList(),
            recentlyInstalledFolder = recentFolder,
            workFolder = state.workFolder, workExpanded = workExpanded, workApps = workApps,
            usageRanking = usageRanking,
            appList = state.settings.listAppearance.appList,
            categories = categories, categoryItems = categoryMembers,
            headphones = modelHeadphones, minuteOfDay = modelTime.hour * 60 + modelTime.minute,
            dayOfWeek = modelTime.dayOfWeek,
        )
    }
    val drawerState = rememberLazyListState()
    // 过渡生命周期：退后台清未决过渡（已提交锁屏保留黑场直至亮屏）；回前台清残留
    val routeLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(routeLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            buttonState.onLifecycleEvent(event)
        }
        routeLifecycle.addObserver(observer)
        onDispose { routeLifecycle.removeObserver(observer) }
    }
    androidx.compose.runtime.LaunchedEffect(buttonState.transition) {
        val transition = buttonState.transition ?: return@LaunchedEffect
        transition.animate()
        if (transition.action != com.galaxyrio.gracelauncher.data.GraceButtonAction.LockScreen) {
            buttonState.clear()
        } else {
            // 先让 Compose 提交全黑末帧再请求锁屏，否则清屏瞬间漏出一帧亮 HOME 画面
            androidx.compose.runtime.withFrameNanos { }
            androidx.compose.runtime.withFrameNanos { }
            if (!routeLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                buttonState.clear()
                return@LaunchedEffect
            }
            transition.lockCommitted = true
            // 模块适配：锁屏动作走 MIUI 原生 toggle 广播（逆向复刻）优先，root/无障碍兜底
            com.galaxyrio.gracelauncher.platform.GraceSystemActions.perform(
                context, com.galaxyrio.gracelauncher.data.GraceButtonTarget(
                    com.galaxyrio.gracelauncher.data.GraceButtonAction.LockScreen))
            // 部分 OEM 接受动作但不执行：1.5s 后若屏幕仍亮且未锁，撤遮罩并提示
            kotlinx.coroutines.delay(1_500)
            val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            val km = context.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            if (!transition.leftForeground && pm?.isInteractive == true && km?.isKeyguardLocked == false) {
                buttonState.clear()
                android.widget.Toast.makeText(context, context.getString(
                    com.homemode4miui.R.string.grace_action_unavailable), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    val searchAlpha by animateFloatAsState(if (searchOpen) 1f else 0f,
        if (buttonState.instantEntrance || buttonState.searchTransition != null) androidx.compose.animation.core.snap() else tween(210), label = "searchFade")
    androidx.compose.runtime.LaunchedEffect(searchOpen, drawerOpen) {
        if (!searchOpen && !drawerOpen) buttonState.clearInstantEntrance()
    }
    // 上游同步 1.2.0（S7）：主页/抽屉切换改为「抬升 + 淡出」（260ms FastOutSlowIn），
    // 取代原来的纯 alpha 交叉淡入（tween 110）。HomeListMotion 的 x = 透明度、y = 抬升量。
    val homeListMotion = remember { com.galaxyrio.gracelauncher.ui.components.HomeListMotion(drawerOpen) }
    androidx.compose.runtime.LaunchedEffect(drawerOpen) {
        homeListMotion.animateTo(drawerOpen)
        // v2.9.141 快捷方式实时刷新：抽屉是快捷方式主要可见面 —— 每次打开都对账一次
        // 系统 pinned 集合（用户在原生桌面/其他应用里删掉的快捷方式不会残留在列表里）。
        // 一次 binder 查询 + 少量图标解码，成本可忽略。
        if (drawerOpen) viewModel.syncPinnedShortcuts()
    }
    val drawerAlpha = homeListMotion.drawer.value.x
    val homeLift = homeListMotion.home.value.y
    val drawerLift = homeListMotion.drawer.value.y
    val pageLiftDistance = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
    val widgetHost = rememberWidgetHost()
    val widgetPickerBusy by viewModel.widgetPickerBusy.collectAsState()
    val widgetProviders by viewModel.widgetProviders.collectAsState()

    // ---- P6（B6.x）附属特性状态 ----
    val iconPacks by viewModel.iconPacks.collectAsState()
    val hostContext = LocalHostContext.current
    // B6.2：天气渲染判定（原版语义：开关开 + 设置加载完成 + 快照就绪）
    val weatherReady = state.settings.weatherEnabled &&
        state.weather.status == WeatherStatus.Ready && state.weather.snapshot?.current != null
    // B6.5：私密空间探测（懒触发即可，纯本地调用）

    /**
     * hotfix3：通知监听授权引导 —— 打开【模块 App 主入口】（MainActivity），在模块
     * 自己的 Activity 里再进系统设置页。历史：
     *   hotfix1 Application+NEW_TASK → MIUI 上设置页秒退；
     *   hotfix2 宿主 Activity 同 task 启动 → startActivity 调用成功但页面被系统
     *   静默拦截（无异常抛出的 BAL 拦截，诊断日志实锤：resolved 正确仍不出现）；
     *   hotfix3 = 原版 GraceLauncher 架构：桌面启动其他应用主入口（LAUNCHER intent）
     *   是桌面本职工作永不被拦；模块前台 Activity 再开设置页是标准路径。
     */
    fun openMediaAccessSettings() {
        runCatching {
            val launch = hostContext.packageManager.getLaunchIntentForPackage(GraceBridge.PACKAGE_MODULE)
            if (launch != null) {
                (hostActivity ?: hostContext).startActivity(launch)
                Toast.makeText(context, R.string.media_access_module_hint, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, R.string.media_access_module_hint, Toast.LENGTH_LONG).show()
            }
        }.onFailure { error ->
            ModLog.e("openMediaAccessSettings failed", error)
            Toast.makeText(context, R.string.media_access_module_hint, Toast.LENGTH_LONG).show()
        }
    }

    // ---- P5（B5.1/B5.2）：启动动画 ----
    // 中枢持有宿主 Activity 引用 + 组合级协程作用域（onHomeDetached dispose composition
    // 时随组合取消，与自托管生命周期对齐）。capture 失败/无 Activity 时降级为
    // makeScaleUpAnimation（无 thumbnail）或纯 startMainActivity（bounds == null），
    // 启动本身永远可达成（砍功能不砍体验）。
    val scope = rememberCoroutineScope()
    val appTransitions = remember(hostActivity) { hostActivity?.let { LauncherAppTransitions(it, scope) } }

    // ---- hotfix3 → hotfix5：壁纸模糊 ----
    // 逐字对齐原版两处：LauncherScreen.kt:710-715（半径 = blurWallpaper ? radius.dp *
    // wallpaperEffectVisibility : 0）+ LauncherAppearance.kt:104-124（WallpaperBlur）。
    // hotfix5 根因：hotfix3 把 radius 的 **dp 数值直接当 px** 传给 setBackgroundBlurRadius
    // （默认 16px ≈ 3.6dp@440dpi），模糊强度被压到肉眼不可见 —— 原版 WallpaperBlur 内部
    // 先 with(LocalDensity) roundToPx() 再 coerce(0,150)，必须补回量纲转换。
    // ① 归宿主 DecorView：必须打在 hostActivity 原窗口上——grace 桌面的 LocalContext 是
    //    模块包装 context（GraceHomeRoot 覆盖），原版 (context as? Activity) 在此必 null；
    // dimfix：全屏表面集合与 searching 判定上移到壁纸效果可见度之前（原版
    // LauncherScreen.kt:530/534 定义顺序本就在 wallpaperEffectVisibility 之前）
    val searching = searchOpen
    // hotfix8：编辑收藏全屏页计入 fullScreen（原版 LauncherScreen.kt:534）
    // folders 阶段：文件夹弹层同窗全屏（原版 LauncherScreen.kt:534 fullScreen 集合）
    val fullScreen = searchOpen || pickerOpen || overlay is LauncherOverlay.Favorites ||
        overlay is LauncherOverlay.Folder
    // dimfix：壁纸效果可见度三分支（原版 LauncherScreen.kt:710-714
    // wallpaperEffectVisibility）：搜索时随 searchAlpha 渐入（搜索页壁纸遮罩/模糊），
    // 其余全屏浮层（picker/Favorites/Folder）为 0，平时随抽屉可见度。
    // hotfix6 误简化为恒等于 drawerAlpha —— 搜索页壁纸效果整体缺失（装机截图实锤：
    // 搜索页壁纸清晰无遮罩）。无 predictive back（宿主非 ComponentActivity），
    // 原版 searchAlpha * (1f - backProgress) 中 backProgress 恒 1，直接用 searchAlpha。
    val wallpaperEffectAlpha = when {
        searching -> searchAlpha
        fullScreen -> 0f
        else -> drawerAlpha
    }
    val wallpaperBlurOn = state.settings.blurWallpaper
    val wallpaperBlurRadius = state.settings.wallpaperBlurRadius
    val blurAvailable = rememberWallpaperBlurAvailable()
    LaunchedEffect(blurAvailable) {
        ModLog.i("WallpaperBlur crossWindowBlurEnabled=$blurAvailable blur=$wallpaperBlurOn")
    }
    WindowWallpaperBlurEffect(hostActivity, wallpaperBlurOn, wallpaperBlurRadius, wallpaperEffectAlpha)

    // ---- hotfix6：壁纸模糊 fallback（Compose 层壁纸快照模糊）----
    // 装机两轮实测：MIUI home 窗口上 setBackgroundBlurRadius 无效（系统侧静默 no-op，
    // 跨窗口模糊可用性与 MIUI 自身策略相关，宿主窗口无法改变）→ 原版路径降级，
    // 补 Niagara 系启动器通用做法：把系统壁纸取成 Bitmap，抽屉打开时以
    // RenderEffect（Modifier.blur）模糊层淡入覆盖在真实壁纸之上。半径用设置值
    // （0..48dp，与设置页滑杆一致），可见度跟随 wallpaperEffectAlpha —— 与原版
    // "模糊随抽屉渐入"的观感一致；静态壁纸逐像素对齐，动态壁纸降级为快照。
    // 窗口 blur 尝试保留（其他 ROM 上生效时位图层反正完全覆盖，视觉一致）。
    //
    // perf1（功耗/冷启动专项根因修复）：原实现 remember{} 在首组合【主线程】同步
    // 取整屏壁纸 drawable 并 toBitmap（binder + 全分辨率解码，4K 屏可达数十 MB
    // 分配）—— 桌面每次重启的首帧最大单点阻塞，且常驻内存。改为 LaunchedEffect
    // + Dispatchers.IO 异步加载，并按屏幕分辨率缩放（toBitmap(width,height) 内部
    // 按目标尺寸重绘，模糊层视觉细节本被 blur 抹平，1x 屏幕分辨率足够）。
    // 视觉零回退：模糊层初始 wallpaperEffectAlpha=0（抽屉打开才渐入），异步加载
    // 完成前的窗口期内该层本就不可见。
    val wallpaperBlurBitmap = rememberWallpaperBlurBitmap(hostContext, wallpaperBlurOn)

    // ---- hotfix6：壁纸遮罩色（解析收编 WallpaperEffects.rememberResolvedWallpaperTint）----
    val resolvedWallpaperTint = rememberResolvedWallpaperTint(state.settings.listAppearance.wallpaperDimColor)

    // ---- hotfix6：隐藏状态栏（原版 LauncherScreen.kt:581-585 rememberLauncherSystemBars）----
    // 原版语义 = autoHide：平时隐藏、列表下拉到顶/边缘滑唤出、3s 自动回收（BEHAVIOR_DEFAULT
    // 透明栏，非沉浸 scrim）。fullScreen/searching 取本仓的全屏浮层集合（search/picker）。
    // hostWindow 显式传入（主树 LocalContext 是包装 context，原版 as? Activity 必 null）。
    // （dimfix：searching/fullScreen 定义已上移至壁纸效果可见度之前）
    val appearance = LocalLauncherAppearance.current
    val statusBarPull = rememberLauncherSystemBars(
        autoHide = state.settings.hideStatusBar && (!fullScreen || searching),
        darkIcons = appearance.darkText,
        allowPullDown = !fullScreen && !editingHome && overlay == null,
        hostWindow = hostActivity?.window,
    )

    // Home 键回桌面：全部状态复位（对齐原版 returnHomeRequests.collect）
    LaunchedEffect(Unit) {
        viewModel.returnHomeRequests.collect {
            drawerOpen = false
            selectedLetter = null
            searchOpen = false
            overlay = null
            editingHome = false
            pickerOpen = false
            popupPickerOwner = null
            popupWidgetReturn = null
            // P5：对齐原版 onHomeIntent —— 取消进行中的启动 capture（launchJob cancel）
            appTransitions?.close()
        }
    }

    // hotfix2：设置页"移动小部件"命令 → 桌面进入 widget 编辑模式（关弹层，同原版
    // LauncherScreen.moveWidget 的 UI 状态切换，仅入口跨进程经桥命令到达）
    LaunchedEffect(Unit) {
        viewModel.moveWidgetRequests.collect {
            drawerOpen = false
            selectedLetter = null
            searchOpen = false
            overlay = null
            pickerOpen = false
            editingHome = true
        }
    }
    // 上游同步补漏：设置页"添加自定义小组件"（效率页 settings_add_widget 行）→
    // 桌面开 WidgetPicker。原版同进程 = LauncherActions.addWidget 直调；本仓设置页
    // 在模块进程，此前该 action 是 no-op 占位 → 入口点了没反应。对齐桌面端
    // addWidget 语义（单 widget 上限检查 + 预载 providers），复用 ADD_POPUP_WIDGET
    // 同款弹层编排（ADD_WIDGET 命令 → 宿主 engine → 本 collect）。
    LaunchedEffect(Unit) {
        viewModel.addWidgetRequests.collect {
            drawerOpen = false
            selectedLetter = null
            searchOpen = false
            overlay = null
            popupPickerOwner = null
            if (state.settings.homeLayout.hasWidget) {
                Toast.makeText(context, R.string.widget_single_limit, Toast.LENGTH_LONG).show()
            } else {
                viewModel.loadWidgetProviders()
                pickerOpen = true
            }
        }
    }
    // folders 阶段（hotfix folders2）：设置页"添加新的小组件" → 桌面开 WidgetPicker 弹层模式
    LaunchedEffect(Unit) {
        viewModel.addPopupWidgetRequests.collect { ownerKey ->
            drawerOpen = false
            selectedLetter = null
            searchOpen = false
            overlay = null
            editingHome = false
            pickerOpen = false
            popupWidgetReturn = null
            viewModel.loadWidgetProviders()
            popupPickerOwner = ownerKey
        }
    }
    LaunchedEffect(model.letters) {
        if (selectedLetter !in model.letters) selectedLetter = null
    }
    // P4：widget 添加结果反馈（bind/写库失败 Toast，对齐原版 fail()）。
    // hotfix folders3：弹层 widget 模式成功后重开文件夹弹层（原版 WidgetSetupActivity
    // finish 后 launcher 恢复、弹层仍在的最上层语义；folderWidgets 流携带新 widget）。
    LaunchedEffect(Unit) {
        viewModel.widgetSetupResults.collect { success ->
            val returnOwner = popupWidgetReturn
            popupWidgetReturn = null
            if (!success) {
                Toast.makeText(context, R.string.widget_setup_error, Toast.LENGTH_LONG).show()
            } else if (returnOwner != null) {
                val folder = state.folders.firstOrNull { "folder:${it.id}" == returnOwner }
                if (folder != null) {
                    overlay = LauncherOverlay.Folder(folder, lastFolderAnchor ?: Rect.Zero)
                }
                // 文件夹已被删 → 保持桌面（updatePopup 已由 requireExistingFolder 兜底失败 toast）
            }
        }
    }

    val favoriteKeys = remember(state.favoriteOrder) { state.favoriteOrder.toHashSet() }

    /** 对齐原版 LauncherRoute.launchApp：bounds 来自 LauncherRow 的 iconBounds（P5 前 route 丢弃）。 */
    fun launchApp(app: LauncherApp, bounds: Rect? = null) {
        val start: (AppLaunchTransition?) -> Unit = { transition ->
            if (!viewModel.launch(app, transition?.sourceBounds, transition?.options)) {
                Toast.makeText(context, R.string.app_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        if (bounds == null) start(null)
        else if (appTransitions != null) appTransitions.launch(launchView, bounds.toAndroidRect(), start)
        else start(AppLaunchTransition.fromIcon(launchView, bounds.toAndroidRect()))
    }

    // 上游同步 v1.1.8 S3：手势/按钮动作分发（原版 LauncherScreen.performGestureAction 语义，
    // 模块适配：① GraceButtonTransition 英雄动画随 S4；② 无障碍三动作（锁屏/通知栏/快捷设置）
    // 经 GraceSystemActions 本进程三层链执行（原生 → root → 无障碍；SYSTEM_ACTION 跨进程
    // 委派路径已废止删除）；Website/Assistant 宿主进程内直接 startActivity（无需无障碍）。
    val homeGestureRadius = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
    fun performGestureAction(target: com.galaxyrio.gracelauncher.data.GraceButtonTarget,
        origin: com.galaxyrio.gracelauncher.ui.components.GraceButtonOrigin,
        fromButton: Boolean = true) {
        val buttonSettings = state.settings.graceButton
        // S8b 诊断打点：动作执行分流
        com.homemode4miui.util.ModLog.i(
            "GraceButton perform action=" + target.action.name + " key=" + target.itemKey +
            " enabled=" + target.enabled + " active=" + target.active +
            " anim=" + buttonSettings.animationsEnabled + " transition=" + buttonState.active)
        // 审计修缮（CODE_AUDIT_2026-10-16 一-3）：SearchSettings.enabled 此前全仓无读取方
        // —— 设置页「搜索」总开关纯存储，关掉后搜索入口（按钮/手势）照样能开。
        // 门禁放在 markInstantEntrance 之前，避免禁用态还触发英雄过渡。
        if (target.action == com.galaxyrio.gracelauncher.data.GraceButtonAction.Search &&
            !state.settings.searchSettings.enabled) return
        if (!target.active || buttonState.active) return
        buttonState.markInstantEntrance(fromButton, buttonSettings.animationsEnabled, target.action)
        when (target.action) {
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Search -> {
                searchQuery.clearText()
                // 英雄过渡：动画开 + 按钮触发才走遮罩展开（搜索页 snap 全透明等待揭幕）
                if (fromButton && buttonSettings.animationsEnabled)
                    buttonState.begin(com.galaxyrio.gracelauncher.ui.components.GraceButtonTransition(
                        com.galaxyrio.gracelauncher.data.GraceButtonAction.Search, origin,
                        durationMillis = buttonSettings.searchAnimationDurationMs))
                searchOpen = true
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Settings ->
                openGraceSettingsInModule(context, "")
            com.galaxyrio.gracelauncher.data.GraceButtonAction.App,
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Shortcut -> {
                // GraceHomeUiState 无 findItem：apps + savedShortcutApps 双池按键解析
                // （savedShortcutApps = P4 长按弹层保存的快捷方式项，与 Shortcut 动作对应）
                val app = target.itemKey?.let { key ->
                    state.apps.firstOrNull { it.key == key }
                        ?: state.savedShortcutApps.firstOrNull { it.key == key }
                }
                if (app != null) launchApp(app)
                else android.widget.Toast.makeText(context, context.getString(
                    com.homemode4miui.R.string.app_unavailable), android.widget.Toast.LENGTH_SHORT).show()
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Folder -> {
                val folder = state.folders.firstOrNull { it.key == target.itemKey }
                if (folder != null) overlay = LauncherOverlay.Folder(folder, lastFolderAnchor ?: Rect.Zero)
                else android.widget.Toast.makeText(context, context.getString(
                    com.homemode4miui.R.string.folder_unavailable), android.widget.Toast.LENGTH_SHORT).show()
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.AppList -> {
                // 上游同步 v1.1.9（LauncherScreen.kt:877）：抽屉已开时 AppList 手势 no-op
                if (drawerOpen) return
                if (fromButton && buttonSettings.animationsEnabled)
                    buttonState.begin(com.galaxyrio.gracelauncher.ui.components.GraceButtonTransition(
                        com.galaxyrio.gracelauncher.data.GraceButtonAction.AppList, origin,
                        durationMillis = buttonSettings.appListAnimationDurationMs))
                selectedLetter = null
                drawerState.requestScrollToItem(0)
                drawerOpen = true
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.WidgetScreen -> {
                // 上游 1.2.0「Widget Screen」在本模块的落地方式（User 决策 2026-10-21）：
                // 不自绘网格页，直接唤出 MIUI 原生负一屏（personalassistant overlay），
                // 小部件由负一屏自身按传统网格承载。唤出链见 hook/MinusOneEntry：
                // 状态机 goToState(FEED_STATE) 主路径 + LauncherClient.showOverlay 兜底。
                val host = hostActivity ?: com.homemode4miui.MainHook.launcher()
                if (!com.homemode4miui.hook.MinusOneEntry.open(host)) {
                    android.widget.Toast.makeText(context, context.getString(
                        com.homemode4miui.R.string.widget_screen_unavailable),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Agenda -> {
                viewModel.refreshWeather(); viewModel.refreshAgenda()
                overlay = LauncherOverlay.Agenda
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.LockScreen -> {
                // 锁屏走遮罩动画，LaunchedEffect(buttonState.transition) 末帧提交（经桥委派）
                buttonState.begin(com.galaxyrio.gracelauncher.ui.components.GraceButtonTransition(
                    com.galaxyrio.gracelauncher.data.GraceButtonAction.LockScreen, origin,
                    originIsButton = fromButton,
                    animationsEnabled = !fromButton || buttonSettings.animationsEnabled))
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Website,
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Assistant,
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Notifications,
            com.galaxyrio.gracelauncher.data.GraceButtonAction.QuickSettings -> {
                // 通知栏/快捷设置无遮罩过渡（原版直弹）；宿主原生（StatusBarManager 反射）优先，
                // root/无障碍由 GraceSystemActions 内部兜底链承接
                com.galaxyrio.gracelauncher.platform.GraceSystemActions.perform(context, target)
            }
            com.galaxyrio.gracelauncher.data.GraceButtonAction.Disabled -> Unit
        }
    }

    /** 对齐原版 LauncherRoute.launchShortcut：弹层快捷方式启动同享图标动画。 */
    fun launchShortcut(shortcut: LauncherShortcut, bounds: Rect? = null) {
        val start: (AppLaunchTransition?) -> Unit = { transition ->
            if (!viewModel.launchShortcut(shortcut, transition?.sourceBounds, transition?.options)) {
                Toast.makeText(context, R.string.shortcut_error, Toast.LENGTH_SHORT).show()
            }
        }
        if (bounds == null) start(null)
        else if (appTransitions != null) appTransitions.launch(launchView, bounds.toAndroidRect(), start)
        else start(AppLaunchTransition.fromIcon(launchView, bounds.toAndroidRect()))
    }

    val actions = remember(viewModel) {
        GracePopupActions(
            shortcuts = viewModel::loadShortcuts,
            cachedShortcuts = viewModel::cachedShortcuts,
            launchShortcutAt = { shortcut, bounds -> launchShortcut(shortcut, bounds) },
            launchShortcut = { launchShortcut(it) },
            appInfo = viewModel::openAppDetails,
            addWidget = {
                if (state.settings.homeLayout.hasWidget) {
                    Toast.makeText(context, R.string.widget_single_limit, Toast.LENGTH_LONG).show()
                } else {
                    viewModel.loadWidgetProviders()
                    pickerOpen = true
                }
            },
            configureWidget = viewModel::configureHomeWidget,
            removeWidget = viewModel::removeHomeWidget,
            moveWidget = { drawerOpen = false; selectedLetter = null; overlay = null; editingHome = true },
            openIconPacks = {
                viewModel.loadIconPacks()
                overlay = LauncherOverlay.IconPacks
            },
        )
    }
    // P4：行拖拽手势（原版 rowGestures：预取 + 拖拽 reveal + 拖拽结束提交）
    // P5：onLaunchAt 接回 iconBounds（P4 临时丢弃），行点击/右滑 reveal 提交均带启动动画
    // 上游同步 v1.1.8 S7（v1.1.7 特性）：文件夹行左滑打开内部第一项。
    // 上游 openFirstItem 走弹层首项（含快捷方式兜底）；本模块宿主 UI 无 popups 模型，
    // 文件夹语义 = appKeys 首个应用直接启动（发布说明口径），弹层版随 P5 弹层批次扩展。
    val openFirstItem: (LauncherApp, Rect) -> Unit = openFirst@{ owner, bounds ->
        if (overlay != null || !state.settings.shortcutsFolders.swipeLeftToOpenFirst) return@openFirst
        // 上游同步 v1.1.8 S8b：openFirstItem 升级弹层首项（原版 firstPopupApp 语义）——
        // 文件夹 = popups 首个非 widget 项；回落 appKeys 首个应用（兼容无弹层数据的旧文件夹）
        val folder = state.folders.firstOrNull { it.key == owner.key } ?: return@openFirst
        val popupKey = state.popups[folder.key].orEmpty().firstOrNull { it.widget == null }?.key
        val app = popupKey?.let { key -> state.apps.firstOrNull { it.key == key } }
            ?: state.apps.firstOrNull { it.key == folder.appKeys.firstOrNull() }
            ?: return@openFirst
        launchApp(app, bounds)
    }
    // perf（v2.9.41）：AppRowGestures 非 @Stable 类实例，旧实现每次重组新建并下传
    // HomeScreen/AppDrawerScreen —— 大子树在每次 uiState 变化（含通知快照高频桥推送）
    // 时跳过不了重组。按语义键 remember：捕获集（viewModel/launchApp/overlay delegate）
    // 均为稳定引用，shortcutsFolders 变化才重建
    val rowGestures = remember(state.settings.shortcutsFolders) {
        AppRowGestures(
            onPrepare = viewModel::prepareShortcuts,
            onLaunchAt = { app, bounds -> launchApp(app, bounds) },
            popupsEnabled = state.settings.shortcutsFolders.enabled,
            onOpenFirst = openFirstItem.takeIf { state.settings.shortcutsFolders.swipeLeftToOpenFirst },
            onDrag = { app, bounds, expanded ->
                val current = overlay as? LauncherOverlay.Shortcuts
                if (current?.app?.key == app.key) {
                    current.reveal.expanded = expanded
                } else {
                    overlay = LauncherOverlay.Shortcuts(app, bounds, ShortcutRevealState(expanded, dragging = true))
                }
            },
            onDragEnd = { commit ->
                (overlay as? LauncherOverlay.Shortcuts)?.reveal?.let {
                    it.expanded = commit
                    it.dragging = false
                }
            },
        )
    }
    // 收藏弹层附加行（零功能回退：P1/P2 临时菜单的收藏增删入口迁入弹层尾部）
    val menuEntriesProvider: (LauncherApp) -> List<PopupEntry> = { app ->
        buildList {
            add(PopupEntry(
                "toggle_favorite",
                if (app.key in favoriteKeys) removeFromFavoritesLabel else addToFavoritesLabel,
            ) { viewModel.toggleFavorite(app) })
            // 上游同步 v1.1.9：编辑收藏直达（带应用打开，FavoritesScreen 自动选入）。
            // dismissFirst：先关弹层再切 overlay —— 否则 onDismiss 会把刚设置的
            // Favorites 再清成 null（右滑面板"编辑收藏"点了没反应的根因）。
            add(PopupEntry("edit_favorites", editFavoritesLabel, dismissFirst = true) {
                overlay = com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlay.Favorites(initialAppKey = app.key)
            })
            // P6（B6.3）：有通知的应用附加打开/清除行（命令经桥到模块进程执行）
            state.notifications[app.packageName]?.firstOrNull()?.let { notification ->
                if (notification.canOpen) add(PopupEntry(
                    "notification_open", notificationOpenLabel,
                ) { viewModel.openNotification(notification.key, notification.revision) })
                if (notification.canDismiss) add(PopupEntry(
                    "notification_dismiss", notificationDismissLabel,
                ) { viewModel.dismissNotification(notification.key, notification.revision) })
            }
        }
    }

    // P5：顶层 provide LocalAppTransitions（对齐原版 MainActivity.setContent）——
    // launcherAnimationTarget 读此 local 注册 LauncherIconTarget，缺省 null 时
    // 图标动画目标整体不生效（降级为无 bounds 启动）。
    CompositionLocalProvider(LocalAppTransitions provides appTransitions,
        // 上游同步 1.2.0：弹层滑动灵敏度（Lab 可调距离/角度）下发到列表行
        com.galaxyrio.gracelauncher.ui.components.LocalPopupGestureSettings
            provides state.settings.shortcutsFolders) {
    // ---- dimfix：壁纸效果层上提为全屏兄弟层（对齐原版 LauncherScreen.kt:730-734 层级）----
    // 原版 wallpaperTint 遮罩与 WallpaperBlur 挂在列表容器（BoxWithConstraints）之外，
    // 不吃容器的 safeDrawing insets padding —— 壁纸效果覆盖全屏，含状态栏/导航栏/
    // 手势区背后的壁纸区域。hotfix6 把两层放进了容器内部，insets 区域露出未遮罩壁纸
    // （状态栏条带观感"遮罩没盖住"）。层级与绘制顺序照搬原版：壁纸效果在最底，
    // 列表容器在其上，LauncherOverlays 再其上。
    // dimfix 定案的 z 序（效果层最底 → 列表容器 → overlays）由调用点位置保持
    WallpaperEffectLayers(
        blurBitmap = wallpaperBlurBitmap.value,
        blurRadiusDp = wallpaperBlurRadius,
        effectAlpha = wallpaperEffectAlpha,
        tint = resolvedWallpaperTint,
        dimEnabled = state.settings.dimWallpaper,
        dimAmount = state.settings.wallpaperDimAmount,
    )
    BoxWithConstraints(
        // The lists extend behind both system bars. Insets belong to their
        // scrollable content, not a parent that clips the whole viewport.
        // hotfix6：nestedScroll(statusBarPull) —— 列表滚到顶继续下拉唤出状态栏
        //（原版 LauncherScreen.kt:738 同款挂点）。
        modifier = Modifier.fillMaxSize()
            .nestedScroll(statusBarPull)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        val statusBarHeight = stableStatusBarInset()
        val bottomInset = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
        val safeHeight = (maxHeight - statusBarHeight - bottomInset).coerceAtLeast(0.dp)
        val regularHomeTop = (safeHeight * if (safeHeight < 600.dp) 0.12f else 0.32f).coerceIn(24.dp, 320.dp)
        val homeTop = statusBarHeight + regularHomeTop
        // G-16（上游 1.3.1 LauncherScreen.kt:1271-1273 同构）：alignWithHome=true 时抽屉
        // 起始高度 = 首页内容顶部（HomeScreen 的 resolvedTop 经 onContentTop 回报）；
        // 默认 false 时保持原公式（statusBarHeight + safeHeight * 0.28f）逐字不变。
        var homeContentTop by remember { mutableStateOf<androidx.compose.ui.unit.Dp?>(null) }
        val drawerTop = homeContentTop?.takeIf { state.settings.listAppearance.appList.alignWithHome }
            ?.coerceAtLeast(statusBarHeight + 8.dp) ?: (statusBarHeight + safeHeight * 0.28f)
        // v2.9.159（User 实锤"调了字母表上下限位置不生效"）：此前 railHeight / railTop 是
        // 硬编码常量（(letters+1)*18dp 与 safeHeight*0.39），AlphabetAppearance 的
        // topPercent / bottomPercent 只在设置页预览里算，桌面根本没读 → 调了纹丝不动。
        // 改为上游 LauncherScreen.kt:1012-1013 同构：layout(viewportHeightDp, entryCount)
        // 统一算 top/height（viewport 用整屏 maxHeight，与上游一致）。
        val alphabetAppearance = state.settings.listAppearance.alphabet.normalized()
        val railLayout = alphabetAppearance.layout(maxHeight.value, model.letters.size + 1)
        val railHeight = railLayout.heightDp.dp
        val railTop = railLayout.topDp.dp

        // （dimfix：壁纸模糊 fallback 层与 wallpaperTint 遮罩已上提为全屏兄弟层，
        // 见 BoxWithConstraints 之前 —— 原版 LauncherScreen.kt:731-734 同构层级）

        // ---- 首页（时钟 + widget + favorites）----
        // P5：LocalHomeAnimationTarget provides true（原版语义）——首页图标 target 标记
        // home = true，为后续 Quickstep 合约返回动画恢复预留（当前裁剪版仅注册）。
        // homeReady 同步揭示（装机反馈：时钟/文件夹先出、应用后跳的分层加载观感）——
        // 收藏子集就绪（两段式 phase 1，v2.9.54）即整块出现，壁纸背景不受影响；
        // AlphabetRail 无需门控：apps 未就绪时 model.letters 为空，rail 自行不渲染。
        CompositionLocalProvider(LocalHomeAnimationTarget provides true) {
            // P11b 前置：首次就绪时把收藏顺序并入 homeOrder（幂等，已有顺序则跳过）
            LaunchedEffect(state.homeReady) {
                if (state.homeReady) viewModel.migrateFavoritesToHomeOrder()
            }
            // 上游 1.2.2（P9c）：桌面应用类别行 —— 按 showOnHome + 条件（耳机/时间段）过滤，
            // 成员用 LauncherUiState.categoryItems 的规则计算（手动/通知/最近安装/常用应用）。
            val headphonesConnected = com.galaxyrio.gracelauncher.ui.home.rememberHeadphonesConnected().value
            // 上游 1.3.1：类别「星期条件」（daysOfWeek）—— 跨零点必须重算，故把当天星期并入 remember key。
            val today = java.time.LocalDate.now().dayOfWeek
            val categoryRows = remember(
                state.settings, state.apps, state.favoriteOrder, state.notifications, headphonesConnected, today,
            ) {
                val launcher = state.toLauncherUiState()
                val now = java.time.LocalTime.now()
                launcher.appCategories
                    // 内置「收藏」类别不进桌面：收藏区本身已是一行，避免重复展示
                    .filter { it.id != com.galaxyrio.gracelauncher.data.FavoritesCategoryId }
                    .filter { it.showOnHome && it.isVisible(headphonesConnected, now.hour * 60 + now.minute, today) }
                    .map { category ->
                        category to launcher.categoryItems(category)
                            .mapNotNull { key -> state.apps.firstOrNull { it.key == key } }
                    }
                    .filter { it.second.isNotEmpty() }
                .also { rows ->
                    // 诊断（category-rows）：类别行为何不显示 —— 打印全部类别与过滤后结果
                    val categories = launcher.appCategories.joinToString { c ->
                        c.id + "(" + c.placement + "/" + c.condition + "/items=" + c.itemKeys.size + ")"
                    }
                    val shown = rows.joinToString { it.first.id + ":" + it.second.size }
                    com.homemode4miui.util.ModLog.i(
                        "categoryRows: headphones=" + headphonesConnected + " cats=" + categories
                            + " shown=" + rows.size + " [" + shown + "]")
                }
            }
            // G-10（上游 1.3.1 HomeScreen.kt:451）：收藏行使用时长文本（逐项 favoriteUsageLabel）。
            // 数字健康 enabled/showUsage/usageAccess 任一不满足时 map 为空 → 渲染与旧版逐字一致。
            val favoriteUsage = com.galaxyrio.gracelauncher.ui.components.favoriteUsageLabels(
                state.favoriteItems, state.toLauncherUiState())
            if (state.homeReady) HomeScreen(
                favorites = state.favoriteItems,
                categoryRows = categoryRows,
                usageLabels = favoriteUsage,
                homeLayout = state.settings.homeLayout,
                clockEnabled = state.settings.clockEnabled,
                clockStyle = state.settings.clockStyle,
                // 上游同步 v1.1.8：列表外观大模型进 HomeScreen（行距/边距/字号/名字可见性）
                listAppearance = state.settings.listAppearance,
                shortcutsFolders = state.settings.shortcutsFolders,
                // 上游同步 v1.1.8 S3：桌面手势（空闲且无弹层/非编辑态时才触发）
                homeGestures = state.settings.homeGestures,
                onHomeGesture = { gesture, position ->
                    if (!drawerOpen && overlay == null && !editingHome) {
                        // 上游同步 v1.1.8 S4：手势原点 = 触点 ±24dp（hero 动画圆心）
                        val r = homeGestureRadius
                        val origin = com.galaxyrio.gracelauncher.ui.components.GraceButtonOrigin(
                            Rect(position.x - r, position.y - r, position.x + r, position.y + r))
                        performGestureAction(state.settings.homeGestures.target(gesture), origin, fromButton = false)
                    }
                },
                // 审计修缮（CODE_AUDIT_2026-10-16 一-8）：此前硬编码 true，设置页关掉
                // 「桌面触感」桌面仍震 —— 设置项语义与实际行为不符。改读真实设置值。
                allowHapticFeedback = state.settings.allowHapticFeedback,
                onLaunchApp = { app -> launchApp(app) },
                onAppDetails = viewModel::openAppDetails,
                onAppShortcuts = { app, bounds -> overlay = LauncherOverlay.Shortcuts(app, bounds) },
                // folders 阶段：收藏区文件夹项（原版 HomeScreen.kt:214-224）
                folders = state.folders,
                // 上游同步 1.2.0（S6d）：编辑态拖动区块排序 → 落 homeOrder
                onReorderHome = { order -> viewModel.updateHomeOrder(order) },
                stackApps = { folder ->
                    (state.popups[folder.key]?.map { it.key } ?: folder.appKeys)
                        .mapNotNull { key -> state.apps.firstOrNull { it.key == key } }
                        .filter { it.folderId == null }
                },
                onOpenFolder = { folder, bounds ->
                    // 上游同步 v1.1.8 S8a：工作资料文件夹点击 = 抽屉内展开/收起（非弹层）
                    if (folder.id == com.galaxyrio.gracelauncher.data.WorkProfileFolderId) {
                        lastFolderAnchor = bounds
                        workExpanded = !workExpanded
                    } else {
                        lastFolderAnchor = bounds
                        overlay = LauncherOverlay.Folder(folder, bounds)
                    }
                },
                onEditFolder = { folder -> openGraceSettingsInModule(context, "folders") },
                // P6（B6.2）：日期点击 → 日程+天气面板（原版 LauncherOverlay.Agenda 语义）
                onDateClick = { overlay = LauncherOverlay.Agenda },
                onClockClick = viewModel::openClock,
                // 上游 1.2.4：天气图标点击 → 打开天气应用（与 Agenda 面板同一条 Intent 链）
                onWeatherClick = { AgendaIntents.openWeatherApp(hostContext) },
                // hotfix2：面板打开即刷新授权态（hasMediaAccess 随面板打开保持新鲜）
                onWidgetMenu = { viewModel.refreshMediaAccess(); overlay = LauncherOverlay.HomeWidgetMenu },
                onCustomWidgetMenu = { overlay = LauncherOverlay.CustomWidgetMenu },
                editingLayout = editingHome,
                widgetInputEnabled = !drawerOpen && overlay == null && !editingHome && !buttonState.active,
                topSpace = homeTop,
                onTopOffsetChange = viewModel::updateHomeLayoutTopOffset,
                onWidgetHeightChange = viewModel::updateHomeLayoutWidgetHeight,
                rowGestures = rowGestures,
                // ---- P6（B6.x）附属特性 ----
                // hotfix1：媒体显示改快照驱动（快照到达 = 权限已授 = 可用），
                // hasMediaAccess 只用于面板授权引导，不再拦截渲染 —— 授权发生在
                // 桌面运行期，一次性探测不刷新时原条件会永久隐藏已可用的组件
                homeMedia = if (state.settings.mediaPlayer) state.homeMedia else null,
                onMediaCommand = { sessionId, command ->
                    // 审计修缮（CODE_AUDIT_2026-10-16 一-2）：mediaAppKey 此前全仓无消费方
                    // —— 设置页选了「无播放会话时点击播放器打开的应用」落库成功，但闲置
                    // 播放器点击恒走桥 → MediaSessionRepository.resumeLastPlayer()（恢复
                    // 上一个播放器），永不读该 key。语义补齐：闲置态 + 用户已配置兜底应用
                    // → 启动它；应用已卸载/不在列表 → 回落原 resumeLastPlayer（G5 降级）。
                    val fallbackKey = state.settings.mediaAppKey
                    val idle = sessionId == com.galaxyrio.gracelauncher.data.media.IdleMediaSessionId &&
                        command == com.galaxyrio.gracelauncher.data.media.MediaCommand.TogglePlayback
                    val fallbackApp = if (idle && !fallbackKey.isNullOrBlank())
                        state.apps.firstOrNull { it.key == fallbackKey } else null
                    if (fallbackApp != null) launchApp(fallbackApp)
                    else {
                        if (idle && !fallbackKey.isNullOrBlank())
                            ModLog.i("GraceLauncherRoute: mediaAppKey unresolvable, resumeLastPlayer fallback: $fallbackKey")
                        viewModel.controlMedia(sessionId, command)
                    }
                },
                onDismissMedia = viewModel::dismissMedia,
                mediaAlwaysVisible = state.settings.mediaAlwaysVisible,
                // P8 媒体 UI 接线：媒体外观/滑动关闭手感（上游 v1.3.1 HomeScreen 媒体块参数）。
                // 此前 HomeScreen 侧未传 → 全部吃默认值，设置页选的外观与手感桌面不生效。
                mediaKeepWhilePlaying = state.settings.mediaKeepWhilePlaying,
                dismissResistance = state.settings.dismissResistance,
                dismissThresholdDp = state.settings.dismissThresholdDp,
                mediaStyle = state.settings.mediaStyle,
                mediaIconDesign = state.settings.iconDesign?.design ?: IconDesign(),
                mediaAlbumContainerColor = rememberMediaAlbumContainerColor(
                    state.homeMedia?.artworkSeedColor, state.settings.toLauncherSettings()),
                notifications = state.notifications,
                calendarAgenda = state.settings.calendarAgenda,
                calendarAboveClock = state.settings.calendarAboveClock,
                showBatteryPercentage = state.settings.showBatteryPercentage,
                events = state.events,
                // 审计修缮：日历「全天事件降权」开关此前
                // 设置页落库齐全但桌面未消费 —— HomeScreen 恒吃 nextVisibleEvent 第 4 参默认 true。
                deprioritizeAllDay = state.settings.calendar.deprioritizeAllDay,
                weather = state.weather.snapshot?.current.takeIf { weatherReady },
                // G-1（2026-12-20）：时钟区 Tasks.org 任务行（上游 HomeScreen.kt:374-376 同构）：
                // 任务快照来自模块进程桥；点击任务行与点击时钟日程一致 → 打开日程面板。
                tasks = state.tasks.tasks,
                showTasks = state.settings.calendar.tasksOrg.enabled,
                taskPreferences = state.settings.calendar.tasksOrg,
                onTaskClick = { overlay = LauncherOverlay.Agenda },
                // G-16：首页内容顶部位置回报（drawerTop 的 alignWithHome 消费）
                onContentTop = { homeContentTop = it },
                modifier = Modifier.retainedPage(visible = !drawerOpen && !searchOpen && !pickerOpen)
                    .graphicsLayer { alpha = 1f - drawerAlpha; translationY = homeLift * pageLiftDistance }
                    .statusBarContentFade()
                    // 上游同步 1.2.0：主页空白区横滑进入 Widget Screen。
                    // 本模块由原生负一屏承载，方向遵循负一屏自身习惯（右滑拉出）：
                    // 命中阈值 220dp，且只在首页空闲态（无抽屉/搜索/弹层/编辑/按钮过渡）生效。
                    .pointerInput(drawerOpen, searchOpen, pickerOpen, overlay, editingHome, buttonState.active) {
                        if (drawerOpen || searchOpen || pickerOpen || overlay != null ||
                            editingHome || buttonState.active) return@pointerInput
                        var accumulated = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { accumulated = 0f },                            onHorizontalDrag = { _, dragAmount -> accumulated += dragAmount },
                            onDragCancel = { accumulated = 0f },
                            onDragEnd = {
                                if (accumulated > 220.dp.toPx()) {
                                    val host = hostActivity ?: com.homemode4miui.MainHook.launcher()
                                    com.homemode4miui.hook.MinusOneEntry.open(host)
                                }
                                accumulated = 0f
                            },
                        )
                    },
            )
        }

        // ---- 应用抽屉（P2 / P4 手势升级）----
        AppDrawerScreen(
            model = model,
            listState = drawerState,
            selectedLetter = selectedLetter,
            selectedLetterState = selectedLetterState,
            topSpace = drawerTop,
            onLaunchApp = { app -> launchApp(app) },
            onAppDetails = viewModel::openAppDetails,
            // v2.9.141：快捷方式项长按 = 移除（确认后 unpin，原生桌面同步消失）
            onRemoveShortcut = { app -> shortcutToRemove = app },
            onAppShortcuts = { app, bounds -> overlay = LauncherOverlay.Shortcuts(app, bounds) },
            rowGestures = rowGestures,
            // 上游 AppDrawerScreen.kt:171 同构：装饰后的文件夹图标项（图标设计器产出）
            folderApps = state.folderApps,
            // folders 阶段：抽屉文件夹（原版 AppDrawerScreen FolderRow 分支）
            onOpenFolder = { folder, bounds ->
                // 上游同步 v1.1.8 S8a：抽屉内工作资料文件夹点击 = 展开/收起
                if (folder.id == com.galaxyrio.gracelauncher.data.WorkProfileFolderId) {
                    workExpanded = !workExpanded
                } else {
                    lastFolderAnchor = bounds
                    overlay = LauncherOverlay.Folder(folder, bounds)
                }
            },
            onEditFolder = { openGraceSettingsInModule(context, "folders") },
            // 上游同步 1.2.0：抽屉内应用堆渲染（isAppStack 的文件夹不再走 FolderRow）
            appStackContent = { folder ->
                com.galaxyrio.gracelauncher.ui.components.AppStack(
                    stack = folder,
                    apps = (state.popups[folder.key]?.map { it.key } ?: folder.appKeys)
                        .mapNotNull { key -> state.apps.firstOrNull { it.key == key } }
                        .filter { it.folderId == null },
                    onLaunch = { app, bounds -> launchApp(app, bounds) },
                    // D7：应用堆成员长按 → 应用详情面板（原为直跳系统应用信息页；
                    // 详情面板内仍有「应用信息」行，能力不丢）。
                    onDetails = { app ->
                        overlay = com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlay.AppDetails(app)
                    },
                    onEdit = { openGraceSettingsInModule(context, "folders") },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            },
            // P6（B6.3）：抽屉行内通知预览（原版 AppDrawerScreen.kt:152 同构）
            notifications = state.notifications,
            // 审计修缮（CODE_AUDIT_2026-10-16 一-9）：此前漏传 → 恒吃默认
            // ShortcutsFoldersSettings()，抽屉行的静默/展开通知预览策略无视用户配置
            // （首页 Route:767 已传，唯独抽屉没传）。同源传 state.settings.shortcutsFolders。
            popupSettings = state.settings.shortcutsFolders,
            // 上游同步 v1.1.8 S8a：工作资料（文件夹展开 + 空态设置入口）
            workExpanded = workExpanded && state.workFolder != null,
            onWorkProfileSettings = { openGraceSettingsInModule(context, "") },
            // G-3：私密空间（成员数据模块暂缺 → 默认折叠；上游 AppDrawerScreen 同参先传齐）
            privateAppsPublic = state.settings.privateSpace.exposesApps,
            onPrivateSpaceSettings = { openGraceSettingsInModule(context, "PrivateSpace") },
            // 模块无 requestPrivateSpace 桌面链路：重试入口回落私密空间设置页
            onRetryPrivateSpace = { openGraceSettingsInModule(context, "PrivateSpace") },
            // dimfix2：搜索打开时抽屉必须让位（上游 LauncherScreen.kt:998 容器级
            // retainedPage(visible = !fullScreen) 语义）。原实现只挡了 drawerOpen，
            // 搜索浮层底下整张应用列表连字母条一起透出（装机实锤：抽屉启动搜索与
            // 首页启动搜索背景完全不同），抽屉页与首页页的可见性条件必须同构。
            modifier = Modifier.retainedPage(visible = drawerOpen && !searchOpen && !pickerOpen)
                .graphicsLayer { alpha = drawerAlpha; translationY = drawerLift * pageLiftDistance }.statusBarContentFade(),
        )

        // ---- v2.9.141：快捷方式移除确认（抽屉长按快捷方式项触发）----
        shortcutToRemove?.let { target ->
            // 配色必须走 MaterialTheme 的 onSurface/primary —— 容器色是 colorScheme.surface，
            // 而 LauncherAppearance.text 是"壁纸对比色"（浅壁纸=深字、深壁纸=浅字），
            // 配 surface 会出现白底白字（装机实锤：对话框一片空白只有卡片形状）。
            val scheme = androidx.compose.material3.MaterialTheme.colorScheme
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { shortcutToRemove = null },
                title = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(com.homemode4miui.R.string.shortcut_remove_title),
                        color = scheme.onSurface,
                    )
                },
                text = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(com.homemode4miui.R.string.shortcut_remove_message),
                        color = scheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        viewModel.removeShortcut(target)
                        shortcutToRemove = null
                    }) {
                        androidx.compose.material3.Text(
                            text = androidx.compose.ui.res.stringResource(com.homemode4miui.R.string.shortcut_remove_action),
                            color = scheme.error,
                        )
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { shortcutToRemove = null }) {
                        androidx.compose.material3.Text(
                            // 不能用 R.string.cancel：模块该 string 的 id 0x7f0b002b 与宿主
                            // com.miui.home 的 integer/config_itemShakeTime(=400) 撞号，
                            // 经宿主 Resources 解析会渲染成 "400"（装机截图实锤）。
                            // 新增字符串的 id 位于模块独有区间，不会与宿主冲突。
                            text = androidx.compose.ui.res.stringResource(com.homemode4miui.R.string.shortcut_remove_cancel),
                            color = scheme.onSurface,
                        )
                    }
                },
                containerColor = scheme.surface,
            )
        }

        // ---- 字母索引 rail（P2）：常驻右侧，scrub 即跳；hotfix3 接 hideAlphabet ----
        // hotfix4 对齐原版 LauncherScreen.kt:837 语义：hideAlphabet ≠ 移除 rail，
        // 而是传 autoHide —— 平时淡出但触摸面保留，手指按下（state.active）立即
        // 淡入显示，scrub 手势完全可用，松手淡出（Niagara 式"隐藏 = 触摸即现"）。
        // 注意 rail 的 onLetterSelected(null) 分支会关抽屉：隐藏态下触摸也走 scrub。
        // searchrail 对齐原版 LauncherScreen.kt:731-741 容器级语义：rail 挂在首页
        // BoxWithConstraints 内，搜索打开时整层随 backProgress 淡出 + 语义清空——
        // 搜索页是 LauncherOverlays 里的独立透明全屏层，从不渲染 rail。移植时容器级
        // alpha 拆到了各子页面（HomeScreen/AppDrawerScreen 均带 !searchOpen），唯独
        // rail 漏了，导致搜索浮层下 A–Z 条常驻（装机截图实锤）。修复 = rail 随
        // searchAlpha 反向淡出（210ms 同款节奏），searchAlpha 到 1 后整个移出组合
        // （不绘制/不命中/无语义，等价原版 retainedPage(visible=false)）。
        if (!editingHome && !pickerOpen && searchAlpha < 1f) AlphabetRail(
            autoHide = state.settings.hideAlphabet && !drawerOpen,
            // 上游同步 v1.1.8：A-Z 列表自定义外观（字形/间距/几何）直达桌面 rail
            alphabet = alphabetAppearance,
            // 上游同步 v1.1.8 S2 补漏（LauncherScreen.kt:1030 逐字）：屏幕左边缘
            // 28dp 字母 scrub 触摸面（listAppearance.leftAlphabet，默认开）。
            // 模块 AlphabetRail 组件本身已带该参数，但此处漏传 → 左侧永远无效。
            leftTouchEnabled = state.settings.listAppearance.leftAlphabet,
            letters = model.letters,
            // G-3：类别分区在字母条上显示类别图标/名（上游 LauncherScreen AlphabetRail 同参）
            categorySections = model.categorySections,
            selectedLetter = if (drawerOpen) selectedLetter else null,
            height = railHeight,
            // 上游同步 1.2.0：字母条定位/触摸面拆成两个独立参数 ——
            // topOffset 只负责字形与指示器的视觉偏移，touchHeight 决定 scrub 触摸面高度。
            // 传 maxHeight（整屏）即 A-Z 手势触发区域扩大到屏幕上下边缘（原先只有字形段可拖），
            // 字形位置不变；配套移除外层 Modifier.offset(y = railTop)。
            topOffset = railTop,
            touchHeight = maxHeight,
            onLetterSelected = { letter ->
                if (letter == null) {
                    drawerOpen = false
                    selectedLetter = null
                } else {
                    selectedLetter = letter
                    // Offset zero uses the list's leading content padding.
                    // LazyColumn clamps this request when the remaining apps
                    // cannot fill the viewport; do not append phantom space.
                    drawerState.requestScrollToItem(model.indexOfSection(letter))
                    drawerOpen = true
                }
            },
            modifier = Modifier.align(Alignment.TopEnd)
                .graphicsLayer { alpha = 1f - searchAlpha },
            onScrubFinished = {
                // The list is already positioned. Only remove the temporary mask;
                // scrolling here would cause a jump between the held and released views.
                selectedLetter = null
            },
            // 上游同步 1.2.0：A-Z 字母条双击动作（默认锁屏、默认关闭）。
            // 双击识别在 scrub 事件流内完成（组件内实现），这里只决定是否消费 + 执行动作：
            // 首页空闲态（无弹层/无按钮过渡/搜索未展开）才受理，避免误触打断手势。
            doubleTapIntervalMs = state.settings.homeGestures.doubleTapIntervalMs,
            onDoubleTap = if (state.settings.homeGestures.enabled &&
                state.settings.homeGestures.alphabetDoubleTap.active &&
                overlay == null && !buttonState.active && searchAlpha < 1f && !editingHome) { position ->
                val radius = homeGestureRadius
                val origin = com.galaxyrio.gracelauncher.ui.components.GraceButtonOrigin(
                    Rect(position.x - radius, position.y - radius,
                        position.x + radius, position.y + radius))
                performGestureAction(state.settings.homeGestures.alphabetDoubleTap, origin, fromButton = false)
            } else null,
        )

        // ---- 搜索浮层（P2）：FAB 入口 ----
        if (searchOpen || searchAlpha > 0f) {
            AppSearchScreen(
                // 上游同步 v1.1.8 S3：搜索页下拉关闭与桌面共享 Lab 灵敏度
                swipeSensitivity = state.settings.homeGestures.swipeSensitivity,
                // 上游同步 v1.1.9（LauncherScreen 语义对齐）：搜索默认排除 effective 隐藏
                //（手动隐藏 ∪ autoHideApps 文件夹成员）；"搜索包含隐藏应用"开关放行。
                // appsWithShortcuts：showInAppList 的已保存/pin 快捷方式与抽屉同源
                apps = if (state.settings.searchSettings.hiddenApps) state.appsWithShortcuts
                       else state.appsWithShortcuts.filter { it.folderId == null && it.key !in state.effectiveHiddenAppKeys },
                recentAppKeys = state.settings.searchSettings.recentAppKeys,
                fuzzy = state.settings.searchSettings.fuzzy,
                suggestions = state.settings.searchSettings.suggestions,
                onLaunch = { app, bounds ->
                    viewModel.recordSearchApp(app.key)
                    launchApp(app, bounds)
                },
                // D7：搜索结果长按 → 应用详情面板（上游 LauncherSheets.kt:176 同语义：
                // onDetails = { onChange(LauncherOverlay.AppDetails(it)) }；搜索层保持打开）。
                onDetails = { app ->
                    overlay = com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlay.AppDetails(app)
                },
                onDismiss = { searchOpen = false },
                enterAlpha = searchAlpha,
                queryState = searchQuery,
                // G-8（v1.2.4 搜索补齐）：联系人/网络搜索与搜索引擎配置直读宿主设置快照。
                searchSettings = state.settings.searchSettings,
                // hostContext（宿主 Context）：联系人 provider / 默认浏览器解析 —— 宿主进程里
                // LocalContext 是模块资源 Context，没有宿主包/数据语义（M3 接缝）。
                hostContext = hostContext,
                // 搜索栏尾部设置按钮 → 模块设置页 Search（openGraceSettingsInModule 自带
                // runCatching + FLAG_ACTIVITY_NEW_TASK，page 由 MainActivity→SettingsActivity 透传）。
                onSettings = { openGraceSettingsInModule(hostContext, "Search") },
            )
        }

        // ---- 上游同步 v1.1.8 S4：Grace Button；v1.1.9 升级 —— 布局可移动
        //（layout.bounds 绝对定位）+ 分区可见性（isVisible(drawerOpen)）----
        // homeReady 同步揭示：按钮属于首页内容面，跟随时钟/收藏区一起出现
        if (state.homeReady && ((!drawerOpen && editingHome) || state.settings.graceButton.isVisible(drawerOpen))) {
            val buttonBounds = state.settings.graceButton.layout.bounds(
                maxWidth.value, maxHeight.value, statusBarHeight.value, bottomInset.value)
            com.galaxyrio.gracelauncher.ui.components.GraceButton(
                settings = state.settings.graceButton,
                editing = editingHome && !drawerOpen,
                size = buttonBounds.size.dp,
                // 上游同步 S8b 修正：搜索打开时按钮禁用（上游 overlay != null 同语义；
                // 模块搜索 overlay 独立于 overlay 状态，需显式排除）
                enabled = overlay == null && !buttonState.active && !searchOpen,
                hidden = buttonState.searchTransition != null || searchOpen,
                heldOrigin = buttonState.transition?.takeIf {
                    it.action == com.galaxyrio.gracelauncher.data.GraceButtonAction.LockScreen && it.originIsButton
                }?.origin,
                // 上游同步 v1.1.8 S8b（LauncherScreen.kt:1054 逐字）：仅当用户保存过
                // 按钮设计（item_icons 有行）才消费自定义 artwork，否则回退默认 G glyph。
                artwork = state.graceButtonApp?.icon.takeIf {
                    com.galaxyrio.gracelauncher.data.icons.GraceButtonIcon.key in state.itemIcons
                },
                // 上游同步 v1.1.8 S8b：按钮图标设计面（IconDesigner → item_icons → design）
                design = com.galaxyrio.gracelauncher.data.icons.GraceButtonIcon
                    .choice(state.itemIcons[com.galaxyrio.gracelauncher.data.icons.GraceButtonIcon.key])
                    .design ?: com.galaxyrio.gracelauncher.data.icons.GraceButtonIcon.defaults,
                onGesture = { gesture, origin ->
                    // S8b 诊断打点：按钮手势 emit（组件层）——桌面拖动/长按无响应时先看此行是否出现
                    com.homemode4miui.util.ModLog.i(
                        "GraceButton emit gesture=" + gesture.name + " active=" +
                        state.settings.graceButton.target(gesture).active +
                        " action=" + state.settings.graceButton.target(gesture).action.name)
                    performGestureAction(state.settings.graceButton.target(gesture), origin)
                },
                onFinishEditing = { editingHome = false },
                // 上游 v1.1.9（LauncherScreen.kt:1073）：绝对定位替代 BottomEnd 固定对齐
                modifier = Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft)
                    .absoluteOffset(x = buttonBounds.left.dp, y = buttonBounds.top.dp),
            )
        }

        // 过渡遮罩（最顶层：hero 圆形展开/锁屏黑场）+ 无障碍引导（按钮 LockScreen 未授权时）
        buttonState.transition?.let {
            com.galaxyrio.gracelauncher.ui.components.GraceButtonTransitionOverlay(it)
        }

        // ---- FAB 已移除（上游同步 S8b 修复）：P4 时代的搜索 FAB 与 GraceButton 完全重叠
        //（同 align/padding/54dp/testTag），z 在上完全遮挡按钮手势——搜索入口由
        // GraceButton 的 tap 动作承担（编辑态完成键 = GraceButton editing 分支）。----

        // ---- WidgetPicker 全屏浮层（P4：原版 WidgetSetupActivity 的宿主内等价物；
        // ---- hotfix folders2：popupPickerOwner 非 null 时为弹层 widget 模式）----
        val popupOwner = popupPickerOwner
        if (pickerOpen || popupOwner != null) {
            WidgetPicker(
                providers = widgetProviders,
                busy = widgetPickerBusy,
                apps = state.apps,
                onBack = { pickerOpen = false; popupPickerOwner = null },
                onSelect = { info ->
                    pickerOpen = false
                    val owner = popupPickerOwner
                    popupPickerOwner = null
                    if (owner != null) {
                        // hotfix folders3：登记回弹目标（widgetSetupResults 成功后重开文件夹弹层）
                        popupWidgetReturn = owner
                        viewModel.addPopupWidgetTo(owner, info)
                    }
                    else viewModel.addHomeWidget(info)
                },
            )
        }

        // ---- D8-3：通知弹层显式状态投影（G1 / G4 / G5）----
        // G1：权限位唯一来源是 BridgeInbox.refreshMediaAccess() →
        //     PermissionGate.notificationAccessReady(application)（读 Settings.Secure 全局键），
        //     宿主进程绝不调 isNotificationListenerAccessGranted(模块component) / MediaAccess.isGranted()。
        // G4：显式 NotificationBridgeStatus，禁止 runCatching{}.getOrDefault(false) 静默折叠；
        //     若上游桥已填充 Stale/Error（NLS 解绑 / 解码失败）则优先尊重，不清行。
        // G5：PermissionRequired 时只隐藏通知区，ShortcutPopup 其余功能（快捷方式/菜单行）照常。
        val notificationPopupStatus = when {
            !state.hasMediaAccess -> NotificationBridgeStatus.PermissionRequired
            state.notificationBridgeStatus == NotificationBridgeStatus.Stale ||
                state.notificationBridgeStatus == NotificationBridgeStatus.Error -> state.notificationBridgeStatus
            state.notifications.values.any { it.isNotEmpty() } -> NotificationBridgeStatus.Ready
            else -> NotificationBridgeStatus.Connecting
        }
        val notificationPopupVisible = notificationPopupStatus != NotificationBridgeStatus.PermissionRequired
        val notificationInteractive = notificationPopupStatus == NotificationBridgeStatus.Ready
        val notificationStatusMessage = when (notificationPopupStatus) {
            NotificationBridgeStatus.Stale, NotificationBridgeStatus.Error -> stringResource(R.string.notification_unavailable)
            else -> null
        }
        // ---- 弹层编排（P4 + P6）：ShortcutPopup / HomeWidgetPanel / Agenda / IconPacks ----
        LauncherOverlays(
            overlay = overlay,
            layout = state.settings.homeLayout,
            apps = state.apps,
            actions = actions,
            hasShortcutAccess = state.hasShortcutAccess,
            menuEntriesProvider = menuEntriesProvider,
            onChange = { overlay = it },
            // D8-3：上游 LauncherSheets.kt:227 ownNotificationsFor(app, expanded = true) 等价注入。
            // 数据/图标/状态全走显式投影；无权限时传空表降级（G5），不清空其他弹层内容。
            notifications = if (notificationPopupVisible) state.notifications else emptyMap(),
            notificationIcons = if (notificationPopupVisible) state.notificationIcons else emptyMap(),
            notificationInteractive = notificationInteractive,
            notificationStatusMessage = notificationStatusMessage,
            // 可编译子集：真实通知 actions 尚未跨桥（D8-1/D8-2），动作按钮降级为
            // 「清除通知」命令 —— 可点、走既有桥命令、失败由系统快照回流自然消行。
            notificationActionLabel = stringResource(R.string.notification_dismiss),
            onOpenNotification = { note -> viewModel.openNotification(note.key, note.revision) },
            onDismissNotification = { note -> viewModel.dismissNotification(note.key, note.revision) },
            onNotificationAction = { note -> viewModel.dismissNotification(note.key, note.revision) },
            dismissResistance = state.settings.dismissResistance,
            dismissThresholdDp = state.settings.dismissThresholdDp,
            // 上游同步 v1.1.8 S8b：弹层行文字可见性跟随列表外观
            showNames = state.settings.listAppearance.showNames(favorites = false),
            // P6：时钟长按面板的附属特性开关行组（原版 HomeWidgetSheet non-custom 尾部）
            widgetMenuExtras = {
                WidgetToggle(stringResource(R.string.settings_calendar_agenda),
                    stringResource(R.string.settings_calendar_agenda_summary),
                    state.settings.calendarAgenda) { enabled ->
                    viewModel.updateSettings { it.copy(calendarAgenda = enabled) }
                    if (enabled) viewModel.refreshAgenda()
                }
                WidgetToggle(stringResource(R.string.settings_weather),
                    stringResource(R.string.weather_settings_enable_summary),
                    state.settings.weatherEnabled) { enabled ->
                    viewModel.updateSettings { it.copy(weatherEnabled = enabled) }
                    if (enabled) viewModel.refreshWeather()
                }
                WidgetToggle(stringResource(R.string.settings_media_player),
                    stringResource(R.string.media_player_summary),
                    state.settings.mediaPlayer) { enabled ->
                    viewModel.updateSettings { it.copy(mediaPlayer = enabled) }
                    // 原版语义：开启且未授权时引导系统通知监听设置（hotfix2：Activity 启动）
                    if (enabled && !state.hasMediaAccess) openMediaAccessSettings()
                }
                WidgetToggle(stringResource(R.string.settings_show_battery), null,
                    state.settings.showBatteryPercentage) { enabled ->
                    viewModel.updateSettings { it.copy(showBatteryPercentage = enabled) }
                }
                // 上游对齐修正：上游 HomeWidgetSheet（时钟面板）没有私密空间行——
                // 此处原为 P6 自加的探测降级面，漏了 enabled 过滤，用户关闭后仍常驻
                // 显示（用户实测反馈）。私密空间管理入口只在设置（效率页）承载，随上游。
            },
            // P6（B6.2）：日程 + 天气面板
            agenda = {
                // D13：AgendaSheet 的外观参数与 SplitButton 状态面此前未接，恒吃默认值
                // → 日程外观设置页改了桌面无效，创建行也永远退化为「新建事件」。
                // 与 details 槽同构：状态用适配器全量投影，动作从 shim 覆盖。
                val agendaState = remember(state) { state.toLauncherUiState() }
                val agendaActions = remember(viewModel) {
                    GraceFavoritesShim.actions(viewModel).copy(
                        // SplitButton 切换事件/任务时只写 agendaAppearance；投影回宿主
                        // GraceHomeSettings，避免只改内存草稿（其余字段原样保留）。
                        updateSettings = { transform ->
                            viewModel.updateSettings { host ->
                                host.copy(agendaAppearance =
                                    transform(host.toLauncherSettings()).agendaAppearance)
                            }
                        },
                        // G-1（2026-12-20）：Tasks.org 任务动作 —— 全部接到宿主 VM：
                        // 读/观察/完成写 provider 由模块进程 TasksBridge 执行（READ/WRITE_TASKS
                        // 仅模块持有，契约 G1）；打开任务/应用/授权引导为宿主可直接发起的 Intent。
                        newTask = { viewModel.newTask() },
                        openTasks = { viewModel.openTasks() },
                        getTasks = { viewModel.getTasks() },
                        openTask = { task -> viewModel.openTask(task) },
                        completeTask = { task -> viewModel.completeTask(task) },
                        refreshTasks = { viewModel.refreshTasks() },
                        requestTasksAccess = { viewModel.requestTasksAccess() },
                        openTasksAccessSettings = { viewModel.openTasksAccessSettings() },
                    )
                }
                AgendaSheet(
                    events = state.events,
                    weather = state.weather,
                    weatherEnabled = state.settings.weatherEnabled,
                    weatherForecastDays = state.settings.weatherForecastDays,
                    calendarAgenda = state.settings.calendarAgenda,
                    deprioritizeAllDay = state.settings.calendar.deprioritizeAllDay,
                    agendaAppearance = state.settings.agendaAppearance,
                    uiState = agendaState,
                    actions = agendaActions,
                    scheduleStatus = state.scheduleStatus,
                    onRefreshAgenda = viewModel::refreshAgenda,
                    onRefreshWeather = viewModel::refreshWeather,
                    onOpenWeather = { AgendaIntents.openWeatherApp(hostContext) },
                    onRequestCalendar = { viewModel.openCalendarApp() },
                    // 设置页选定的日历应用定向打开事件；不可用由 AgendaIntents 回落系统默认（G5）。
                    onOpenEvent = { AgendaIntents.openEvent(hostContext, it, state.settings.calendar.appPackage) },
                    onNewEvent = { AgendaIntents.newEvent(hostContext) },
                    onDismiss = { overlay = null },
                )
            },
            // P6（B6.4）：图标包单选面板
            iconPacks = {
                IconPackPanel(
                    packs = iconPacks,
                    selected = state.settings.enabledIconPackPackages.firstOrNull(),
                    busy = false,
                    onSelect = { pkg ->
                        viewModel.setIconPack(pkg)
                        overlay = null
                    },
                    onDismiss = { overlay = null },
                )
            },
            // hotfix8：编辑收藏全屏页（原版 LauncherOverlay.Favorites → FavoritesScreen；
            // uiState/actions 经 GraceFavoritesShim 从宿主 VM 投影，toggle/reorder 直连 FavoritesStore）
            favorites = { initialAppKey ->
                val shimState = remember(state) { GraceFavoritesShim.uiState(state) }
                val shimActions = remember(viewModel) { GraceFavoritesShim.actions(viewModel) }
                FavoritesScreen(
                    uiState = shimState,
                    actions = shimActions,
                    onToggle = viewModel::toggleFavorite,
                    onReorder = viewModel::reorderFavorites,
                    // 上游同步 v1.1.9：带应用打开时自动选入收藏（弹层"编辑收藏"直达）
                    initialAppKey = initialAppKey,
                    // folders 阶段：文件夹入口接通（原版默认行为；FavoriteFoldersScreen
                    // 经 shim actions.setFolderFavorites 直连宿主 Room）
                    onDone = { overlay = null },
                )
            },
            // D7（2026-12-07）：上游 AppDetails 全家挂载槽。
            //   uiState 用 GraceLauncherUiStateAdapter.toLauncherUiState()（全量投影：
            //   settings / shownShortcutKeys / savedShortcutKeys / folders / categories）；
            //   actions 的详情/弹层编辑动作由 LauncherDetailsOverlays 用 AppDetailsActions
            //   的真实实现整体覆盖（LauncherActions 默认 lambda 拿不到 Context）。
            // G-2（2026-12-20）：
            //   - hostContext（宿主 Context）给数据层：LocalContext 是模块资源 Context，
            //     其数据库/SP 目录宿主进程不可写；
            //   - hostScope 用路由级长生命周期 scope：hideApp/deleteFolder/updateSettings 等
            //     在 onChange(null) 关闭弹层后仍要完成写库（弹层级 rememberCoroutineScope 会随组合取消）；
            //   - onRequestPopupWidgetPicker：弹层编辑器「添加小组件」→ 复用 addPopupWidgetRequests
            //     同款流程（关弹层 → 加载 provider → popupPickerOwner 打开弹层模式 WidgetPicker）。
            details = { detailOverlay ->
                val detailState = remember(state) { state.toLauncherUiState() }
                val detailActions = remember(viewModel) {
                    GraceFavoritesShim.actions(viewModel).copy(
                        // 移除已保存快捷方式：宿主 ShortcutSync.removeShortcut 落 Room +
                        // dismissShortcut + 清图标设计（ShortcutSync.kt:318）。它内部异步
                        // launch 且返回 Unit，故此处恒 true —— AppDetailsSheet 的确认框
                        // 据此关闭；真实移除在 IO 协程完成（失败已在内部 ModLog）。
                        removeShortcut = { app -> viewModel.removeShortcut(app); true },
                    )
                }
                com.galaxyrio.gracelauncher.ui.overlays.LauncherDetailsOverlays(
                    overlay = detailOverlay,
                    uiState = detailState,
                    actions = detailActions,
                    onChange = { overlay = it },
                    onLaunchApp = { app -> launchApp(app) },
                    // 消费段：saved_shortcuts.showInAppList / renames 落库后触发宿主重装饰
                    // （AppsLoader 的 decorate 读取这两个快照，非 Flow 观察）。
                    onShortcutVisibilityChanged = { viewModel.refreshApps() },
                    hostContext = hostContext,
                    hostScope = scope,
                    onRequestPopupWidgetPicker = { ownerKey ->
                        drawerOpen = false
                        selectedLetter = null
                        searchOpen = false
                        overlay = null
                        editingHome = false
                        pickerOpen = false
                        popupWidgetReturn = null
                        viewModel.loadWidgetProviders()
                        popupPickerOwner = ownerKey
                    },
                )
            },
            // folders 阶段：文件夹弹层（原版 LauncherSheets.kt:164-197；成员路由层解析）
            folder = {
                // 分发保证 slot 仅在 overlay is Folder 时组合
                val folderOverlay = overlay as LauncherOverlay.Folder
                // G-3（2026-12-20）：内置文件夹（最近安装 / 私密空间）不在 Room folders 表 →
                // 用 overlay 携带的即时 folder（LauncherUiState.recentlyInstalledFolder 派生），
                // 否则找不到会立刻把弹层关掉（最近安装 点开无反应）。
                val folder = state.folders.firstOrNull { it.id == folderOverlay.folder.id }
                    ?: folderOverlay.folder.takeIf {
                        it.id == com.galaxyrio.gracelauncher.data.RecentlyInstalledFolderId ||
                            it.id == com.galaxyrio.gracelauncher.data.PrivateSpaceFolderId
                    }
                if (folder == null) {
                    // 原版 LauncherSheets.kt:172-174：文件夹已删 → 关闭弹层
                    androidx.compose.runtime.LaunchedEffect(folderOverlay.folder.id) { overlay = null }
                } else {
                    FolderPopup(
                        folder = folder,
                        // hotfix folders2：成员解析含已保存快捷方式（appKeys 里的 shortcut key）
                        apps = state.apps + state.savedShortcutApps,
                        // hotfix folders2：弹层 widget 项（原版 ShortcutPopup entry.widget 分支）
                        widgets = state.folderWidgets[folder.id].orEmpty(),
                        // 上游同步 1.2.0（S5b）：弹层 widget 尺寸/缩放/全宽回写
                        onUpdateWidget = { key, layout, save ->
                            viewModel.updatePopupWidget(key, layout, save)
                        },
                        anchor = folderOverlay.anchor,
                        reveal = folderOverlay.reveal,
                        onLaunchApp = { app, bounds ->
                            overlay = null
                            launchApp(app, bounds)
                        },
                        onEdit = {
                            overlay = null
                            openGraceSettingsInModule(context, "folders")
                        },
                        // D7：文件夹长按 → 文件夹详情面板（上游 LauncherSheets.kt:211-216）。
                        // 上游 returnTo 仅对内置档案文件夹（私密/工作/最近安装）非 null，
                        // 普通用户文件夹为 null —— 详情关闭即回桌面，不回弹文件夹弹层。
                        onDetails = { member ->
                            overlay = com.galaxyrio.gracelauncher.ui.overlays.LauncherOverlay.AppDetails(member)
                        },
                        onDismiss = { overlay = null },
                    )
                }
            },
        )
    }
    } // CompositionLocalProvider(LocalAppTransitions)
}

private fun Rect.toAndroidRect() = android.graphics.Rect(
    left.toInt(), top.toInt(), right.toInt(), bottom.toInt(),
)

private fun Modifier.retainedPage(visible: Boolean): Modifier =
    // A premeasured page must not leak hidden apps into TalkBack's tree.
    then(if (visible) Modifier else Modifier.clearAndSetSemantics {}).layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        if (visible) placeable.placeRelative(0, 0)
    }
}
