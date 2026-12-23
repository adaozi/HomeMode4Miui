/*
 * 上游 GraceLauncher v1.2.4 同步（G-7）：ui/overlays/ItemSelectionScreen.kt 全量移植 +
 * 模块适配。
 *
 * 本文件承载：
 *   - HomepageEditorScreen（v1.2.4 编辑首页：锁编辑 / 调高 / 加 widget / Grace 小组件 /
 *     类别 / 文件夹 / 应用堆 / 分组快捷项 / 内嵌类别/文件夹编辑页）
 *   - AppListEditorScreen（v1.2.4 编辑应用列表：区块排序 / 必选键 / 类别 / Grace 启动器
 *     区块 + 其最近安装/设置子页）
 *   - ItemSelectionScreen 扩展（category/graceWidget/symbol 条目、checkboxOnly、mandatoryKeys、
 *     onEditSelected、onAddCategory/onAddGraceWidget/onAddGraceLauncher、只读已选等）
 *   - 既有 PrivateSpaceEditorScreen / ProfileEditorScreen / FavoritesScreen / PopupEditorScreen
 *     保持原签名与行为（含 v2.9.157 快捷方式可选池修复、foldersEnabled 降级）。
 *
 * 模块差异（逐项）：
 *   1. R 一律 com.homemode4miui.R（M4）；文案全部复用模块既有 string。
 *   2. 暂无 AppGroupPickerScreen（属 P13）：CategoryItemsEditor / PopupEditorScreen 的
 *      「文件夹/应用堆」分组入口未启用（与模块现状一致，不改它们的签名/行为）。
 *   3. 首页编辑器移除 widget：模块宿主首页 widget 仍存 homeLayout（单 widget 上限，
 *      ADD_WIDGET → 宿主 WidgetPicker → WidgetController.addHome 写 homeLayout），
 *      且宿主 SAVE_POPUP 强制保留 widget 项 → 走 actions.updateSettings 写 homeLayout
 *      （withoutWidget + homeOrder 剔除 key，经 MUTATE_SETTINGS 的 homeLayoutJson 增量落库）；
 *      其余键仍按上游走 actions.updatePopup(homeContentOwner(), ...)。
 *   4. SelectionChoice 的「仅勾选框切换 / 行点击编辑」语义需要上游 v1.2.4 AppSelectionRow
 *      的 onCheckboxClick/checkboxEnabled/shape 参数；模块 ui/components 不改，
 *      本文件内私有 SelectionRow 与上游 AppSelectionRow 逐字同构。
 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.overlays

import android.appwidget.AppWidgetManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.*
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.AppSelectionList
import com.galaxyrio.gracelauncher.ui.components.CategoryIndicator
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.components.ShortcutPickerScreen
import com.galaxyrio.gracelauncher.ui.settings.AppCategoriesSettings
import com.galaxyrio.gracelauncher.ui.settings.FavoriteFoldersScreen
import com.galaxyrio.gracelauncher.ui.settings.LauncherSettingsScreen
import com.galaxyrio.gracelauncher.ui.settings.SettingsActionItem
import com.galaxyrio.gracelauncher.ui.settings.SettingsFeatureBanner
import com.galaxyrio.gracelauncher.ui.settings.SettingsList
import com.galaxyrio.gracelauncher.ui.settings.SettingsScaffold
import com.galaxyrio.gracelauncher.ui.settings.SettingsToggleItem
import com.galaxyrio.gracelauncher.ui.settings.categoryLabel
import com.galaxyrio.gracelauncher.ui.widgets.WidgetPreview
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 上游 v1.2.4：条目扩展 category/graceWidget/symbol；既有 4 参调用点零改动。 */
internal data class SelectionEntry(val key: String, val label: String, val app: LauncherApp? = null, val widget: HomeLayout? = null,
    val graceWidget: GraceWidget? = null, val category: AppCategory? = null, val symbol: LauncherSymbol? = null)

@Composable
private fun graceWidgetLabel(widget: GraceWidget): String = stringResource(when (widget) {
    GraceWidget.ClockCalendar -> R.string.settings_clock_style
    GraceWidget.Media -> R.string.settings_media_player
    GraceWidget.Baseline -> R.string.grace_widget_baseline
})

private fun GraceWidget.symbol() = when (this) {
    GraceWidget.ClockCalendar -> LauncherSymbol.Clock
    GraceWidget.Media -> LauncherSymbol.Music
    GraceWidget.Baseline -> LauncherSymbol.Move
}

/** 内联「应用分组」候选行（隐私空间/工作资料文件夹）。ItemSelectionScreen 为 internal → 本类同可见性。 */
internal data class SelectionOption(val entry: SelectionEntry, val checked: Boolean, val enabled: Boolean)

@Composable
private fun profileGroupChoices(state: LauncherUiState, selectedKeys: Set<String>) = listOf(
    SelectionOption(SelectionEntry(PrivateSpaceFolderKey, stringResource(R.string.private_space_title), state.folderItem(state.privateFolder)),
        PrivateSpaceFolderKey in selectedKeys, state.canFavoritePrivateSpace),
    // 模块差异：LauncherUiState.workFolder 可空（workProfiles 为空返回 null）→ 安全调用。
    SelectionOption(SelectionEntry(WorkProfileFolderKey, stringResource(R.string.work_profile_title),
        state.workFolder?.let { state.folderItem(it) }),
        WorkProfileFolderKey in selectedKeys, state.canFavoriteWorkProfile),
)

