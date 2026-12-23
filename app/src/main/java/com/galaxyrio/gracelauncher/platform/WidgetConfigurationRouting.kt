package com.galaxyrio.gracelauncher.platform

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log

internal enum class WidgetReconfigurationRoute { Wait, Direct, Host }

/** Reconfiguration is a foreground user action, not an automatic launch during onCreate. */
internal fun widgetReconfigurationRoute(
    queued: Boolean,
    resumed: Boolean,
    focused: Boolean,
    sameProfile: Boolean,
): WidgetReconfigurationRoute = when {
    !queued || !resumed || !focused -> WidgetReconfigurationRoute.Wait
    sameProfile -> WidgetReconfigurationRoute.Direct
    // Only AppWidgetHost can launch the provider's configuration across profiles.
    else -> WidgetReconfigurationRoute.Host
}

/**
 * 模块适配（无 WidgetSetupActivity）：宿主进程内直接启动 provider 配置页。
 *
 * 上游由 WidgetSetupActivity 持 Activity + startActivityForResult 完成配置往返；本模块的
 * widget 绑定全链路在宿主进程（allocate/bind/落库，见 WidgetController），配置页同样在
 * 宿主进程以 NEW_TASK 启动，结果由 provider 直接写回 AppWidgetManager，宿主无需接收
 * onActivityResult。跨 profile（route=Host）无 Activity 可借 startAppWidgetConfigureActivityForResult，
 * 退化为同一 Intent 直启并记日志（契约 M7：失败降级不抛）。
 *
 * @return true = 配置页已启动；false = 无配置页或启动失败（调用方负责 Toast）。
 */
internal fun launchWidgetConfiguration(context: Context, info: AppWidgetProviderInfo, widgetId: Int): Boolean {
    val configuration = info.configure ?: return false
    val route = widgetReconfigurationRoute(
        queued = true,
        resumed = true,
        focused = true,
        sameProfile = info.profile == Process.myUserHandle(),
    )
    if (route == WidgetReconfigurationRoute.Wait) return false
    val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
        .setComponent(configuration)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent, widgetConfigurationOptions())
        true
    } catch (error: ActivityNotFoundException) {
        Log.w(TAG, "direct configure unavailable id=$widgetId route=$route", error)
        false
    } catch (error: SecurityException) {
        Log.w(TAG, "direct configure denied id=$widgetId route=$route", error)
        false
    }
}

private const val TAG = "GraceWidgetSetup"
