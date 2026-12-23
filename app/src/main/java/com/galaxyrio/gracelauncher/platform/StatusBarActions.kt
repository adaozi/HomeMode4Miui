/*
 * 上游 v1.2.4 平台层补齐（P13）—— 原路径 GraceLauncher-src platform/StatusBarActions.kt。
 *
 * 模块适配（M2 嫁接，非逐字覆盖）：
 *   上游本文件自带一份 StatusBarManager 反射（managerClass / notifications / quickSettings
 *   三个 lazy）。本模块已有唯一权威实现 HostSystemActions（LauncherUtils.expandStatusBar
 *   复刻 + ModLog + runCatching 零崩溃兜底），且该实现已挂在 GraceSystemActions 的
 *   「原生 → root → 无障碍」三层链首层。
 *   再起一份反射 = 两套状态栏路径漂移（某天只修一处），违反 M2 / G5。
 *   故保留上游符号与语义（expand(context, action) -> Boolean，Opt-in / best-effort /
 *   绝不触发兜底），实现委托 HostSystemActions。
 */
package com.galaxyrio.gracelauncher.platform

import android.content.Context
import com.galaxyrio.gracelauncher.data.GraceButtonAction

/** Opt-in, best-effort non-SDK APIs. No hidden-API exemptions or elevated permissions. */
internal object StatusBarActions {
    /**
     * 通知栏 / 快捷设置走宿主原生 StatusBarManager 反射。
     * 返回值仅确认「已派发」—— OEM 可能静默忽略该请求，由用户决定是否保留 Lab 开关。
     * 非这两个动作恒 false（上游语义：实验性调用失败绝不触发兜底）。
     */
    fun expand(context: Context, action: GraceButtonAction): Boolean = when (action) {
        GraceButtonAction.Notifications -> HostSystemActions.expandNotifications(context)
        GraceButtonAction.QuickSettings -> HostSystemActions.expandQuickSettings(context)
        else -> false
    }
}