@Composable
internal fun PrivateSpaceEditorScreen(owner: LauncherApp, uiState: LauncherUiState, actions: LauncherActions,
    onBack: () -> Unit, header: @Composable () -> Unit) {
    ItemSelectionScreen(
        title = stringResource(R.string.edit_app_popup, owner.label), tag = "private_space_editor",
        selected = uiState.privateSpaceApps.map { SelectionEntry(it.key, it.label, it) },
        apps = emptyList(), enabled = !uiState.privateAppsLoading && !uiState.privateAppsFailed,
        onToggle = {}, onRemove = {}, onReorder = actions.reorderPrivateApps, onDone = onBack,
        header = header, reorderOnly = true, loading = uiState.privateAppsLoading,
    )
}

/** 上游同步 v1.1.8 S8b：工作资料应用编辑器（ProfileEditorScreen，PrivateSpaceEditorScreen 的 work 泛化）。 */
@Composable
internal fun ProfileEditorScreen(owner: LauncherApp, uiState: LauncherUiState, actions: LauncherActions,
    onBack: () -> Unit, work: Boolean = false, header: @Composable () -> Unit) {
    val loading = if (work) uiState.isLoadingApps else uiState.privateAppsLoading
    val failed = if (work) uiState.appLoadFailed else uiState.privateAppsFailed
    ItemSelectionScreen(
        title = stringResource(R.string.edit_app_popup, owner.label), tag = "work_profile_editor",
        selected = (if (work) uiState.workProfileApps else uiState.privateSpaceApps).map { SelectionEntry(it.key, it.label, it) },
        apps = emptyList(), enabled = !loading && !failed,
        onToggle = {}, onRemove = {}, onReorder = if (work) actions.reorderWorkApps else actions.reorderPrivateApps, onDone = onBack,
        header = header, reorderOnly = true, loading = loading,
    )
}

/**
 * 上游 v1.2.4（G-7）：编辑首页。
 *
 * 已选 = homeItems（Grace 小组件[时钟日历/媒体/基准线] + 桌面 widget + 已放置首页的类别 +
 * 收藏文件夹[含私密空间/工作资料]）；可选池 = allApps（勾选=收藏，走 onToggle/onReorder，
 * 由设置页路由传入 actions.toggleFavorite / actions.reorderFavorites）。
 * 子页：锁编辑横幅（favorites_lock_editing）、调整高度（homepage_adjust_height → moveWidget）、
 * Grace 小组件开关、类别多选（AppCategoriesSettings）、文件夹 / 应用堆（FavoriteFoldersScreen）、
 * 内嵌 LauncherSettingsScreen(initialCategoryId / initialFolderId) 编辑页。
 */
