package com.galaxyrio.gracelauncher.ui.widgets

import android.appwidget.AppWidgetManager
import android.util.Log
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.homemode4miui.R // 模块 namespace（上游为 com.galaxyrio.gracelauncher.R）
import com.galaxyrio.gracelauncher.data.HomeLayout
import com.galaxyrio.gracelauncher.platform.launchWidgetConfiguration

/** Always expose settings; some providers have a configure Activity but omit feature flags. */
@Composable
internal fun WidgetConfigurationButton(layout: HomeLayout, onBeforeOpen: () -> Unit) {
    val context = LocalContext.current
    AssistChip(onClick = {
        // Look up at click time so provider updates do not leave a stale settings target.
        val info = runCatching { AppWidgetManager.getInstance(context).getAppWidgetInfo(layout.widgetId) }
            .getOrElse {
                Log.e("GraceWidgetSetup", "settings lookup failed id=${layout.widgetId}", it)
                Toast.makeText(context, R.string.widget_configuration_launch_error, Toast.LENGTH_LONG).show()
                return@AssistChip
            }
        if (info?.configure == null) {
            Toast.makeText(context, R.string.widget_no_configuration, Toast.LENGTH_SHORT).show()
            return@AssistChip
        }
        onBeforeOpen()
        // 模块适配：上游经 WidgetSetupActivity 往返；本模块宿主进程直启 provider 配置页。
        if (!launchWidgetConfiguration(context, info, layout.widgetId)) {
            Log.e("GraceWidgetSetup", "reconfigure launch failed id=${layout.widgetId} provider=${info.provider}")
            Toast.makeText(context, R.string.widget_configuration_launch_error, Toast.LENGTH_LONG).show()
        }
    }, label = { Text(stringResource(R.string.widget_settings_button), maxLines = 1) },
        modifier = Modifier.testTag("widget_settings"))
}
