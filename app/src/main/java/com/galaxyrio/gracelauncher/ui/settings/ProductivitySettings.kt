@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.AppSelectionList
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.overlays.PopupEditorScreen
import com.galaxyrio.gracelauncher.ui.overlays.TextEntryDialog
import com.galaxyrio.gracelauncher.ui.overlays.FolderPlacementDialog
import com.galaxyrio.gracelauncher.ui.overlays.DeleteFolderDialog
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherTypography
import com.galaxyrio.gracelauncher.ui.theme.SystemLauncherTypography
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun ProductivitySettings(
    uiState: LauncherUiState,
    actions: LauncherActions,
    onBack: () -> Unit,
    navigate: (SettingsPage) -> Unit,
) {
    val settings = uiState.settings
    SettingsScaffold(stringResource(R.string.settings_productivity), "settings_productivity", onBack) { padding ->
        SettingsList(padding) {
            item { SettingsHeading(stringResource(R.string.settings_instant_access)) }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_clock), clockAppSummary(uiState),
                    0, 10, "settings_clock",
                    leading = { LauncherIcon(LauncherSymbol.Clock) },
                ) { navigate(SettingsPage.Clock) }
            }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_calendar_agenda), stringResource(R.string.settings_calendar_agenda_summary),
                    1, 10, "calendar_agenda",
                    leading = { LauncherIcon(LauncherSymbol.Calendar) },
                ) { navigate(SettingsPage.Calendar) }
            }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_weather),
                    stringResource(if (settings.weatherEnabled) R.string.weather_settings_enabled_summary else R.string.weather_settings_disabled_summary),
                    2, 10, "settings_weather",
                    leading = { LauncherIcon(LauncherSymbol.Weather) },
                ) { navigate(SettingsPage.Weather) }
            }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_media_player), stringResource(R.string.media_player_summary),
                    3, 10, "settings_media_player",
                    leading = { LauncherIcon(LauncherSymbol.Music) },
                ) { navigate(SettingsPage.MediaPlayer) }
            }
            item {
                SettingsActionItem(stringResource(R.string.settings_search), stringResource(R.string.search_settings_summary),
                    4, 10, "settings_open_search", leading = { LauncherIcon(LauncherSymbol.Search) }) { navigate(SettingsPage.Search) }
            }
            item {
                SettingsActionItem(stringResource(R.string.settings_grace_button), null,
                    5, 10, "settings_grace_button", leading = {
                        // Render the artwork at 20dp inside the 24dp slot,
                        // leaving 2dp above and below the logo.
                        Icon(painterResource(R.drawable.ic_grace_solid), contentDescription = null,
                            modifier = Modifier.size(24.dp).graphicsLayer { scaleX = 5f / 3f; scaleY = 5f / 3f })
                    }) { navigate(SettingsPage.GraceButton) }
            }
            item {
                SettingsActionItem(stringResource(R.string.shortcuts_folders_title), null, 6, 10, "settings_shortcuts_folders",
                    leading = { LauncherIcon(LauncherSymbol.Outbound) }) { navigate(SettingsPage.ShortcutsFolders) }
            }
            item {
                SettingsActionItem(stringResource(R.string.widget_add), null, 7, 10, "settings_add_widget",
                    leading = { LauncherIcon(LauncherSymbol.Widgets) }, onClick = actions.addWidget)
            }
            // 上游 1.2.2（P9b）：应用类别（按条件决定应用出现在桌面还是抽屉）
            item {
                SettingsActionItem(stringResource(R.string.app_categories_title), null, 8, 10, "settings_app_categories",
                    leading = { LauncherIcon(LauncherSymbol.Apps) }) { navigate(SettingsPage.AppCategories) }
            }
            // 上游 1.2.3：数字健康（「常用应用」类别的前置开关；宿主本身已有使用情况权限）
            item {
                SettingsActionItem(stringResource(R.string.digital_wellbeing), null, 9, 10, "settings_digital_wellbeing",
                    leading = { LauncherIcon(LauncherSymbol.Hourglass) }) { navigate(SettingsPage.DigitalWellbeing) }
            }
            item {
                Spacer(Modifier.height(12.dp))
                SettingsActionItem(stringResource(R.string.settings_move_widget), null, 0, 1, "settings_move_widget",
                    leading = { LauncherIcon(LauncherSymbol.Move) }, onClick = actions.moveWidget)
            }
            item { SettingsHeading(stringResource(R.string.settings_app_organization)) }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_hide_apps), pluralStringResource(R.plurals.settings_hidden_count, uiState.effectiveHiddenAppKeys.size, uiState.effectiveHiddenAppKeys.size),
                    0, 5, "settings_open_hidden_apps",
                    leading = { LauncherIcon(LauncherSymbol.VisibilityOff) },
                ) { navigate(SettingsPage.HiddenApps) }
            }
            item {
                SettingsActionItem(
                    stringResource(R.string.settings_folders), pluralStringResource(R.plurals.settings_folder_count, uiState.folders.count { !it.isAppStack }, uiState.folders.count { !it.isAppStack }),
                    1, 5, "settings_open_folders",
                    leading = { LauncherIcon(LauncherSymbol.Folder) },
                ) { navigate(SettingsPage.Folders) }
            }
            // 上游同步 1.2.0（S4c）：应用堆独立管理页（创建时直接就是堆）
            item {
                SettingsActionItem(
                    stringResource(R.string.app_stacks_title),
                    pluralStringResource(R.plurals.settings_folder_count, uiState.folders.count { it.isAppStack }, uiState.folders.count { it.isAppStack }),
                    2, 5, "settings_open_app_stacks",
                    leading = { LauncherIcon(LauncherSymbol.Steppers) },
                ) { navigate(SettingsPage.AppStacks) }
            }
            // 上游同步 v1.1.8 S8b：Work Profile 行恢复（S8a 数据面 + ProfileSettingsScreen work 面）
            item {
                SettingsActionItem(stringResource(R.string.work_profile_title), stringResource(R.string.work_profile_summary),
                    3, 5, "settings_open_work_profile", leading = { LauncherIcon(LauncherSymbol.Work) }) { navigate(SettingsPage.WorkProfile) }
            }
            item {
                SettingsActionItem(stringResource(R.string.private_space_title), stringResource(R.string.private_space_summary),
                    4, 5, "settings_open_private_space", leading = { LauncherIcon(LauncherSymbol.Lock) }) { navigate(SettingsPage.PrivateSpace) }
            }
            item { SettingsHeading(stringResource(R.string.settings_advanced)) }
            // G-7（2026-12-20）：编辑首页 / 编辑应用列表（上游 v1.2.4 ProductivitySettings.kt:125-135；
            // 上游首页行字面用 settings_home_screen，模块已有 HomeScreen 行同用该文案，故这里用 edit_homepage 免重复）
            item {
                SettingsActionItem(stringResource(R.string.edit_homepage), null, 0, 7, "settings_edit_homepage",
                    leading = { LauncherIcon(LauncherSymbol.Home) }) { navigate(SettingsPage.Homepage) }
            }
            item {
                SettingsActionItem(stringResource(R.string.settings_folder_app_list), null, 1, 7, "settings_app_list",
                    leading = { LauncherIcon(LauncherSymbol.Apps) }) { navigate(SettingsPage.AppList) }
            }
            // 上游 1.3.0（D11）：首页设置页（启用首页 / 锁定滚动 / 关闭拉伸）
            item {
                SettingsActionItem(stringResource(R.string.settings_home_screen), null, 2, 7, "settings_open_home_screen",
                    leading = { LauncherIcon(LauncherSymbol.Home) }) { navigate(SettingsPage.HomeScreen) }
            }
            // 上游 1.3.0（D11）：页面设置页（屏幕旋转 + 记住桌面位置）
            item {
                SettingsActionItem(stringResource(R.string.settings_screens), null, 3, 7, "settings_open_screens",
                    leading = { LauncherIcon(LauncherSymbol.Apps) }) { navigate(SettingsPage.Screens) }
            }
            // 上游同步 v1.1.8 S3：Gestures 行恢复（桌面手势目标编辑，GraceButtonSettingsScreen home 面）
            item {
                SettingsActionItem(stringResource(R.string.settings_gestures), null, 4, 7, "settings_gestures",
                    leading = { LauncherIcon(LauncherSymbol.Gesture) }) { navigate(SettingsPage.Gestures) }
            }
            item {
                SettingsToggleItem(
                    stringResource(R.string.settings_allow_haptics), stringResource(R.string.settings_allow_haptics_summary),
                    settings.allowHapticFeedback, 5, 7, "allow_haptics",
                    leading = { LauncherIcon(LauncherSymbol.Vibration) },
                ) { value -> actions.updateSettings { current -> current.copy(allowHapticFeedback = value) } }
            }
            // 上游同步 1.2.0（S6c）：主页区块顺序（时钟/小组件/媒体）
            item {
                SettingsActionItem(stringResource(R.string.settings_home_order), stringResource(R.string.settings_home_order_summary),
                    6, 7, "settings_home_order", leading = { LauncherIcon(LauncherSymbol.Resize) }) {
                    navigate(SettingsPage.HomeOrder)
                }
            }
        }
    }
}