@Composable
internal fun HomepageEditorScreen(uiState: LauncherUiState, actions: LauncherActions, onToggle: (LauncherApp) -> Unit, onReorder: (List<String>) -> Unit,
    initialAppKey: String? = null, onDone: () -> Unit) {
    var initialSelectionApplied by rememberSaveable(initialAppKey) { mutableStateOf(false) }
    LaunchedEffect(initialAppKey, uiState.isLoadingApps, uiState.isLoadingSettings, uiState.settingsLoadFailed) {
        if (!initialSelectionApplied && initialAppKey != null && !uiState.isLoadingApps &&
            !uiState.isLoadingSettings && !uiState.settingsLoadFailed) {
            val app = uiState.findItem(initialAppKey) ?: return@LaunchedEffect
            initialSelectionApplied = true
            if (initialAppKey !in uiState.favoriteKeys) onToggle(app)
        }
    }
    var choosingFolders by rememberSaveable { mutableStateOf(false) }
    var choosingStacks by rememberSaveable { mutableStateOf(false) }
    var choosingCategories by rememberSaveable { mutableStateOf(false) }
    var choosingGraceWidgets by rememberSaveable { mutableStateOf(false) }
    var editingCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    if (editingCategoryId != null || editingFolderId != null) {
        LauncherSettingsScreen(uiState, actions, onBack = { editingCategoryId = null; editingFolderId = null },
            initialCategoryId = editingCategoryId, initialFolderId = editingFolderId, closePrivateSpaceOnDispose = false)
        return
    }
    if (choosingCategories) {
        BackHandler { choosingCategories = false }
        AppCategoriesSettings(uiState, actions, { choosingCategories = false },
            selectedIds = uiState.appCategories.filter { it.showOnHome }.map { it.id }.toSet(),
            onToggle = { id -> actions.updateAppCategory(id) { it.copy(placement = if (it.showOnHome) CategoryPlacement.None else CategoryPlacement.Home) } },
            onEdit = { editingCategoryId = it })
        return
    }
    if (choosingGraceWidgets) {
        BackHandler { choosingGraceWidgets = false }
        SettingsScaffold(stringResource(R.string.grace_widgets_title), "homepage_grace_widgets", { choosingGraceWidgets = false }) { padding ->
            SettingsList(padding) {
                items(GraceWidget.entries, key = { it.key }) { grace ->
                    SettingsToggleItem(graceWidgetLabel(grace), null, grace.enabled(uiState.settings), grace.ordinal,
                        GraceWidget.entries.size, "favorites_${grace.key}", leading = { LauncherIcon(grace.symbol()) }) { checked ->
                        actions.updateSettings { grace.setEnabled(it, checked) }
                    }
                }
            }
        }
        return
    }
    if (choosingStacks) {
        FavoriteFoldersScreen(uiState, actions, appStacks = true) { choosingStacks = false }
        return
    }
    if (choosingFolders) {
        FavoriteFoldersScreen(uiState, actions) { choosingFolders = false }
        return
    }
    ItemSelectionScreen(
        title = stringResource(R.string.edit_homepage), tag = "favorites",
        header = {
            Column {
                SettingsFeatureBanner(stringResource(R.string.favorites_lock_editing), uiState.settings.homeLayout.editingLocked,
                    "favorites_lock_editing") { locked ->
                    actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(editingLocked = locked)) }
                }
                SettingsActionItem(stringResource(R.string.homepage_adjust_height), null, 0, 1, "homepage_adjust_height",
                    enabled = !uiState.isLoadingSettings && !uiState.settingsLoadFailed,
                    leading = { LauncherIcon(LauncherSymbol.Move) }, onClick = actions.moveWidget)
            }
        },
        selected = uiState.homeItems.map { item ->
            val grace = GraceWidget.fromKey(item.key)
            val app = uiState.findItem(item.key)
            val category = uiState.appCategories.firstOrNull { it.key == item.key }
            SelectionEntry(item.key, if (category != null) categoryLabel(category) else if (grace != null) graceWidgetLabel(grace) else
                item.widget?.widgetLabel ?: app?.label ?: stringResource(R.string.popup_item_unavailable), app, item.widget, grace, category)
        },
        apps = uiState.allApps, enabled = !uiState.isLoadingSettings && !uiState.settingsLoadFailed,
        onToggle = onToggle, onRemove = { key ->
            val grace = GraceWidget.fromKey(key)
            val category = uiState.appCategories.firstOrNull { it.key == key }
            when {
                category != null -> actions.updateAppCategory(category.id) { it.copy(placement = CategoryPlacement.None) }
                grace != null -> actions.updateSettings { grace.setEnabled(it, false) }
                uiState.homeItems.any { it.key == key && it.widget != null } -> {
                    // 模块差异：宿主首页 widget 存 homeLayout（单 widget），SAVE_POPUP 宿主强制保留
                    // widget 项 → 清 homeLayout + homeOrder 剔除 key（MUTATE_SETTINGS 落库）；
                    // 其余（app_popups[HomeContentKey] 的 widget 项）保持上游 updatePopup 路径。
                    val layout = uiState.settings.homeLayout
                    if (layout.hasWidget && key == "widget:${layout.widgetId}") {
                        actions.updateSettings { settings ->
                            val current = settings.homeLayout
                            if (!current.hasWidget || key != "widget:${current.widgetId}") settings
                            else settings.copy(homeLayout = current.withoutWidget().copy(
                                homeOrder = current.homeOrder?.filterNot { it == key }))
                        }
                    } else actions.updatePopup(homeContentOwner(), emptyList()) { it.filterNot { entry -> entry.key == key } }
                }
                else -> uiState.findItem(key)?.let(onToggle)
            }
        }, onReorder = onReorder, onDone = onDone,
        onAddWidget = actions.addWidget,
        onAddGraceWidget = { choosingGraceWidgets = true },
        onAddCategory = { choosingCategories = true },
        onAddFolder = { choosingFolders = true },
        onAddStack = { choosingStacks = true },
        appGroupChoices = profileGroupChoices(uiState, uiState.favoriteKeys),
        emptyMessage = stringResource(R.string.homepage_empty),
        showApps = false, checkboxOnly = true,
        onEditSelected = { entry -> when {
            entry.category != null -> ({ editingCategoryId = entry.category.id })
            entry.app?.folderId?.let { id -> uiState.folders.any { it.id == id } } == true -> ({ editingFolderId = entry.app.folderId })
            else -> null
        } },
    )
}

/**
 * 上游 v1.2.4（G-7）：编辑应用列表。
 *
 * 区块 = appList.orderedKeys(appCategories)（AllApps / BottomFolders / GraceLauncher / 抽屉类别）；
 * AllApps 与 BottomFolders 为必选（mandatoryKeys，不可移除）；onReorder 写 appList.order；
 * 子页：类别多选（selectionPlacement = AppList，新建即落抽屉）、Grace 启动器确认行
 * （showGraceLauncher=false → 移除该区块）、GraceLauncher 设置子页（最近安装 / Grace 设置两开关）、
 * 内嵌 LauncherSettingsScreen(initialCategoryId) 类别编辑页。
 */
