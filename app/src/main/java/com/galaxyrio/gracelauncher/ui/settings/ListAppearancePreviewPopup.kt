/*
 * D8-3（2026-12-08）：列表外观预览的状态、样本内容与预览弹层 —— 移植自
 * GraceLauncher v1.3.1（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/ListAppearancePreviewPopup.kt（267 行）
 *
 * 【必要偏离】
 *   1. 上游 `performPopupGesture` / `resolvePopupGesture`（ui/PopupGestureActions.kt）
 *      与 `AppRowGestures` 的 notification 参数在本模块不存在；手势预览改为
 *      AppRowGestures 已有的 onLaunchAt / onDrag / onDragEnd 等价接线。
 *   2. 上游 FolderPopup / ShortcutPopup 会再开一个全屏 morph 面板；本批按
 *      P5a 契约仅用 LauncherSheetHost（禁止 ModalBottomSheet），在 sheet 内容槽里
 *      用真实 LauncherAppRow / FolderRow / NotificationPopupItem 呈现同样四种样本。
 *   3. 契约 M4：R 引用 com.homemode4miui.R；M6：图标走 AppIcon；M7：renderIcon
 *      失败回落模块应用图标（见 rememberListAppearancePreviewContent 的 runCatching）。
 */
package com.galaxyrio.gracelauncher.ui.settings

import android.content.ComponentName
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.homemode4miui.util.ModLog
import com.galaxyrio.gracelauncher.data.CategoryIcon
import com.galaxyrio.gracelauncher.data.CategoryPlacement
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.ListAppearance
import com.galaxyrio.gracelauncher.data.NotificationDisplay
import com.galaxyrio.gracelauncher.data.icons.IconDominantColor
import com.galaxyrio.gracelauncher.data.icons.renderIcon
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppRowGestures
import com.galaxyrio.gracelauncher.ui.components.LauncherAppRow
import com.galaxyrio.gracelauncher.ui.components.LocalListAppearance
import com.galaxyrio.gracelauncher.ui.components.LocalPopupGestureSettings
import com.galaxyrio.gracelauncher.ui.overlays.LauncherSheetHost
import com.galaxyrio.gracelauncher.ui.overlays.NotificationPopupItem
import com.galaxyrio.gracelauncher.ui.overlays.ShortcutRevealState
import com.galaxyrio.gracelauncher.ui.overlays.launcherSheetBottomInset
import com.galaxyrio.gracelauncher.ui.theme.LocalFontShadowEnabled
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance
import com.galaxyrio.gracelauncher.ui.theme.rememberLauncherAppearance

internal class ListAppearancePreviewPanel(
    val anchor: Rect,
    val app: LauncherApp? = null,
    val reveal: ShortcutRevealState = ShortcutRevealState(),
    val parent: ListAppearancePreviewPanel? = null,
)

private const val FirstPreviewNotification = "list-preview:notification-first"
private const val PreviewRevision = 0L

/** 上游 ListAppearancePreviewState：预览面板栈 + 仅样本通知的清除集合。 */
@Stable
internal class ListAppearancePreviewState(val showNotifications: Boolean) {
    internal val postedAt: Long = System.currentTimeMillis()
    internal var panel by mutableStateOf<ListAppearancePreviewPanel?>(null)
        private set
    internal var dismissedNotifications by mutableStateOf(emptySet<String>())
        private set

    internal fun dismissNotification(key: String, revision: Long): Boolean {
        if (!key.startsWith("list-preview:") || revision != PreviewRevision || key in dismissedNotifications) return false
        dismissedNotifications += key
        return true
    }

    fun openFolder(anchor: Rect) {
        panel = ListAppearancePreviewPanel(anchor)
    }

    fun dragFolder(anchor: Rect, expanded: Boolean) {
        val current = panel
        if (current != null && current.app == null) current.reveal.expanded = expanded
        else panel = ListAppearancePreviewPanel(anchor, reveal = ShortcutRevealState(expanded, dragging = true))
    }

