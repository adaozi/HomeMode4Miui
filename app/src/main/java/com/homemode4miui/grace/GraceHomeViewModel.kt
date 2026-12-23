/*
 * P1 裁剪版 ViewModel —— 新建文件（非搬运），语义对齐 GraceLauncher v1.1.4 的
 * ui/LauncherViewModel.kt（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）。
 *
 * 与原版 LauncherViewModel 的关系（PORTING_GraceLauncher.md B1.3/B3.x/B4.x）：
 *   - 保留：应用加载（AppRepository：LauncherApps 查询 + PM 兜底 + LauncherAppOrder 排序）、
 *     favorites（FavoritesStore SP 收藏/排序/迁移，原版 v1.1.4 favorites 即走 SP）、
 *     settings（GraceSettingsRepository：Room launcher_settings 表 + SP seed 迁移，
 *     P3 起 Room 为准）、包变化广播自刷新、时钟打开路径（Android 标准 SHOW_ALARMS，
 *     对齐原版 LauncherSettings.clockAppKey == null 的默认语义）
 *   - P4 新增：ShortcutRepository（弹层快捷方式查询/缓存/启动）、
 *     widget 管理链路（allocate → bind → 写库 → configure 启动 → 删除；
 *     原版此链路在 WidgetSetupActivity —— 模块 App 进程 Room 与宿主不互通，
 *     故本模块在宿主进程内完成，picker UI 为宿主 Compose 全屏浮层）、
 *     homeLayout 读写（topOffset/widgetHeight，Room launcher_settings.homeLayoutJson）
 *   - 裁剪：folders、Private Space UI 载体（folders 阶段）
 *   - P6 新增（B6.x，PORTING_GraceLauncher.md）：附属特性接线 ——
 *     ① 桥快照接收（GraceBridgeReceiver：媒体/通知/天气 JSON → 状态流）；
 *     ② 命令上行（媒体控制/通知打开与清除/天气刷新 → 模块 App 进程执行）；
 *     ③ 日程（CalendarRepository 宿主进程直读 + READ_CALENDAR 能力探测降级）；
 *     ④ 图标包（AppRepository.loadApps(iconPackPackages) 渲染装饰）；
 *     ⑤ 通知监听权限探测（无权限 = 媒体/通知组件隐藏，不阻塞主链路）
 *
 * 宿主进程注意：本类在 com.miui.home 进程内运行，AndroidViewModel 持有的
 * Application 即宿主 Application；receiver 注销由 GraceHomeView.onHomeDetached
 * 显式调用 shutdown()（手动构造的 ViewModel 不走 onCleared）。
 */
package com.homemode4miui.grace

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetProviderInfo
import android.content.pm.ActivityInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.galaxyrio.gracelauncher.data.AppRepository
import com.galaxyrio.gracelauncher.data.FavoritesStore
import com.galaxyrio.gracelauncher.data.GraceHomeSettings
import com.galaxyrio.gracelauncher.data.WorkProfileFolderId
import com.galaxyrio.gracelauncher.data.PrivateSpaceDisplay
import com.galaxyrio.gracelauncher.data.GraceSettingsRepository
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherAppOrder
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.LauncherShortcut
import com.galaxyrio.gracelauncher.data.ShortcutRepository
import com.galaxyrio.gracelauncher.data.ShortcutResult
import com.galaxyrio.gracelauncher.data.media.MediaCommand
import com.galaxyrio.gracelauncher.data.media.MediaSessionRepository
import com.galaxyrio.gracelauncher.data.media.NowPlaying
import com.galaxyrio.gracelauncher.data.tasks.TaskCompletionResult
import com.galaxyrio.gracelauncher.data.tasks.TaskItem
import com.galaxyrio.gracelauncher.data.tasks.TasksPreferences
import com.galaxyrio.gracelauncher.data.tasks.TasksRepository
import com.galaxyrio.gracelauncher.data.tasks.TasksState
import com.galaxyrio.gracelauncher.data.weather.WeatherState
import com.galaxyrio.gracelauncher.data.weather.WeatherStatus
import com.galaxyrio.gracelauncher.platform.ClockLaunchResult
import com.galaxyrio.gracelauncher.platform.ClockLauncher
import com.homemode4miui.R
import com.homemode4miui.bridge.GraceBridge
import com.homemode4miui.bridge.GraceSettingsBridge
import com.homemode4miui.util.ModLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