@Composable
internal fun AppListEditorScreen(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    var choosingCategories by rememberSaveable { mutableStateOf(false) }
    var editingCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingGrace by rememberSaveable { mutableStateOf(false) }
    val appearance = uiState.settings.listAppearance
    val layout = appearance.appList
    if (editingCategoryId != null) {
        LauncherSettingsScreen(uiState, actions, onBack = { editingCategoryId = null },
            initialCategoryId = editingCategoryId, closePrivateSpaceOnDispose = false)
        return
    }
    if (choosingCategories) {
        BackHandler { choosingCategories = false }
        AppCategoriesSettings(uiState, actions, { choosingCategories = false },
            selectedIds = uiState.appCategories.filter { it.placement == CategoryPlacement.AppList }.map { it.id }.toSet(),
            selectionPlacement = CategoryPlacement.AppList,
            onToggle = { id -> actions.updateAppCategory(id) {
                it.copy(placement = if (it.placement == CategoryPlacement.AppList) CategoryPlacement.None else CategoryPlacement.AppList).normalized()
            } }, onEdit = { editingCategoryId = it })
        return
    }
    if (editingGrace) {
        BackHandler { editingGrace = false }
        SettingsScaffold(stringResource(R.string.app_name), "app_list_grace", { editingGrace = false }) { padding ->
            SettingsList(padding) {
                item { Spacer(Modifier.height(24.dp)) }
                item {
                    SettingsToggleItem(stringResource(R.string.recently_installed), null, appearance.showRecentlyInstalled,
                        0, 2, "app_list_recently_installed") { checked ->
                        actions.updateSettings { it.copy(listAppearance = it.listAppearance.copy(showRecentlyInstalled = checked)) }
                    }
                }
                item {
                    SettingsToggleItem(stringResource(R.string.app_list_grace_settings), null, layout.showGraceSettings,
                        1, 2, "app_list_grace_settings") { checked ->
                        actions.updateSettings { it.copy(listAppearance = it.listAppearance.copy(
                            appList = it.listAppearance.appList.copy(showGraceSettings = checked))) }
                    }
                }
            }
        }
        return
    }
    ItemSelectionScreen(stringResource(R.string.app_list_edit), "app_list_editor",
        selected = layout.orderedKeys(uiState.appCategories).mapNotNull { key ->
            when (key) {
                AppListBlock.AllApps.key -> SelectionEntry(key, stringResource(R.string.favorites_all_apps), symbol = LauncherSymbol.Apps)
                AppListBlock.BottomFolders.key -> SelectionEntry(key, stringResource(R.string.app_list_bottom_folders), symbol = LauncherSymbol.Folder)
                AppListBlock.GraceLauncher.key -> SelectionEntry(key, stringResource(R.string.app_name), symbol = LauncherSymbol.Settings)
                else -> uiState.appCategories.firstOrNull { it.key == key }?.let { SelectionEntry(key, categoryLabel(it), category = it) }
            }
        }, apps = emptyList(), enabled = !uiState.isLoadingSettings && !uiState.settingsLoadFailed,
        onToggle = {}, onRemove = { key ->
            if (key == AppListBlock.GraceLauncher.key) actions.updateSettings { it.copy(listAppearance = it.listAppearance.copy(
                appList = it.listAppearance.appList.copy(showGraceLauncher = false))) }
            else uiState.appCategories.firstOrNull { it.key == key }?.let { category ->
                actions.updateAppCategory(category.id) { it.copy(placement = CategoryPlacement.None) }
            }
        }, onReorder = { keys -> actions.updateSettings { it.copy(listAppearance = it.listAppearance.copy(
            appList = it.listAppearance.appList.copy(order = keys))) } }, onDone = onBack,
        showApps = false, checkboxOnly = true,
        mandatoryKeys = setOf(AppListBlock.AllApps.key, AppListBlock.BottomFolders.key),
        onAddCategory = { choosingCategories = true },
        onAddGraceLauncher = if (layout.showGraceLauncher) null else ({ actions.updateSettings {
            it.copy(listAppearance = it.listAppearance.copy(appList = it.listAppearance.appList.copy(showGraceLauncher = true)))
        } }),
        onEditSelected = { entry -> when {
            entry.category != null -> ({ editingCategoryId = entry.category.id })
            entry.key == AppListBlock.GraceLauncher.key -> ({ editingGrace = true })
            else -> null
        } },
    )
}

