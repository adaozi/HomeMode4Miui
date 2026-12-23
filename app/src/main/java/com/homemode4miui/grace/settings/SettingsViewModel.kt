/*
 * C 组（C1/C3）模块进程设置 ViewModel —— 新建文件（非搬运）。
 *
 * 语义对齐原版 LauncherViewModel 的设置面（GPL-3.0），但数据通路换桥：
 *   - 读：GraceSettingsSnapshotStore（宿主快照）+ 模块本地查询（应用列表/图标包/天气/
 *     快捷方式 —— PackageManager/LauncherApps/小米天气 provider 在模块进程可直接访问）；
 *   - 写：LauncherActions.updateSettings 等 → 乐观更新本地状态 + GraceSettingsBridge
 *     命令广播 → 宿主 GraceSettingsHostEngine 落 Room/SP → 快照回推（权威态收敛）。
 *
 * 降级登记（本阶段明确不做，详见 PORTING_GraceLauncher.md C 组验收节）：
 *   - 快照超时（桌面未挂载/广播被拦）→ settingsLoadFailed → 设置页整体只读
 *     （SettingsStorageState.canEdit 语义，与原版"Room 未 seed 不初始化草稿"同构）；
 *   - 图标设计器图片导入（importItemIcon）：图片文件必须落【宿主】filesDir 才能被
 *     宿主渲染，模块进程导入无意义 → 返回 false（UI 走 icon_edit_failed 提示）；
 *   - 私人空间建档/解锁（requestPrivateSpace）：需宿主 Activity 鉴权 → 乐观回调，
 *     编辑器 app 列表空（privateApps 不跨桥）；ps 状态行数据来自快照；
 *   - 弹层 widget 项（addPopupWidget/addWidget）：宿主 widget host 特有 → no-op；
 *   - 快捷方式查询（shortcuts/cachedShortcuts）：模块进程无 shortcut host 权限 →
 *     DefaultLauncherRequired（UI 显示"设为默认桌面"提示，与原版语义一致）。
 */