class GraceHomeViewModel(application: Application) : AndroidViewModel(application) {
    private val favoritesStore = FavoritesStore(application)
    private val appRepository = AppRepository(application)
    private val settingsRepository = GraceSettingsRepository(application)
    /** 上游 1.2.3：使用时长采集（数字健康 / 常用应用类别）。 */
    private val usageRepository = com.galaxyrio.gracelauncher.data.UsageRepository.get(application)
    private var usageJob: kotlinx.coroutines.Job? = null
    /** P6（B6.2）：日程仓储已迁至 AgendaFeed（2026-11-15 拆分第 2 步）。 */
    /** P6（B6.1/B6.2/B6.3）：桥快照接收（模块 App 进程 → 宿主进程显式广播）。 */
    private val bridgeReceiver = GraceBridgeReceiver(this)
    /** C 组（C3）：设置命令引擎（模块设置页 → 本进程落 Room/SP → 快照回推）。 */
    private val settingsHostEngine: GraceSettingsHostEngine by lazy {
        GraceSettingsHostEngine(application, viewModelScope, ::onSettingsMutated, ::onBridgeMoveWidget,
            ::onBridgeAddWidget, ::onBridgeAddPopupWidget, ::onBridgeShortcutQuery,
            weatherJson = {
                val w = _uiState.value.weather
                if (w.status == WeatherStatus.Disabled) null else GraceBridge.encodeWeatherWire(w)
            },
            onWeatherRefresh = { refreshWeatherForSettings() },
            onRefreshUsage = { refreshUsage(forceRanking = true) },
            onUsage = { usage -> _uiState.update { it.copy(usage = usage) } },
            appCatalog = {
                _uiState.value.apps.map { app ->
                    com.homemode4miui.bridge.GraceSettingsBridge.AppWire(
                        component = app.componentName.flattenToString(),
                        label = app.label,
                        serial = app.userSerial,
                    )
                }
            })
    }
    /**
     * B6.2 天气宿主引擎**已迁至 WeatherFeed**（2026-11-15 拆分第 3 步）。
     * 原先那两个引擎互相引用（设置刷新 ↔ 天气回推快照）靠 by lazy 断开初始化环，
     * 现在由 VM 注入两个 lambda（preferredLocationId / onSnapshotInvalidated）实现同样的解耦。
     */
    /**
     * 上游同步 v1.1.8 S8b：图标渲染管线（moduleResourceContext / ItemIconStore）
     * **已迁至 AppsLoader**（拆分第 8 步）—— 它只被图标装饰链路消费。
     */

    // ---- 设置页 widget 命令入口（moveWidget / addWidget / addPopupWidget 三个 request flow）
    //      已随 widget 域迁至 WidgetSlot（拆分第 5 步）；VM 保留 onBridge* 私有转发，
    //      因为 GraceSettingsHostEngine 的构造参数是方法引用。 ----

    /** hotfix2：设置页"移动小部件"命令 → 桌面进入 widget 编辑模式（原版同进程直改 editingHome）。 */
    private fun onBridgeMoveWidget() = widget.onMoveWidget()

    /** 上游同步补漏：设置页"添加自定义小组件"命令 → 桌面开 WidgetPicker（跨进程 UI 动作）。 */
    private fun onBridgeAddWidget() = widget.onAddWidget()

    /** folders 阶段（hotfix folders2）：设置页"添加新的小组件"命令 → 桌面开 WidgetPicker 弹层模式。 */
    private fun onBridgeAddPopupWidget(ownerKey: String) = widget.onAddPopupWidget(ownerKey)

    private val _uiState = MutableStateFlow(GraceHomeUiState(
        // Room 首读前的瞬时默认（loadInitial 在 init 即触发，正常先于首帧组合到达）
        settings = GraceHomeSettings(),
    ))
    val uiState = _uiState.asStateFlow()

    private var rotationJob: Job? = null

    /**
     * 屏幕旋转消费端接线：设置值 → 宿主 Launcher Activity.requestedOrientation。
     *
     * 写入侧两处开关（LabSettings / ScreenSettings）写同一个 allowScreenRotation
     * → Room → 桥 → 本进程 SettingsSync 观察流 → _uiState.settings（契约 §2 五落点已齐）。
     * true = SCREEN_ORIENTATION_UNSPECIFIED（跟随系统）；false = SCREEN_ORIENTATION_PORTRAIT。
     * MIUI 宿主可能拒绝第三方改 orientation（契约 G7 宿主能力限制）：每次调用全
     * runCatching + ModLog，失败只记日志、绝不带崩宿主（契约 M7）。
     */
    fun bindScreenRotation(activity: Activity) {
        rotationJob?.cancel()
        rotationJob = viewModelScope.launch {
            _uiState.map { it.settings.allowScreenRotation }.distinctUntilChanged().collect { allowed ->
                applyScreenRotation(activity, allowed)
            }
        }
    }

    /** onHomeAttached 复用路径补一次（宿主可能自行复位 orientation），幂等。 */
    fun applyScreenRotation(activity: Activity) =
        applyScreenRotation(activity, _uiState.value.settings.allowScreenRotation)

    private fun applyScreenRotation(activity: Activity, allowed: Boolean) {
        runCatching {
            if (activity.isFinishing || activity.isDestroyed) return@runCatching
            val requested = if (allowed) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            if (activity.requestedOrientation != requested) {
                activity.requestedOrientation = requested
                ModLog.i("GraceHomeViewModel screenRotation -> $requested (allow=$allowed)")
            }
        }.onFailure { ModLog.e("GraceHomeViewModel applyScreenRotation failed", it) }
    }

    /** 日程域（2026-11-15 拆分第 2 步）：events / scheduleStatus 与日历失效链的持有者。 */
    private val agenda = AgendaFeed(application, viewModelScope, _uiState)