@Composable
internal fun FavoritesScreen(uiState: LauncherUiState, actions: LauncherActions, onToggle: (LauncherApp) -> Unit, onReorder: (List<String>) -> Unit,
    initialAppKey: String? = null, onDone: () -> Unit,
    // hotfix8（宿主 shim 适配）：false = 隐藏收藏文件夹入口（宿主 folders 渲染载体随 folders
    // 阶段，空实现会让"新建文件夹"静默失败）。默认 true 与原版行为一致。
    foldersEnabled: Boolean = true) {
    // 上游 v1.1.9：带 initialAppKey 打开时自动把该应用选入收藏（列表长按"编辑收藏"直达）。
    var initialSelectionApplied by rememberSaveable(initialAppKey) { mutableStateOf(false) }
    LaunchedEffect(initialAppKey, uiState.isLoadingApps, uiState.isLoadingSettings, uiState.settingsLoadFailed) {
        if (!initialSelectionApplied && initialAppKey != null && !uiState.isLoadingApps &&
            !uiState.isLoadingSettings && !uiState.settingsLoadFailed) {
            val app = uiState.findItem(initialAppKey) ?: return@LaunchedEffect
            initialSelectionApplied = true
            if (initialAppKey !in uiState.favoriteKeys) onToggle(app)
        }
    }
    var choosingShortcut by rememberSaveable { mutableStateOf(false) }
    var choosingFolders by rememberSaveable { mutableStateOf(false) }
    if (choosingFolders) {
        FavoriteFoldersScreen(uiState, actions) { choosingFolders = false }
        return
    }
    if (choosingShortcut) {
        ShortcutPickerScreen(uiState, actions, uiState.favoriteKeys, { choosingShortcut = false }, onToggle)
        return
    }
    ItemSelectionScreen(
        title = stringResource(R.string.edit_favorites), tag = "favorites",
        selected = uiState.favoriteItems.map { SelectionEntry(it.key, it.label, it) },
        // v2.9.157（User 实锤"快捷方式不能加到收藏"）：可选池补 shortcutApps ——
        // LauncherUiState.allApps 只含真实应用，快捷方式收藏项此前既选不到也取消不掉。
        // distinctBy 防 key 重复（LazyColumn key 相同会崩）。
        apps = (uiState.allApps + uiState.shortcutApps).distinctBy { it.key },
        enabled = !uiState.isLoadingSettings && !uiState.settingsLoadFailed,
        onToggle = onToggle, onRemove = { key -> uiState.findItem(key)?.let(onToggle) }, onReorder = onReorder, onDone = onDone,
        onAddShortcut = { choosingShortcut = true },
        onAddFolder = if (foldersEnabled) ({ choosingFolders = true }) else null,
        includeShortcuts = true,
    )
}

@Composable
internal fun PopupEditorScreen(owner: LauncherApp, uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    header: (@Composable () -> Unit)? = null) {
    val isFolder = owner.folderId != null
    var retry by remember { mutableIntStateOf(0) }
    val result by produceState(if (isFolder) ShortcutResult(ShortcutStatus.Ready) else actions.cachedShortcuts(owner) ?: ShortcutResult(ShortcutStatus.Loading),
        owner.key, uiState.hasShortcutAccess, retry, uiState.itemRevision) { if (!isFolder) value = actions.shortcuts(owner) }
    val shortcuts = result.shortcuts.map { uiState.findItem(it.key) ?: it.asApp(owner) }
    val entries = uiState.popupItems(owner, shortcuts)
    val missing = stringResource(R.string.popup_item_unavailable)
    val selected = entries.map { item ->
        val app = uiState.findItem(item.key) ?: shortcuts.firstOrNull { it.key == item.key }
        SelectionEntry(item.key, item.widget?.widgetLabel ?: app?.label ?: missing, app, item.widget)
    }
    val ready = !uiState.isLoadingSettings && !uiState.settingsLoadFailed &&
        (uiState.popups.containsKey(owner.key) || result.status == ShortcutStatus.Ready || result.status == ShortcutStatus.DefaultLauncherRequired)
    var choosingShortcut by rememberSaveable(owner.key) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (choosingShortcut) {
        ShortcutPickerScreen(uiState, actions, entries.map { it.key }.toSet(), { choosingShortcut = false }, busy = saving, onSelect = { app ->
            saving = true
            scope.launch {
                try {
                    if (actions.rememberShortcut(app)) actions.updatePopup(owner, shortcuts) { current ->
                        if (current.any { it.key == app.key }) current.filterNot { it.key == app.key } else current + PopupItem(app.key)
                    }
                } finally { saving = false }
            }
        })
        return
    }
    ItemSelectionScreen(
        title = stringResource(R.string.edit_app_popup, owner.label), tag = "popup_editor", selected = selected,
        apps = uiState.allApps.filterNot { it.key == owner.key }, enabled = ready,
        shortcuts = shortcuts.takeUnless { isFolder }, shortcutTitle = stringResource(R.string.popup_app_shortcuts, owner.label),
        header = header,
        shortcutStatus = result.status, onRetry = { retry++ },
        onAddWidget = { actions.addPopupWidget(owner, shortcuts) },
        onAddShortcut = { choosingShortcut = true },
        onToggle = { app -> actions.updatePopup(owner, shortcuts) { current ->
            if (current.any { it.key == app.key }) current.filterNot { it.key == app.key } else current + PopupItem(app.key)
        } },
        onRemove = { key -> actions.updatePopup(owner, shortcuts) { it.filterNot { item -> item.key == key } } },
        onReorder = { keys -> actions.updatePopup(owner, shortcuts) { current ->
            val byKey = current.associateBy { it.key }
            keys.mapNotNull(byKey::get) + current.filterNot { it.key in keys }
        } }, onDone = onBack,
    )
}

