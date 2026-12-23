/*
 * P6 裁剪版 —— 移植自 GraceLauncher v1.1.4（GPL-3.0，
 * https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/overlays/AgendaSheet.kt
 *
 * 保留：日程按日分组（weatherAgendaDays）、当日逐时预报（HourlyWeather）、
 *   每日高低温（DailyWeather）、事件行（AgendaEvent：日历色条 + 时间 + 剩余）、
 *   天气不可用引导行（WeatherConnectionNotice）、日历权限/错误行（降级版）。
 *
 * 裁剪与降级（对齐 PORTING_GraceLauncher.md B6.2）：
 *   - LauncherUiState/LauncherActions 聚合 → 显式参数 + 独立回调（本模块惯例）
 *   - 原版 ModalBottomSheet（独立窗口，hotfix2 资源错位坑）→ 同窗口面板
 *     （LauncherOverlays 分发时已置于宿主 Compose 树内）
 *   - newEvent/openEvent → 系统日历 Intent（原版日历写路径的降级等价）；
 *     requestWeatherAccess → 引导刷新（provider 无权限门槛，本动作即重拉快照）；
 *     openWeatherApp → 打开小米天气（未装走市场兜底），失败 Toast。
 */
package com.galaxyrio.gracelauncher.ui.overlays

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.AgendaAppearance
import com.galaxyrio.gracelauncher.data.AgendaEntry
import com.galaxyrio.gracelauncher.data.AgendaWidgetKey
import com.galaxyrio.gracelauncher.data.agendaDaysWithTasks
import com.galaxyrio.gracelauncher.data.ClockAgenda
import com.galaxyrio.gracelauncher.data.ClockAgendaField
import com.galaxyrio.gracelauncher.data.ClockTasks
import com.galaxyrio.gracelauncher.data.ClockTaskField
import com.galaxyrio.gracelauncher.data.ScheduleEvent
import com.galaxyrio.gracelauncher.data.tasks.TaskItem
import com.galaxyrio.gracelauncher.data.tasks.TasksPreferences
import com.galaxyrio.gracelauncher.data.tasks.TasksStatus
import com.galaxyrio.gracelauncher.data.tasks.visibleTaskItems
import com.galaxyrio.gracelauncher.data.weather.WeatherSnapshot
import com.galaxyrio.gracelauncher.data.weather.WeatherStatus
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.components.eventRemainingText
import com.galaxyrio.gracelauncher.ui.components.rememberMinuteTick
import com.galaxyrio.gracelauncher.ui.components.taskRemainingText
import com.galaxyrio.gracelauncher.ui.home.ClockAgendaContent
import com.galaxyrio.gracelauncher.ui.home.ClockTaskContent
import com.galaxyrio.gracelauncher.ui.home.clockAgendaFields
import com.galaxyrio.gracelauncher.ui.home.clockTaskFields
import com.galaxyrio.gracelauncher.ui.weather.HourlyWeather
import com.galaxyrio.gracelauncher.ui.weather.WeatherSourceNote
import com.galaxyrio.gracelauncher.ui.weather.weatherAgendaDays
import com.homemode4miui.grace.GraceScheduleStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

// Keep a modest indent beneath each date, with one shared column for the plus
// and calendar-color marker and another for all agenda text.
private val AgendaItemInset = 4.dp
private val AgendaLeadingWidth = 24.dp
private val AgendaContentGap = 8.dp

