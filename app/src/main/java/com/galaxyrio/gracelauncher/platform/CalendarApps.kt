/*
 * 上游 v1.2.4 同步（P12）：日历应用发现。
 * 移植自 GraceLauncher-src/app/src/main/java/com/galaxyrio/gracelauncher/platform/CalendarApps.kt
 * （只搬 calendarAppPackages —— CalendarAppSettings 页依赖；openCalendarEvent 属 D13 日程面板范围）。
 */
package com.galaxyrio.gracelauncher.platform

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// CalendarContract does not expose a public constant for this provider MIME type.
private const val CALENDAR_EVENT_MIME_TYPE = "vnd.android.cursor.item/event"

private fun calendarEventIntent(id: Long): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(
    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), CALENDAR_EVENT_MIME_TYPE,
)

/** Discover apps in this profile; calendar provider IDs are not shared across profiles. */
@Suppress("DEPRECATION")
internal suspend fun calendarAppPackages(context: Context): Set<String> = withContext(Dispatchers.IO) {
    val manager = context.packageManager
    val eventHandlers = manager.queryIntentActivities(calendarEventIntent(0L), PackageManager.MATCH_DEFAULT_ONLY)
    val calendarHandlers = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR), 0)
    val dateHandlers = manager.queryIntentActivities(Intent(Intent.ACTION_VIEW,
        CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath("0").build()), PackageManager.MATCH_DEFAULT_ONLY)
    (eventHandlers + calendarHandlers + dateHandlers).mapNotNull { result ->
        result.activityInfo?.takeIf { it.exported && it.enabled && it.applicationInfo.enabled }?.packageName
    }.toSet()
}