@Composable
internal fun HiddenAppsSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    // Store edits, not a snapshot of a possibly still-loading manual hidden set.
    // Folder-derived keys are never copied into manual storage by the Save action.
    var selection by rememberSaveable { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    val selectedKeys = uiState.hiddenAppKeys.toMutableSet().apply {
        selection.forEach { (key, hidden) -> if (hidden) add(key) else remove(key) }
    }
    val folderHidden = uiState.folderHiddenAppKeys
    val checkedKeys = selectedKeys.toSet() + folderHidden
    val queryState = rememberTextFieldState()
    val enabled = LocalSettingsStorageState.current.canEdit
    SettingsScaffold(
        stringResource(R.string.settings_hide_apps), "settings_hidden_apps", onBack,
        actions = {
            SettingsAppBarAction(
                text = stringResource(R.string.settings_save),
                onClick = { actions.setHiddenApps(selectedKeys.toSet()); onBack() },
                enabled = LocalSettingsStorageState.current.canEdit,
                modifier = Modifier.testTag("hidden_apps_save"),
            )
        },
    ) { padding ->
        AppSelectionList(
            apps = uiState.allApps, selectedKeys = checkedKeys, query = queryState,
            onSelect = { app -> if (app.key !in folderHidden) selection = selection + (app.key to (app.key !in selectedKeys)) },
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
            enabled = enabled, itemTagPrefix = "hidden_app",
            lockedKeys = folderHidden, lockedLabel = stringResource(R.string.hidden_from_folder),
        ) {
            item {
                Text(stringResource(R.string.settings_hide_apps_description), Modifier.padding(horizontal = 8.dp, vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Text(pluralStringResource(R.plurals.settings_select_count, checkedKeys.size, checkedKeys.size),
                    Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun FavoriteFoldersScreen(uiState: LauncherUiState, actions: LauncherActions, appStacks: Boolean = false, onBack: () -> Unit) {
    // Only keep pending changes here. Folder placement remains the source of truth,
    // including folders created/edited through the normal settings page below.
    var selection by rememberSaveable { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (editingId != null) {
        LauncherSettingsScreen(uiState, actions, onBack = { editingId = null }, initialFolderId = editingId,
            closePrivateSpaceOnDispose = false)
        return
    }
    val selectedIds = uiState.folders.filter { selection[it.id] ?: it.placement.inFavorites }
        .map { it.id }.toSet()
    val confirm: () -> Unit = {
        if (!saving) {
            if (selection.isEmpty()) onBack() else {
                saving = true
                val pending = selection.toMap()
                scope.launch {
                    try {
                        if (actions.setFolderFavorites(pending)) onBack()
                    } finally { saving = false }
                }
            }
        }
    }
    BackHandler(onBack = confirm)
    MaterialTheme(typography = if (uiState.settings.applyFontToSettings) LocalLauncherTypography.current else SystemLauncherTypography) {
        CompositionLocalProvider(LocalSettingsStorageState provides SettingsStorageState(
            uiState.isLoadingSettings, uiState.settingsLoadFailed, uiState.settingsSaveFailed,
        )) {
            FolderSettings(uiState, actions, confirm, selectedIds = selectedIds, enabled = !saving,
                appStacks = appStacks,
                onToggle = { id -> selection = selection + (id to (id !in selectedIds)) },
                onEdit = { editingId = it })
        }
    }
}

@Composable
internal fun FolderSettings(
    uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    selectedIds: Set<String>? = null, onToggle: (String) -> Unit = {}, enabled: Boolean = true,
    singleChoice: Boolean = false,
    // 上游同步 1.2.0（S4c）：同一页复用为「应用堆」管理（只列 isAppStack 项），
    // 新建时直接带上 isAppStack，省掉"先建文件夹再开开关"两步。
    appStacks: Boolean = false,
    /** 上游 v1.2.4（P12）：分组选择器勾选成员时不得改写收藏位置（AppGroupPickerScreen 用）。 */
    selectionChangesFavorites: Boolean = true,
    newPlacement: FolderPlacement = FolderPlacement.Favorites,
    /** 上游 v1.2.4（P12）：排除自身与祖先文件夹（AppGroupPickerScreen 防自包含）。 */
    excludedIds: Set<String> = emptySet(),
    onEdit: (String) -> Unit,
) {
    val folders = remember(uiState.folders, appStacks, excludedIds) {
        uiState.folders.filter { it.isAppStack == appStacks && it.id !in excludedIds }
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    var openingId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openingId, folders, uiState.settingsSaveFailed) {
        val id = openingId ?: return@LaunchedEffect
        if (folders.any { it.id == id }) {
            openingId = null
            onEdit(id)
        } else if (uiState.settingsSaveFailed) openingId = null
    }
    SettingsScaffold(stringResource(if (appStacks) R.string.app_stacks_title else R.string.settings_folders),
        if (appStacks) "settings_app_stacks" else "settings_folders", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            item {
                SettingsActionItem(
                    stringResource(if (appStacks) R.string.app_stack_create else R.string.settings_folder_create),
                    null, 0, 1, if (appStacks) "app_stack_create" else "folder_create",
                    enabled = enabled && openingId == null,
                    leading = { LauncherIcon(LauncherSymbol.Plus) },
                ) { creating = true }
            }
            if (folders.isEmpty()) {
                item { Text(stringResource(if (appStacks) R.string.app_stacks_empty else R.string.settings_folder_empty),
                    Modifier.padding(horizontal = 4.dp, vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                item { SettingsHeading(stringResource(if (appStacks) R.string.app_stacks_title else R.string.settings_folders)) }
                itemsIndexed(folders, key = { _, folder -> folder.id }) { index, folder ->
                    val count = uiState.popups[folder.key]?.size ?: folder.appKeys.size
                    val checked = selectedIds?.contains(folder.id)
                    // An action selects a target, not whether the folder belongs in favorites.
                    val placement = if (checked == null || singleChoice || !selectionChangesFavorites) folder.placement else folder.placement.withFavorites(checked)
                    SettingsActionItem(
                        folder.name,
                        pluralStringResource(R.plurals.settings_folder_summary, count, count, placement.label()),
                        index, folders.size, "folder:${folder.id}",
                        enabled = enabled,
                        modifier = Modifier.semantics {
                            if (checked != null) {
                                if (singleChoice) {
                                    role = Role.RadioButton
                                    selected = checked
                                } else {
                                    role = Role.Checkbox
                                    toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                                }
                            }
                        },
                        leading = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                if (checked != null) {
                                    if (singleChoice) RadioButton(checked, onClick = null,
                                        enabled = enabled && LocalSettingsStorageState.current.canEdit)
                                    else Checkbox(checked, onCheckedChange = null,
                                        enabled = enabled && LocalSettingsStorageState.current.canEdit)
                                }
                                if (appStacks) LauncherIcon(LauncherSymbol.Steppers) else AppIcon(uiState.folderItem(folder), size = 32.dp)
                            }
                        },
                    ) { if (selectedIds == null) onEdit(folder.id) else onToggle(folder.id) }
                }
            }
        }
    }
    if (creating) TextEntryDialog(stringResource(if (appStacks) R.string.app_stack_create else R.string.settings_folder_create),
        "", { creating = false }, { name ->
        val id = UUID.randomUUID().toString()
        actions.saveFolder(LauncherFolder(id, name, emptyList(), newPlacement, autoHideApps = appStacks, isAppStack = appStacks))
        creating = false
        openingId = id
    })
}

@Composable
internal fun FolderEditorSettings(folderId: String?, uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    onEditIcon: (LauncherApp) -> Unit = {}) {
    val folder = uiState.folders.firstOrNull { it.id == folderId }
    if (folder == null) {
        SettingsScaffold(stringResource(R.string.settings_folder_edit), "settings_folder_editor", onBack) { padding ->
            Box(Modifier.padding(padding)) {
                Text(stringResource(R.string.folder_unavailable), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    val app = uiState.folderItem(folder)
    var rename by rememberSaveable(folder.id) { mutableStateOf(false) }
    var placement by rememberSaveable(folder.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(folder.id) { mutableStateOf(false) }
    PopupEditorScreen(app, uiState, actions, onBack, header = {
        Column(Modifier.padding(top = 16.dp)) {
            SettingsActionItem(folder.name, stringResource(R.string.settings_folder_name), 0, 4, "folder_name",
                leading = { AppIcon(app, Modifier.clickable(onClickLabel = stringResource(R.string.icon_designer_title)) { onEditIcon(app) }, size = 36.dp) }) { rename = true }
            Spacer(Modifier.height(ListItemDefaults.SegmentedGap))
            SettingsActionItem(stringResource(R.string.settings_folder_placement), folder.placement.label(), 1, 4, "folder_placement",
                leading = { LauncherIcon(LauncherSymbol.Folder) }) { placement = true }
            Spacer(Modifier.height(ListItemDefaults.SegmentedGap))
            SettingsToggleItem(stringResource(R.string.settings_folder_auto_hide), stringResource(R.string.settings_folder_auto_hide_summary),
                folder.autoHideApps, 2, 4, "folder_auto_hide") { actions.setFolderAutoHide(folder.id, it) }
            Spacer(Modifier.height(ListItemDefaults.SegmentedGap))
            // 上游同步 1.2.0：文件夹 → 横向应用堆（同一套成员/位置，仅换渲染形态）
            SettingsToggleItem(stringResource(R.string.folder_app_stack), stringResource(R.string.folder_app_stack_summary),
                folder.isAppStack, 3, 4, "folder_app_stack") { actions.setFolderAppStack(folder.id, it) }
            TextButton(onClick = { confirmDelete = true }, enabled = LocalSettingsStorageState.current.canEdit, modifier = Modifier.testTag("folder_delete")) {
                Text(stringResource(if (folder.isAppStack) R.string.app_stack_delete else R.string.settings_folder_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    })
    if (rename) TextEntryDialog(stringResource(if (folder.isAppStack) R.string.app_stack_rename else R.string.rename_folder), folder.name, { rename = false }, {
        actions.rename(app, it); rename = false
    })
    if (placement) FolderPlacementDialog(folder.placement, folder.appListAtBottom, { placement = false },
        titleRes = if (folder.isAppStack) R.string.app_stack_placement else R.string.settings_folder_placement) { selected, atBottom ->
        actions.updateFolder(folder.id, null, selected, atBottom); placement = false
    }
    if (confirmDelete) DeleteFolderDialog(folder.name, { confirmDelete = false }, appStack = folder.isAppStack) {
        actions.deleteFolder(folder.id); onBack()
    }
}

@Composable
internal fun FolderPlacement.label(): String = stringResource(
    when (this) {
        FolderPlacement.Favorites -> R.string.settings_folder_favorites
        FolderPlacement.AppList -> R.string.settings_folder_app_list
        FolderPlacement.Both -> R.string.settings_folder_both
        FolderPlacement.None -> R.string.settings_folder_nowhere
    },
)

/**
 * 上游同步 1.2.0（S6c）：主页区块顺序。
 * 模块可排序区块只有三类 —— 时钟（含日期与日程，都在 HomeClockHeader 内部）、
 * 单个小组件、媒体播放器；收藏列表恒在尾部（与上游一致）。
 */
@Composable
internal fun HomeOrderSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val layout = uiState.settings.homeLayout
    val available = remember(layout.hasWidget, layout.widgetId, uiState.settings.mediaPlayer,
        uiState.settings.calendarAgenda, uiState.settings.clockEnabled) {
        buildList {
            // 上游 P3（1.2.2）：时钟与日程已合并为单一区块（内部区域由 ClockStyle.regions 控制）
            if (uiState.settings.clockEnabled || uiState.settings.calendarAgenda) {
                add(com.galaxyrio.gracelauncher.data.GraceWidget.ClockCalendar.key)
            }
            if (layout.hasWidget) add("widget:${layout.widgetId}")
            if (uiState.settings.mediaPlayer) add(com.galaxyrio.gracelauncher.data.GraceWidget.Media.key)
        }
    }
    val current = remember(layout.homeOrder, available) {
        val order = layout.homeOrder ?: available
        (order.filter { it in available } + available).distinct()
    }
    fun move(from: Int, delta: Int) {
        val to = from + delta
        if (from !in current.indices || to !in current.indices) return
        val next = current.toMutableList()
        val moved = next.removeAt(from)
        next.add(to, moved)
        actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(homeOrder = next)) }
    }
    SettingsScaffold(stringResource(R.string.settings_home_order), "settings_home_order", onBack) { padding ->
        SettingsList(padding) {
            item(key = "home_order_intro") { Spacer(Modifier.height(24.dp)) }
            item(key = "home_order_summary") {
                androidx.compose.material3.Text(
                    stringResource(R.string.settings_home_order_summary),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            }
            current.forEachIndexed { index, key ->
                item(key = "home_order_$key") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.Text(
                            homeBlockLabel(key), Modifier.weight(1f),
                            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
                        androidx.compose.material3.TextButton(onClick = { move(index, -1) },
                            enabled = index > 0 && LocalSettingsStorageState.current.canEdit) {
                            androidx.compose.material3.Text(stringResource(R.string.home_order_move_up))
                        }
                        androidx.compose.material3.TextButton(onClick = { move(index, 1) },
                            enabled = index < current.lastIndex && LocalSettingsStorageState.current.canEdit) {
                            androidx.compose.material3.Text(stringResource(R.string.home_order_move_down))
                        }
                    }
                }
            }
            // 恢复上游默认顺序（时钟 → 日程 → 小组件 → 媒体）
            item(key = "home_order_reset") {
                SettingsActionItem(stringResource(R.string.home_order_reset), null, 0, 1, "home_order_reset") {
                    actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(homeOrder = null)) }
                }
            }
        }
    }
}

@Composable
private fun homeBlockLabel(key: String): String = when (key) {
    com.galaxyrio.gracelauncher.data.GraceWidget.ClockCalendar.key -> stringResource(R.string.grace_home_order_clock_calendar)
    com.galaxyrio.gracelauncher.data.GraceWidget.Media.key -> stringResource(R.string.home_order_media)
    else -> stringResource(R.string.home_order_widget)
}
