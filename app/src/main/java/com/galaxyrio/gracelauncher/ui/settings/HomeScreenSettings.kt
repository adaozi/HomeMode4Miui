package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState

/**
 * 移植自 GraceLauncher v1.3.1（GPL-3.0）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/HomeScreenSettings.kt
 *
 * 上游 1.3.0「首页」设置页。相对上游仅两处模块化适配：
 *   1. R 改用 com.homemode4miui.R（模块无 com.galaxyrio.gracelauncher.R）；
 *   2. 新增文案用 grace_ 前缀独立 string 名（契约 M4：禁撞宿主资源 id）。
 * 其余逐字保留。
 */
@Composable
internal fun HomeScreenSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit, onEdit: () -> Unit) {
    val home = uiState.settings.homeLayout
    SettingsScaffold(stringResource(R.string.settings_home_screen), "home_screen_settings", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.grace_home_screen_enable), home.enabled, "home_screen_enabled") { enabled ->
                    actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(enabled = enabled)) }
                }
            }
            item {
                SettingsActionItem(stringResource(R.string.edit_homepage), null, 0, 3, "home_screen_edit", onClick = onEdit)
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_home_disable_scrolling), stringResource(R.string.grace_home_disable_scrolling_summary),
                    home.disableScrolling, 1, 3, "home_disable_scrolling") { disabled ->
                    actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(disableScrolling = disabled)) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_home_disable_stretch), null,
                    home.disableStretch, 2, 3, "home_disable_stretch") { disabled ->
                    actions.updateSettings { it.copy(homeLayout = it.homeLayout.copy(disableStretch = disabled)) }
                }
            }
        }
    }
}