    /**
     * 设置域（拆分第 7 步）：settings / hidden_apps / folders 三条 Room 观察流、
     * 收藏序、文件夹收藏、图标包面板。全仓的**公共写通道** —— 其他域通过
     * `settings.update(lambda)` 落库（WidgetSlot 的 homeLayout 即走这里）。
     */
    private val settings = SettingsSync(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        settingsRepository = settingsRepository,
        favoritesStore = favoritesStore,
        onIconPacksChanged = { refreshApps() },
        installedIconPacks = { appRepository.iconPacks.installedPacks() },
        // G-6：重命名 / 文件夹名变化 → 轻量重装饰（实现见 onDecorationInputsChanged）
        onDecorationInputsChanged = ::onDecorationInputsChanged,
    )

    /** 天气域（拆分第 3 步）：weather 状态 + 小米天气 provider 直读引擎。 */
    private val weather = WeatherFeed(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        // 首选城市是设置域的数据（宿主 Room 行），以 lambda 注入避免域间持有
        preferredLocationId = { settingsHostEngine.currentWeatherLocationId() },
        onSnapshotInvalidated = { settingsHostEngine.pushSnapshot() },
    )

    /** 桥快照域（拆分第 4 步）：通知/媒体状态、回放抑制三段时间窗、命令上行。 */
    private val bridge = BridgeInbox(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        // 回前台顺带补读日程（后台期间日历可能被改）；Manual 模式由 AgendaFeed 内部抑制
        onReturnedToForeground = { refreshAgendaOnHomeEntry() },
    )

    /** 部件域（拆分第 5 步）：picker 数据、增删/配置、homeLayout 编辑把手。 */
    private val widget = WidgetSlot(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        settingsRepository = settingsRepository,
        updateSettings = { transform -> settings.update(transform) },
    )

    /**
     * 应用装载域（拆分第 8 步）：枚举 / 全量解码 / 图标装饰 / decorateMutex + 代际。
     *
     * 对 ShortcutSync **零直接依赖**：装载前的 pinned 对账、装饰尾部的快捷方式重建
     * 都用 lambda 注入 —— 因为 ShortcutSync 反过来要调本类的 decorate（双向依赖，
     * 见 docs/VIEWMODEL_SPLIT_PLAN.md §4-8）。
     */
    private val appsLoader: AppsLoader = AppsLoader(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        appRepository = appRepository,
        settingsRepository = settingsRepository,
        favoritesStore = favoritesStore,
        onRefreshPinned = { shortcuts.syncPinned(force = true) },
        buildShortcuts = { rows -> shortcuts.buildForRows(rows) },
    )

    /**
     * 快捷方式域（拆分第 6 步）：saved_shortcuts 对账 / 图标解码 / 查询 / 启动 / 系统回调。
     *
     * 注意 decorate 是 lambda 而非 AppsLoader 实例：buildShortcutApps 要调装饰，
     * 而装饰路径（applyItemIconSnapshot）又要回调 buildForRows —— 双向依赖，
     * 只能靠「谁调用谁传参」断开（见 docs/VIEWMODEL_SPLIT_PLAN.md §4-8）。
     */
    private val shortcuts: ShortcutSync = ShortcutSync(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        shortcutRepository = ShortcutRepository(application),
        decorate = { list -> appsLoader.decorate(list) },
        onFavoriteKeyOrphaned = { key -> settings.dropFavoriteKey(key) },
        // G-13：pin 钩子落库 + 写收藏后自广播 → 刷新收藏序（实现见 onPinnedShortcutSaved）
        onPinnedShortcutSaved = ::onPinnedShortcutSaved,
    )

    // ---- Route 访问面（转发到 WidgetSlot，保持 UI 零改动）----
    val widgetProviders = widget.widgetProviders
    val widgetPickerBusy = widget.widgetPickerBusy
    val widgetSetupResults = widget.widgetSetupResults
    val moveWidgetRequests = widget.moveWidgetRequests
    val addWidgetRequests = widget.addWidgetRequests
    val addPopupWidgetRequests = widget.addPopupWidgetRequests

    /**
     * P2：Home 键回桌面请求流（GraceHomeView.onHomeIntent 转发）。路由层收集后
     * 复位两态 UI（关抽屉/搜索/字母 scrub），对齐原版 returnHomeRequests 语义。
     */
    private val _returnHomeRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val returnHomeRequests: kotlinx.coroutines.flow.SharedFlow<Unit> = _returnHomeRequests

    /**
     * hotfix return-anim：HOME intent 透传流（返回动画恢复）。Intent 原样携带
     * Quickstep 注入的 GestureNavContract extra（gesture_nav_contract_v1）；null =
     * 已在桌面复位路径（onNewIntentWhenAlreadyOnHome，无合约）。路由层收集后转发
     * LauncherAppTransitions.onHomeIntent —— 上游 MainActivity 同构接线。
     */
    private val _homeIntentRequests = MutableSharedFlow<Intent?>(extraBufferCapacity = 4)
    val homeIntentRequests: kotlinx.coroutines.flow.SharedFlow<Intent?> = _homeIntentRequests

    // ---- P4：widget picker 状态 / WidgetController 已迁至 WidgetSlot（拆分第 5 步）----