/**
 * 上游 v1.2.4（G-7）：收藏 / 首页 / 应用列表 / 类别 / 弹层共用的全屏编辑器。
 * 扩展参数全部带默认值 → 既有调用点（FavoritesScreen / PrivateSpaceEditorScreen /
 * ProfileEditorScreen / PopupEditorScreen / CategoryItemsEditor）零改动兼容。
 */
@Composable
internal fun ItemSelectionScreen(
    title: String, tag: String, selected: List<SelectionEntry>, apps: List<LauncherApp>, enabled: Boolean,
    onToggle: (LauncherApp) -> Unit, onRemove: (String) -> Unit, onReorder: (List<String>) -> Unit, onDone: () -> Unit,
    shortcuts: List<LauncherApp>? = null, shortcutTitle: String = "", shortcutStatus: ShortcutStatus = ShortcutStatus.Ready,
    onRetry: () -> Unit = {}, onAddWidget: (() -> Unit)? = null,
    onAddShortcut: (() -> Unit)? = null,
    onAddCategory: (() -> Unit)? = null,
    onAddFolder: (() -> Unit)? = null,
    onAddStack: (() -> Unit)? = null,
    onAddGraceWidget: (() -> Unit)? = null,
    onAddGraceLauncher: (() -> Unit)? = null,
    appGroupChoices: List<SelectionOption> = emptyList(),
    header: (@Composable () -> Unit)? = null,
    selectedNotice: (@Composable () -> Unit)? = null,
    reorderOnly: Boolean = false,
    readOnlySelected: Boolean = false,
    mandatoryKeys: Set<String> = emptySet(),
    loading: Boolean = false,
    emptyMessage: String? = null,
    showApps: Boolean = true,
    checkboxOnly: Boolean = false,
    onEditSelected: (SelectionEntry) -> (() -> Unit)? = { null },
    /** v2.9.157：可选池是否放行快捷方式（收藏页需要；弹层编辑器另有专属入口，保持原行为）。 */
    includeShortcuts: Boolean = false,
) {
    val selectedKeys = selected.map { it.key }
    val selectedEntries = selected.associateBy { it.key }
    val list = rememberLazyListState()
    val query = rememberTextFieldState()
    val commit by rememberUpdatedState(onReorder)
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val reorder = remember(list) { FavoritesReorderState(list, selectedKeys, { commit(it) }) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    } }
    LaunchedEffect(selectedKeys) { reorder.synchronize(selectedKeys) }
    val density = LocalDensity.current
    LaunchedEffect(reorder.draggingKey, density) {
        if (reorder.draggingKey == null) return@LaunchedEffect
        val edge = with(density) { 64.dp.toPx() }
        val speed = with(density) { 640.dp.toPx() }
        var previous = withFrameNanos { it }
        while (isActive && reorder.draggingKey != null) {
            val frame = withFrameNanos { it }
            val seconds = ((frame - previous) / 1_000_000_000f).coerceIn(0f, 0.032f)
            previous = frame
            reorder.autoScroll(edge, speed * seconds)
        }
    }
    SettingsScaffold(title, "${tag}_screen", onDone, fixedCollapsed = true, actions = {
        TextButton(onClick = onDone, modifier = Modifier.testTag("${tag}_done")) { Text(stringResource(R.string.done)) }
    }) { padding ->
        AppSelectionList(
            apps = if (includeShortcuts) apps else apps.filter { it.shortcut == null },
            selectedKeys = selectedKeys.toSet(), query = query, onSelect = onToggle,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            state = list, listTag = "${tag}_list", searchTag = "${tag}_search", itemTagPrefix = "favorite_all",
            enabled = enabled && reorder.draggingKey == null, userScrollEnabled = reorder.draggingKey == null,
            showApps = showApps && !reorderOnly,
        ) {
            if (header != null) item(key = "editor_header", contentType = "header") { header() }
            item(key = "selected_header", contentType = "header") { SelectionHeading(stringResource(R.string.favorites_selected), "${tag}_selected") }
            if (selectedNotice != null) item(key = "selected_notice") { selectedNotice() }
            if (loading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp)) }
            if (!loading && reorder.keys.isEmpty() && selectedNotice == null) item(key = "empty") {
                Text(emptyMessage ?: stringResource(if (reorderOnly) R.string.private_space_empty else if (onAddWidget == null) R.string.favorites_empty else R.string.popup_empty), Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val selectedRows = reorder.keys.mapNotNull(selectedEntries::get)
            itemsIndexed(selectedRows, key = { _, entry -> FavoritesReorderState.itemKey(entry.key) },
                contentType = { _, entry -> if (entry.widget == null) "selected" else "widget" }) { rowIndex, entry ->
                val dragging = reorder.draggingKey == entry.key
                val offset by rememberReorderTranslation(reorder, entry.key)
                val background by animateColorAsState(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                    label = "selectionLift")
                val index = reorder.keys.indexOf(entry.key)
                val moveUp = stringResource(R.string.favorites_move_up)
                val moveDown = stringResource(R.string.favorites_move_down)
                Column(Modifier.then(if (dragging) Modifier else Modifier.animateItem())
                    .zIndex(if (dragging || reorder.drop?.key == entry.key) 1f else 0f)
                    .graphicsLayer { translationY = offset }
                    .padding(bottom = ListItemDefaults.SegmentedGap)
                    .clip(ListItemDefaults.segmentedShapes(rowIndex, selectedRows.size).shape).background(background)
                    .semantics {
                        customActions = buildList {
                            if (enabled && !readOnlySelected && index > 0) add(CustomAccessibilityAction(moveUp) { reorder.moveBy(entry.key, -1) })
                            if (enabled && !readOnlySelected && index < reorder.keys.lastIndex) add(CustomAccessibilityAction(moveDown) { reorder.moveBy(entry.key, 1) })
                        }
                    }) {
                    val edit = if (readOnlySelected) null else onEditSelected(entry)
                    SelectionChoice(entry, true, "favorite:${entry.key}", enabled && reorder.draggingKey == null,
                        { if (entry.key !in mandatoryKeys) onRemove(entry.key) },
                        selectable = !reorderOnly && !readOnlySelected, checkboxEnabled = entry.key !in mandatoryKeys,
                        checkboxOnly = checkboxOnly, shape = RectangleShape, onRowClick = edit) {
                        if (edit != null) IconButton(onClick = edit, enabled = enabled && reorder.draggingKey == null,
                            modifier = Modifier.testTag("favorite_edit:${entry.key}")) {
                            Icon(painterResource(R.drawable.ms_edit), stringResource(R.string.homepage_edit_item, entry.label))
                        }
                        if (!readOnlySelected) {
                          var menu by remember { mutableStateOf(false) }
                          Box {
                            IconButton(onClick = { menu = true }, enabled = enabled,
                                modifier = Modifier.testTag("favorite_drag:${entry.key}").pointerInput(reorder, entry.key, enabled) {
                                    if (enabled) detectDragGestures(
                                        onDragStart = { reorder.start(entry.key) }, onDragEnd = { reorder.finish(false) },
                                        onDragCancel = { reorder.finish(true) },
                                    ) { change, amount -> change.consume(); reorder.drag(amount.y) }
                                }) {
                                Icon(painterResource(R.drawable.ms_drag_indicator), stringResource(R.string.favorites_reorder, entry.label), Modifier.size(24.dp))
                            }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text(moveUp) }, enabled = index > 0, onClick = { reorder.moveBy(entry.key, -1); menu = false })
                                DropdownMenuItem(text = { Text(moveDown) }, enabled = index < reorder.keys.lastIndex, onClick = { reorder.moveBy(entry.key, 1); menu = false })
                            }
                          }
                        }
                    }
                    entry.widget?.let { SelectedWidgetPreview(it) }
                }
            }
            if (shortcuts != null) {
                item(key = "shortcuts_header", contentType = "header") { SelectionHeading(shortcutTitle, "popup_shortcuts") }
                when (shortcutStatus) {
                    ShortcutStatus.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp)) }
                    ShortcutStatus.DefaultLauncherRequired -> item {
                        // 模块 hook 宿主桌面（本身即默认启动器），此状态仅中继降级时出现；
                        // 无"设为默认"动作可给，只提示。
                        Text(stringResource(R.string.shortcut_permission), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    ShortcutStatus.Error -> item { TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) } }
                    ShortcutStatus.Ready -> if (shortcuts.isEmpty()) item {
                        Text(stringResource(R.string.no_shortcuts), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                items(shortcuts, key = { "shortcut:${it.key}" }, contentType = { "app" }) { app ->
                    SelectionChoice(SelectionEntry(app.key, app.label, app), app.key in selectedKeys, "popup_choice:${app.key}", enabled,
                        { onToggle(app) })
                }
            }
            if (onAddWidget != null) {
                item(key = "widgets_header", contentType = "header") {
                    SelectionHeading(stringResource(if (onAddGraceWidget != null) R.string.homepage_widgets else R.string.popup_custom_widget), "popup_widgets")
                }
                if (onAddGraceWidget != null) item(key = "add_grace_widget") {
                    AddSelectionContent("${tag}_grace_widgets", enabled, onAddGraceWidget, stringResource(R.string.grace_widgets_title))
                }
                item(key = "add_widget") {
                    AddSelectionContent("popup_add_widget", enabled, onAddWidget,
                        stringResource(if (onAddGraceWidget != null) R.string.popup_custom_widget else R.string.popup_add_new))
                }
            }
            if (onAddCategory != null || onAddGraceLauncher != null || onAddShortcut != null || onAddFolder != null || onAddStack != null || appGroupChoices.isNotEmpty()) item(key = "app_groups_header", contentType = "header") {
                SelectionHeading(stringResource(if (onAddCategory != null) R.string.homepage_app_group else R.string.favorites_shortcuts_app_group), "${tag}_app_groups")
            }
            if (onAddCategory != null) item(key = "add_category") {
                AddSelectionContent("${tag}_add_category", enabled, onAddCategory, stringResource(R.string.homepage_add_categories))
            }
            if (onAddGraceLauncher != null) item(key = "add_grace_launcher") {
                AddSelectionContent("${tag}_add_grace", enabled, onAddGraceLauncher, stringResource(R.string.app_list_add_grace))
            }
            if (onAddShortcut != null) {
                item(key = "add_shortcut") {
                    AddSelectionContent("${tag}_add_shortcut", enabled, onAddShortcut,
                        stringResource(R.string.favorites_add_shortcut))
                }
            }
            if (onAddFolder != null) {
                item(key = "add_folder") {
                    AddSelectionContent("${tag}_add_folder", enabled, onAddFolder,
                        stringResource(R.string.favorites_add_folder))
                }
            }
            if (onAddStack != null) {
                item(key = "add_stack") {
                    AddSelectionContent("${tag}_add_stack", enabled, onAddStack,
                        stringResource(R.string.favorites_add_app_stack))
                }
            }
            appGroupChoices.forEach { choice ->
                item(key = "app_group:${choice.entry.key}") {
                    SelectionChoice(choice.entry, choice.checked, "${tag}_group:${choice.entry.key}",
                        enabled && choice.enabled && reorder.draggingKey == null,
                        { choice.entry.app?.let(onToggle) })
                }
            }
            if (showApps && !reorderOnly) item(key = "all_header", contentType = "header") {
                SelectionHeading(stringResource(R.string.favorites_all_apps), "${tag}_all_apps")
            }
        }
    }
}

