/*
 * 上游同步 v1.1.8 S3（2026-10-11）—— 移植自 GraceLauncher v1.1.8 原版（GPL-3.0）。
 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.GraceButtonSettings
import com.galaxyrio.gracelauncher.data.ShortcutsFoldersSettings
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import kotlin.math.roundToInt

@Composable
internal fun AdvancedSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    navigate: (SettingsPage) -> Unit, onChooseDefaultHome: () -> Unit) {
    SettingsScaffold(stringResource(R.string.settings_advanced), "settings_advanced", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            // 上游 v1.2.4（P12）：屏幕旋转开关（原属 ScreenSettings，本批按上游结构上移到高级页首）
            item {
                SettingsToggleItem(stringResource(R.string.settings_allow_screen_rotation),
                    stringResource(R.string.settings_allow_screen_rotation_summary), uiState.settings.allowScreenRotation,
                    0, 1, "allow_screen_rotation") { enabled ->
                    actions.updateSettings { it.copy(allowScreenRotation = enabled) }
                }
            }
            item { SettingsHeading(stringResource(R.string.settings_lab)) }
            item {
                SettingsActionItem(stringResource(R.string.settings_grace_button), null, 0, 5, "lab_open_grace_button",
                    leading = { Icon(painterResource(R.drawable.ic_grace_solid), null,
                        Modifier.size(24.dp).graphicsLayer { scaleX = 5f / 3f; scaleY = 5f / 3f }) }) {
                    navigate(SettingsPage.LabGraceButton)
                }
            }
            item {
                SettingsActionItem(stringResource(R.string.settings_gestures), null, 1, 5, "lab_open_gesture",
                    leading = { LauncherIcon(LauncherSymbol.Gesture) }) { navigate(SettingsPage.LabGesture) }
            }
            // 上游同步 1.2.0：Pop-up 触发灵敏度
            item {
                SettingsActionItem(stringResource(R.string.lab_popup), null, 2, 5, "lab_open_popup",
                    leading = { LauncherIcon(LauncherSymbol.Outbound) }) { navigate(SettingsPage.LabPopup) }
            }
            // 上游 v1.2.4（P12）：滑动关闭阻尼
            item {
                SettingsActionItem(stringResource(R.string.lab_swipe_dismiss), null, 3, 5, "lab_open_dismiss",
                    leading = { LauncherIcon(LauncherSymbol.Delete) }) { navigate(SettingsPage.LabDismiss) }
            }
            // 上游 v1.2.4（P12）：无障碍降级偏好
            item {
                SettingsActionItem(stringResource(R.string.lab_accessibility), null, 4, 5, "lab_open_accessibility",
                    leading = { LauncherIcon(LauncherSymbol.Settings) }) { navigate(SettingsPage.LabAccessibility) }
            }
            item { SettingsHeading(stringResource(R.string.settings_debug)) }
            item {
                SettingsActionItem(stringResource(R.string.choose_default_launcher), null, 0, 1, "debug_choose_default_home",
                    leading = { LauncherIcon(LauncherSymbol.Home) }, onClick = onChooseDefaultHome)
            }
        }
    }
}

/** 无障碍降级偏好页：实现策略由平台层固定，无用户可调项（字段保留兼容，不暴露开关）。 */
@Composable
internal fun LabAccessibilitySettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    SettingsScaffold(stringResource(R.string.lab_accessibility), "lab_accessibility", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
internal fun LabGraceButtonSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings.graceButton
    val defaults = remember { GraceButtonSettings() }
    SettingsScaffold(stringResource(R.string.settings_grace_button), "lab_grace_button", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.lab_animation), settings.animationsEnabled, "lab_animation_enabled") { value ->
                    actions.updateSettings { it.copy(graceButton = it.graceButton.copy(animationsEnabled = value)) }
                }
            }
            item {
                LabSliderItem(stringResource(R.string.settings_search), settings.searchAnimationDurationMs,
                    defaults.searchAnimationDurationMs, 100..1500, 0, 2, "lab_search_duration", enabled = settings.animationsEnabled,
                    onReset = { actions.updateSettings { it.copy(graceButton = it.graceButton.copy(searchAnimationDurationMs = defaults.searchAnimationDurationMs)) } },
                    onChange = { value -> actions.updateSettings { it.copy(graceButton = it.graceButton.copy(searchAnimationDurationMs = value)) } })
            }
            item {
                LabSliderItem(stringResource(R.string.settings_folder_app_list), settings.appListAnimationDurationMs,
                    defaults.appListAnimationDurationMs, 100..1500, 1, 2, "lab_list_duration", enabled = settings.animationsEnabled,
                    onReset = { actions.updateSettings { it.copy(graceButton = it.graceButton.copy(appListAnimationDurationMs = defaults.appListAnimationDurationMs)) } },
                    onChange = { value -> actions.updateSettings { it.copy(graceButton = it.graceButton.copy(appListAnimationDurationMs = value)) } })
            }
        }
    }
}