    // 应用装载域（appLoadJob / iconsJob / 装饰互斥代际 / 壁纸与包变化广播 /
    //  iconStore）已迁至 AppsLoader（拆分第 8 步）。

    init {
        // 装载域（拆分第 8 步）：注册包变化/壁纸广播 + 启动 item_icons 跟随
        appsLoader.start()
        // P6：桥快照广播。hotfix1：必须 EXPORTED —— NOT_EXPORTED 动态 receiver 在
        // Android 13+ 只收同 UID/系统广播，模块进程（异 UID）的显式 setPackage 广播
        // 被系统丢弃（授权后媒体行不出现的根因）。信任面见 GraceBridgeReceiver 头注。
        ContextCompat.registerReceiver(application, bridgeReceiver, GraceBridgeReceiver.intentFilter(),
            ContextCompat.RECEIVER_EXPORTED)
        // notif1：挂载即拉取快照 —— 引擎指纹去重是模块进程持久单例，桌面重启后
        // 重启前的通知/媒体快照不会重发（要等新通知/切歌），必须显式拉取。
        bridge.requestSnapshot()
        // B6.2：天气首装载（本进程直读小米天气 provider；后续 ContentObserver 失效）
        weather.refresh("mount")
        // 数字健康：首刷 + 设置变化跟随（enabled 变化时才真正查询，见 refreshUsage）
        refreshUsage()
        viewModelScope.launch {
            _uiState.map { it.settings.digitalWellbeing }.distinctUntilChanged().collect {
                refreshUsage()
            }
        }
        // 日历刷新频率（refreshMode）消费：模式切换 / 查询窗口变化都重算定时器。
        // 上游 LauncherViewModel.updateCalendarRefreshPolicy 同构；StateFlow 首次收集即应用当前值。
        viewModelScope.launch {
            _uiState.map { Triple(it.settings.calendarAgenda, it.settings.calendar.refreshMode, it.settings.calendar.query) }
                .distinctUntilChanged().collect { agenda.updateRefreshPolicy() }
        }
        // 设置域（拆分第 7 步）：启动 settings / hidden_apps / folders 三条 Room 观察流
        settings.start()
        // 快捷方式域（拆分第 6 步）：启动 saved_shortcuts 流跟随 + 注册系统 shortcut 回调
        shortcuts.start()
        refreshApps()
        // perf2（功耗/冷启动专项）：shortcut/media 权限探测各含一次【同步 binder 往返】
        // （hasShortcutHostPermission / isNotificationListenerAccessGranted 查询），
        // 原实现串行跑在挂载主线程（GraceHomeView.onHomeAttached 内构造本 VM），
        // 直接计入桌面冷启动关键路径。改为协程延后一拍：首帧后立即执行，两个状态
        // 位到达前 UI 按"无权限"默认渲染，有权限时随后点亮 —— 无视觉回退。
        viewModelScope.launch {
            refreshShortcutAccess()
            refreshMediaAccess()
        }
        refreshAgenda()
        // G-1（2026-12-20）：Tasks.org 策略同步 —— 宿主 Room 设置（calendar.tasksOrg）为准，
        // 变化（含模块设置页经桥落库后的回流 / 首读）即下发模块 TasksBridge；模块进程持有
        // READ/WRITE_TASKS 权限，宿主只投影状态（契约 G1/G2）。仅策略字段变化才发命令。
        viewModelScope.launch {
            _uiState.map { it.settings.calendar.tasksOrg }.distinctUntilChanged().collect { preferences ->
                bridge.syncTasksPolicy(preferences)
            }
        }
        // B6.2：天气首装载已由 init 的 weatherHostEngine.refresh("mount") 承接
        // （本进程直读 provider，不再向模块进程请求）
    }

    /** 补齐「桌面上的快捷方式」（实现见 ShortcutSync：系统 pinned 对账 + 图标解码 + upsert）。 */
    fun syncPinnedShortcuts(force: Boolean = false) = shortcuts.syncPinned(force)

    /** 用户主动移除快捷方式（dismiss + 系统 unpin + 清图标设计，见 ShortcutSync）。 */
    fun removeShortcut(app: LauncherApp) = shortcuts.removeShortcut(app)

    /**
     * 应用装载入口（实现见 AppsLoader：枚举 → 全量解码 → 装饰 → 锁内原子换入）。
     * 包变化广播、图标包切换、挂载首次装载都走这里，内部按代际丢弃过期结果。
     */
    fun refreshApps() = appsLoader.refreshApps()

    /**
     * 原版 AppRepository.launch 对齐：LauncherApps.startMainActivity（宿主即默认桌面）。
     * P5（B5.1）：透传 sourceBounds/options —— AppLaunchTransition 的动画请求
     * （thumbnail scale-up），由 GraceLauncherRoute.launchApp 构造。
     */
    fun launch(app: LauncherApp, sourceBounds: Rect? = null, options: Bundle? = null): Boolean {
        if (app.folderId != null) return false
        // 上游 LauncherViewModel.launch 逐字：快捷方式项走 startShortcut（抽屉里
        // showInAppList 的 pin 快捷方式、弹层快捷方式同路径），不能按主 Activity 启动
        app.shortcut?.let { return launchShortcut(it, sourceBounds, options) }
        return appRepository.launch(app, sourceBounds, options).also { success ->
            if (!success) ModLog.e("GraceHomeViewModel launch failed: ${app.key}", null)
        }
    }