    fun finishFolderDrag(commit: Boolean) {
        panel?.takeIf { it.app == null }?.reveal?.let {
            it.expanded = commit
            it.dragging = false
        }
    }

    fun openNotificationApp(app: LauncherApp, anchor: Rect) {
        panel = ListAppearancePreviewPanel(anchor, app = app)
    }

    fun dragNotificationApp(app: LauncherApp, anchor: Rect, expanded: Boolean) {
        val current = panel
        if (current != null && current.app?.key == app.key && current.parent == null) current.reveal.expanded = expanded
        else panel = ListAppearancePreviewPanel(anchor, app = app,
            reveal = ShortcutRevealState(expanded, dragging = true))
    }

    fun finishNotificationAppDrag(commit: Boolean) {
        panel?.takeIf { it.app != null && it.parent == null }?.reveal?.let {
            it.expanded = commit
            it.dragging = false
        }
    }

    internal fun dismiss(current: ListAppearancePreviewPanel) {
        if (panel === current) panel = current.parent
    }
}

@Composable
internal fun rememberListAppearancePreviewState(showNotifications: Boolean) =
    remember(showNotifications) { ListAppearancePreviewState(showNotifications) }

internal data class ListAppearancePreviewContent(
    val ordinaryApp: LauncherApp,
    val folder: LauncherFolder,
    val apps: List<LauncherApp>,
    val notifications: List<AppNotification>,
    val notificationApp: LauncherApp,
    val appNotifications: List<AppNotification>,
)

@Composable
internal fun rememberListAppearancePreviewContent(
    uiState: LauncherUiState,
    state: ListAppearancePreviewState,
): ListAppearancePreviewContent {
    val folderName = stringResource(R.string.list_preview_folder)
    val title = stringResource(R.string.list_preview_notification_title)
    val text = stringResource(R.string.list_preview_notification_text)
    val appName = stringResource(R.string.app_name)
    val context = LocalContext.current
    val candidates = remember(uiState.apps, uiState.effectiveHiddenAppKeys) {
        uiState.apps.filter {
            it.folderId == null && it.shortcut == null && it.user == null && !it.isLauncherSettings &&
                !it.isPrivateSpace && !it.isWorkProfile && !it.isArchived &&
                it.key !in uiState.effectiveHiddenAppKeys && it.icon != null
        }.distinctBy(LauncherApp::packageName)
    }
    // M7：图标渲染失败不得把设置页带崩；回落到无图标 LauncherApp（AppIcon 有字母兜底）。
    val sources = if (candidates.isEmpty()) remember(context, appName) {
        val bitmap = runCatching { renderIcon(context.applicationInfo.loadIcon(context.packageManager), 96) }
            .onFailure { ModLog.e("ListAppearancePreview renderIcon failed", it) }.getOrNull()
        listOf(LauncherApp(ComponentName(context.packageName, "Preview"), appName, bitmap?.asImageBitmap(),
            originalIconColor = bitmap?.let { IconDominantColor.of(it) }))
    } else candidates
    val content = remember(state, sources, folderName, title, text) {
        fun sampleApp(index: Int, packageName: String) = sources[index % sources.size]
            .copy(componentName = ComponentName(packageName, "Sample"))
        val apps = listOf(sampleApp(2, "list.preview.messages"), sampleApp(3, "list.preview.calendar"))
        val notificationApp = sampleApp(1, "list.preview.notifications")
        fun sampleNotification(key: String, packageName: String) = AppNotification(
            key = key, packageName = packageName, title = title, text = text,
            postedAt = state.postedAt, revision = PreviewRevision, canDismiss = true, canOpen = true,
        )
        ListAppearancePreviewContent(
            ordinaryApp = sampleApp(0, "list.preview.app0"),
            folder = LauncherFolder("list-preview", folderName, apps.map(LauncherApp::key), FolderPlacement.AppList),
            apps = apps,
            notifications = if (state.showNotifications) listOf(
                sampleNotification("list-preview:messages", apps[0].packageName),
                sampleNotification("list-preview:calendar", apps[1].packageName),
            ) else emptyList(),
            notificationApp = notificationApp,
            appNotifications = if (state.showNotifications) listOf(
                sampleNotification(FirstPreviewNotification, notificationApp.packageName),
                sampleNotification("list-preview:notification-second", notificationApp.packageName),
            ) else emptyList(),
        )
    }
    return content.copy(
        notifications = content.notifications.filterNot { it.key in state.dismissedNotifications },
        appNotifications = content.appNotifications.filterNot { it.key in state.dismissedNotifications },
    )
}

