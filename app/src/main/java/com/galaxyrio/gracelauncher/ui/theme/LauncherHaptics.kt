/*
 * 上游 v1.2.4 主题层补齐（P13）—— 原路径 GraceLauncher-src ui/theme/LauncherHaptics.kt。
 * 逐字移植（M1）。整文件仅 rememberLauncherHaptics 一个符号。
 * 消费方登记：模块当前零消费（与 CODE_AUDIT 2026-10-16 记录一致）——
 *   ui/components/AlphabetRail.kt:137 直接取 LocalHapticFeedback.current，
 *   platform/HomeWidgetHost.kt:62 走 View.performHapticFeedback + 自有 hapticsEnabled，
 *   两者都不经本包装。data 层 allowHapticFeedback 字段已 5 落点齐全，接线点在
 *   AlphabetRail / HomeWidgetHost（分属 D3 / P7 禁改区），本批只补符号不改接线。
 */
package com.galaxyrio.gracelauncher.ui.theme

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback

/** The launcher can disable feedback, but never overrides the system's choice. */
@Composable
internal fun rememberLauncherHaptics(enabled: Boolean): HapticFeedback {
    val context = LocalContext.current
    val delegate = LocalHapticFeedback.current
    return remember(context, delegate, enabled) {
        object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                if (enabled && Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0) {
                    delegate.performHapticFeedback(hapticFeedbackType)
                }
            }
        }
    }
}
