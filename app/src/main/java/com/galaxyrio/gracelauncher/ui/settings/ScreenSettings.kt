package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState

/**
 * 移植自 GraceLauncher v1.3.1（GPL-3.0）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/ScreenSettings.kt
 *
 * 上游 1.3.0「页面」设置页（屏幕旋转 + 记住桌面位置）。相对上游仅两处模块化适配：
 *   1. R 改用 com.homemode4miui.R（模块无 com.galaxyrio.gracelauncher.R）；
 *   2. 新增文案用 grace_ 前缀独立 string 名（契约 M4：禁撞宿主资源 id）。
 * 其余逐字保留。
 */
@Composable
internal fun ScreenSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    SettingsScaffold(stringResource(R.string.settings_screens), "settings_screens", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            item {
                SettingsToggleItem(stringResource(R.string.settings_allow_screen_rotation),
                    stringResource(R.string.settings_allow_screen_rotation_summary), uiState.settings.allowScreenRotation,
                    0, 2, "allow_screen_rotation") { enabled ->
                    actions.updateSettings { it.copy(allowScreenRotation = enabled) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.grace_settings_remember_screen_position),
                    stringResource(R.string.grace_settings_remember_screen_position_summary), uiState.settings.rememberScreenPosition,
                    1, 2, "remember_screen_position") { enabled ->
                    actions.updateSettings { it.copy(rememberScreenPosition = enabled) }
                }
            }
        }
    }
}