@Composable
private fun AddSelectionContent(tag: String, enabled: Boolean, onClick: () -> Unit,
    label: String = stringResource(R.string.popup_add_new)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag).clip(RoundedCornerShape(16.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { LauncherIcon(LauncherSymbol.Plus) }
        }
        Spacer(Modifier.width(16.dp))
        Text(label)
    }
}

@Composable
private fun SelectionHeading(text: String, tag: String) {
    Text(text, Modifier.fillMaxWidth().testTag(tag).semantics { heading() }.padding(horizontal = 8.dp, vertical = 16.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SelectionChoice(entry: SelectionEntry, checked: Boolean, tag: String, enabled: Boolean, onToggle: () -> Unit,
    modifier: Modifier = Modifier, selectable: Boolean = true, checkboxOnly: Boolean = false,
    checkboxEnabled: Boolean = true,
    shape: Shape = RoundedCornerShape(16.dp),
    onRowClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    SelectionRow(entry.label, checked, if (checkboxOnly) onRowClick ?: {} else onToggle, modifier.testTag(tag), enabled = enabled,
        selectable = selectable, trailing = trailing, checkboxEnabled = checkboxEnabled, shape = shape,
        onCheckboxClick = if (checkboxOnly) onToggle else null, icon = {
            if (entry.category != null) {
                if (entry.category.icon == CategoryIcon.None) LauncherIcon(LauncherSymbol.Category) else CategoryIndicator(entry.category.icon)
            }
            else if (entry.graceWidget != null) LauncherIcon(entry.graceWidget.symbol())
            else if (entry.app != null) AppIcon(entry.app, size = 36.dp)
            else LauncherIcon(entry.symbol ?: LauncherSymbol.Apps)
        })
}

/**
 * 上游 v1.2.4 AppSelectionRow 的模块内私有副本（仅本编辑器用）：模块 ui/components 的
 * AppSelectionRow 无 onCheckboxClick / checkboxEnabled / shape，而 G-7 的
 * 「勾选框切换成员 / 行点击进编辑页（checkboxOnly）」需要这三项；其余渲染逐字一致。
 */
@Composable
private fun SelectionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleChoice: Boolean = false,
    selectable: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    annotation: String? = null,
    onCheckboxClick: (() -> Unit)? = null,
    checkboxEnabled: Boolean = enabled,
    shape: Shape = RoundedCornerShape(16.dp),
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(shape)
            .then(when {
                !selectable -> Modifier
                onCheckboxClick != null -> Modifier.clickable(enabled = enabled, onClick = onClick)
                singleChoice -> Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                else -> Modifier.toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            }).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectable) {
            if (singleChoice) RadioButton(selected, null, Modifier.size(24.dp), enabled = enabled)
            else Checkbox(selected, if (onCheckboxClick == null) null else ({ onCheckboxClick() }), Modifier.size(24.dp), enabled = enabled && checkboxEnabled)
            Spacer(Modifier.width(16.dp))
        }
        if (icon != null) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { icon() }
            Spacer(Modifier.width(16.dp))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f, fill = annotation == null), maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
            if (annotation != null) Text(annotation, Modifier.widthIn(max = 120.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
private fun SelectedWidgetPreview(layout: HomeLayout) {
    val context = LocalContext.current
    val info = remember(layout.widgetId) { runCatching { AppWidgetManager.getInstance(context).getAppWidgetInfo(layout.widgetId) }.getOrNull() }
    if (info != null) WidgetPreview(info, null, Modifier.fillMaxWidth().height(160.dp).padding(start = 48.dp, end = 16.dp, bottom = 12.dp))
    else Text(stringResource(R.string.widget_preview_unavailable), Modifier.padding(start = 48.dp, bottom = 16.dp), style = MaterialTheme.typography.bodySmall)
}
