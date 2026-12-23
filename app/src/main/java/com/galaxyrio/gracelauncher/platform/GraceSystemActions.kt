/*
 * 上游同步 v1.1.8 S3（2026-10-11）—— 移植自 GraceLauncher v1.1.8 原版（GPL-3.0）。
 */
package com.galaxyrio.gracelauncher.platform

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.galaxyrio.gracelauncher.data.GraceButtonAction
import com.galaxyrio.gracelauncher.data.GraceButtonTarget
import java.net.URI

/** Only explicit Grace-button actions; no scheduled or automatic system actions. */
internal object GraceSystemActions {
    val hasAccessibility: Boolean get() = GraceAccessibilityService.connected

    fun websiteUri(input: String): Uri? = runCatching {
        val text = input.trim()
        if (text.isEmpty() || text.length > 2048) return null
        val uri = URI(if ("://" in text) text else "https://$text")
        if (uri.scheme?.lowercase() !in setOf("https", "http") || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.port !in -1..65535) return null
        Uri.parse(uri.toASCIIString())
    }.getOrNull()

    fun perform(context: Context, target: GraceButtonTarget): Boolean = when (target.action) {
        GraceButtonAction.Website -> target.url?.let(::websiteUri)?.let { uri ->
            open(context, Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } ?: false
        GraceButtonAction.Assistant -> open(context, Intent(Intent.ACTION_ASSIST)) ||
            open(context, Intent(Intent.ACTION_VOICE_COMMAND))
        GraceButtonAction.LockScreen, GraceButtonAction.Notifications, GraceButtonAction.QuickSettings ->
            // HomeMode4Miui：三层兜底链 —— MIUI 原生（逆向实锤，宿主/模块进程均可用）
            // → root（su 命令行）→ 无障碍服务。原生层逆自 MiuiHomeOS2/OS3 双版本一致实现。
            // P13：选路统一收口到 platform/SystemActionRouting（上游 v1.2.4 逐字），
            // 状态栏反射统一收口到 platform/StatusBarActions（委托 HostSystemActions，
            // 不再存在第二份反射实现）。
            //
            // preferNonAccessibility 恒 true：本模块原生层零授权、宿主进程本地完成，
            // 无任何理由优先无障碍；上游该开关是为「只有无障碍可用」的第三方桌面准备的。
            // root 层内部失败仍异步回退 a11y（GraceRootActions），三层链完整（G5）。
            performGlobalSystemAction(
                action = target.action,
                preferNonAccessibility = true,
                accessibility = { GraceAccessibilityService.perform(it) },
                statusBar = { action -> nativeThenRoot(context, action) },
            )
        else -> false
    }

    /**
     * 三层链前两层：MIUI 原生 → root。任一层失败降级到下一层，绝不抛（M7）。
     * 第三层（无障碍）由 GraceRootActions 在 su 失败时异步投递。
     */
    private fun nativeThenRoot(context: Context, action: GraceButtonAction): Boolean =
        (when (action) {
            // 锁屏：MIUI 原生 toggle 广播（extra_TOGGLE_ID=10，OS2/OS3 一致）
            GraceButtonAction.LockScreen -> HostSystemActions.lockScreen(context)
            // 通知栏 / 快捷设置：StatusBarManager 反射（LauncherUtils.expandStatusBar 复刻）
            GraceButtonAction.Notifications, GraceButtonAction.QuickSettings -> StatusBarActions.expand(context, action)
            else -> false
        }) || GraceRootActions.perform(action)

    fun openAccessibilitySettings(context: Context): Boolean = open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    private fun open(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

/** No event subscriptions, window-content retrieval, key filtering or gesture injection. */
class GraceAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply { eventTypes = 0 }
        current = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var current: GraceAccessibilityService? = null
        internal val connected: Boolean get() = current != null

        internal fun perform(action: GraceButtonAction): Boolean {
            val id = when (action) {
                GraceButtonAction.LockScreen -> GLOBAL_ACTION_LOCK_SCREEN // API 28, our minimum.
                GraceButtonAction.Notifications -> GLOBAL_ACTION_NOTIFICATIONS
                GraceButtonAction.QuickSettings -> GLOBAL_ACTION_QUICK_SETTINGS
                else -> return false
            }
            return runCatching { current?.performGlobalAction(id) == true }.getOrDefault(false)
        }
    }
}
