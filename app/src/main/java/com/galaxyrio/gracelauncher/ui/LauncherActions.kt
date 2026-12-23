package com.galaxyrio.gracelauncher.ui

import androidx.compose.ui.geometry.Rect
import android.net.Uri
import com.galaxyrio.gracelauncher.data.AgendaAppearance
import com.galaxyrio.gracelauncher.data.HomeLayout
import com.galaxyrio.gracelauncher.data.ItemIcon
import com.galaxyrio.gracelauncher.data.MediaPlayerStyle
import com.galaxyrio.gracelauncher.data.PopupItem
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.ClockStyle
import com.galaxyrio.gracelauncher.data.LauncherShortcut
import com.galaxyrio.gracelauncher.data.ShortcutResult
import com.galaxyrio.gracelauncher.data.ShortcutStatus
import com.galaxyrio.gracelauncher.data.WallpaperTextMode
import com.galaxyrio.gracelauncher.data.tasks.TaskItem

/**
 * Platform actions are injected so all launcher surfaces can be previewed and tested.
 *
 * 审计修缮（2026-10-16）：裁掉 19 个零消费字段（screenTime/importItemIcon/
 * showShortcutInAppList/categorize/copyPackageName/storePage/newEvent/openEvent/
 * refreshAgenda/themedIcons/reorderFavorites/launchAppAt/launchSearchApp/
 * prepareShortcuts + controlMedia 系 5 个）——上游 70+ 字段聚合接口搬运残留，
 * 经 `actions.\w+` 全量扫描核实零调用后删除；恢复入口见 docs/CODE_AUDIT_2026-10-16.md。
 *
 * D1（2026-12-07，UiState 契约收口）：补齐上游 1.3.1 有、模块缺且**依赖类型在模块已存在**
 * 的动作字段（仅数据类字段 + 空实现，执行逻辑属 D7/D8）。未补字段及原因见交付报告。
 */