    /** P1 应用信息入口（长按收藏行菜单）；原版走 AppDetails 弹层，P4 恢复。 */
    fun openAppDetails(app: LauncherApp): Boolean = runCatching {
        val context = getApplication<Application>()
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { ModLog.e("GraceHomeViewModel openAppDetails failed: ${app.key}", it) }.isSuccess

    // ---- P4：快捷方式（实现见 ShortcutSync，签名对齐原版 LauncherActions 字段）----

    suspend fun loadShortcuts(app: LauncherApp): ShortcutResult = shortcuts.loadShortcuts(app)

    fun cachedShortcuts(app: LauncherApp): ShortcutResult? = shortcuts.cachedShortcuts(app)

    fun prepareShortcuts(app: LauncherApp) = shortcuts.prepareShortcuts(app)

    fun launchShortcut(
        shortcut: LauncherShortcut,
        sourceBounds: Rect? = null,
        options: Bundle? = null,
    ): Boolean = shortcuts.launchShortcut(shortcut, sourceBounds, options)

    private fun refreshShortcutAccess() = shortcuts.refreshAccess()

    // ---- widget 增删 / 配置（拆分第 5 步：实现见 WidgetSlot）----

    fun loadWidgetProviders() = widget.loadProviders()

    fun addHomeWidget(info: AppWidgetProviderInfo) = widget.addHome(info)

    fun removeHomeWidget() = widget.removeHome()

    fun addPopupWidgetTo(ownerKey: String, info: AppWidgetProviderInfo) =
        widget.addPopupTo(ownerKey, info)

    /** folders 阶段：模块设置页快捷方式代查（实现见 ShortcutSync）。 */
    private fun onBridgeShortcutQuery(json: String) = shortcuts.onBridgeQuery(json)

    // ---- homeLayout 编辑把手 / 配置页（实现见 WidgetSlot）----

    fun configureHomeWidget() = widget.configure()

    fun updateHomeLayoutTopOffset(offset: Float) = widget.updateTopOffset(offset)

    fun updateHomeLayoutWidgetHeight(height: Int) = widget.updateWidgetHeight(height)

    fun updateHomeOrder(order: List<String>) = widget.updateHomeOrder(order)

    /**
     * P11b 一次性迁移：把 FavoritesStore 里保存的收藏顺序并入 `homeLayout.homeOrder`。
     *
     * 背景：上游 1.2.2+ 首页顺序是**单一来源** homeOrder（区块 / 类别 / 收藏都是其中条目）；
     * 模块此前双源 —— FavoritesStore(SP) 存收藏顺序，homeOrder 只存区块顺序。
     * 本函数幂等（homeOrder 非空即跳过），且写失败不影响旧读取路径（收藏仍从 Store 读）。
     */
    fun migrateFavoritesToHomeOrder() {
        val state = _uiState.value
        if (!state.homeReady) return
        if (!state.settings.homeLayout.homeOrder.isNullOrEmpty()) return
        if (state.favoriteOrder.isEmpty()) return
        val blocks = buildList {
            if (state.settings.clockEnabled || state.settings.calendarAgenda) {
                add(com.galaxyrio.gracelauncher.data.GraceWidget.ClockCalendar.key)
            }
            if (state.settings.homeLayout.hasWidget) add("widget:${state.settings.homeLayout.widgetId}")
            if (state.settings.mediaPlayer) add(com.galaxyrio.gracelauncher.data.GraceWidget.Media.key)
        }
        val order = (blocks + state.favoriteOrder).distinct()
        ModLog.i("favorites→homeOrder migrate: blocks=" + blocks.size
            + " favorites=" + state.favoriteOrder.size + " total=" + order.size)
        updateHomeOrder(order)
    }

    fun updatePopupWidget(
        ownerKey: String,
        layout: com.galaxyrio.gracelauncher.data.HomeLayout,
        save: Boolean,
    ) = widget.updatePopupWidget(ownerKey, layout, save)

    /**
     * 打开时钟：优先用户在设置页选定的自定义时钟应用（clockAppKey，5 落点齐全），
     * 未设置 / 组件串无法解析 / 应用已卸载 / 无 handler 时回落系统闹钟
     * （AlarmClock.ACTION_SHOW_ALARMS）。
     *
     * 审计修缮（CODE_AUDIT_2026-10-16 一-1）：此前无条件发 SHOW_ALARMS，设置页选完
     * 自定义时钟应用落库成功但桌面点击仍打开系统闹钟 —— 「设置改了不生效」。
     * 执行端走 P13 新建的 platform/ClockLauncher（内部全 catch，M7 宿主零崩溃）。
     * G5：自定义应用失效必须降级到系统闹钟，不能「点了没反应」。
     */
    fun openClock(): Boolean {
        val context = getApplication<Application>()
        val appKey = _uiState.value.settings.clockAppKey?.takeIf { it.isNotBlank() }
        if (appKey != null && ClockLauncher.open(context, appKey) == ClockLaunchResult.Opened) return true
        // 回落：未设置 / 自定义应用已卸载或被禁（ActivityNotFoundException → NoHandler）
        // / 其它失败（Failed）→ 标准 SHOW_ALARMS。
        return ClockLauncher.open(context) == ClockLaunchResult.Opened
    }

    // ---- 收藏 / 设置写通道 / 图标包（实现见 SettingsSync）----

    fun toggleFavorite(app: LauncherApp) = settings.toggleFavorite(app)

    fun reorderFavorites(keys: List<String>) = settings.reorderFavorites(keys)

    suspend fun setFolderFavorites(selection: Map<String, Boolean>): Boolean =
        settings.setFolderFavorites(selection)

    /** 设置页命令入口（落库与快照回推都在引擎协程内，onReceive 主线程零阻塞）。 */
    fun onSettingsCommand(cmd: String?, arg1: String?, arg2: String?, json: String?) {
        settingsHostEngine.handle(cmd, arg1, arg2, json)
    }

    /** 引擎落库回调（设置行走 Room 观察流自动生效，这里补 SP 面收藏序）。 */
    private fun onSettingsMutated() = settings.onMutated()

    /**
     * G-6：重命名（SP renames）或文件夹名变化 → 只重跑内存列表装饰（应用 / 文件夹 /
     * 快捷方式），不重新枚举应用；装载在途时让路（在途装载的 decorate 读最新输入）。
     */
    private fun onDecorationInputsChanged() = appsLoader.refreshDecorations()

    /** G-13：pin 钩子（宿主进程）已写 saved_shortcuts + FavoritesStore → 刷新收藏序。 */
    private fun onPinnedShortcutSaved() = settings.refreshFavoriteOrderAfterPin()

    fun updateSettings(transform: (GraceHomeSettings) -> GraceHomeSettings) = settings.update(transform)

    /**
     * 上游 1.2.3：刷新应用使用时长（数字健康）。
     * 只有在 digitalWellbeing 开启且有 UsageStats 权限时才真正查询；否则仅同步 hasAccess，
     * 让「常用应用」类别如实显示为空（而不是偷偷用默认值）。
     */
    fun refreshUsage(forceRanking: Boolean = false) {
        val state = _uiState.value
        if (state.isLoadingApps && state.apps.isEmpty()) return
        val settings = state.settings.digitalWellbeing
        val access = runCatching { usageRepository.hasAccess() }.getOrDefault(false)
        if (!settings.enabled || !access) {
            _uiState.update { it.copy(usage = com.galaxyrio.gracelauncher.data.UsageSnapshot(hasAccess = access)) }
            return
        }
        val needOpenCounts = state.settings.appCategories.orEmpty().any { category ->
            category.inclusion == com.galaxyrio.gracelauncher.data.CategoryInclusion.Dynamic &&
                category.dynamicRule == com.galaxyrio.gracelauncher.data.CategoryDynamicRule.FrequentlyOpened
        }
        _uiState.update { it.copy(usage = it.usage.copy(hasAccess = true, loading = true)) }
        usageJob?.cancel()
        usageJob = viewModelScope.launch {
            val result = runCatching { usageRepository.refresh(settings, forceRanking, needOpenCounts) }
                .getOrElse { com.galaxyrio.gracelauncher.data.UsageSnapshot(hasAccess = access) }
            // 结果只在设置没变的前提下写回（避免旧结果覆盖新设置）
            if (_uiState.value.settings.digitalWellbeing == settings) {
                _uiState.update { it.copy(usage = result) }
            }
        }
    }

    /**
     * 上游 1.2.3：刷新应用使用时长（数字健康）。
     * 只有在 digitalWellbeing 开启且有 UsageStats 权限时才真正查询；否则仅同步 hasAccess，
     * 让「常用应用」类别如实显示为空（而不是偷偷用默认值）。
     */

    /** Home 键回桌面（GraceHomeView.onHomeIntent 转发）：复位抽屉/搜索两态。 */
    fun requestReturnHome() {
        // hotfix1：hasMediaAccess 是启动时的一次性探测 —— 授权发生在桌面运行期，
        // Home 键回桌面是唯一稳定的刷新点（面板开关行 summary 依赖此状态）
        refreshMediaAccess()
        _returnHomeRequests.tryEmit(Unit)
    }

    /** hotfix return-anim：复位 + HOME intent 透传（上游 MainActivity.onNewIntent 同构）。 */
    fun onHomeIntent(intent: Intent?) {
        requestReturnHome()
        _homeIntentRequests.tryEmit(intent)
    }

    /** P2：搜索结果打开应用后记录最近使用（原版 LauncherViewModel.launchSearchApp 语义）。 */
    fun recordSearchApp(appKey: String) {
        updateSettings { it.copy(searchSettings = it.searchSettings.recordApp(appKey)) }
    }

    // ================= P6（B6.x）附属特性 =================

    /** B6.1：通知监听权限探测（实现见 BridgeInbox：模块 App 的 listener 组件，公开 API 任意进程可查）。 */
    fun refreshMediaAccess() = bridge.refreshMediaAccess()

    /**
     * B6.2：日程刷新（拆分第 2 步 —— 实现搬到 AgendaFeed：权限探测 / 静默刷新 /
     * ContentObserver 失效链 / 查询降级全在那边）。本方法保留为对外签名。
     */
    fun refreshAgenda() = agenda.refresh()

    /** 回前台补读：AgendaFeed 按 refreshMode 裁决（Manual 不自动刷新）。 */
    fun refreshAgendaOnHomeEntry() = agenda.refreshOnHomeEntry()

    /**
     * B6.2 权限降级：宿主 manifest 不可改、无法在宿主进程内弹 READ_CALENDAR 授权
     * ——"Connect calendar" 降级为打开系统日历应用（实现见 AgendaFeed）。
     */
    fun openCalendarApp(): Boolean = agenda.openCalendarApp()

    // ---- 桥快照摄入（GraceBridgeReceiver 转发；实现见 BridgeInbox）----

    fun onBridgeMedia(media: NowPlaying?, artChanged: Boolean) = bridge.onMedia(media, artChanged)

    fun onBridgeNotifications(snapshot: com.homemode4miui.bridge.NotificationSnapshot) =
        bridge.onNotifications(snapshot)

    /** D8（G-4）：通知快照解码失败 → 显式 Error 状态（保留上一份快照，不清行）。 */
    fun onBridgeNotificationError(error: Throwable? = null) = bridge.onNotificationError(error)

    /** 宿主桌面退后台 / 回前台（实现在 BridgeInbox：后台只滚动 pending，回前台一次性应用 + 700ms 宽限）。 */
    fun onHostPaused() = bridge.onHostPaused()

    fun onHostResumed() {
        bridge.onHostResumed()
        // G-14：回桌面检查图标包失败重试是否到期（上游 refreshOnResume 同款，到期才重刷）
        appsLoader.consumeDueIconPackRetries()
    }

    // ---- G-1（2026-12-20）：Tasks.org 任务链路 ----
    // 读/观察/写 provider 全在模块 App 进程 TasksBridge（READ/WRITE_TASKS 权限所在，契约 G1）；
    // 宿主只投影状态（tools/Agenda/时钟）并下发命令；直接 Intent 动作（打开任务/应用/详情页）
    // 在宿主进程完成（无需特殊权限，全链 runCatching + Toast 降级，M7）。

    /** 任务快照（模块进程 ACTION_TASKS 解码成功 → 合并窗口落 state）。 */
    fun onBridgeTasks(state: TasksState) = bridge.onTasks(state)

    /** 任务快照整包解码失败（G4/G5：保留上一份快照，状态置 Error）。 */
    fun onBridgeTasksError(error: Throwable? = null) = bridge.onTasksError(error)

    /** 任务完成回执（ACTION_TASK_RESULT：解锁勾选框 + 失败显式 Toast）。 */
    fun onBridgeTaskResult(id: Long, result: TaskCompletionResult) = bridge.onTaskResult(id, result)

    /** 下发任务策略（测试/特殊入口用；VM init 已观察设置流自动下发）。 */
    fun syncTasksPolicy(preferences: TasksPreferences) = bridge.syncTasksPolicy(preferences)

    /** 刷新任务（TasksSettings 重试 / TasksConnectionNotice Error 动作）：命令模块侧重读。 */
    fun refreshTasks() = bridge.refreshTasks()

    /** 完成任务（Agenda 勾选框）：前置校验 + 置灰 + 发 TASK_COMPLETE，写操作在模块进程。 */
    fun completeTask(task: TaskItem) = bridge.completeTask(task)

    /** 打开单条任务（上游 LauncherScreen.openTask 逐字语义 + NEW_TASK）：失败回落打开 Tasks.org。 */
    fun openTask(task: TaskItem) {
        val context = getApplication<Application>()
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(TasksRepository.taskUri(task.id), "vnd.android.cursor.item/vnd.org.tasks.task")
                .setPackage(TasksRepository.Package)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ModLog.e("GraceHomeViewModel openTask failed id=${task.id}", it) }.isSuccess
        if (!opened) launchTasksApp(newTask = false)
    }

