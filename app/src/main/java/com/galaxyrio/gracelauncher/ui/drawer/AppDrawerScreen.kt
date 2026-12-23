/*
 * P2 裁剪版 —— 移植自 GraceLauncher v1.1.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/drawer/AppDrawerScreen.kt
 *
 * 裁剪说明（恢复节点见 PORTING_GraceLauncher.md B2.1）：
 *   - folders 阶段：恢复 DrawerItem.Folder 行分支（FolderRow）+ onOpenFolder/onEditFolder
 *     回调（原版逐字；reveal 拖拽 morph 参数保留默认 no-op，弹层同窗口实现）
 *   - P6（B6.3）：恢复 notifications 参数（原版 AppDrawerScreen.kt:66/152 逐字：
 *     行内通知预览 label+age+正文+箭头，渲染分支在 LauncherRow）；
 *     folderApps / highlightedAppKey 仍待对应阶段
 *   - P4 升级：恢复 onAppShortcuts（行右滑 → ShortcutPopup reveal morph，原版
 *     soul 交互）+ rowGestures（拖拽 reveal/launchAt）；删 P2 临时 DropdownMenu
 *     长按菜单（收藏增删入口迁入弹层 menuEntries，长按保持原版应用信息语义）
 *   - 保留 retainItemSpace（字母 scrub 期间隐藏其他组不改滚动几何）
 *   - scrubfix：retainItemSpace 拆双参 —— composedVisible 仍按组合期值清语义
 *     （一帧滞后仅影响 TalkBack，不可见）；liveVisible 改为 placement 块内实时
 *     读 selectedLetterState 快照（snapshot-observed，Modifier.offset{} 同款
 *     重放置观察语义）：即使重组因任何原因滞后一帧，隐藏/显示也在当帧 layout
 *     生效 —— 快速滑字母条时旧字母行残留的第二道防线（第一道 =
 *     GraceHomeView.createRecomposer 换 AndroidUiDispatcher，重组先于 traversal）
 */
package com.galaxyrio.gracelauncher.ui.drawer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.homemode4miui.R // P2：模块 namespace 为 com.homemode4miui，R 类随之（原版为 com.galaxyrio.gracelauncher.R）
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.ShortcutsFoldersSettings
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.ui.components.AppListSectionHeader
import com.galaxyrio.gracelauncher.ui.components.AppRowGestures
import com.galaxyrio.gracelauncher.ui.components.FolderRow
import com.galaxyrio.gracelauncher.ui.components.LauncherAppRow
import com.galaxyrio.gracelauncher.ui.components.LauncherLayout
import com.galaxyrio.gracelauncher.ui.components.LocalListAppearance
import com.galaxyrio.gracelauncher.ui.components.startPadding
import com.galaxyrio.gracelauncher.ui.components.endPadding
import com.galaxyrio.gracelauncher.ui.settings.categoryLabel
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance

@Composable
fun AppDrawerScreen(
    model: AppListModel,
    listState: LazyListState,
    selectedLetter: String?,
    // scrubfix：与 selectedLetter 同源的原始 state —— placement 块实时读取用。
    // 不能用 rememberUpdatedState 包装（那是组合期写入，同样滞后一帧）。
    selectedLetterState: State<String?>,
    topSpace: Dp,
    onLaunchApp: (LauncherApp) -> Unit,
    onAppDetails: (LauncherApp) -> Unit,
    onAppShortcuts: (LauncherApp, Rect) -> Unit,
    /**
     * v2.9.141：快捷方式项长按 = 移除（长按普通应用仍是应用信息）。
     * pin 快捷方式并入应用列表后原本长按只会打开"创建它的应用"的系统详情页，
     * 用户反馈"快捷方式不能删除"（实锤）。
     */
    onRemoveShortcut: (LauncherApp) -> Unit = {},
    rowGestures: AppRowGestures = AppRowGestures(),
    modifier: Modifier = Modifier,
    onOpenFolder: (LauncherFolder, Rect) -> Unit = { _, _ -> },
    onEditFolder: (LauncherFolder) -> Unit = {},
    /** 上游同步 1.2.0：应用堆在抽屉内的渲染槽（null = 按普通文件夹行显示）。 */
    appStackContent: (@Composable (LauncherFolder) -> Unit)? = null,
    // P6（B6.3）：行内通知预览（快照桥下发；空 map = 无通知/监听未授权，行自然无预览）
    notifications: Map<String, List<AppNotification>> = emptyMap(),
    // 上游同步 v1.1.8：ShortcutsFoldersSettings（通知显示策略；swipeLeftToOpenFirst 随 S3/S7）
    popupSettings: ShortcutsFoldersSettings = ShortcutsFoldersSettings(),
    // 上游同步 v1.1.8 S8a：工作资料（文件夹展开态 + 空态设置入口）
    workExpanded: Boolean = false,
    onWorkProfileSettings: () -> Unit = {},
    // 上游 1.3.1：私密空间（空态行 / 成员行交互降级；模块暂无私密应用数据源 → 默认折叠）
    privateAppsPublic: Boolean = false,
    privateLoading: Boolean = false,
    privateFailed: Boolean = false,
    onPrivateSpaceSettings: () -> Unit = {},
    onRetryPrivateSpace: () -> Unit = {},
    // 上游 LauncherViewModel.kt:445-447 同构：装饰后的文件夹图标项（key = folder id），
    // 图标设计器对文件夹的产出经 ItemIconStore.apply 渲染；空 map = 全部默认圆标。
    folderApps: Map<String, LauncherApp> = emptyMap(),
) {
    val appearance = LocalLauncherAppearance.current
    // 上游同步 v1.1.8：列表外观（边距/字号/名字可见性）+ 行标签样式
    val listAppearance = LocalListAppearance.current
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .testTag("app_drawer"),
        // Scrollable leading space, not padding on the viewport: earlier groups
        // may occupy this area after jumping to a later letter. The small, real
        // bottom inset lets LazyColumn naturally clamp sections near the end
        // without clipping scrolling rows above the navigation bar.
        contentPadding = PaddingValues(start = listAppearance.startPadding, end = listAppearance.endPadding, top = topSpace, bottom = 24.dp),
        userScrollEnabled = selectedLetter == null,
    ) {
        items(
            items = model.items,
            key = DrawerItem::key,
            contentType = { when (it) {
                is DrawerItem.Header -> "header"
                is DrawerItem.App, is DrawerItem.PrivateApp -> "app"
                is DrawerItem.Folder -> "folder"
                DrawerItem.PrivateStatus, DrawerItem.WorkStatus -> "status"
            } },
        ) { item ->
            // Keep every item's key and measured height. Hiding a group must
            // not change scroll bounds or move the selected header on release.
            Box(
                Modifier.retainItemSpace(
                    composedVisible = selectedLetter == null || item.section == selectedLetter,
                    liveVisible = { selectedLetterState.value == null || item.section == selectedLetterState.value },
                )
            ) {
                when (item) {
                    // G-9（上游 1.3.1 AppDrawerScreen 同构）：分区标题走 AppListSectionHeader ——
                    // 读 symbolText/hideSymbol/symbolHorizontalOffset，类别标题带 CategoryIndicator。
                    is DrawerItem.Header -> {
                        val category = model.categorySections[item.section]
                        AppListSectionHeader(
                            label = if (category != null) categoryLabel(category) else when (item.section) {
                                FolderSection -> stringResource(R.string.drawer_folders)
                                GraceSection -> stringResource(R.string.app_name)
                                else -> item.section
                            },
                            modifier = Modifier.testTag("section:${item.section}"),
                            icon = category?.icon,
                        )
                    }
                    is DrawerItem.App -> LauncherAppRow(
                        app = item.app,
                        onClick = { onLaunchApp(item.app) },
                        // v2.9.141：快捷方式项长按 → 移除；普通应用长按 → 应用信息
                        onLongClick = {
                            if (item.app.shortcut != null) onRemoveShortcut(item.app)
                            else onAppDetails(item.app)
                        },
                        onSwipeRight = { onAppShortcuts(item.app, it) },
                        gestures = rowGestures,
                        // 上游同步 v1.1.8：名字可见性 + 通知按 shortcutsFolders 策略过滤
                        showLabel = listAppearance.showNames(favorites = false),
                        notification = notifications[item.app.packageName].orEmpty()
                            .firstOrNull { popupSettings.showsNotification(it.silent, expanded = false) }
                            .takeUnless { item.app.user != null },
                    )
                    is DrawerItem.Folder -> if (item.folder.isAppStack && appStackContent != null) appStackContent(item.folder) else FolderRow(
                        folder = item.folder,
                        // 上游 AppDrawerScreen.kt:171 同构：优先装饰后的文件夹图标
                        app = folderApps[item.folder.id] ?: item.folder.asApp(),
                        onOpen = { onOpenFolder(item.folder, it) },
                        onLongClick = { onEditFolder(item.folder) },
                        // 上游同步 v1.1.8 S7：抽屉文件夹行左滑打开内部第一项
                        onSwipeLeft = rowGestures.onOpenFirst?.let { open -> { bounds ->
                            open(folderApps[item.folder.id] ?: item.folder.asApp(), bounds)
                        } },
                    )
                    // 上游 1.3.1：私密空间成员行（仅 privateExpanded 且私密应用数据可用时由模型产出；
                    // 非公开态禁用右滑弹层与左滑首项，与上游 AppDrawerScreen 同构）
                    is DrawerItem.PrivateApp -> LauncherAppRow(
                        app = item.app,
                        onClick = { onLaunchApp(item.app) },
                        onLongClick = { onAppDetails(item.app) },
                        onSwipeRight = { if (privateAppsPublic) onAppShortcuts(item.app, it) },
                        gestures = if (privateAppsPublic) rowGestures else AppRowGestures(popupsEnabled = false),
                        showLabel = listAppearance.showNames(favorites = false, insideFolder = true),
                    )
                    // 上游 1.3.1 PrivateStatus：空态/加载/失败三态 + 设置/重试入口
                    DrawerItem.PrivateStatus -> Column(Modifier.padding(start = LauncherLayout.ContentInset, bottom = 12.dp)) {
                        Text(stringResource(when {
                            privateLoading -> R.string.private_space_loading
                            privateFailed -> R.string.private_space_unavailable
                            else -> R.string.private_space_empty
                        }), Modifier.padding(vertical = 12.dp), color = appearance.text,
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = appearance.textShadow))
                        if (!privateLoading) TextButton(onClick = if (privateFailed) onRetryPrivateSpace else onPrivateSpaceSettings) {
                            Text(stringResource(if (privateFailed) R.string.retry else R.string.private_space_setup), color = appearance.text)
                        }
                    }
                    // 上游同步 v1.1.8 S8a：工作资料空态（无应用时提示 + 设置入口）
                    DrawerItem.WorkStatus -> Column(Modifier.padding(start = LauncherLayout.ContentInset, bottom = 12.dp)) {
                        Text(stringResource(R.string.work_profile_no_apps), Modifier.padding(vertical = 12.dp), color = appearance.text,
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = appearance.textShadow))
                        TextButton(onClick = onWorkProfileSettings) { Text(stringResource(R.string.work_profile_setup), color = appearance.text) }
                    }
                }
            }
        }
    }
}

private fun Modifier.retainItemSpace(
    composedVisible: Boolean,
    liveVisible: () -> Boolean,
): Modifier =
    // Unlike alpha=0, not placing a child also removes its invisible hit targets.
    // Clear descendants from TalkBack while retaining the complete list geometry.
    // liveVisible 在 placement 块内求值并观察快照：状态变化只触发重放置（不重测量、
    // 不依赖重组时序），scrub 跳转与区段隐藏严格同帧。
    then(if (composedVisible) Modifier else Modifier.clearAndSetSemantics {}).layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            if (liveVisible()) placeable.placeRelative(0, 0)
        }
    }