data class LauncherActions(
    // ---- 上游 1.3.1 契约补齐（D1）：默认桌面 / 备份 ----
    val requestDefaultHome: () -> Unit = {},
    val exportBackup: suspend (Uri) -> Result<Unit> = { Result.failure(UnsupportedOperationException()) },
    val restoreBackup: suspend (Uri) -> Result<Unit> = { Result.failure(UnsupportedOperationException()) },
    val openHome: () -> Unit = {},
    val chooseWallpaper: () -> Unit = {},
    val requestPrivateSpace: (Boolean, () -> Unit) -> Unit = { _, _ -> },
    val closePrivateSpace: () -> Unit = {},
    val openPrivateSpaceSettings: () -> Unit = {},
    val reorderPrivateApps: (List<String>) -> Unit = {},
    val resetPrivateSpaceAppearance: suspend () -> Boolean = { false },
    val reorderWorkApps: (List<String>) -> Unit = {},
    val resetWorkProfileAppearance: suspend () -> Boolean = { false },
    val openWorkProfileSettings: () -> Unit = {},
    val appInfo: (LauncherApp) -> Unit = {},
    val uninstall: (LauncherApp) -> Unit = {},
    val rename: (LauncherApp, String) -> Unit = { _, _ -> },
    val setItemIcon: suspend (LauncherApp, ItemIcon?) -> Boolean = { _, _ -> false },
    /** 上游 1.3.1 新增：移除已保存的快捷方式。 */
    val removeShortcut: suspend (LauncherApp) -> Boolean = { false },
    val rememberShortcut: suspend (LauncherApp) -> Boolean = { false },
    val updatePopup: (LauncherApp, List<LauncherApp>, (List<PopupItem>) -> List<PopupItem>) -> Unit = { _, _, _ -> },
    val addPopupWidget: (LauncherApp, List<LauncherApp>) -> Unit = { _, _ -> },
    // ---- 上游 1.3.1 契约补齐（D1）：Tasks.org 任务面 ----
    val newTask: () -> Unit = {},
    val addAgendaWidget: () -> Unit = {},
    val refreshCalendarSources: () -> Unit = {},
    val requestTasksAccess: () -> Unit = {},
    val openTasksAccessSettings: () -> Unit = {},
    val refreshTasks: () -> Unit = {},
    val openTasks: () -> Unit = {},
    val getTasks: () -> Unit = {},
    val openTask: (TaskItem) -> Unit = {},
    val completeTask: (TaskItem) -> Unit = {},
    val textMode: (WallpaperTextMode) -> Unit = {},
    val refreshIconPacks: () -> Unit = {},
    val refreshApps: () -> Unit = {},
    val updateSettings: ((LauncherSettings) -> LauncherSettings) -> Unit = {},
    // 上游 1.2.2：应用类别（按条件决定应用出现在桌面还是抽屉）
    val saveAppCategory: (com.galaxyrio.gracelauncher.data.AppCategory) -> Unit = {},
    val updateAppCategory: (String, (com.galaxyrio.gracelauncher.data.AppCategory) -> com.galaxyrio.gracelauncher.data.AppCategory) -> Unit = { _, _ -> },
    val deleteAppCategory: (String) -> Unit = {},
    val toggleCategoryItem: (String, LauncherApp) -> Unit = { _, _ -> },
    /** 上游 1.2.2：申请使用时长权限（常用应用类别的前置）。 */
    val requestUsageAccess: () -> Unit = {},
    /** 上游 1.2.3：立即重算「常用应用」排名（数字健康页按钮）。 */
    val refreshUsageRanking: () -> Unit = {},
    val applyClockStyle: suspend (ClockStyle) -> Boolean = { false },
    // ---- 上游 1.3.1 契约补齐（D1）：日程外观 / 媒体样式（applyFontShadow 因模块无 FontShadow 类型未补）----
    val applyAgendaAppearance: suspend (AgendaAppearance, HomeLayout?) -> Boolean = { _, _ -> false },
    val discardAgendaWidgetDraft: suspend () -> Boolean = { false },
    val applyMediaStyle: suspend (MediaPlayerStyle) -> Boolean = { false },
    val deleteFonts: suspend (Set<String>) -> Boolean = { false },
    val applyIconDesign: suspend (ItemIcon) -> Boolean = { false },
    val deleteIconDesigns: suspend (Set<String>) -> Boolean = { false },
    val setHiddenApps: (Set<String>) -> Unit = {},
    val hideApp: (LauncherApp) -> Unit = {},
    val setFolderAutoHide: (String, Boolean) -> Unit = { _, _ -> },
    val saveFolder: (LauncherFolder) -> Unit = {},
    val updateFolder: (String, String?, FolderPlacement?, Boolean?) -> Unit = { _, _, _, _ -> },
    /** 上游同步 1.2.0：把文件夹切换为横向应用堆（App Stack）或改回普通文件夹。 */
    val setFolderAppStack: (String, Boolean) -> Unit = { _, _ -> },
    val setFolderFavorites: suspend (Map<String, Boolean>) -> Boolean = { false },
    val deleteFolder: (String) -> Unit = {},
    val shortcuts: suspend (LauncherApp) -> ShortcutResult = { ShortcutResult(ShortcutStatus.DefaultLauncherRequired) },
    val cachedShortcuts: (LauncherApp) -> ShortcutResult? = { null },
    val launchShortcutAt: ((LauncherShortcut, Rect) -> Unit)? = null,
    val launchShortcut: (LauncherShortcut) -> Unit = {},
    // ---- 上游 1.3.1 契约补齐（D1）：收藏增删 / 日历权限 / 天气按需刷新 ----
    /**
     * 上游 `LauncherActions.kt:105`。上游 `HomeScreen.kt:192` 提交的是**已映射回 owner 的 keys**
     * （类别行多行渲染时 keys 是成员 key，需 `homeContent.owners[it] ?: it` 再 distinct）。
     * 模块 `HomeScreen.kt:177/306` 的 `onReorderHome: (List<String>) -> Unit` 签名一致，
     * D2 切换时把 `onReorderHome` 接到本字段即可。执行逻辑属 D2/D7。
     */
    val reorderFavorites: (List<String>) -> Unit = {},
    val toggleFavorite: (LauncherApp) -> Unit = {},
    val requestMediaAccess: () -> Unit = {},
    val requestWeatherAccess: () -> Unit = {},
    val requestCalendarAccess: () -> Unit = {},
    val addWidget: () -> Unit = {},
    val configureWidget: () -> Unit = {},
    val removeWidget: () -> Unit = {},
    val moveWidget: () -> Unit = {},
    val refreshWeather: () -> Unit = {},
    val refreshWeatherIfNeeded: () -> Unit = {},
    val openWeatherApp: () -> Unit = {},
    /**
     * 上游 v1.2.4 同步（P12）：日历设置页「立即刷新」按钮。
     * 2026-10-16 审计曾以「零消费」裁掉；本批 CalendarSettings 移植后重新需要，
     * 故补回（默认空实现，SettingsViewModel 侧接线属 D13 日程面板范围）。
     */
    val refreshAgenda: () -> Unit = {},
    // ---- P5b（2026-12-07，User 拍板回填）：AppDetailsSheet 依赖的 4 个动作 ----
    // 2026-10-16 审计曾以「零消费」裁掉；本批 AppDetailsSheet 落地后重新有真实触发点。
    // 默认值仅为让 2 个既有构造点（GraceFavoritesShim / SettingsViewModel）编译通过；
    // **宿主弹层路径由 `LauncherDetailsOverlays` 用 `ui/overlays/AppDetailsActions.kt`
    // 的真实实现整体覆盖**（Context 由 LocalContext 提供），故宿主侧四段闭环完整。
    /** 上游 LauncherSheets.kt:338 —— 把已保存快捷方式并入/撤出应用列表（saved_shortcuts.showInAppList）。 */
    val showShortcutInAppList: (LauncherApp, Boolean) -> Unit = { _, _ -> },
    /** 上游 LauncherSheets.kt:349 —— 打开该应用的数字健康/使用时长页。 */
    val screenTime: (LauncherApp) -> Unit = {},
    /** 上游 LauncherSheets.kt:372 —— 跳应用商店详情页。 */
    val storePage: (LauncherApp) -> Unit = {},
    /** 上游 LauncherSheets.kt:376 —— 复制包名到剪贴板。 */
    val copyPackageName: (LauncherApp) -> Unit = {},
)