    /** 新建任务（上游 LauncherScreen.newTask：Tasks.org static_new_task 同款导出 Activity）。 */
    fun newTask() = launchTasksApp(newTask = true)

    /** 打开 Tasks.org 首页（标准 launch intent）。 */
    fun openTasks() = launchTasksApp(newTask = false)

    /** 获取 Tasks.org（未安装/需更新时打开官网，上游 LauncherScreen.getTasks 同款）。 */
    fun getTasks() {
        val context = getApplication<Application>()
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://tasks.org"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            ModLog.e("GraceHomeViewModel getTasks failed", it)
            toast(R.string.app_unavailable)
        }
    }

    /**
     * 任务读取/写入权限授权引导（G7）：READ_TASKS / WRITE_TASKS 是 Tasks.org 定义的自定义
     * 权限，只有模块 App（com.homemode4miui）声明持有 —— 宿主进程无法弹权限框，
     * 故跳【模块自身】应用详情页由用户在该页授予（与模块 SettingsViewModel 同一路径）。
     */
    fun requestTasksAccess() = openTasksAccessSettings()

    fun openTasksAccessSettings() {
        val context = getApplication<Application>()
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", GraceBridge.PACKAGE_MODULE, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            ModLog.e("GraceHomeViewModel openTasksAccessSettings failed", it)
            toast(R.string.action_unavailable)
        }
    }

    /**
     * Tasks.org 启动链（对齐上游 LauncherScreen.newTask/openTasks + 原 Route.launchTasksApp）：
     * newTask 优先显式导出 Activity（`com.todoroo.astrid.activity.MainActivity` + open_task=0），
     * 失败回落标准 launch intent；未安装/被拒 → Toast 可见反馈（不静默）。
     */
    private fun launchTasksApp(newTask: Boolean) {
        val context = getApplication<Application>()
        val packageName = TasksRepository.Package
        if (newTask) {
            val explicit = Intent(Intent.ACTION_VIEW)
                .setClassName(packageName, "com.todoroo.astrid.activity.MainActivity")
                .putExtra("open_task", 0)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(explicit) }
                    .onFailure { ModLog.e("GraceHomeViewModel newTask failed", it) }.isSuccess) return
        }
        val home = runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }
            .onFailure { ModLog.e("GraceHomeViewModel Tasks.org launch probe failed", it) }
            .getOrNull()?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (home == null) {
            toast(R.string.app_unavailable)
            return
        }
        if (!runCatching { context.startActivity(home) }
                .onFailure { ModLog.e("GraceHomeViewModel openTasks failed", it) }.isSuccess) {
            toast(R.string.app_unavailable)
        }
    }

    private fun toast(resId: Int) {
        runCatching { Toast.makeText(getApplication(), resId, Toast.LENGTH_SHORT).show() }
            .onFailure { ModLog.e("GraceHomeViewModel toast failed res=$resId", it) }
    }

    // ---- 命令上行（宿主 → 模块 App 进程；命令在持有 token 的进程内执行）----

    /** B6.1：媒体控制（上一首/播放暂停/下一首/打开播放器）。 */
    fun controlMedia(sessionId: String, command: MediaCommand) = bridge.controlMedia(sessionId, command)

    /** B6.1：本地划走（原版 dismiss 语义：只影响本桌面显示，不取消系统通知）。 */
    fun dismissMedia(sessionId: String, revision: Long): Boolean = bridge.dismissMedia(sessionId, revision)

    /** B6.3：打开通知（contentIntent 由模块 App 进程以 BAL 选项发送）。 */
    fun openNotification(key: String, revision: Long): Boolean = bridge.openNotification(key, revision)

    /** B6.3：清除通知（系统侧 cancel，原版"等 onNotificationRemoved"语义经快照回流）。 */
    fun dismissNotification(key: String, revision: Long): Boolean = bridge.dismissNotification(key, revision)

    /** B6.2：天气刷新请求（实现见 WeatherFeed；宿主进程内直读小米天气 provider）。 */
    fun refreshWeather() = weather.refresh("manual")

    /** 设置页「刷新天气」命令入口（reason 独立，排障时能和手动刷新区分开）。 */
    private fun refreshWeatherForSettings() = weather.refresh("settings")

    // ---- B6.4：图标包选择（面板数据 + 单选落库）----

    /** 图标包面板数据（实现见 SettingsSync：null = 加载中）。 */
    val iconPacks = settings.iconPacks

    fun loadIconPacks() = settings.loadIconPacks()

    /** 单选简化（原版多选 fallback 顺序随 C 组设置页恢复）：null = 系统图标。 */
    fun setIconPack(pkg: String?) = settings.setIconPack(pkg)

    /** GraceHomeView.onHomeDetached 显式调用（手动构造的 ViewModel 不走 onCleared）。 */
    fun shutdown() {
        // 装载域：取消装载/图标流 + 解绑包变化/壁纸广播（实现见 AppsLoader.dispose）
        appsLoader.dispose()
        // 设置域：取消三条 Room 观察流（实现见 SettingsSync.dispose）
        settings.dispose()
        // 快捷方式域：取消流跟随 + 解绑系统回调 + 关闭仓储（实现见 ShortcutSync.dispose）
        shortcuts.dispose()
        // v2.9.126：日程失效监听解绑（实现已迁 AgendaFeed，dispose 负责 job + observer）
        agenda.dispose()
        // B6.2：天气引擎停摆（反注册 ContentObserver；VM 每次 attach 新建，dispose 即终态）
        weather.dispose()
        // 桥快照域：取消宽限期收尾 job + 清 pending
        bridge.dispose()
        // 屏幕旋转观察流（绑定宿主 Activity，detach 必须停）
        rotationJob?.cancel()
        rotationJob = null
        // 桥命令接收器（仍在 VM 内注册，见 init）
        runCatching { getApplication<Application>().unregisterReceiver(bridgeReceiver) }
            .onFailure { ModLog.e("GraceHomeViewModel unregister bridge receiver failed", it) }
    }
}
