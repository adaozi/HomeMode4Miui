/*
 * 上游同步 v1.1.8（S2/S7）—— 移植自 GraceLauncher v1.1.8 原版
 * ui/settings/ShortcutsFoldersSettings.kt（弹层/文件夹设置 + 通知显示策略）。
 */
package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.NotificationDisplay
import com.galaxyrio.gracelauncher.data.ShortcutsFoldersSettings
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol

@Composable
internal fun ShortcutsFoldersSettingsScreen(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings.shortcutsFolders
    var requestAccess by rememberSaveable { mutableStateOf(false) }
    fun update(change: (ShortcutsFoldersSettings) -> ShortcutsFoldersSettings) =
        actions.updateSettings { it.copy(shortcutsFolders = change(it.shortcutsFolders)) }

    // 上游 v1.2.4（P12）：页标题对齐上游 —— 上游用 popups_title（shortcuts_folders_title
    // 在上游是 ProductivitySettings 里该行的 summary 文案，不是页标题）。
    SettingsScaffold(stringResource(R.string.popups_title), "shortcuts_folders_settings", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.shortcuts_folders_enable), settings.enabled, "shortcuts_folders_enabled") { value ->
                    update { it.copy(enabled = value) }
                }
            }
            if (!uiState.media.hasAccess) item {
                SettingsActionItem(stringResource(R.string.notification_allow), stringResource(R.string.media_access_required),
                    0, 1, "notifications_access", leading = { LauncherIcon(LauncherSymbol.Notifications) }) { requestAccess = true }
                Spacer(Modifier.height(12.dp))
            }
            item {
                SettingsToggleItem(stringResource(R.string.popup_swipe_left_first), stringResource(R.string.popup_swipe_left_first_summary),
                    settings.swipeLeftToOpenFirst, 0, 3, "popup_swipe_left_first") { value ->
                    update { it.copy(swipeLeftToOpenFirst = value) }
                }
            }
            item {
                NotificationDisplayItem(stringResource(R.string.popup_silent_notifications),
                    settings.silentNotifications, settings.enabled, 1, "popup_silent") { mode ->
                    update { it.copy(silentNotifications = mode) }
                }
            }
            item {
                NotificationDisplayItem(stringResource(R.string.popup_normal_notifications),
                    settings.normalNotifications, settings.enabled, 2, "popup_normal") { mode ->
                    update { it.copy(normalNotifications = mode) }
                }
            }
            // 装机实测（2026-12-08）：抽屉行内通知预览的策略「找不到设置的地方」。
            // 字段与文案早已在仓（data/ShortcutsFoldersSettings.kt 的
            // singleLineNotificationPreviews / multipleAppNotificationPreviews，
            // D11 批已补；strings popup_single_line_previews / popup_multiple_app_previews
            // 均已存在），消费侧也已在（LauncherUiState.previewNotifications →
            // multipleAppNotificationPreviews），**唯独设置页没有任何入口**。
            // 二者都走 shortcutsFoldersJson（JSON 列），5 落点自动通，无需 Room 迁移。
            // 上游 v1.3.1 把这两项放在 NotificationAppearanceSettings（依赖
            // NotificationIndicator/IndicatorStyle/NotificationTextLocation 等模块没有的
            // 类型），本仓按契约 M3 在既有弹层设置页补语义等价入口。
            item { SettingsHeading(stringResource(R.string.grace_popup_notification_previews_heading)) }
            item {
                SettingsToggleItem(stringResource(R.string.popup_single_line_previews),
                    stringResource(R.string.popup_single_line_previews_summary),
                    settings.singleLineNotificationPreviews, 0, 2, "popup_single_line_previews",
                    enabled = settings.enabled) { value ->
                    update { it.copy(singleLineNotificationPreviews = value) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.popup_multiple_app_previews),
                    stringResource(R.string.popup_multiple_app_previews_summary),
                    settings.multipleAppNotificationPreviews, 1, 2, "popup_multiple_app_previews",
                    enabled = settings.enabled) { value ->
                    update { it.copy(multipleAppNotificationPreviews = value) }
                }
            }
            // G-11①（2026-12-20）：通知动作四开关此前只有数据字段与 JSON 桥接、无任何 UI 入口
            // （上游 NotificationAppearanceSettings 中承载；模块按 M3 在既有弹层设置页补
            // 语义等价入口）。字段已走 shortcutsFoldersJson 5 落点，无需 Room 迁移。
            item { SettingsHeading(stringResource(R.string.grace_popup_notification_actions_heading)) }
            item {
                SettingsToggleItem(stringResource(R.string.grace_popup_notification_actions),
                    stringResource(R.string.grace_popup_notification_actions_summary),
                    settings.notificationActions, 0, 4, "popup_notification_actions",
                    enabled = settings.enabled) { value ->
                    update { it.copy(notificationActions = value) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_popup_notification_direct_reply),
                    stringResource(R.string.grace_popup_notification_direct_reply_summary),
                    settings.notificationDirectReply, 1, 4, "popup_notification_direct_reply",
                    enabled = settings.enabled && settings.notificationActions) { value ->
                    update { it.copy(notificationDirectReply = value) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_popup_notification_suggested_replies),
                    stringResource(R.string.grace_popup_notification_suggested_replies_summary),
                    settings.notificationSuggestedReplies, 2, 4, "popup_notification_suggested_replies",
                    enabled = settings.enabled && settings.notificationActions) { value ->
                    update { it.copy(notificationSuggestedReplies = value) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_popup_notification_progress),
                    stringResource(R.string.grace_popup_notification_progress_summary),
                    settings.notificationProgress, 3, 4, "popup_notification_progress",
                    enabled = settings.enabled) { value ->
                    update { it.copy(notificationProgress = value) }
                }
            }
        }
    }
    if (requestAccess) AlertDialog(
        onDismissRequest = { requestAccess = false },
        title = { Text(stringResource(R.string.notification_allow)) },
        text = { Text(stringResource(R.string.media_access_explanation)) },
        confirmButton = {
            TextButton(onClick = { requestAccess = false; actions.requestMediaAccess() }, modifier = Modifier.testTag("media_access_continue")) {
                Text(stringResource(R.string.media_open_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = { requestAccess = false }) { Text(stringResource(R.string.settings_cancel)) }
        },
    )
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun NotificationDisplayItem(title: String, selected: NotificationDisplay, enabled: Boolean,
    index: Int, tag: String, onSelect: (NotificationDisplay) -> Unit) {
    val canEdit = enabled && LocalSettingsStorageState.current.canEdit
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index, 3),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        enabled = canEdit,
        modifier = Modifier.testTag(tag),
        content = {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title)
                // M3 connected buttons have asymmetric end shapes and animate to
                // the checked shape, rather than sharing a segmented outline.
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    NotificationDisplay.entries.forEachIndexed { buttonIndex, mode ->
                        ToggleButton(
                            checked = selected == mode,
                            onCheckedChange = { onSelect(mode) },
                            enabled = canEdit,
                            shapes = when (buttonIndex) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                NotificationDisplay.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                                .testTag("$tag:${mode.id}").semantics { role = Role.RadioButton },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(when (mode) {
                                NotificationDisplay.Normal -> R.string.popup_notification_normal
                                NotificationDisplay.ExpandedOnly -> R.string.popup_notification_expanded
                                NotificationDisplay.Hidden -> R.string.popup_notification_hidden
                            }), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        },
    )
}