@Composable
internal fun LabGestureSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings.homeGestures
    val systemInterval = LocalViewConfiguration.current.doubleTapTimeoutMillis.toInt().coerceIn(150, 700)
    SettingsScaffold(stringResource(R.string.settings_gestures), "lab_gesture", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            item {
                LabSliderItem(stringResource(R.string.lab_swipe_sensitivity), settings.swipeSensitivity, 100,
                    50..200, 0, 2, "lab_swipe_sensitivity", valueFormat = R.string.lab_percentage,
                    description = stringResource(R.string.lab_swipe_sensitivity_summary),
                    onReset = { actions.updateSettings { it.copy(homeGestures = it.homeGestures.copy(swipeSensitivity = 100)) } },
                    onChange = { value -> actions.updateSettings { it.copy(homeGestures = it.homeGestures.copy(swipeSensitivity = value)) } })
            }
            item {
                LabSliderItem(stringResource(R.string.lab_double_tap_interval), settings.doubleTapIntervalMs ?: systemInterval,
                    systemInterval, 150..700, 1, 2, "lab_double_tap_interval",
                    description = stringResource(R.string.lab_double_tap_interval_summary),
                    hasOverride = settings.doubleTapIntervalMs != null,
                    onReset = { actions.updateSettings { it.copy(homeGestures = it.homeGestures.copy(doubleTapIntervalMs = null)) } },
                    onChange = { value -> actions.updateSettings { it.copy(homeGestures = it.homeGestures.copy(doubleTapIntervalMs = value)) } })
            }
        }
    }
}

/**
 * 上游同步 1.2.0：Pop-up 触发灵敏度。
 * 两个参数下达给 LauncherComponents 的 detectPopupDragGestures：
 *   distance = touchSlop 之外额外要求的手指行程（0..48dp，默认 8）
 *   angle    = 允许相对水平方向的最大偏角（10..90°，默认 45）
 */
@Composable
internal fun LabPopupSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings.shortcutsFolders
    val defaults = remember { ShortcutsFoldersSettings() }
    SettingsScaffold(stringResource(R.string.lab_popup), "lab_popup", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            item {
                LabSliderItem(stringResource(R.string.lab_popup_distance), settings.popupSwipeDistanceDp,
                    defaults.popupSwipeDistanceDp, 0..48, 0, 2, "lab_popup_distance",
                    valueFormat = R.string.lab_dp, description = stringResource(R.string.lab_popup_distance_summary),
                    onReset = { actions.updateSettings { it.copy(shortcutsFolders = it.shortcutsFolders.copy(popupSwipeDistanceDp = defaults.popupSwipeDistanceDp)) } },
                    onChange = { value -> actions.updateSettings { it.copy(shortcutsFolders = it.shortcutsFolders.copy(popupSwipeDistanceDp = value)) } })
            }
            item {
                LabSliderItem(stringResource(R.string.lab_popup_angle), settings.popupSwipeAngleDegrees,
                    defaults.popupSwipeAngleDegrees, 10..90, 1, 2, "lab_popup_angle",
                    valueFormat = R.string.lab_degrees, description = stringResource(R.string.lab_popup_angle_summary),
                    onReset = { actions.updateSettings { it.copy(shortcutsFolders = it.shortcutsFolders.copy(popupSwipeAngleDegrees = defaults.popupSwipeAngleDegrees)) } },
                    onChange = { value -> actions.updateSettings { it.copy(shortcutsFolders = it.shortcutsFolders.copy(popupSwipeAngleDegrees = value)) } })
            }
        }
    }
}

/** 上游 v1.2.4（P12）：滑动关闭阻尼 / 阈值（模块 LauncherSettings 已有两字段）。 */
@Composable
internal fun LabDismissSettings(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings
    SettingsScaffold(stringResource(R.string.lab_swipe_dismiss), "lab_dismiss", onBack) { padding ->
        SettingsList(padding) {
            item { Spacer(Modifier.height(24.dp)) }
            item {
                LabSliderItem(stringResource(R.string.lab_dismiss_resistance), settings.dismissResistance, 75,
                    0..90, 0, 2, "lab_dismiss_resistance", valueFormat = R.string.lab_percentage,
                    description = stringResource(R.string.lab_dismiss_resistance_summary),
                    onReset = { actions.updateSettings { it.copy(dismissResistance = 75) } },
                    onChange = { value -> actions.updateSettings { it.copy(dismissResistance = value) } })
            }
            item {
                LabSliderItem(stringResource(R.string.lab_dismiss_threshold), settings.dismissThresholdDp, 72,
                    24..160, 1, 2, "lab_dismiss_threshold", valueFormat = R.string.lab_dp,
                    description = stringResource(R.string.lab_dismiss_threshold_summary),
                    onReset = { actions.updateSettings { it.copy(dismissThresholdDp = 72) } },
                    onChange = { value -> actions.updateSettings { it.copy(dismissThresholdDp = value) } })
            }
        }
    }
}

/** Keep local drag feedback smooth and persist only the released value. */
@Composable
private fun LabSliderItem(title: String, value: Int, default: Int, range: IntRange, index: Int, count: Int, tag: String,
    enabled: Boolean = true, valueFormat: Int = R.string.lab_milliseconds, description: String? = null,
    hasOverride: Boolean = value != default,
    onReset: () -> Unit, onChange: (Int) -> Unit) {
    var draft by remember(value) { mutableFloatStateOf(value.coerceIn(range).toFloat()) }
    val editable = enabled && LocalSettingsStorageState.current.canEdit
    SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        content = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f))
                Text(stringResource(valueFormat, draft.roundToInt()), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelLarge)
            }
        },
        supportingContent = {
            Column(Modifier.fillMaxWidth()) {
                if (description != null) Text(description, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Slider(draft, onValueChange = { draft = it }, enabled = editable,
                        onValueChangeFinished = { onChange(draft.roundToInt().coerceIn(range)) },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        modifier = Modifier.weight(1f).testTag(tag).semantics { contentDescription = title })
                    IconButton(onClick = { draft = default.toFloat(); onReset() }, enabled = editable && (hasOverride || draft.roundToInt() != default),
                        modifier = Modifier.size(48.dp).testTag("${tag}_reset")) {
                        Icon(painterResource(R.drawable.ms_restart_alt), stringResource(R.string.clock_reset_value, title))
                    }
                }
            }
        })
}
