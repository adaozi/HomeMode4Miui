/*
 * 上游 v1.2.4 平台层补齐（P13）—— 原路径 GraceLauncher-src platform/ClockLauncher.kt。
 * 逐字移植（M1），唯一差异：android.util.Log → com.homemode4miui.util.ModLog
 * （模块日志统一出口，M7；ModLog 只有 i(String) / e(String, Throwable) 两个重载）。
 */
package com.galaxyrio.gracelauncher.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.provider.AlarmClock
import com.homemode4miui.util.ModLog

internal enum class ClockLaunchResult { Opened, NoHandler, Failed }

internal object ClockLauncher {
    fun open(context: Context, appKey: String? = null): ClockLaunchResult = try {
        // Let Android honor its default app / resolver. A visibility-filtered
        // resolveActivity query must not prevent an otherwise valid launch.
        val intent = if (appKey == null) Intent(AlarmClock.ACTION_SHOW_ALARMS) else {
            val component = requireNotNull(ComponentName.unflattenFromString(appKey)) { "Invalid clock app component" }
            // Launch exactly the saved activity, just like its app-list entry.
            // Do not fall back silently if the user's chosen app was removed.
            Intent.makeMainActivity(component)
        }
        // 本模块的调用点全部来自宿主进程的 Application Context（GraceHomeViewModel
        // getApplication()），非 Activity Context 必须带 FLAG_ACTIVITY_NEW_TASK，
        // 否则 startActivity 抛 AndroidRuntimeException → 恒 Failed（时钟点了没反应）。
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ClockLaunchResult.Opened
    } catch (error: ActivityNotFoundException) {
        ModLog.i("ClockLauncher: no activity handles the clock action (custom=${appKey != null}) ${error.javaClass.simpleName}")
        ClockLaunchResult.NoHandler
    } catch (error: Exception) {
        // Permission/OEM failures are not evidence that no clock is installed.
        ModLog.e("ClockLauncher: unable to open the clock (custom=${appKey != null})", error)
        ClockLaunchResult.Failed
    }
}