@Composable
fun AgendaSheet(
    events: List<ScheduleEvent>,
    weather: com.galaxyrio.gracelauncher.data.weather.WeatherState,
    weatherEnabled: Boolean,
    weatherForecastDays: Int,
    calendarAgenda: Boolean,
    /** 设置页 calendar.deprioritizeAllDay：面板日程顺序同样尊重用户配置。 */
    deprioritizeAllDay: Boolean = true,
    /** D13：日程外观设置；宿主 Route 未传时保持默认外观，不影响既有调用点。 */
    agendaAppearance: AgendaAppearance = AgendaAppearance(),
    /** D13：SplitButton 创建行需要完整状态面；未传时保留原简化「新建事件」行。 */
    uiState: LauncherUiState? = null,
    actions: LauncherActions = LauncherActions(),
    scheduleStatus: GraceScheduleStatus,
    onRefreshAgenda: () -> Unit,
    onRefreshWeather: () -> Unit,
    onOpenWeather: () -> Unit,
    onRequestCalendar: () -> Unit,
    onOpenEvent: (ScheduleEvent) -> Unit,
    onNewEvent: () -> Unit,
    onDismiss: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    // perf3 公共组件（v2.9.41）：repeatOnLifecycle(STARTED) 节拍（原实现裸 while(true)）
    val now = rememberMinuteTick()
    val today = now.atZone(zone).toLocalDate()
    val snapshot = weather.snapshot.takeIf { weatherEnabled }
    val forecastDays = weatherForecastDays.coerceIn(1, 14)
    val forecasts = remember(snapshot?.daily, today, forecastDays) {
        snapshot?.daily.orEmpty().filter { it.date >= today && it.date < today.plusDays(forecastDays.toLong()) }.associateBy { it.date }
    }
    val agendaEvents = events.takeIf { calendarAgenda }.orEmpty()
    val appearance = agendaAppearance
    // G-1（2026-12-20，上游 AgendaSheet.kt:86-91 逐字语义）：Tasks.org 任务区。
    // 开关/选表/排序来自设置 calendar.tasksOrg；数据为适配层投影的宿主 tasks（模块进程桥推）。
    // uiState 未传（旧调用点）时保持无任务区的原样降级。
    val taskPreferences = uiState?.settings?.calendar?.tasksOrg ?: TasksPreferences()
    val tasksEnabled = uiState != null && taskPreferences.enabled &&
        !uiState.isLoadingSettings && !uiState.settingsLoadFailed
    val tasksState = uiState?.tasks
    val completingTaskIds = uiState?.completingTaskIds.orEmpty()
    val locale = LocalConfiguration.current.locales[0]
    val tasks = remember(tasksState?.tasks, taskPreferences, tasksEnabled, zone, locale) {
        if (tasksEnabled && tasksState != null) visibleTaskItems(tasksState.tasks, taskPreferences, zone, locale)
        else emptyList()
    }
    val undatedTasks = remember(tasks) { tasks.filter { it.dueAt == null } }
    // G-5（上游 AgendaSheet :78）：日程外观页保存的弹层 widget 取自 uiState.popups[AgendaWidgetKey]。
    // 宿主 popups 流由 Room 观察实时刷新；uiState 未传（旧调用点）时保持无 widget 的原样。
    val agendaWidget = uiState?.popups?.get(AgendaWidgetKey).orEmpty().firstNotNullOfOrNull { it.widget }
    val groups: Map<java.time.LocalDate, List<AgendaEntry>> = remember(
        agendaEvents, tasks, forecasts, today, zone, forecastDays, deprioritizeAllDay,
        appearance.showDailyContent, appearance.tasksFirst,
    ) {
        if (appearance.showDailyContent) {
            val eventDays = weatherAgendaDays(agendaEvents, forecasts.keys.toList(), today, forecastDays, zone,
                deprioritizeAllDay = deprioritizeAllDay)
            // G-1（上游 :98-100）：日历 + 天气日期 + 全部任务合并按日分组（含逾期/远期/无日期任务）
            agendaDaysWithTasks(eventDays, tasks, zone, deprioritizeAllDay, appearance.tasksFirst)
        } else {
            // 上游 :101-104：不显示每日内容时只保留今日独立区（无日期标题/条目/空日间隔）
            mapOf(today to emptyList<AgendaEntry>())
        }
    }
    Box(Modifier.fillMaxSize().testTag("launcher_sheet")) {
        // Scrim（对齐 HomeWidgetPanel；原版 ModalBottomSheet 独立窗口 → 同窗口面板）
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null, onClick = onDismiss).clearAndSetSemantics {})
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .heightIn(max = panelWindowHeight() * 0.9f).testTag("agenda_sheet"),
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            // 原版 Agenda sheet 用 surfaceContainer 区分主面板
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().height(panelWindowHeight() * 0.66f).padding(horizontal = 30.dp)) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.your_agenda), fontSize = 25.sp, fontWeight = FontWeight.Medium)
                }
                if ((calendarAgenda && scheduleStatus == GraceScheduleStatus.Loading && agendaEvents.isEmpty()) ||
                    ((appearance.showDailyContent || appearance.showUndatedTasks) && tasksEnabled &&
                        tasksState?.status == TasksStatus.Loading && tasks.isEmpty()) ||
                    (weatherEnabled && weather.status == WeatherStatus.Loading && snapshot == null)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("agenda_list"), contentPadding = PaddingValues(bottom = 20.dp)) {
                    // G-5（上游 AgendaSheet :123-124）：日程面板顶部渲染已保存的弹层 widget（只读、不可编辑）。
                    if (agendaWidget != null) item(key = "agenda_widget") {
                        PopupWidgetItem(agendaWidget, selected = false, enabled = true, haptics = false,
                            maxHeight = panelWindowHeight().value.toInt(), onChange = { _, _ -> },
                            onDragStart = {}, onDrag = {}, onDragEnd = {}, onResizing = {},
                            horizontalInset = 0.dp, editable = false)
                        Spacer(Modifier.height(12.dp))
                    }
                    groups.forEach { (date, dayEntries) ->
                        // G-1（上游 :131）：showDailyContent=false 时不造每日日期标题（仅今日独立区）
                        if (appearance.showDailyContent) item(key = "day:$date") {
                            // D13：日期/相对天数/字段顺序与右对齐由 AgendaDayHeader 统一驱动。
                            AgendaDayHeader(date, today, forecasts[date], snapshot?.current.takeIf { date == today },
                                agendaAppearance, weatherEnabled, snapshot)
                        }
                        if (date == today) {
                            if (snapshot != null) item(key = "today_weather") {
                                HourlyWeather(snapshot, now)
                                WeatherSourceNote(snapshot, now, onOpenWeather)
                            }
                            else if (weatherEnabled && weather.status != WeatherStatus.Loading) item(key = "weather_unavailable") {
                                WeatherConnectionNotice(weather.status, onOpenWeather, onRefreshWeather)
                            }
                            // G-1（上游 AgendaSheet.kt:143-150）：无日期任务固定显示在今日区（全部显示，不受天数窗口限制）
                            if (appearance.showUndatedTasks && undatedTasks.isNotEmpty()) {
                                items(undatedTasks, key = { "undated_task:${it.id}" }) { task ->
                                    AgendaTask(task, now, appearance.taskContent, appearance.taskPrimaryFields,
                                        completing = task.id in completingTaskIds,
                                        onComplete = { actions.completeTask(task) },
                                        onClick = { actions.openTask(task) })
                                }
                                item(key = "space:undated_tasks") { Spacer(Modifier.height(12.dp)) }
                            }
                            // G-1（上游 :151-153）：任务连接/权限/错误提示（Disabled/Loading/Ready 由内部 return 隐藏）
                            if ((appearance.showDailyContent || appearance.showUndatedTasks) && tasksEnabled) {
                                item(key = "tasks_connection") {
                                    TasksConnectionNotice(tasksState?.status ?: TasksStatus.Disabled, actions)
                                }
                            }
                            // Calendar access is independent of weather access: keep the forecast visible
                            // when the user has not connected a calendar, or its provider fails.
                            if (calendarAgenda) {
                                when (scheduleStatus) {
                                    GraceScheduleStatus.PermissionRequired -> item(key = "calendar_permission") {
                                        Text(stringResource(R.string.calendar_permission_description), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.height(8.dp))
                                        Button(onClick = onRequestCalendar) { Text(stringResource(R.string.connect_calendar)) }
                                    }
                                    GraceScheduleStatus.Error -> item(key = "calendar_error") {
                                        Text(stringResource(R.string.calendar_error))
                                        TextButton(onClick = onRefreshAgenda) { Text(stringResource(R.string.retry)) }
                                    }
                                    else -> Unit
                                }
                            }
                            // G-1（上游 :170-172）：日历或任务任一启用即渲染事件/任务 SplitButton
                            if (calendarAgenda || tasksEnabled) item(key = "new_event") {
                                // D13：完整状态面到位时用事件/任务 SplitButton；宿主 Route 未传时保留原降级行。
                                if (uiState != null) AgendaCreateButton(uiState, actions) else NewAgendaEvent(onNewEvent)
                            }
                        }
                        // G-1（上游 :174-182）：日历事件与任务按日混排（AgendaEntry；任务含勾选框/逾期着色/列表色点）
                        items(dayEntries, key = { "$date:${it.key}" }) { entry ->
                            when (entry) {
                                is AgendaEntry.Calendar -> AgendaEvent(entry.event, now,
                                    appearance.calendarContent, appearance.calendarPrimaryFields) { onOpenEvent(entry.event) }
                                is AgendaEntry.Task -> AgendaTask(entry.task, now,
                                    appearance.taskContent, appearance.taskPrimaryFields,
                                    completing = entry.task.id in completingTaskIds,
                                    onComplete = { actions.completeTask(entry.task) },
                                    onClick = { actions.openTask(entry.task) })
                            }
                        }
                        if (appearance.showDailyContent) item(key = "space:$date") { Spacer(Modifier.height(20.dp)) }
                    }
                    // G-1（上游 :185-194）：空态仅在日历/任务均无条目且任务就绪时显示（避免加载/错误时误报"无任务"）
                    val tasksReady = !tasksEnabled || tasksState?.status == TasksStatus.Ready
                    if (appearance.showDailyContent && calendarAgenda && agendaEvents.isEmpty() && tasks.isEmpty() &&
                        tasksReady && scheduleStatus == GraceScheduleStatus.Ready) item {
                        Text(stringResource(R.string.no_upcoming_events), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if ((appearance.showDailyContent || appearance.showUndatedTasks) && tasksEnabled && !calendarAgenda &&
                        tasks.isEmpty() && tasksReady) item {
                        Text(stringResource(R.string.tasks_no_unfinished), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** G-1（上游 AgendaSheet.kt:199-212 移植）：任务连接状态提示 + 动作（获取应用/授权/重试）。 */
@Composable
private fun TasksConnectionNotice(status: TasksStatus, actions: LauncherActions) {
    val (message, label, onClick) = when (status) {
        TasksStatus.Disabled, TasksStatus.Loading, TasksStatus.Ready -> return
        TasksStatus.NotInstalled -> Triple(R.string.tasks_not_installed, R.string.tasks_get_app, actions.getTasks)
        TasksStatus.PermissionRequired -> Triple(R.string.tasks_permission_required, R.string.tasks_connect, actions.requestTasksAccess)
        TasksStatus.UpdateRequired -> Triple(R.string.tasks_update_required, R.string.tasks_update_app, actions.getTasks)
        TasksStatus.Error -> Triple(R.string.tasks_error, R.string.retry, actions.refreshTasks)
    }
    Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton(onClick = onClick, modifier = Modifier.testTag("agenda_tasks_connection_action")) {
        Text(stringResource(label))
    }
}

@Composable
private fun WeatherConnectionNotice(status: WeatherStatus, onOpen: () -> Unit, onRefresh: () -> Unit) {
    // 小米天气（com.miui.weather2）为系统预装：NotInstalled/UnsupportedVersion 实际不可达，
    // 统一收敛到"打开天气"动作（未装时 openWeatherApp 内部走市场兜底）。
    val (message, label, onClick) = when (status) {
        WeatherStatus.Disabled, WeatherStatus.Loading -> return
        WeatherStatus.NotInstalled -> Triple(R.string.weather_settings_not_installed, R.string.weather_settings_open, onOpen)
        WeatherStatus.PermissionRequired -> Triple(R.string.weather_settings_permission, R.string.weather_settings_open, onOpen)
        WeatherStatus.UnsupportedVersion -> Triple(R.string.weather_settings_incompatible, R.string.weather_settings_open, onOpen)
        WeatherStatus.NoLocations -> Triple(R.string.weather_settings_no_locations, R.string.weather_settings_open, onOpen)
        WeatherStatus.NoWeather, WeatherStatus.Ready -> Triple(R.string.weather_settings_no_data, R.string.weather_settings_open, onOpen)
        WeatherStatus.Error -> Triple(R.string.weather_settings_unavailable, R.string.retry, onRefresh)
    }
    Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    TextButton(onClick = onClick, modifier = Modifier.testTag("weather_connection_action")) { Text(stringResource(label)) }
}

@Composable
private fun NewAgendaEvent(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("new_event")
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = AgendaItemInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(AgendaLeadingWidth), contentAlignment = Alignment.Center) {
            LauncherIcon(LauncherSymbol.Plus, modifier = Modifier.testTag("new_event:icon"), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(AgendaContentGap))
        Text(stringResource(R.string.new_event), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
}

/** D13：日程任务行（上游 AgendaSheet 逐字移植，仅换模块已有的任务模型/字段渲染 API）。 */
@Composable
internal fun AgendaTask(task: TaskItem, now: Instant, content: ClockTasks, primaryFields: Set<ClockTaskField>,
    completing: Boolean, onComplete: () -> Unit, onClick: () -> Unit,
    interactive: Boolean = true,
) {
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val clockPattern = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
    val timeFormat = remember(locale, clockPattern, zone) { DateTimeFormatter.ofPattern(clockPattern, locale).withZone(zone) }
    val time = task.dueAt?.let { due ->
        if (task.dueAllDay) stringResource(R.string.all_day) else timeFormat.format(due)
    }
    val remaining = taskRemainingText(task, now).takeIf { it.isNotEmpty() }
    val listName = task.listName.ifBlank { stringResource(R.string.tasks_org) }
    val details = listOfNotNull(time, remaining, listName).joinToString(" · ")
    val completeLabel = stringResource(R.string.tasks_mark_complete, task.title)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).testTag("agenda_task:${task.id}")
            .clip(RoundedCornerShape(16.dp))
            .padding(horizontal = AgendaItemInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(AgendaLeadingWidth), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Checkbox(
                    checked = completing,
                    onCheckedChange = if (interactive) ({ checked -> if (checked) onComplete() }) else null,
                    enabled = !completing && !task.isReadOnly,
                    modifier = Modifier.size(AgendaLeadingWidth).testTag("agenda_task_complete:${task.id}")
                        .semantics { contentDescription = completeLabel },
                    colors = CheckboxDefaults.colors(uncheckedColor = task.listColor?.let { Color(it).copy(alpha = 1f) }
                        ?: MaterialTheme.colorScheme.onSurfaceVariant),
                )
            }
        }
        Spacer(Modifier.width(AgendaContentGap))
        Column(Modifier.weight(1f).heightIn(min = 66.dp).clickable(enabled = interactive, role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.Center) {
            val primary = clockTaskFields(task, content.visibleFields.filter { it in primaryFields })
            if (primary == listOf(ClockTaskField.Title)) {
                Text(task.title, Modifier.fillMaxWidth(), fontSize = 16.sp,
                    textAlign = if (ClockTaskField.Title in content.rightAligned) TextAlign.Right else TextAlign.Left)
            } else if (primary.isNotEmpty()) {
                ClockTaskContent(task, now, primary, content.copy(typography = content.typography.copy(size = 16)),
                    MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("agenda_task_primary:${task.id}"))
            }
            val requested = content.visibleFields.filterNot { it in primaryFields }
            val defaultFields = AgendaAppearance.defaultTaskContent().visibleFields.filterNot { it == ClockTaskField.Title }
            if (primary.all { it == ClockTaskField.Title } && requested == defaultFields && requested.none { it in content.rightAligned }) {
                Text(details, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val fields = clockTaskFields(task, requested)
                if (fields.isNotEmpty()) ClockTaskContent(task, now, fields, content, MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("agenda_task_supporting:${task.id}"))
            }
        }
    }
}

/** D13：默认参数保留宿主旧调用点 `AgendaEvent(event, now) { … }`；字段样式由设置页外观驱动。 */
@Composable
internal fun AgendaEvent(event: ScheduleEvent, now: Instant, content: ClockAgenda = AgendaAppearance.defaultCalendarContent(),
    primaryFields: Set<ClockAgendaField> = setOf(ClockAgendaField.Title), interactive: Boolean = true, onClick: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val clockPattern = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
    val timeFormat = remember(locale, clockPattern) { DateTimeFormatter.ofPattern(clockPattern, locale).withZone(ZoneId.systemDefault()) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (event.isAllDay) 48.dp else 66.dp).testTag("agenda_event:${event.id}")
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = interactive, role = Role.Button, onClick = onClick)
            .padding(horizontal = AgendaItemInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(AgendaLeadingWidth), contentAlignment = Alignment.Center) {
            Box(Modifier.width(5.dp).height(if (event.isAllDay) 22.dp else 40.dp)
                .testTag("agenda_event_indicator:${event.id}")
                .background(event.calendarColor?.let { Color(it).copy(alpha = 1f) } ?: MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)))
        }
        Spacer(Modifier.width(AgendaContentGap))
        Column(Modifier.weight(1f)) {
            val primary = clockAgendaFields(event, content.visibleFields.filter { it in primaryFields })
            if (primary == listOf(ClockAgendaField.Title)) {
                Text(event.title, Modifier.fillMaxWidth(), fontSize = 16.sp,
                    textAlign = if (ClockAgendaField.Title in content.rightAligned) TextAlign.Right else TextAlign.Left)
            } else if (primary.isNotEmpty()) {
                ClockAgendaContent(event, now, primary, content.typography.copy(size = 16),
                    modifier = Modifier.testTag("agenda_event_primary:${event.id}"),
                    color = MaterialTheme.colorScheme.onSurface, rightAligned = content.rightAligned)
            }
            val requested = content.visibleFields.filterNot { it in primaryFields }
            val defaultFields = AgendaAppearance.defaultCalendarContent().visibleFields.filterNot { it == ClockAgendaField.Title }
            if (primary.all { it == ClockAgendaField.Title } && requested == defaultFields && requested.none { it in content.rightAligned }) {
                if (!event.isAllDay) Text("${timeFormat.format(event.startsAt)}–${timeFormat.format(event.endsAt)} · ${eventRemainingText(event, now)}",
                    fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val fields = clockAgendaFields(event, requested)
                if (fields.isNotEmpty()) ClockAgendaContent(event, now, fields, content.typography,
                    modifier = Modifier.testTag("agenda_event_supporting:${event.id}"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, rightAligned = content.rightAligned)
            }
        }
    }
}

/** B6.2 降级动作：系统日历意图（新建/查看），失败 Toast（宿主无日历 app 时）。 */
object AgendaIntents {
    fun openEvent(context: android.content.Context, event: ScheduleEvent, appPackage: String? = null) {
        val uri = CalendarContract.Events.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.Events._ID, event.id.toString()).build()
        val systemIntent = Intent(Intent.ACTION_VIEW).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun start(intent: Intent): Boolean = runCatching {
            context.startActivity(intent)
            true
        }.getOrElse { error ->
            if (error !is ActivityNotFoundException) com.homemode4miui.util.ModLog.e("AgendaIntents openEvent failed", error)
            false
        }
        // G5：指定应用不可用（未安装/无 VIEW 能力/启动被拒）必须回落系统默认日历。
        // 仅靠 resolveActivity 预检会被 Android 11+ 包可见性误判，故直接尝试并捕获异常。
        if (!appPackage.isNullOrBlank()) {
            val targeted = Intent(systemIntent).setPackage(appPackage)
            if (start(targeted)) return
            com.homemode4miui.util.ModLog.i("AgendaIntents openEvent: $appPackage unavailable, fallback to system calendar")
        }
        if (!start(systemIntent)) Toast.makeText(context, R.string.action_unavailable, Toast.LENGTH_SHORT).show()
    }

    fun newEvent(context: android.content.Context) {
        runCatching {
            // EDIT 快速创建路径：begin 指向 1 小时后的整点（原版 newEvent 语义近似）。
            val begin = (System.currentTimeMillis() + 3_600_000L) / 900_000L * 900_000L
            context.startActivity(Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 3_600_000L)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { error ->
            if (error !is ActivityNotFoundException) com.homemode4miui.util.ModLog.e("AgendaIntents newEvent failed", error)
            Toast.makeText(context, R.string.action_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    fun openWeatherApp(context: android.content.Context) {
        runCatching {
            context.packageManager.getLaunchIntentForPackage(
                com.galaxyrio.gracelauncher.data.weather.MiuiWeatherRepository.PACKAGE_NAME)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(it)
            } ?: Toast.makeText(context, R.string.action_unavailable, Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            if (error !is ActivityNotFoundException) com.homemode4miui.util.ModLog.e("AgendaIntents openWeatherApp failed", error)
            Toast.makeText(context, R.string.action_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}
