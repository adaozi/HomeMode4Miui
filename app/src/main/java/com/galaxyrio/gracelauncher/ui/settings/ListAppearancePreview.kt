@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

/*
 * D8-3（2026-12-08）：真实行 + 通知角标的列表外观预览 —— 移植自 GraceLauncher v1.3.1
 * （GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/ListAppearancePreview.kt（79 行）
 *
 * 【适配】FolderRow(notification=...) / gestures 参数在模块不存在；分区头直接调用
 * 上游同源 AppListSectionHeader（G-9 已移植，真实抽屉与预览共用同一偏移/隐藏/图标逻辑），
 * FolderRow 的角标改用其已有的 trailing 槽 + LauncherSymbol.Notifications（M6 不绕开组件）。
 */
package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.CategoryIcon
import com.galaxyrio.gracelauncher.data.CategoryPlacement
import com.galaxyrio.gracelauncher.data.ListAppearance
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppListSectionHeader
import com.galaxyrio.gracelauncher.ui.components.FolderRow
import com.galaxyrio.gracelauncher.ui.components.LauncherAppRow
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.components.LocalLauncherInputEnabled
import com.galaxyrio.gracelauncher.ui.components.LocalListAppearance
import com.galaxyrio.gracelauncher.ui.components.LocalPopupGestureSettings
import com.galaxyrio.gracelauncher.ui.components.appListEndPadding
import com.galaxyrio.gracelauncher.ui.components.horizontalPadding
import com.galaxyrio.gracelauncher.ui.theme.LocalFontShadowEnabled
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance
import com.galaxyrio.gracelauncher.ui.theme.rememberLauncherAppearance

@Composable
internal fun ListAppearancePreview(
    uiState: LauncherUiState,
    list: ListAppearance,
    iconSize: Int,
    modifier: Modifier,
    popupState: ListAppearancePreviewState,
) {
    val appearance = rememberLauncherAppearance(uiState.textMode, uiState.themedIcons, iconSize, uiState.settings.iconDisplay)
    val content = rememberListAppearancePreviewContent(uiState, popupState)
    val sampleState = rememberListPreviewUiState(uiState, list, content)
    val gestures = rememberListPreviewGestures(sampleState, popupState)
    val popupSettings = sampleState.settings.shortcutsFolders
    val notifications = popupSettings.previewNotifications(content.notifications)
    CompositionLocalProvider(
        LocalFontShadowEnabled provides true,
        LocalLauncherAppearance provides appearance,
        LocalListAppearance provides list,
        LocalLauncherInputEnabled provides false,
        LocalPopupGestureSettings provides popupSettings,
    ) {
        // 与抽屉同宽、同换行；高样本只滚动，不缩放几何。
        Column(
            modifier.fillMaxWidth().testTag("list_appearance_preview")
                .clipToBounds().verticalScroll(rememberScrollState())
                .padding(start = list.horizontalPadding, end = list.appListEndPadding),
        ) {
            AppListSectionHeader("A", Modifier.testTag("list_preview_section"))
            LauncherAppRow(
                content.ordinaryApp, {}, {}, Modifier.testTag("list_preview_first_app"),
                showLabel = list.showNames(favorites = false),
            )
            CompositionLocalProvider(LocalLauncherInputEnabled provides true) {
                LauncherAppRow(
                    content.notificationApp, {}, {}, Modifier.testTag("list_preview_notification_app"),
                    onSwipeRight = { bounds -> popupState.openNotificationApp(content.notificationApp, bounds) },
                    gestures = gestures,
                    showLabel = list.showNames(favorites = false),
                    notification = content.appNotifications.firstOrNull(),
                )
                if (!popupState.showNotifications) {
                    val category = uiState.appCategories.firstOrNull { it.placement == CategoryPlacement.AppList }
                    AppListSectionHeader(
                        category?.let { categoryLabel(it) } ?: stringResource(R.string.app_category_pinned),
                        Modifier.testTag("list_preview_category"),
                        icon = when (category?.icon) {
                            null -> CategoryIcon.Keep
                            CategoryIcon.None -> CategoryIcon.Circle
                            else -> category.icon
                        },
                    )
                }
                FolderRow(
                    content.folder,
                    popupState::openFolder,
                    null,
                    Modifier.testTag("list_preview_folder"),
                    onDrag = popupState::dragFolder,
                    onDragEnd = popupState::finishFolderDrag,
                    showLabel = list.showNames(favorites = false),
                    // 模块 FolderRow 无 notifications 参数（上游有），用 trailing 承载通知角标。
                    trailing = if (notifications.isEmpty()) null else {
                        { LauncherIcon(LauncherSymbol.Notifications, Modifier.size(18.dp)) }
                    },
                )
            }
        }
    }
}