package com.homemode4miui.grace.settings

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.galaxyrio.gracelauncher.data.AgendaAppearance
import com.galaxyrio.gracelauncher.data.AgendaWidgetDraftKey
import com.galaxyrio.gracelauncher.data.AgendaWidgetKey
import com.galaxyrio.gracelauncher.data.AppRepository
import com.galaxyrio.gracelauncher.data.CalendarSource
import com.galaxyrio.gracelauncher.data.ClockStyle
import com.galaxyrio.gracelauncher.data.HomeLayout
import com.galaxyrio.gracelauncher.data.ItemIcon
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.LauncherShortcut
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.PopupItem
import com.galaxyrio.gracelauncher.data.PrivateSpaceDefaultName
import com.galaxyrio.gracelauncher.data.ShortcutRepository
import com.galaxyrio.gracelauncher.data.ShortcutResult
import com.galaxyrio.gracelauncher.data.ShortcutStatus
import com.galaxyrio.gracelauncher.data.WallpaperTextMode
import com.galaxyrio.gracelauncher.data.icons.IconPackRepository
import com.galaxyrio.gracelauncher.data.media.MediaCommand
import com.galaxyrio.gracelauncher.data.tasks.TaskCompletionResult
import com.galaxyrio.gracelauncher.data.tasks.TaskItem
import com.galaxyrio.gracelauncher.data.tasks.TasksRepository
import com.galaxyrio.gracelauncher.data.tasks.TasksState
import com.galaxyrio.gracelauncher.data.tasks.TasksStatus
import com.galaxyrio.gracelauncher.data.weather.MiuiWeatherRepository
import com.galaxyrio.gracelauncher.platform.PrivateSpaceController
import com.galaxyrio.gracelauncher.platform.PrivateSpaceState
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.ScheduleStatus
import com.homemode4miui.bridge.GraceSettingsBridge
import com.homemode4miui.bridge.GraceSettingsSnapshotStore
import com.homemode4miui.util.ModLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import com.galaxyrio.gracelauncher.data.synchronizeCategoryPlacement

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val appRepository = AppRepository(application)
    private val iconPacksRepository = IconPackRepository(application)
    private val shortcutRepository = ShortcutRepository(application)
    private val settingsWriteMutex = Mutex()
    /** 日历「立即刷新」反馈计时（宿主 observer 800ms 防抖 + 查询，留出余量）。 */
    private var agendaRefreshJob: Job? = null

    /**
     * 日历源读取已上移宿主进程（com.miui.home 自身持有 READ_CALENDAR 且在
     * CalendarProvider 白名单内）——与天气同模式，设置页只读快照回带，
     * 模块 App 进程不再声明 READ_CALENDAR，也不会弹第二次权限框。
     * Tasks.org 自定义权限仍由模块进程持有，保持直读。
     */
    private val tasksRepository = TasksRepository(application)
    private var tasksLoadJob: Job? = null

    /**
     * 宿主快照回带的应用清单（GraceSettingsBridge.Snapshot.appCatalog）。
     * 模块 App 进程枚举可见集可能少于宿主桌面（MIUI 对第三方调用方裁剪），
     * refreshApps 只用它补本地缺的 key，不参与装饰/图标链。
     */
    private var bridgedCatalog: List<com.galaxyrio.gracelauncher.data.LauncherApp> = emptyList()

    /** 快照到达前 true；超时仍无快照 → settingsLoadFailed（只读面）。 */
    private val _uiState = MutableStateFlow(LauncherUiState(
        isLoadingSettings = true,
        // 上游同步 v1.1.8 S8b（LauncherViewModel.kt:254）：Grace 按钮虚拟项注入。
        // IconDesignerSettings 经 findItem 解析后进入按钮特化面；仅为身份载体，
        // 预览位图由 IconDesigner 经 ItemIconStore.layers 现算（不依赖此处 icon）。
        graceButtonApp = com.galaxyrio.gracelauncher.data.icons.GraceButtonIcon.item(application),
    ))
    val uiState = _uiState.asStateFlow()

    /** hotfix2：跨进程 UI 动作后关闭设置页回桌面（moveWidget 请求桌面 editingHome）。 */
    private val _closeRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val closeRequests: kotlinx.coroutines.flow.SharedFlow<Unit> = _closeRequests

    init {
        GraceSettingsSnapshotStore.ensureRegistered(application)
        GraceSettingsSnapshotStore.requestSnapshot(application)
        // folders 阶段（hotfix folders2）：快捷方式代查回包接收（同快照生命周期）
        com.homemode4miui.bridge.GraceShortcutsRelay.ensureRegistered(application)

        viewModelScope.launch {
            // 快照超时（≈4s）：桌面未挂载/宿主被杀 → 只读。迟到快照到达后自然清除。
            delay(4_000)
            if (GraceSettingsSnapshotStore.snapshot.value == null) {
                ModLog.i("SettingsViewModel: snapshot timeout, settings read-only")
                // G4/G5：宿主不可达 ≠ 日历权限缺失，显式 Error 而非 PermissionRequired
                _uiState.update {
                    it.copy(isLoadingSettings = false, settingsLoadFailed = true,
                        calendarSourcesStatus = ScheduleStatus.Error)
                }
            }
        }
        viewModelScope.launch {
            GraceSettingsSnapshotStore.snapshot.collect { snapshot ->
                if (snapshot == null) return@collect
                // 保存后回读校验（C 方案）：先缓存权威行的 encodeRow，供超时兜底打日志，
                // 再走 applySnapshot，最后比对「待校验表」里的字段是否等于刚写的值。
                lastSnapshotRow = runCatching { GraceSettingsBridge.encodeRow(snapshot.settings) }.getOrNull()
                lastSnapshotPopups = snapshot.popupsJson
                applySnapshot(snapshot)
                verifyAgainstSnapshot(snapshot)
            }
        }
        refreshApps()
        refreshIconPacks()
        refreshWeather()
        // 日历页「立即刷新」恒灰修复：默认 ScheduleStatus.PermissionRequired 不代表真实权限。
        updateCalendarCapabilityStatus()
        // G7：日历源页 / Tasks.org 页首帧即按真实权限与 provider 状态填充，
        // 不再停在 LauncherUiState 的 Loading 默认空页（契约 G4/G5）。
        refreshCalendarSources()
        refreshTasks()
    }

    override fun onCleared() {
        GraceSettingsSnapshotStore.unregister(getApplication())
        com.homemode4miui.bridge.GraceShortcutsRelay.unregister(getApplication())
        super.onCleared()
    }

    fun refreshApps() {
        // G7：SettingsActivity.onResume 调本函数 —— 用户从宿主权限页返回时同步重拉
        // 日历源 / Tasks.org 状态，避免「已授权但设置页仍显示连接引导」。
        refreshCalendarSources()
        refreshTasks()
        loadAppsFromSnapshotCatalog()
    }

    /**
     * applySnapshot 内部的应用列表重算：只刷新本地装饰链，不再请求桥快照 ——
     * 否则 applySnapshot → refreshApps → REQUEST_SNAPSHOT → 新快照自激循环。
     */
    private fun loadAppsFromSnapshotCatalog() {
        viewModelScope.launch {
            runCatching {
                val local = appRepository.loadApps(_uiState.value.settings.enabledIconPackPackages)
                // 桥回带的宿主清单补差集：模块进程枚举不到、但宿主抽屉里有的应用
                // （装机实锤：pin/系统组件的个别应用设置页缺失 → 隐藏应用页找不到）。
                // 只补 key 缺失项，图标留空（AppSelectionList 走占位图），不覆盖本地装饰。
                val known = local.mapTo(HashSet()) { it.key }
                val apps = local + bridgedCatalog.filterNot { it.key in known }
                // 上游同步 v1.1.8 S8b：工作资料枚举（仅 managed profile，MIUI 双开不受影响）
                val workProfiles = appRepository.workProfiles()
                val workSerials = workProfiles.map { it.serial }.toSet()
                val workProfileApps = if (workProfiles.isNotEmpty()) {
                    appRepository.loadWorkApps(workProfiles, _uiState.value.settings.enabledIconPackPackages)
                } else emptyList()
                // 主列表收编：managed profile 应用排除（已进工作文件夹），MIUI 双开（clone）保留
                val personal = apps.filterNot { it.userSerial != null && it.userSerial in workSerials }
                _uiState.update { it.copy(apps = personal, isLoadingApps = false, appLoadFailed = false,
                    workProfiles = workProfiles, workProfileApps = workProfileApps) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                ModLog.e("SettingsViewModel: app load failed", error)
                _uiState.update { it.copy(isLoadingApps = false, appLoadFailed = true) }
            }
        }
    }

    fun refreshIconPacks() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingIconPacks = true) }
            val packs = runCatching { iconPacksRepository.installedPacks() }.getOrDefault(emptyList())
            _uiState.update { it.copy(iconPacks = packs, isLoadingIconPacks = false, iconPacksLoadFailed = false) }
        }
    }

    /**
     * B6.2：天气数据已上移宿主进程（小米天气 provider 白名单拒绝模块 App 进程，
     * 装机实锤 hasAccessProvider=false），本进程不再直读 —— 刷新 = 发宿主命令，
     * 新天气经 GraceSettingsBridge.Snapshot.weatherJson 回带（applySnapshot 解出）。
     */
    fun refreshWeather() {
        // 天气读取在宿主进程；新数据装载完成后宿主主动推快照回带（applySnapshot 解出）
        send(GraceSettingsBridge.Cmd.WEATHER_REFRESH)
    }

    /**
     * 日历设置页「立即刷新」（契约 G4/G5/G7）。
     *
     * 权限状态：模块进程用 PackageManager.checkPermission(READ_CALENDAR, 包名) 读宿主的
     * 授权态 —— 公开 API，不受 G1 的 NotificationListener 守卫影响；据此如实填
     * scheduleStatus，而不是沿用 LauncherUiState 的 PermissionRequired 默认值（恒灰根因）。
     *
     * 刷新触发：不需要新增桥命令。宿主 AgendaFeed.ensureObserver() 监听
     * CalendarContract.CONTENT_URI 及其 descendants，onChange → scheduleRefresh（800ms
     * 防抖）→ refresh() 在宿主进程重读 provider。故模块侧 notifyChange 同一 authority
     * 即可让宿主真正重载日历数据（syncToNetwork=false，避免触发账户同步）。
     * 全程 runCatching（M7）；notify 失败如实置 Error，不静默。
     */
    private fun refreshAgendaFromSettings() {
        if (!calendarCapabilityGranted()) {
            _uiState.update { it.copy(scheduleStatus = ScheduleStatus.PermissionRequired) }
            return
        }
        val notified = runCatching {
            getApplication<Application>().contentResolver.notifyChange(
                android.provider.CalendarContract.CONTENT_URI, null, false)
        }.onFailure { ModLog.e("SettingsViewModel: agenda notifyChange failed", it) }.isSuccess
        if (!notified) {
            _uiState.update { it.copy(scheduleStatus = ScheduleStatus.Error) }
            return
        }
        agendaRefreshJob?.cancel()
        _uiState.update { it.copy(scheduleStatus = ScheduleStatus.Loading) }
        agendaRefreshJob = viewModelScope.launch {
            delay(AGENDA_REFRESH_FEEDBACK_MS)
            updateCalendarCapabilityStatus()
        }
    }

    /** G1 例外说明：checkPermission(权限, 包名) 可查任意包授权态，无 NotificationListener 守卫。 */
    private fun calendarCapabilityGranted(): Boolean = runCatching {
        getApplication<Application>().packageManager.checkPermission(
            android.Manifest.permission.READ_CALENDAR,
            com.homemode4miui.bridge.GraceBridge.PACKAGE_HOST,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.onFailure { ModLog.e("SettingsViewModel: calendar permission probe failed", it) }
        .getOrDefault(false)

    /** 权限/开关变化后同步按钮能力位；G4：不用异常兜底猜权限。 */
    private fun updateCalendarCapabilityStatus() {
        val status = when {
            !_uiState.value.settings.calendarAgenda -> ScheduleStatus.Ready
            calendarCapabilityGranted() -> ScheduleStatus.Ready
            else -> ScheduleStatus.PermissionRequired
        }
        _uiState.update { it.copy(scheduleStatus = status) }
    }

    // ================= G7：日历源（宿主桥回推）/ Tasks.org 权限与 provider 读取（模块进程）=================

    /**
     * 「选择日历」页的数据填充（契约 G4：显式 ScheduleStatus，禁止静默空列表）。
     * 日历源已随天气模式上移宿主进程：本进程只发 REQUEST_SNAPSHOT，宿主直读
     * Calendars 表后回带 calendarSources + calendarSourcesStatus（applySnapshot 解开）。
     * 权限判定只在宿主进程做（宿主自身包名），模块不再探测/申请 READ_CALENDAR。
     */
    private fun refreshCalendarSources() {
        _uiState.update { it.copy(calendarSourcesStatus = ScheduleStatus.Loading) }
        send(GraceSettingsBridge.Cmd.REQUEST_SNAPSHOT)
    }

    /**
     * 授权引导（G7 ②）。READ_CALENDAR 只归宿主 com.miui.home —— 桌面日程 AgendaFeed
     * 与设置页「选择日历」共用这一份授权态；模块无权替宿主弹框，只能跳宿主的
     * 「应用详情 → 权限」让用户手动授予。
     * SettingsActivity 为 singleTop，用户返回后 CalendarSourcesSettings 的 RESUMED effect 会重拉。
     */
    private fun requestCalendarAccess() {
        if (calendarCapabilityGranted()) return // 已授权：不跳无意义的权限页
        val context = getApplication<Application>()
        val target = com.homemode4miui.bridge.GraceBridge.PACKAGE_HOST
        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$target")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }
                .onFailure { ModLog.e("SettingsViewModel: requestCalendarAccess failed", it) }.isSuccess) {
            showToast(com.homemode4miui.R.string.grace_action_unavailable)
        }
    }

    /** Tasks.org provider 读取镜像上游 requestTasksRead 的显式状态链（G4）。 */
    private fun refreshTasks() {
        val state = _uiState.value
        if (state.isLoadingSettings || state.settingsLoadFailed) return
        val preferences = state.settings.calendar.tasksOrg
        if (!preferences.enabled) {
            if (state.tasks.status != TasksStatus.Disabled) {
                _uiState.update { it.copy(tasks = TasksState(status = TasksStatus.Disabled)) }
            }
            return
        }
        if (tasksLoadJob?.isActive == true) return
        tasksLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(tasks = it.tasks.copy(status = TasksStatus.Loading)) }
            val snapshot = runCatching { tasksRepository.refresh(preferences.selectedListIds) }
                .onFailure { ModLog.e("SettingsViewModel: tasks refresh failed", it) }.getOrNull()
            _uiState.update { it.copy(tasks = snapshot?.state ?: TasksState(TasksStatus.Error)) }
        }
    }

    /**
     * Tasks.org 自定义权限（org.tasks.permission.READ_TASKS / WRITE_TASKS）无系统设置页入口，
     * 且 SettingsViewModel 非 Activity 无法起 requestPermissions launcher —— 按上游
     * openTasksAccessSettings 同一路径跳【模块自身】应用详情页（用户在该页授予权限）。
     * 未安装 Tasks.org 时先给明确提示（G5，不制造死链）。
     */
    private fun requestTasksAccess() {
        val context = getApplication<Application>()
        val installed = runCatching { context.packageManager.getApplicationInfo(TasksRepository.Package, 0) }.isSuccess
        if (!installed) {
            showToast(com.homemode4miui.R.string.grace_action_unavailable)
            return
        }
        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }
                .onFailure { ModLog.e("SettingsViewModel: requestTasksAccess failed", it) }.isSuccess) {
            showToast(com.homemode4miui.R.string.grace_action_unavailable)
        }
    }

    /** 打开单条任务：上游 1.3.1 LauncherScreen.openTask 逐字语义 + 未装降级。 */
    private fun openTask(task: TaskItem) {
        val context = getApplication<Application>()
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(TasksRepository.taskUri(task.id), "vnd.android.cursor.item/vnd.org.tasks.task")
            .setPackage(TasksRepository.Package)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }
                .onFailure { ModLog.e("SettingsViewModel: openTask failed", it) }.isSuccess) {
            openTasksApp(newTask = false) // 内部已含 launch intent / 官网 / Toast 三级降级
        }
    }

    /** 完成任务：provider 写操作在模块进程完成（WRITE_TASKS），失败显式文案不静默。 */
    private fun completeTask(task: TaskItem) {
        if (task.id in _uiState.value.completingTaskIds) return
        val context = getApplication<Application>()
        if (task.isReadOnly) {
            showToast(com.homemode4miui.R.string.tasks_read_only)
            return
        }
        if (runCatching { context.checkSelfPermission(TasksRepository.WritePermission) }
                .getOrDefault(android.content.pm.PackageManager.PERMISSION_DENIED) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            showToast(com.homemode4miui.R.string.tasks_write_permission_required)
            requestTasksAccess()
            return
        }
        _uiState.update { it.copy(completingTaskIds = it.completingTaskIds + task.id) }
        viewModelScope.launch {
            try {
                when (runCatching { tasksRepository.completeTask(task.id) }
                    .onFailure { ModLog.e("SettingsViewModel: completeTask failed", it) }
                    .getOrDefault(TaskCompletionResult.Error)) {
                    TaskCompletionResult.Success, TaskCompletionResult.NotFound -> refreshTasks()
                    TaskCompletionResult.PermissionRequired -> {
                        showToast(com.homemode4miui.R.string.tasks_write_permission_required)
                        requestTasksAccess()
                    }
                    TaskCompletionResult.ReadOnly -> showToast(com.homemode4miui.R.string.tasks_read_only)
                    TaskCompletionResult.Error -> showToast(com.homemode4miui.R.string.tasks_complete_error)
                }
            } finally {
                _uiState.update { it.copy(completingTaskIds = it.completingTaskIds - task.id) }
            }
        }
    }

    /** G5/M4：统一 Toast 出口，模块独立 string；Toast 自身也兜底（宿主零崩溃）。 */
    private fun showToast(textRes: Int) {
        runCatching {
            android.widget.Toast.makeText(getApplication<Application>(), textRes, android.widget.Toast.LENGTH_SHORT).show()
        }.onFailure { ModLog.e("SettingsViewModel: toast failed", it) }
    }

    /**
     * 宿主回带的快捷方式缩略图（Base64 PNG）→ ImageBitmap。
     * v2.9.155：图标设计器列表/预览需要真实图标，而模块进程没有 LauncherApps
     * 快捷方式图标权限（只有宿主有）；失败返回 null，列表退化为无图（可接受降级）。
     */
    private fun decodeShortcutThumbnail(png: String?): ImageBitmap? {
        if (png.isNullOrBlank()) return null
        return runCatching {
            val bytes = android.util.Base64.decode(png, android.util.Base64.NO_WRAP)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }

    /** 快照 → uiState（模块本地查询面保留，桥面覆盖）。 */
    private fun applySnapshot(snapshot: GraceSettingsBridge.Snapshot) {
        // 诊断（favorites-0）：设置页收藏来源是否为空
        com.homemode4miui.util.ModLog.i("settings snapshot: favKeys=" + snapshot.favoriteKeys.size
            + " favOrder=" + snapshot.favoriteOrder.size + " apps=" + _uiState.value.apps.size)
        val previousWeatherLocationId = _uiState.value.settings.weatherLocationId
        // 宿主应用清单（补本地枚举差集，refreshApps 尾部合并）
        bridgedCatalog = snapshot.appCatalog.mapNotNull { wire ->
            val component = android.content.ComponentName.unflattenFromString(wire.component)
                ?: return@mapNotNull null
            com.galaxyrio.gracelauncher.data.LauncherApp(
                componentName = component,
                label = wire.label.ifBlank { component.packageName },
                icon = null,
                userSerial = wire.serial,
            )
        }
        // B6.2：天气随快照回带（宿主进程读取；null = 宿主尚无数据，保持现状）
        val bridgedWeather = snapshot.weatherJson?.let { json ->
            runCatching { com.homemode4miui.bridge.GraceBridge.decodeWeatherWire(json) }.getOrNull()
        }
        // 日历源同模式：宿主进程直读 Calendars 表，模块只解码快照（不再直读 provider）
        val bridgedCalendarSources = snapshot.calendarSources.map { wire ->
            CalendarSource(
                id = wire.id, name = wire.name,
                accountName = wire.accountName, accountType = wire.accountType,
                color = wire.color, visible = wire.visible,
            )
        }
        // v2.9.154：桌面快捷方式并入设置侧 shortcutApps —— 图标设计器要能选中快捷方式。
        // 模块进程读不到宿主 saved_shortcuts 表，只能靠快照回带；key 必须与宿主
        // LauncherApp.key 逐字一致（shortcut:<pkg>/<Uri.encode(id)>），否则设计器
        // 存下的 item_icons 行在桌面侧查不到。
        val bridgedShortcuts = snapshot.savedShortcuts.mapNotNull { wire ->
            if (wire.key.startsWith("profile:") || wire.packageName.isBlank()) return@mapNotNull null
            val activity = wire.activity?.let { android.content.ComponentName.unflattenFromString(it) }
            val component = activity
                ?: android.content.ComponentName(wire.packageName, "")
            // v2.9.155：宿主回带的缩略图（MIUI 样式化图标，与桌面同一张）→ 设计器列表/预览
            val icon = decodeShortcutThumbnail(wire.iconPng)
            com.galaxyrio.gracelauncher.data.LauncherApp(
                componentName = component,
                label = wire.label.ifBlank { wire.shortcutId },
                icon = icon,
                shortcut = com.galaxyrio.gracelauncher.data.LauncherShortcut(
                    id = wire.shortcutId, packageName = wire.packageName,
                    label = wire.label, icon = icon, activity = activity,
                ),
            )
        }
        _uiState.update { current ->
            current.copy(
                isLoadingSettings = false,
                settingsLoadFailed = !snapshot.ok,
                // 保存失败改为闩锁（saveFailedLatched）：快照到达不再无条件清除 ——
                // 否则「校验判失败」会被紧随其后的下一份快照立刻抹掉，用户完全感知不到（G4）。
                // 闩锁只由下一次真实保存动作清除（见 clearSaveFailed）。
                settingsSaveFailed = saveFailedLatched,
                settings = snapshot.settings,
                hiddenAppKeys = snapshot.hiddenAppKeys,
                folders = snapshot.folders,
                // 快捷方式池 = 查询结果 ∪ 宿主桌面清单（后者带 key，图标设计器入口用）
                shortcutApps = (current.shortcutApps + bridgedShortcuts)
                    .distinctBy { it.key },
                // folders 阶段：宿主快照 ok = 桌面已挂载 = 宿主持 HOME 角色 → 快捷方式
                // 代查（SHORTCUTS_QUERY）预期可达；真正的查询失败在 shortcutsFor 降级
                hasShortcutAccess = snapshot.ok,
                popups = snapshot.popupsJson.mapValues { (_, json) ->
                    runCatching { PopupItem.decode(json) }.getOrDefault(emptyList())
                },
                itemIcons = snapshot.itemIcons,
                itemRevision = current.itemRevision + 1,
                favoriteKeys = snapshot.favoriteKeys,
                favoriteOrder = snapshot.favoriteOrder,
                textMode = snapshot.textMode,
                themedIcons = snapshot.themedIcons,
                categories = snapshot.categories,
                privateSpace = snapshot.privateSpace?.let {
                    PrivateSpaceState(supported = it.supported, user = null, serial = it.serial,
                        locked = it.locked, accessible = it.accessible, revision = it.revision, lockVersion = it.lockVersion)
                } ?: current.privateSpace,
                weather = bridgedWeather ?: current.weather,
                // 宿主不可达（ok=false）的兜底快照没有日历字段 → 显式 Error，不误报权限缺失（G4/G5）
                calendarSources = bridgedCalendarSources,
                calendarSourcesStatus = if (snapshot.ok) snapshot.calendarSourcesStatus else ScheduleStatus.Error,
            )
        }
        // 快照带来真实 calendarAgenda 开关 → 重算「立即刷新」能力位（G4）
        updateCalendarCapabilityStatus()
        // G7：快照带来真实 tasksOrg 开关/选中列表 → 按权威设置重拉任务 provider
        refreshTasks()
        // 图标包顺序可能变了 → 应用列表装饰链刷新（不回发 REQUEST_SNAPSHOT，避免自激）
        loadAppsFromSnapshotCatalog()
        // C 组（C4）：weatherLocationId 变化 → 宿主天气引擎按首选城市重读（新数据随快照回带）
        if (previousWeatherLocationId != snapshot.settings.weatherLocationId) {
            send(GraceSettingsBridge.Cmd.WEATHER_REFRESH)
        }
    }

    // ================= 写路径（乐观更新 + 桥命令）=================

    val actions = LauncherActions(
        // 审计修缮（CODE_AUDIT_2026-10-16 一-10）：此前 no-op，高级页「设为默认启动器」
        // 点了无反应。注意 DefaultHome.requestIntent() 已被移除且**不能**在模块进程重新
        // 请求 HOME 角色 —— 本模块是 hook 宿主 com.miui.home 的 LSPosed 模块，宿主桌面
        // 本身就是系统默认启动器；由 HomeMode4Miui 抢 HOME 角色会直接破坏桌面。
        // 故接系统「默认应用 → 桌面」选择页（ACTION_HOME_SETTINGS），把选择权交还用户，
        // 语义诚实且零副作用。全 catch（M7：本进程崩不得）。
        requestDefaultHome = {
            runCatching {
                getApplication<Application>().startActivity(
                    Intent(android.provider.Settings.ACTION_HOME_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { ModLog.e("SettingsViewModel: requestDefaultHome failed", it) }
        },
        // 审计修缮（2026-12-08）：壁纸页「选择壁纸」此前只有 LauncherActions 的默认空
        // lambda，全仓无实现 → 点击零反应。按 Android 标准 ACTION_SET_WALLPAPER 拉起
        // 系统壁纸选择器；模块 App 进程需 FLAG_ACTIVITY_NEW_TASK。
        // G5/M7：resolveActivity 预检 + 全 catch；无选择器/启动失败均 ModLog + Toast
        // 提示（复用既有 grace_action_unavailable，M4 不新增宿同名 string）。
        chooseWallpaper = { chooseWallpaper() },
        requestPrivateSpace = { _, onResult -> onResult() }, // 降级：v1 无建档面（见头注）
        closePrivateSpace = { send(GraceSettingsBridge.Cmd.PS_CLOSE) },
        // 审计修缮（2026-10-16）：接上现成执行端（此前 no-op，私密空间「系统设置」点击无反应）
        openPrivateSpaceSettings = {
            com.galaxyrio.gracelauncher.platform.PrivateSpaceProbe.openSettings(getApplication())
        },
        reorderPrivateApps = {},        // 降级：私人空间 app 序不跨桥（见头注）
        resetPrivateSpaceAppearance = sendAndTrue {
            mutateSettingsDirect { it.copy(privateSpace = it.privateSpace.copy(name = PrivateSpaceDefaultName)) }
        },
        appInfo = ::openAppDetails,
        uninstall = { app -> runCatching {
            getApplication<Application>().startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } },
        // hotfix folders2：原版 renameApp 逐字分支（LauncherViewModel.kt:589-596）——
        // 文件夹名存 folders 表（Room），SP label: 重命名对文件夹无意义；
        //   - 普通文件夹 → UPDATE_FOLDER{name}；
        //   - 私人空间文件夹 → privateSpace.name 走设置行增列；
        //   - 其余（app/shortcut）保持 SP label 语义。
        rename = { app, label ->
            val folderId = app.folderId
            when {
                folderId == null -> send(GraceSettingsBridge.Cmd.RENAME, app.key, label)
                folderId == com.galaxyrio.gracelauncher.data.PrivateSpaceFolderId ->
                    mutateSettingsDirect { it.copy(privateSpace = it.privateSpace.copy(
                        name = label.trim().ifBlank { com.galaxyrio.gracelauncher.data.PrivateSpaceDefaultName })) }
                else -> send(GraceSettingsBridge.Cmd.UPDATE_FOLDER,
                    json = JSONObject().put("id", folderId).put("name", label).toString())
            }
        },
        setItemIcon = { app, icon ->
            _uiState.update { state ->
                state.copy(
                    itemIcons = if (icon == null) state.itemIcons - app.key else state.itemIcons + (app.key to icon),
                    itemRevision = state.itemRevision + 1,
                )
            }
            send(GraceSettingsBridge.Cmd.SET_ITEM_ICON, app.key, json = icon?.encode())
            true
        },
        rememberShortcut = { app -> rememberShortcut(app, null) },
        updatePopup = { owner, defaults, transform ->
            val next = transform(_uiState.value.popupItems(owner, defaults))
            _uiState.update { it.copy(popups = it.popups + (owner.key to next)) }
            val keys = next.filter { it.widget == null }.map { it.key }
            send(GraceSettingsBridge.Cmd.SAVE_POPUP, owner.key, json = JSONArray(keys).toString())
        },
        // G-7（首页编辑器）：收藏增删 / 收藏序重排（此前均未赋值 = 默认空实现，首页编辑器
        // 勾选与拖拽排序会「点了没反应」）。
        //   - toggleFavorite：收藏成员存宿主 SP（FavoritesStore），模块进程无写权 →
        //     乐观更新本地 favoriteOrder/favoriteKeys + TOGGLE_FAVORITE 命令（宿主 toggle 后
        //     回推快照收敛，G4；与 toggleCategoryItem 的收藏类别支路同一条既有命令）。
        //   - reorderFavorites：同上游 LauncherViewModel.reorderFavorites —— 首页顺序单一来源
        //     homeLayout.homeOrder，mergeHomeOrder 保留暂不可见的旧项；经 applySettingsSuspend
        //     的 diffRow → MUTATE_SETTINGS(homeLayoutJson) 增量落宿主 Room（无需新桥命令）。
        toggleFavorite = { app ->
            val state = _uiState.value
            val current = (state.favoriteOrder + state.favoriteKeys).distinct()
            val order = if (app.key in state.favoriteKeys) current.filterNot { it == app.key }
                else current + app.key
            _uiState.update { it.copy(favoriteOrder = order, favoriteKeys = order.toSet()) }
            send(GraceSettingsBridge.Cmd.TOGGLE_FAVORITE, arg1 = app.key)
        },
        reorderFavorites = { keys ->
            val state = _uiState.value
            val visibleOrder = state.homeItems.map { it.key }
            mutateSettingsDirect { current ->
                current.copy(homeLayout = current.homeLayout.copy(
                    homeOrder = com.galaxyrio.gracelauncher.data.mergeHomeOrder(keys,
                        current.homeLayout.homeOrder ?: visibleOrder)))
            }
        },
        // hotfix folders2：弹层 widget 宿主特有 —— 走 moveWidget 同款桥命令 + 关设置页，
        // 宿主 Route 收 ADD_POPUP_WIDGET 开 WidgetPicker 弹层模式（ownerKey 随行）
        addPopupWidget = { owner, _ ->
            send(GraceSettingsBridge.Cmd.ADD_POPUP_WIDGET, arg1 = owner.key)
            viewModelScope.launch { _closeRequests.emit(Unit) }
        },
        // 审计修缮（2026-10-16）：移除 categorize/copyPackageName/storePage/newEvent/
        // openEvent/themedIcons 赋值 —— 对应 LauncherActions 字段零消费已删。
        // refreshAgenda 于 2026-12-08 按 P12 日历页重新接线（见 refreshAgendaFromSettings）。
        refreshAgenda = { refreshAgendaFromSettings() },
        // G7：日历源多选页刷新 = 请求宿主快照（宿主直读 Calendars 表，显式 ScheduleStatus）
        refreshCalendarSources = { refreshCalendarSources() },
        textMode = { mode -> send(GraceSettingsBridge.Cmd.TEXT_MODE, mode.name); _uiState.update { it.copy(textMode = mode) } },
        refreshIconPacks = ::refreshIconPacks,
        refreshApps = ::refreshApps,
        updateSettings = { transform ->
            viewModelScope.launch {
                val (old, new) = settingsWriteMutex.withLock {
                    val current = _uiState.value.settings
                    val next = transform(current)
                    clearSaveFailed()
                    _uiState.update { it.copy(settings = next) }
                    current to next
                }
                GraceSettingsBridge.diffRow(old, new)?.let { delta ->
                    // S8b 诊断：设置侧发出的增量 keys
                    com.homemode4miui.util.ModLog.i(
                        "GraceSettings diffRow keys=" + delta.keys().asSequence().toList().toString())
                    send(GraceSettingsBridge.Cmd.MUTATE_SETTINGS, json = delta.toString())
                    armSaveVerify(delta)
                }
            }
        },
        applyClockStyle = { style -> applySettingsSuspend { it.copy(clockStyle = style) } },
        // D13 闭环 + G-5：
        // [G-5] 上游 applyAgendaAppearance 是「外观 + 面板 widget」的原子提交
        // （LauncherSettingsRepository.saveAgendaAppearance）：外观 normalize 且不覆盖
        // 日程面板自选的 lastCreateAction；widget 草稿来自 AgendaWidgetDraftKey 行，
        // 与已保存的 AgendaWidgetKey 行/首页 homeLayout.widgetId 一起做引用回收。
        // 之前 widget != null 分支只记日志仍返回 true（草稿从未落库，G-5 差距），
        // 现在走新桥命令 SAVE_AGENDA_APPEARANCE（payload 见 GraceSettingsBridge.Cmd），
        // 宿主同事务落库并回收旧 widgetId；本侧乐观更新 settings/popups + armSaveVerify
        // 回读 agendaAppearanceJson 收敛（同 applySettingsSuspend，G4）。
        // widget == null 同样走该命令（上游语义：selected==null → 删 AgendaWidgetKey，
        // 即外观页移除已选 widget）；因此不能再走仅外观的 MUTATE_SETTINGS 旧路径。
        applyAgendaAppearance = { appearance, widget -> commitAgendaAppearance(appearance, widget) },
        // D13：日程外观页「添加 widget」= 上游 WidgetSetupActivity(EXTRA_POPUP_OWNER=
        // AgendaWidgetDraftKey)。宿主 Route 已有 ADD_POPUP_WIDGET 消费端（WidgetPicker
        // 落 app_popups），复用即可，无需新桥命令；关设置页回桌面选 widget。
        addAgendaWidget = {
            send(GraceSettingsBridge.Cmd.ADD_POPUP_WIDGET,
                arg1 = com.galaxyrio.gracelauncher.data.AgendaWidgetDraftKey)
            viewModelScope.launch { _closeRequests.emit(Unit) }
        },
        // 装机实测（2026-12-08）：媒体外观页保存恒报「未能保存更改」——
        // LauncherActions.applyMediaStyle 只有声明（默认 { false }）全仓无实现，
        // MediaPlayerAppearanceSettings.saveAndExit 拿到 false 就弹保存失败 Toast。
        // 与 applyClockStyle / applyIconDesign 同构：写 settings.mediaStyle →
        // diffRow 出 mediaStyleJson 增量 → MUTATE_SETTINGS 上行 → 宿主
        // GraceSettingsHostEngine.applyDelta 落 Room（mediaStyleJson 列，5 落点已齐）。
        // 返回值语义：写库路径抛异常 → false（设置页弹保存失败，不静默 true，G4）；
        // 正常 → true。applySettingsSuspend 内部已 catch，不外抛（M7 宿主零崩溃）。
        applyMediaStyle = { style -> applySettingsSuspend { it.copy(mediaStyle = style) } },
        // G7 + G-5：日程外观页「放弃更改」= 发桥命令让宿主删 app_popups 草稿行并回收
        // 草稿 widgetId（宿主 discardAgendaWidgetDraft → HomeWidgetHost.deleteAppWidgetId），
        // 模块侧同步乐观移除草稿 popup。返回值语义：可以发起即 true（UI 退出）；
        // 广播失败由 send() 记日志且快照不会更新 —— M7 下不崩不卡死。
        discardAgendaWidgetDraft = {
            runCatching {
                send(GraceSettingsBridge.Cmd.DISCARD_AGENDA_WIDGET_DRAFT)
                _uiState.update { it.copy(popups = it.popups - AgendaWidgetDraftKey) }
                true
            }.getOrElse { error ->
                ModLog.e("SettingsViewModel: discardAgendaWidgetDraft failed", error)
                false
            }
        },
        applyIconDesign = { choice -> applySettingsSuspend { it.copy(iconDesign = choice) } },
        deleteIconDesigns = { keys ->
            _uiState.update { it.copy(itemIcons = it.itemIcons - keys) }
            send(GraceSettingsBridge.Cmd.DELETE_ICON_DESIGNS, json = JSONArray(keys.toList()).toString())
            true
        },
        // 上游同步 v1.1.8 S5：字体管理器删除导入字体（ClockFontStore.delete，typeface 缓存同步清空）
        deleteFonts = { ids ->
            runCatching {
                com.galaxyrio.gracelauncher.data.ClockFontStore(getApplication()).delete(ids)
                true
            }.getOrDefault(false)
        },
        // 上游同步 v1.1.8 S8b：工作资料应用排序（workProfile.appOrder，经桥落 Room workProfileJson）
        reorderWorkApps = { keys ->
            // mutateSettingsDirect：设置进程直写（appOrder 经桥 workProfileJson delta 落 Room）
            mutateSettingsDirect { it.copy(workProfile = it.workProfile.copy(appOrder = keys)) }
            true
        },
        resetWorkProfileAppearance = sendAndTrue {
            mutateSettingsDirect { it.copy(workProfile = it.workProfile.copy(appOrder = emptyList())) }
        },
        openWorkProfileSettings = {
            // MIUI/Android 无统一工作资料设置入口，跳系统设置（登记：后续可细化 per-profile 页）
            runCatching {
                getApplication<Application>().startActivity(
                    Intent(android.provider.Settings.ACTION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        },
        setHiddenApps = { keys ->
            _uiState.update { it.copy(hiddenAppKeys = keys) }
            send(GraceSettingsBridge.Cmd.SET_HIDDEN_APPS, json = JSONArray(keys.toList()).toString())
        },
        // 上游同步 v1.1.9：单应用隐藏（AppDetails 弹层）＝ 并入手动隐藏表
        hideApp = { app ->
            val keys = _uiState.value.hiddenAppKeys + app.key
            _uiState.update { it.copy(hiddenAppKeys = keys) }
            send(GraceSettingsBridge.Cmd.SET_HIDDEN_APPS, json = JSONArray(keys.toList()).toString())
        },
        // 上游同步 v1.1.9：文件夹成员派生隐藏 —— 整 folder 走 SAVE_FOLDER 通道
        setFolderAutoHide = { id, enabled ->
            _uiState.value.folders.firstOrNull { it.id == id }?.let { folder ->
                send(GraceSettingsBridge.Cmd.SAVE_FOLDER, json = encodeFolder(folder.copy(autoHideApps = enabled)))
            }
        },
        saveFolder = { folder -> send(GraceSettingsBridge.Cmd.SAVE_FOLDER, json = encodeFolder(folder)) },
        // 上游同步 1.2.0：应用堆开关键走整对象保存（与 setFolderAutoHide 同构）
        setFolderAppStack = { id, enabled ->
            _uiState.value.folders.firstOrNull { it.id == id }?.let { folder ->
                send(GraceSettingsBridge.Cmd.SAVE_FOLDER, json = encodeFolder(folder.copy(isAppStack = enabled)))
            }
        },
        updateFolder = { id, name, placement, appListAtBottom ->
            val delta = JSONObject().put("id", id)
            name?.let { delta.put("name", it) }
            placement?.let { delta.put("placement", it.name) }
            appListAtBottom?.let { delta.put("appListAtBottom", it) }
            send(GraceSettingsBridge.Cmd.UPDATE_FOLDER, json = delta.toString())
        },
        setFolderFavorites = { selection ->
            send(GraceSettingsBridge.Cmd.SET_FOLDER_FAVORITES, json = JSONObject().apply {
                selection.forEach { (id, favorite) -> put(id, favorite) }
            }.toString())
            true
        },
        deleteFolder = { id -> send(GraceSettingsBridge.Cmd.DELETE_FOLDER, arg1 = id) },
        // hotfix folders2：快捷方式代查 —— ShortcutPickerScreen 的 load(app) 并发调用
        // 合并为一次宿主批量查询（结果缓存到本次设置页会话；图标跨桥为空，登记降级）
        shortcuts = { app -> shortcutsViaBridge(app) },
        cachedShortcuts = { _ -> null },
        // 审计修缮（2026-10-16）：移除 prepareShortcuts/launchAppAt/launchSearchApp 赋值 ——
        // 字段零消费已删。（reorderFavorites 于 2026-12-20 G-7 重新接线，见上方
        // toggleFavorite/reorderFavorites 两项；收藏编辑宿主 shim 面仍直走
        // GraceHomeViewModel.reorderFavorites，不经桥。）
        launchShortcutAt = null,
        launchShortcut = {},
        requestMediaAccess = { openNotificationListenerSettings() },
        requestWeatherAccess = { refreshWeather() }, // provider permission 模块 manifest 自持
        // G7 ②：模块 READ_CALENDAR → 模块应用详情；宿主 READ_CALENDAR → 宿主应用详情。
        requestCalendarAccess = { requestCalendarAccess() },
        // D13 A3：TasksSettings 页「打开 Tasks.org」/「获取应用」此前点了无反应。
        // 只依赖 Android 标准 Intent（无新增权限、无 provider），故低风险实现；
        // G7 补齐 provider 权限声明 + 引导 UI 后，以下 5 项 action 同步闭环。
        newTask = { openTasksApp(newTask = true) },
        openTasks = { openTasksApp(newTask = false) },
        getTasks = { openTasksWebsite() },
        refreshTasks = { refreshTasks() },
        requestTasksAccess = { requestTasksAccess() },
        openTasksAccessSettings = { requestTasksAccess() },
        openTask = { task -> openTask(task) },
        completeTask = { task -> completeTask(task) },
        // 上游同步补漏：原为 no-op 占位（"桌面 widget 编辑走宿主"），效率页
        // 「添加自定义小组件」点击无反应。对齐 moveWidget 跨进程模式：发命令 +
        // 关设置页，桌面 Route 收 ADD_WIDGET 开 WidgetPicker。
        addWidget = {
            send(GraceSettingsBridge.Cmd.ADD_WIDGET)
            viewModelScope.launch { _closeRequests.emit(Unit) }
        },
        configureWidget = {},
        removeWidget = {},
        // hotfix2：编辑模式在桌面进程（原版同进程直改 editingHome）→ 发桥命令 +
        // 关闭设置页，用户回到桌面即见 widget 编辑态（宿主 Route 消费 MOVE_WIDGET）
        moveWidget = {
            send(GraceSettingsBridge.Cmd.MOVE_WIDGET)
            viewModelScope.launch { _closeRequests.emit(Unit) }
        },
        refreshWeather = ::refreshWeather,
        openWeatherApp = ::openWeatherApp,
        // 上游 1.2.2：应用类别写操作 —— 走既有 applySettingsSuspend（diffRow → 桥命令 →
        // 宿主 applyDelta 的 appCategoriesJson 已通，无需新增桥命令）。
        saveAppCategory = { category ->
            viewModelScope.launch {
                applySettingsSuspend { current ->
                    val categories = current.appCategories.orEmpty()
                    if (categories.any { it.id == category.id }) current
                    else synchronizeCategoryPlacement(current, current.copy(appCategories = categories + category))
                }
            }
        },
        updateAppCategory = { id, transform ->
            viewModelScope.launch {
                applySettingsSuspend { current ->
                    val next = current.copy(appCategories = current.appCategories.orEmpty().map {
                        if (it.id == id) transform(it).copy(id = id) else it
                    })
                    synchronizeCategoryPlacement(current, next)
                }
            }
        },
        deleteAppCategory = { id ->
            if (id !in com.galaxyrio.gracelauncher.data.BuiltInCategoryIds) viewModelScope.launch {
                applySettingsSuspend { current ->
                    synchronizeCategoryPlacement(current,
                        current.copy(appCategories = current.appCategories.orEmpty().filterNot { it.id == id }))
                }
            }
        },
        // 模块侧读使用时长（宿主无 AppOps 授权）→ 读完推给桌面，见 refreshModuleUsage()
        refreshUsageRanking = { refreshModuleUsage() },
        requestUsageAccess = {
            // 授权对象是**模块自己**（模块 manifest 已声明 PACKAGE_USAGE_STATS）。
            // 宿主 com.miui.home 虽然也声明了，但 AppOps 实测是 default（调用被拒），
            // 模块既不能改宿主清单、也不应依赖 root 改 AppOps —— 由用户在系统「使用情况访问」
            // 里给「HomeMode4Miui」授权，读到数据后经 PUSH_USAGE 推给宿主桌面。
            openUsageAccessSettings()
                },
        toggleCategoryItem = { id, app ->
            // 收藏类别（settings-favorites）：成员不存 appCategories.itemKeys，而是
            // 宿主 SP 里的收藏序（LauncherUiState.categoryItems 读取时派生）——
            // 走 appCategories 增量落库对收藏无效，必须发宿主侧 toggle 命令，
            // 由宿主改 SP 后重发快照闭环（模块侧不做乐观猜测，等快照收敛）。
            if (id == com.galaxyrio.gracelauncher.data.FavoritesCategoryId) {
                send(GraceSettingsBridge.Cmd.TOGGLE_FAVORITE, arg1 = app.key)
            } else viewModelScope.launch {
                applySettingsSuspend { current ->
                    current.copy(appCategories = current.appCategories.orEmpty().map { category ->
                        if (category.id != id) category else category.copy(itemKeys =
                            if (app.key in category.itemKeys) category.itemKeys - app.key
                            else category.itemKeys + app.key)
                    })
                }
            }
        },
    )

    /**
     * G-5：日程外观 + 面板 widget 的原子提交（跨进程版上游 LauncherViewModel.applyAgendaAppearance）。
     *
     * 与 applySettingsSuspend 同构（乐观更新 + 桥命令 + armSaveVerify 回读），差异：
     *  - 走 SAVE_AGENDA_APPEARANCE 而非 MUTATE_SETTINGS：宿主在同一 Room 事务里更新
     *    agendaAppearance、写/删 AgendaWidgetKey、删 AgendaWidgetDraftKey，并回收不再被
     *    任何 popup/homeLayout 引用的 widgetId（saveAgendaAppearance 逐字移植上游）；
     *  - widget == null 也走该命令（上游语义：selected==null → 删 AgendaWidgetKey，
     *    「外观页移除已选 widget」才能生效）；外观无变化时 diffRow 为 null 不能用于
     *    跳过发送，故始终发命令、始终校验 agendaAppearanceJson。
     *  - 本地 popups 同步乐观收敛：草稿行移除；选中 widget 写入 AgendaWidgetKey 行
     *    （与宿主 PopupItem("widget:<id>", layout) 编码一致），随后由宿主快照覆盖。
     */
    private suspend fun commitAgendaAppearance(appearance: AgendaAppearance, widget: HomeLayout?): Boolean =
        try {
            settingsWriteMutex.withLock {
                val current = _uiState.value.settings
                val nextAppearance = appearance.normalized().copy(
                    lastCreateAction = current.agendaAppearance.lastCreateAction)
                val selected = widget?.takeIf { it.hasWidget }
                clearSaveFailed()
                _uiState.update { state ->
                    val popups = state.popups.toMutableMap().apply {
                        remove(AgendaWidgetDraftKey)
                        if (selected == null) remove(AgendaWidgetKey)
                        else put(AgendaWidgetKey, listOf(PopupItem("widget:${selected.widgetId}", selected)))
                    }
                    state.copy(
                        settings = state.settings.copy(agendaAppearance = nextAppearance),
                        popups = popups,
                    )
                }
                val payload = JSONObject()
                    .put("agendaAppearanceJson", nextAppearance.encode())
                    .put("widgetJson", selected?.encode() ?: JSONObject.NULL)
                send(GraceSettingsBridge.Cmd.SAVE_AGENDA_APPEARANCE, json = payload.toString())
                // 回读校验：提交后宿主的权威态应为 —— 外观列 = 刚写入值；AgendaWidgetKey 行 =
                // 选中 widget（selected==null 则行不存在）；AgendaWidgetDraftKey 行不存在。
                // 外观未改仅改 widget 时，靠 popups 期望识别宿主是否真的落库（见 pendingPopupExpected）。
                val expectedPopups: Map<String, List<PopupItem>> = mapOf(
                    AgendaWidgetDraftKey to emptyList<PopupItem>(),
                    AgendaWidgetKey to if (selected == null) emptyList()
                        else listOf(PopupItem("widget:${selected.widgetId}", selected)),
                )
                armSaveVerify(JSONObject().put("agendaAppearanceJson", nextAppearance.encode()), expectedPopups)
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ModLog.e("SettingsViewModel: commitAgendaAppearance failed", error)
            markSaveFailed()
            false
        }

    private suspend fun applySettingsSuspend(transform: (LauncherSettings) -> LauncherSettings): Boolean =
        try {
            settingsWriteMutex.withLock {
                val current = _uiState.value.settings
                val next = transform(current)
                clearSaveFailed()
                _uiState.update { it.copy(settings = next) }
                GraceSettingsBridge.diffRow(current, next)?.let { delta ->
                    send(GraceSettingsBridge.Cmd.MUTATE_SETTINGS, json = delta.toString())
                    // C 方案：发出增量后登记「待校验表」+ 起超时兜底（见 armSaveVerify）。
                    armSaveVerify(delta)
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ModLog.e("SettingsViewModel: apply failed", error)
            markSaveFailed()
            false
        }

    private fun mutateSettingsDirect(transform: (LauncherSettings) -> LauncherSettings) {
        viewModelScope.launch { applySettingsSuspend(transform) }
    }

    // ================= 保存后回读校验（C 方案）=================
    //
    // 为什么不用 ack：sendBroadcast 是单向的，把 send() 改成返回 Boolean 只能捕获
    // 「广播构造失败」（极罕见），真正丢设置的场景全在 send 成功之后 —— 宿主进程
    // 没收到（MIUI 省电拦截/被杀）、token 校验失败被丢弃、宿主落 Room 抛异常。
    // 加 ack 广播则 MIUI 可能连 ack 一起拦 → 产生「假失败」，体验更差。
    // 故改为：保存后主动 REQUEST_SNAPSHOT 拉权威快照，比对「刚写的列」是否等于期望值。
    //
    // 比对方式：待校验表存的是 GraceSettingsBridge.diffRow 产出的 delta（值来自
    // encodeRow(new)，与 DB 列名同源）；快照到达时对 encodeRow(snapshot.settings)
    // 取同名列比较。JSON 列（clockStyleJson / mediaStyleJson / iconDesignJson /
    // shortcutsFoldersJson …）走结构化比对，键序/空白差异不算失败，避免假失败。
    //
    // 不一致不立即判失败：可能是上一条命令的在途快照（宿主 80ms 合并窗口），故只
    // 记日志并继续等；只有超时（SAVE_VERIFY_TIMEOUT_MS）仍不一致才报失败。全程
    // runCatching 兜底（M7：比对逻辑本身不得抛异常）。

    /** 待校验表：DB 列名 → 期望值（encodeRow 产物，与 MUTATE_SETTINGS delta 同源）。 */
    private val pendingExpected = LinkedHashMap<String, Any?>()
    /**
     * G-5：弹层期望（ownerKey → 期望的 PopupItem 列表；空列表 = 该行应不存在）。
     * 与 pendingExpected 同批登记：日程外观未改、仅提交/移除 widget 时 settings 列与旧值
     * 相同（单靠列比对会「假成功」），必须同时比对快照 app_popups 才能识别宿主是否真落库。
     */
    private val pendingPopupExpected = LinkedHashMap<String, List<PopupItem>>()
    private val verifyLock = Any()
    private var verifyJob: Job? = null
    /** 最近一份权威快照的行编码 / popupsJson（超时兜底打日志用）。 */
    private var lastSnapshotRow: JSONObject? = null
    private var lastSnapshotPopups: Map<String, String>? = null
    /**
     * 保存失败闩锁：置位后由快照回推保持，直到下一次真实保存动作清除。
     * 修复「校验判失败 → 下一份快照立刻把 settingsSaveFailed 抹回 false」的静默失败。
     */
    @Volatile private var saveFailedLatched = false

    private fun markSaveFailed() {
        saveFailedLatched = true
        _uiState.update { it.copy(settingsSaveFailed = true) }
    }

    private fun clearSaveFailed() {
        saveFailedLatched = false
        _uiState.update { it.copy(settingsSaveFailed = false) }
    }

    /** 登记期望值并起超时兜底；连续保存（拖滑块）会重置计时，不会中途误报。 */
    private fun armSaveVerify(delta: JSONObject, popups: Map<String, List<PopupItem>> = emptyMap()) {
        val keys = runCatching { delta.keys().asSequence().toList() }.getOrDefault(emptyList())
        if (keys.isEmpty() && popups.isEmpty()) return
        synchronized(verifyLock) {
            keys.forEach { key -> pendingExpected[key] = delta.opt(key) }
            popups.forEach { (owner, items) -> pendingPopupExpected[owner] = items }
        }
        verifyJob?.cancel()
        verifyJob = viewModelScope.launch {
            // MUTATE_SETTINGS 已上行；再拉一次快照触发宿主回推权威态。
            send(GraceSettingsBridge.Cmd.REQUEST_SNAPSHOT)
            var waited = 0L
            while (waited < SAVE_VERIFY_TIMEOUT_MS) {
                delay(SAVE_VERIFY_RETRY_MS)
                waited += SAVE_VERIFY_RETRY_MS
                if (isPendingEmpty()) return@launch
                // 宿主可能没收到 MUTATE（省电拦截）→ 重发拉取请求，不重发写入。
                send(GraceSettingsBridge.Cmd.REQUEST_SNAPSHOT)
            }
            if (isPendingEmpty()) return@launch
            val detail = describeMismatch()
            clearPending()
            ModLog.e("SettingsViewModel: save verify FAILED after " + SAVE_VERIFY_TIMEOUT_MS
                + "ms: " + detail, null)
            markSaveFailed()
        }
    }

    /** 快照到达时比对待校验表；全部一致 → 清表（成功），否则保留等下一份/超时。 */
    private fun verifyAgainstSnapshot(snapshot: GraceSettingsBridge.Snapshot) {
        val expected = synchronized(verifyLock) {
            if (pendingExpected.isEmpty() && pendingPopupExpected.isEmpty()) return
            LinkedHashMap(pendingExpected) to LinkedHashMap(pendingPopupExpected)
        }
        if (!snapshot.ok) return // 宿主引擎不可达 → 交给超时兜底，不在此判失败
        val actual = runCatching { GraceSettingsBridge.encodeRow(snapshot.settings) }.getOrNull() ?: return
        val mismatched = expected.first.filter { (key, want) -> !valuesEqual(want, actual.opt(key)) }
        val mismatchedPopups = expected.second.filter { (owner, want) ->
            !popupMatches(owner, want, snapshot.popupsJson)
        }
        if (mismatched.isEmpty() && mismatchedPopups.isEmpty()) {
            clearPending()
            verifyJob?.cancel()
            verifyJob = null
            ModLog.i("SettingsViewModel: save verify ok keys=" + expected.first.keys.toString()
                + " popups=" + expected.second.keys.toString())
            return
        }
        // 不立即判失败：在途/陈旧快照的可能仍在（宿主 80ms 合并窗口）。
        ModLog.i("SettingsViewModel: save verify pending mismatch (awaiting newer snapshot): "
            + mismatched.entries.joinToString("; ") { (k, v) -> k + " expected=" + v + " actual=" + actual.opt(k) }
            + mismatchedPopups.entries.joinToString("; ") { (k, v) -> k + " expectedPopups=" + PopupItem.encode(v) })
    }

    /**
     * G-5：弹层期望比对 —— 快照 popupsJson 原文解出后按同一编码器（PopupItem.encode）比对；
     * 宿主行不存在 = 空列表（编码为 "[]"），与空期望等价。全程 runCatching（M7）。
     */
    private fun popupMatches(owner: String, want: List<PopupItem>, popupsJson: Map<String, String>?): Boolean =
        runCatching {
            val actual = popupsJson?.get(owner)?.let { PopupItem.decode(it) }.orEmpty()
            PopupItem.encode(actual) == PopupItem.encode(want)
        }.getOrDefault(false)

    private fun isPendingEmpty(): Boolean = synchronized(verifyLock) {
        pendingExpected.isEmpty() && pendingPopupExpected.isEmpty()
    }

    private fun clearPending() {
        // 只清表，不取消 verifyJob —— 超时路径里本函数就在 verifyJob 协程内调用，
        // 自取消会让紧随其后的 ModLog/markSaveFailed 处于 cancelling 态（脆弱）。
        synchronized(verifyLock) { pendingExpected.clear(); pendingPopupExpected.clear() }
    }

    private fun describeMismatch(): String {
        val expected = synchronized(verifyLock) { LinkedHashMap(pendingExpected) }
        val expectedPopups = synchronized(verifyLock) { LinkedHashMap(pendingPopupExpected) }
        val actual = lastSnapshotRow
        val popupNote = if (expectedPopups.isEmpty()) "" else " popups=" + expectedPopups.keys
        if (actual == null) return "no snapshot received (host unreachable?) keys=" + expected.keys + popupNote
        val bad = expected.filter { (key, want) -> !valuesEqual(want, actual.opt(key)) }
        val badPopups = expectedPopups.filter { (owner, want) ->
            !popupMatches(owner, want, lastSnapshotPopups)
        }
        if (bad.isEmpty() && badPopups.isEmpty()) {
            return "snapshot matched but arrived after timeout keys=" + expected.keys + popupNote
        }
        return bad.entries.joinToString("; ") { (k, v) -> k + " expected=" + v + " actual=" + actual.opt(k) } +
            badPopups.entries.joinToString("; ") { (k, v) -> k + " expectedPopups=" + PopupItem.encode(v) }
    }

    /**
     * 列值等价判定。JSON 列按结构比对（键序/空白不算差异），数值列跨进程类型
     * 归一（Integer vs Long），其余按 equals。全程不抛异常（M7）。
     */
    private fun valuesEqual(expected: Any?, actual: Any?): Boolean = runCatching {
        if (expected == null && actual == null) return@runCatching true
        if (expected is Number && actual is Number) return@runCatching expected.toDouble() == actual.toDouble()
        if (expected is String && actual is String) {
            val oa = runCatching { JSONObject(expected) }.getOrNull()
            val ob = runCatching { JSONObject(actual) }.getOrNull()
            if (oa != null && ob != null) return@runCatching jsonEquals(oa, ob)
            val aa = runCatching { JSONArray(expected) }.getOrNull()
            val ab = runCatching { JSONArray(actual) }.getOrNull()
            if (aa != null && ab != null) return@runCatching jsonEquals(aa, ab)
        }
        expected == actual
    }.getOrDefault(false)

    private fun jsonEquals(a: Any?, b: Any?): Boolean = when {
        a is JSONObject && b is JSONObject -> {
            val ka = a.keys().asSequence().toSet()
            val kb = b.keys().asSequence().toSet()
            ka == kb && ka.all { jsonEquals(a.opt(it), b.opt(it)) }
        }
        a is JSONArray && b is JSONArray ->
            a.length() == b.length() && (0 until a.length()).all { jsonEquals(a.opt(it), b.opt(it)) }
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    private companion object {
        /** 保存后回读校验总超时：超时仍不一致才报失败（避免「假失败」）。 */
        const val SAVE_VERIFY_TIMEOUT_MS = 4_000L
        /** 校验期间重发 REQUEST_SNAPSHOT 的间隔（约 3 次重试，不产生广播风暴）。 */
        const val SAVE_VERIFY_RETRY_MS = 1_200L
        /** 日历刷新按钮的 Loading 反馈时长（宿主 AgendaFeed 800ms 防抖 + 查询余量）。 */
        const val AGENDA_REFRESH_FEEDBACK_MS = 1_400L
    }

    /** SET_ITEM_ICON 已内联乐观路径。 */

    // ---- hotfix folders2：快捷方式代查（单飞行批 + 会话内缓存）----

    private val shortcutsMutex = Mutex()
    private var shortcutResults: Map<String, List<GraceSettingsBridge.ShortcutWire>>? = null

    private suspend fun shortcutsViaBridge(app: LauncherApp): ShortcutResult {
        if (shortcutResults == null) {
            shortcutsMutex.withLock {
                if (shortcutResults == null) {
                    val context = getApplication<Application>()
                    val relay = com.homemode4miui.bridge.GraceShortcutsRelay
                    relay.ensureRegistered(context)
                    relay.reset()
                    relay.request(context, _uiState.value.allApps.map(LauncherApp::key))
                    val batch = kotlinx.coroutines.withTimeoutOrNull(4_000) {
                        relay.results.filterNotNull().first()
                    }
                    if (batch == null) {
                        ModLog.i("SettingsViewModel: shortcuts relay timeout")
                        return ShortcutResult(ShortcutStatus.DefaultLauncherRequired)
                    }
                    shortcutResults = batch
                    // 快捷方式项在编辑器/选择器里的行标签与身份（icon 为空，登记降级）
                    _uiState.update { state -> state.copy(shortcutApps = batch.values.flatten().map { wire ->
                        val shortcut = wire.toLauncherShortcut()
                        LauncherApp(
                            componentName = shortcut.activity
                                ?: android.content.ComponentName(wire.packageName, "fallback"),
                            label = shortcut.label.ifBlank { wire.shortcutId },
                            icon = null, shortcut = shortcut,
                        )
                    }) }
                }
            }
        }
        val list = shortcutResults?.get(app.key).orEmpty()
        return ShortcutResult(ShortcutStatus.Ready, list.map { it.toLauncherShortcut() })
    }

    private fun GraceSettingsBridge.ShortcutWire.toLauncherShortcut() =
        com.galaxyrio.gracelauncher.data.LauncherShortcut(
            id = shortcutId, packageName = packageName, label = label, icon = null,
            activity = activity?.let(android.content.ComponentName::unflattenFromString),
        )

    private suspend fun rememberShortcut(app: LauncherApp, showInAppList: Boolean?): Boolean {
        val shortcut = app.shortcut ?: return false
        return try {
            settingsWriteMutex.withLock {
                _uiState.update { state ->
                    state.copy(shortcutApps = state.shortcutApps.filterNot { it.key == app.key } + app)
                }
                val entityJson = JSONObject()
                    .put("itemKey", app.key)
                    .put("packageName", shortcut.packageName)
                    .put("shortcutId", shortcut.id)
                    .put("activity", (shortcut.activity ?: app.componentName).flattenToString())
                    .put("label", app.originalLabel)
                    .put("showInAppList", showInAppList ?: false)
                send(GraceSettingsBridge.Cmd.REMEMBER_SHORTCUT, arg1 = app.key, json = entityJson.toString())
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ModLog.e("SettingsViewModel: rememberShortcut failed", error)
            markSaveFailed()
            false
        }
    }

    // ================= 杂项 =================

    private fun send(cmd: String, arg1: String? = null, arg2: String? = null, json: String? = null) {
        runCatching {
            getApplication<Application>().sendBroadcast(GraceSettingsBridge.command(cmd, arg1, arg2, json))
        }.onFailure { ModLog.e("SettingsViewModel: send $cmd failed", it) }
    }

    private fun sendAndTrue(block: () -> Unit): suspend () -> Boolean = {
        block(); true
    }

    /**
     * 壁纸页「选择壁纸」→ 系统壁纸选择器（契约 G5 降级路径、M7 零崩溃）。
     * 预检 resolveActivity：无选择器时不能静默，ModLog + Toast 明确告知用户；
     * 启动本身也全 catch（MIUI 可能临时拒绝跨进程 Activity 启动）。
     */
    private fun chooseWallpaper() {
        val context = getApplication<Application>()
        val intent = Intent(Intent.ACTION_SET_WALLPAPER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = runCatching {
            context.packageManager.resolveActivity(intent,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        }.onFailure { ModLog.e("SettingsViewModel: resolve wallpaper picker failed", it) }.getOrNull()
        if (resolved == null) {
            ModLog.e("SettingsViewModel: no wallpaper picker available", null)
            showWallpaperUnavailable(context)
            return
        }
        runCatching { context.startActivity(intent) }.onFailure { error ->
            ModLog.e("SettingsViewModel: chooseWallpaper failed", error)
            showWallpaperUnavailable(context)
        }
    }

    /** G5：不可用提示走模块已有 grace_ 文案（M4，勿复用宿主同名 string）；Toast 自身也兜底。 */
    private fun showWallpaperUnavailable(context: android.content.Context) {
        runCatching {
            android.widget.Toast.makeText(context,
                com.homemode4miui.R.string.grace_action_unavailable,
                android.widget.Toast.LENGTH_SHORT).show()
        }.onFailure { ModLog.e("SettingsViewModel: wallpaper unavailable toast failed", it) }
    }

    private fun openAppDetails(app: LauncherApp) {
        runCatching {
            getApplication<Application>().startActivity(
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ModLog.e("SettingsViewModel: appInfo failed", it) }
    }

    private fun copyToClipboard(text: String) {
        runCatching {
            val clipboard = getApplication<Application>().getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("package", text))
        }
    }

    private fun openNotificationListenerSettings() {
        runCatching {
            getApplication<Application>().startActivity(
                Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** 上游 1.2.3：跳系统「使用情况访问」授权页（数字健康 / 常用应用类别的数据前置）。 */
    /**
     * P9d：在模块进程读使用时长并推给宿主桌面。
     *
     * 为什么在模块读：宿主（com.miui.home）的 GET_USAGE_STATS AppOps 是 default（实测调用被拒），
     * 模块无法改宿主权限；模块自己声明并让用户授权后即可读取，再经 PUSH_USAGE 推给桌面。
     */
    fun refreshModuleUsage() {
        viewModelScope.launch {
            val settings = _uiState.value.settings.digitalWellbeing
            val repository = com.galaxyrio.gracelauncher.data.UsageRepository.get(getApplication())
            val access = runCatching { repository.hasAccess() }.getOrDefault(false)
            val usage = runCatching {
                if (!settings.enabled || !access) com.galaxyrio.gracelauncher.data.UsageSnapshot(hasAccess = access)
                else repository.refresh(settings, forceRanking = true, needOpenCounts = true)
            }.getOrElse { com.galaxyrio.gracelauncher.data.UsageSnapshot(hasAccess = access, failed = true) }
            _uiState.update { it.copy(usage = usage) }
            com.homemode4miui.util.ModLog.i("refreshModuleUsage: access=" + access
                + " day=" + usage.day.size + " openCounts=" + usage.openCounts.size)
            send(GraceSettingsBridge.Cmd.PUSH_USAGE,
                json = GraceSettingsBridge.encodeUsage(usage).toString())
        }
    }

    /**
     * P9d：在模块进程读使用时长并推给宿主桌面。
     *
     * 为什么在模块读：宿主（com.miui.home）的 GET_USAGE_STATS AppOps 是 default（实测调用被拒），
     * 模块无法改宿主权限；模块自己声明并让用户授权后即可读取，再经 PUSH_USAGE 推给桌面。
     */
    private fun openUsageAccessSettings() {
        runCatching {
            val intent = android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(intent)
        }.onFailure { com.homemode4miui.util.ModLog.e("openUsageAccessSettings failed", it) }
    }

    /** D13 A3：Tasks.org 入口（低风险 Intent 面）；provider/权限动作不在此处。 */
    private fun openTasksApp(newTask: Boolean) {
        val context = getApplication<Application>()
        val packageName = com.galaxyrio.gracelauncher.data.tasks.TasksRepository.Package
        val explicit = if (newTask) Intent(Intent.ACTION_VIEW)
            .setClassName(packageName, "com.todoroo.astrid.activity.MainActivity")
            .putExtra("open_task", 0)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else null
        val launched = explicit?.let { intent ->
            runCatching { context.startActivity(intent) }
                .onFailure { ModLog.e("SettingsViewModel: newTask explicit intent failed", it) }.isSuccess
        } ?: false
        if (launched) return
        val home = runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }
            .onFailure { ModLog.e("SettingsViewModel: Tasks.org launch intent probe failed", it) }
            .getOrNull()?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (home == null) {
            showTasksUnavailable(context)
            return
        }
        if (!runCatching { context.startActivity(home) }
                .onFailure { ModLog.e("SettingsViewModel: openTasks failed", it) }.isSuccess) {
            showTasksUnavailable(context)
        }
    }

    /** D13 A3：TasksSettings「获取应用」= 上游 actions.getTasks（tasks.org 官网）。 */
    private fun openTasksWebsite() {
        val context = getApplication<Application>()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://tasks.org"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }
                .onFailure { ModLog.e("SettingsViewModel: openTasksWebsite failed", it) }.isSuccess) {
            showTasksUnavailable(context)
        }
    }

    /** G5/M4：复用模块独立 string，不碰宿主同名资源；Toast 自身也兜底。 */
    private fun showTasksUnavailable(context: android.content.Context) {
        runCatching {
            android.widget.Toast.makeText(context,
                com.homemode4miui.R.string.grace_action_unavailable,
                android.widget.Toast.LENGTH_SHORT).show()
        }.onFailure { ModLog.e("SettingsViewModel: tasks unavailable toast failed", it) }
    }

    private fun openWeatherApp() {
        // 天气读取在宿主进程，但拉起入口仍在模块进程（MAIN/LAUNCHER queries 覆盖可见性）
        val context = getApplication<Application>()
        val launch = runCatching {
            context.packageManager.getLaunchIntentForPackage(MiuiWeatherRepository.PACKAGE_NAME)
        }.getOrNull()
        if (launch != null) {
            runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("market://details?id=${MiuiWeatherRepository.PACKAGE_NAME}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun encodeFolder(folder: LauncherFolder): String = JSONObject()
        .put("id", folder.id).put("name", folder.name)
        .put("placement", folder.placement.name)
        .put("appListAtBottom", folder.appListAtBottom)
        .put("autoHideApps", folder.autoHideApps)
        .put("isAppStack", folder.isAppStack)
        .put("keys", JSONArray(folder.appKeys))
        .toString()

}