@Composable
internal fun rememberListPreviewUiState(
    uiState: LauncherUiState,
    list: ListAppearance,
    content: ListAppearancePreviewContent,
) = remember(uiState.settings, list, content) {
    LauncherUiState(
        apps = content.apps + content.notificationApp + content.ordinaryApp,
        folders = listOf(content.folder),
        notifications = (content.notifications + content.appNotifications).groupBy(AppNotification::packageName),
        hasShortcutAccess = true,
        settings = uiState.settings.copy(
            listAppearance = list,
            shortcutsFolders = uiState.settings.shortcutsFolders.copy(
                enabled = true, normalNotifications = NotificationDisplay.Normal,
            ),
        ),
    )
}

@Composable
internal fun rememberListPreviewGestures(
    sampleState: LauncherUiState,
    state: ListAppearancePreviewState,
): AppRowGestures {
    val latest by rememberUpdatedState(sampleState)
    return remember(state) {
        AppRowGestures(
            onLaunchAt = { app, bounds -> state.openNotificationApp(latest.findItem(app.key) ?: app, bounds) },
            onDrag = { app, bounds, expanded -> state.dragNotificationApp(app, bounds, expanded) },
            onDragEnd = { commit -> state.finishNotificationAppDrag(commit) },
        )
    }
}

/** 预览弹层宿主：只在 LauncherSheetHost 的 content 槽内读 launcherSheetBottomInset()。 */
@Composable
internal fun ListAppearancePreviewPopup(
    uiState: LauncherUiState,
    list: ListAppearance,
    iconSize: Int,
    state: ListAppearancePreviewState,
) {
    val current = state.panel ?: return
    val content = rememberListAppearancePreviewContent(uiState, state)
    val appearance = rememberLauncherAppearance(uiState.textMode, uiState.themedIcons, iconSize, uiState.settings.iconDisplay)
    val sampleState = rememberListPreviewUiState(uiState, list, content)
    CompositionLocalProvider(
        LocalFontShadowEnabled provides false,
        LocalLauncherAppearance provides appearance,
        LocalListAppearance provides list,
        LocalPopupGestureSettings provides sampleState.settings.shortcutsFolders,
    ) {
        LauncherSheetHost(
            hideStatusBar = uiState.settings.hideStatusBar,
            onDismissRequest = { state.dismiss(current) },
            sheetTag = "list_appearance_preview_popup",
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp + launcherSheetBottomInset())
                    .testTag("list_appearance_preview_panel"),
            ) {
                val app = current.app
                Text(
                    if (app == null) content.folder.name else app.label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                if (app != null && state.showNotifications) {
                    content.appNotifications.forEach { notification ->
                        NotificationPopupItem(
                            app = sampleState.findItem(app.key) ?: app,
                            notification = notification,
                            onOpen = {},
                            onDismiss = { state.dismissNotification(notification.key, notification.revision) },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
                val members = if (app == null) content.apps else listOf(content.notificationApp) + content.apps
                members.forEach { member ->
                    LauncherAppRow(
                        app = sampleState.findItem(member.key) ?: member,
                        onClick = { if (app != null) state.dismiss(current) },
                        onLongClick = {},
                        modifier = Modifier.testTag("list_preview_popup_app:${member.key}"),
                        showLabel = list.showNames(favorites = false, insideFolder = app == null),
                    )
                }
            }
        }
    }
}
