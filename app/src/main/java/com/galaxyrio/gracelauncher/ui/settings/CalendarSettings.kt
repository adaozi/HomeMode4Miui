/*
 * 上游 v1.2.4 同步（P12）：日程设置页结构对齐。
 * 移植自 GraceLauncher-src/.../ui/settings/CalendarSettings.kt（分组/行序/对话框逐字）。
 *
 * 与上游的差异（模块适配，勿删）：
 *   1. 保留模块独有的「日程显示在时钟上方」与「显示电量百分比」两行 —— 模块宿主桌面
 *      （GraceHomeSettings）实际消费这两个字段，上游 v1.2.4 已把它们移出日历页。
 *   2. G-1（2026-12-20）：恢复上游 Tasks.org 分组（settings_tasks / tasks_org 行 +
 *      tasksStatusSummary 状态摘要），onTasks 路由到 TasksOrg 页 —— 此前裁掉导致
 *      TasksSettings 无入口、calendar.tasksOrg.enabled 唯一写入点不可达（任务分支恒关）。
 *   3. 保留模块对「连接日历」入口的审计结论：scheduleStatus 在模块进程由 SettingsViewModel
 *      按权限实际填充，故此处按上游条件渲染（不再像旧版那样无条件移除）。
 */
package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.CalendarPreferences
import com.galaxyrio.gracelauncher.data.CalendarRefreshMode
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.ScheduleStatus

@Composable
internal fun CalendarSettings(
    uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    onCalendars: () -> Unit = {}, onCalendarApp: () -> Unit = {}, onTasks: () -> Unit = {}, onAppearance: () -> Unit = {},
) {
    val calendar = uiState.settings.calendar
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    when (dialog) {
        "days" -> SettingsSelectionDialog(
            stringResource(R.string.calendar_read_days), CalendarPreferences.DaysAheadOptions, calendar.daysAhead, "calendar_days",
            { it.toString() }, { pluralStringResource(R.plurals.calendar_days_value, it, it) },
            onSelect = { days ->
                actions.updateSettings { it.copy(calendar = it.calendar.copy(daysAhead = days)) }
                dialog = null
            }, onDismiss = { dialog = null },
        )
        "refresh" -> SettingsSelectionDialog(
            stringResource(R.string.calendar_refresh_frequency), CalendarRefreshMode.entries, calendar.refreshMode,
            "calendar_refresh_mode", { it.name }, { it.label() },
            onSelect = { mode ->
                actions.updateSettings { it.copy(calendar = it.calendar.copy(refreshMode = mode)) }
                dialog = null
            }, onDismiss = { dialog = null },
        )
    }
    SettingsScaffold(stringResource(R.string.settings_calendar_agenda), "settings_calendar", onBack,
        actions = { SettingsAppearanceAction(onAppearance) }) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.calendar_enable), uiState.settings.calendarAgenda, "calendar_agenda") { enabled ->
                    actions.updateSettings { it.copy(calendarAgenda = enabled) }
                }
            }
            // 审计修缮（2026-10-16）保留：上游的「连接日历」行在模块进程仍是死链 ——
            // 2026-12-08 起 SettingsViewModel 已按宿主授权态填 scheduleStatus，但模块进程
            // 无法弹 READ_CALENDAR 授权框（模块 manifest 未声明，G7 仍属 D13）。
            // 行无条件常驻 + 点击无反应 = 死链，故按 P12「不留死链」继续移除。
            // 日历权限实际在宿主授予（B6.2 AgendaFeed）；「立即刷新」按钮已接宿主
            // CalendarProvider 观察者链，见 SettingsViewModel.refreshAgendaFromSettings。
            // 模块独有（见文件头差异 1）：宿主桌面实际消费这两个字段。
            item {
                SettingsToggleItem(stringResource(R.string.calendar_above_clock), null, uiState.settings.calendarAboveClock,
                    0, 2, "calendar_above_clock") { value -> actions.updateSettings { it.copy(calendarAboveClock = value) } }
            }
            item {
                SettingsToggleItem(stringResource(R.string.settings_show_battery), null, uiState.settings.showBatteryPercentage,
                    1, 2, "show_battery") { value -> actions.updateSettings { it.copy(showBatteryPercentage = value) } }
            }
            item { SettingsHeading(stringResource(R.string.calendar_reading)) }
            item {
                val ids = calendar.selectedCalendarIds
                SettingsActionItem(stringResource(R.string.calendar_sources),
                    if (ids == null) stringResource(R.string.calendar_sources_visible)
                    else pluralStringResource(R.plurals.calendar_sources_selected, ids.size, ids.size),
                    0, 4, "calendar_sources", onClick = onCalendars)
            }
            item {
                SettingsActionItem(stringResource(R.string.calendar_read_days),
                    pluralStringResource(R.plurals.calendar_days_value, calendar.daysAhead, calendar.daysAhead),
                    1, 4, "calendar_read_days", onClick = { dialog = "days" })
            }
            item {
                SettingsActionItem(stringResource(R.string.calendar_refresh_frequency), calendar.refreshMode.label(),
                    2, 4, "calendar_refresh_frequency", onClick = { dialog = "refresh" })
            }
            item {
                val loading = uiState.scheduleStatus == ScheduleStatus.Loading
                SettingsActionItem(stringResource(if (loading) R.string.calendar_refreshing else R.string.calendar_refresh_now),
                    if (uiState.scheduleStatus == ScheduleStatus.Error) stringResource(R.string.calendar_error) else null,
                    3, 4, "calendar_refresh_now", enabled = uiState.settings.calendarAgenda && !loading &&
                        !uiState.isLoadingSettings && !uiState.settingsLoadFailed && uiState.scheduleStatus != ScheduleStatus.PermissionRequired,
                    onClick = actions.refreshAgenda)
            }
            item { SettingsHeading(stringResource(R.string.calendar_display)) }
            item {
                SettingsToggleItem(stringResource(R.string.calendar_deprioritize_all_day),
                    stringResource(R.string.calendar_deprioritize_all_day_summary), calendar.deprioritizeAllDay,
                    0, 1, "calendar_deprioritize_all_day") { enabled ->
                    actions.updateSettings { it.copy(calendar = it.calendar.copy(deprioritizeAllDay = enabled)) }
                }
            }
            item { SettingsHeading(stringResource(R.string.calendar_open_events)) }
            item {
                SettingsActionItem(stringResource(R.string.calendar_app), calendarAppSummary(uiState),
                    0, 1, "calendar_app", onClick = onCalendarApp)
            }
            // G-1（上游 CalendarSettings.kt:93-97）：Tasks.org 分组 + 入口（状态摘要来自 uiState.tasks）
            item { SettingsHeading(stringResource(R.string.settings_tasks)) }
            item {
                SettingsActionItem(stringResource(R.string.tasks_org), tasksStatusSummary(uiState.tasks.status),
                    0, 1, "calendar_tasks_org", onClick = onTasks)
            }
        }
    }
}

@Composable
private fun CalendarRefreshMode.label(): String = stringResource(when (this) {
    CalendarRefreshMode.EveryMinute -> R.string.calendar_refresh_minute
    CalendarRefreshMode.Every15Minutes -> R.string.calendar_refresh_15_minutes
    CalendarRefreshMode.Hourly -> R.string.calendar_refresh_hour
    CalendarRefreshMode.OnHomeEntry -> R.string.calendar_refresh_home
    CalendarRefreshMode.Manual -> R.string.calendar_refresh_manual
})
