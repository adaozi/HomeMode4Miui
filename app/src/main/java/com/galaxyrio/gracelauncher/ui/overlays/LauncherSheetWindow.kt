/*
 * P5a 弹层框架 —— 移植自 GraceLauncher v1.2.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/overlays/LauncherSheetWindow.kt（94 行）
 *
 * 保留（逐字）：LauncherSheetLayout / LocalLauncherSheetLayout / launcherSheetLayout /
 *   LauncherSheetSystemBars / launcherSheetBottomInset。
 *
 * 与上游的差异（仅 2 处，均为模块硬约束所迫，非"改进"）：
 *   1. 【符号避让】上游同文件的 `panelWindowHeight()` 在本模块已由
 *      ui/overlays/HomeSheets.kt:90 声明（internal fun panelWindowHeight(): Dp），
 *      同包重复声明 = 编译期 redeclaration 错误。本批禁止修改现有文件，故此处
 *      改名为 `launcherSheetWindowHeight()`，函数体逐字保留。
 *      行为等价性：本模块弹层为【同窗口】实现，layout.windowHeight 与
 *      HomeSheets.panelWindowHeight() 同源于 LocalWindowInfo.containerSize.height，
 *      二者取值恒等，改名无功能差异。
 *   2. 【契约 M7】上游直接改写 dialog window 的 bar 颜色/控制器；本模块跑在
 *      com.miui.home 宿主进程，零崩溃是底线，故整段包 runCatching + ModLog，
 *      失败降级为"不设置"，绝不抛。
 *
 * 本批只建框架，不迁移任何现有 sheet（ShortcutPopup / AgendaSheet /
 *   PopupWidgetEditor / IconPackGrid / ItemSelectionScreen 均未改动）。
 */
package com.galaxyrio.gracelauncher.ui.overlays

import android.graphics.Color
import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.homemode4miui.util.ModLog

internal data class LauncherSheetLayout(
    val windowHeight: Dp,
    val topInset: Dp,
    val bottomInset: Dp,
    val contentInsets: WindowInsets,
)

internal val LocalLauncherSheetLayout = staticCompositionLocalOf<LauncherSheetLayout?> { null }

/** Read before creating the modal: a new dialog starts without measured insets. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun launcherSheetLayout(hideStatusBar: Boolean): LauncherSheetLayout {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    var safeInsets = WindowInsets.navigationBarsIgnoringVisibility
        .union(WindowInsets.captionBarIgnoringVisibility).union(WindowInsets.displayCutout)
    if (!hideStatusBar) safeInsets = safeInsets.union(WindowInsets.statusBarsIgnoringVisibility)
    val left = safeInsets.getLeft(density, direction)
    val top = safeInsets.getTop(density)
    val right = safeInsets.getRight(density, direction)
    val bottom = safeInsets.getBottom(density)
    // Keep geometry independent of bar visibility while focus moves between the two windows.
    return remember(windowHeight, density, left, top, right, bottom) {
        LauncherSheetLayout(
            windowHeight = windowHeight,
            topInset = with(density) { top.toDp() },
            bottomInset = with(density) { bottom.toDp() },
            contentInsets = WindowInsets(left = left, top = top, right = right, bottom = 0),
        )
    }
}

/**
 * 上游 `panelWindowHeight()` 逐字（改名以避让 HomeSheets.kt:90 的同名 internal 声明）。
 * 优先读弹层布局（弹层窗口与宿主窗口高度可能不同），缺省回落宿主窗口高度。
 */
@Composable
internal fun launcherSheetWindowHeight(): Dp = LocalLauncherSheetLayout.current?.windowHeight
    ?: with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }

/** ModalBottomSheet owns a separate window; changing the activity window doesn't affect its bars. */
@Composable
@Suppress("DEPRECATION")
internal fun LauncherSheetSystemBars(hideStatusBar: Boolean) {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view) { it.parent as? View }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    }
    DisposableEffect(window, hideStatusBar) {
        window?.let {
            runCatching {
                // ModalBottomSheet already configures edge-to-edge and bar icon appearance.
                // Apply visibility once, without the desktop's resume/focus/auto-hide machinery.
                if (Build.VERSION.SDK_INT < 35) it.statusBarColor = Color.TRANSPARENT
                it.navigationBarColor = Color.TRANSPARENT
                it.navigationBarDividerColor = Color.TRANSPARENT
                if (Build.VERSION.SDK_INT >= 29) {
                    it.isStatusBarContrastEnforced = false
                    it.isNavigationBarContrastEnforced = false
                }
                WindowCompat.getInsetsController(it, it.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    if (hideStatusBar) hide(WindowInsetsCompat.Type.statusBars())
                    else show(WindowInsetsCompat.Type.statusBars())
                }
            }.onFailure { t -> ModLog.e("LauncherSheetSystemBars failed", t) }
        }
        // Only the sheet's window was changed; it is discarded when the modal closes.
        onDispose { }
    }
}

/** This space belongs inside scroll content, so the final action can scroll clear of system controls. */
@Composable
internal fun launcherSheetBottomInset(): Dp = checkNotNull(LocalLauncherSheetLayout.current) {
    "Launcher sheet layout must come from the host window"
}.bottomInset
