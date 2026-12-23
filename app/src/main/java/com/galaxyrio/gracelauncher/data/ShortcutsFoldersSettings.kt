package com.galaxyrio.gracelauncher.data

import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import org.json.JSONObject

enum class NotificationDisplay(val id: String) {
    Normal("normal"), ExpandedOnly("expanded"), Hidden("hidden");

    fun visible(expanded: Boolean): Boolean = this == Normal || (expanded && this == ExpandedOnly)
}

data class ShortcutsFoldersSettings(
    val enabled: Boolean = true,
    val swipeLeftToOpenFirst: Boolean = false,
    val silentNotifications: NotificationDisplay = NotificationDisplay.Hidden,
    val normalNotifications: NotificationDisplay = NotificationDisplay.Normal,
    val popupSwipeDistanceDp: Int = 8,
    val popupSwipeAngleDegrees: Int = 45,
    val singleLineNotificationPreviews: Boolean = false,
    val multipleAppNotificationPreviews: Boolean = false,
    // ---- 上游 1.3.x 同步（D11，2026-12-07）：通知显示策略 10 个新 boolean ----
    // 全部走 shortcutsFoldersJson（JSON 列），5 落点自动通，无需 Room 迁移。
    // decode 一律 optBoolean + 上游默认值 —— 已装机用户 JSON 无这些键时不得抛（G5）。
    /** 合并同一发送者的重复通知。 */
    val reduceRepeatedSenders: Boolean = true,
    /** 通知动作按钮（回复/归档等）总开关。 */
    val notificationActions: Boolean = true,
    /** 通知内直接回复。 */
    val notificationDirectReply: Boolean = true,
    /** 通知建议回复（Smart Reply）。 */
    val notificationSuggestedReplies: Boolean = true,
    /** 通知进度条。 */
    val notificationProgress: Boolean = true,
    /** 加宽通知详情区。 */
    val widerNotificationDetails: Boolean = false,
    /** 通知图标居中。 */
    val centerNotificationIcons: Boolean = true,
    /** 显示通知绝对时间（而非相对时间）。 */
    val showAbsoluteNotificationTime: Boolean = false,
    /** 通知弹层显示按钮。 */
    val showNotificationPopupButton: Boolean = true,
    /** 紧凑型通知箭头。 */
    val compactNotificationArrow: Boolean = false,
) {
    fun showsNotification(silent: Boolean, expanded: Boolean): Boolean = enabled &&
        (if (silent) silentNotifications else normalNotifications).visible(expanded)

    /** Select from already visible, newest-first notifications without changing the full pop-up. */
    fun previewNotifications(notifications: List<AppNotification>): List<AppNotification> =
        if (multipleAppNotificationPreviews) notifications.distinctBy { it.packageName } else notifications.take(1)

    fun encode(): String = JSONObject().put("enabled", enabled)
        .put("swipeLeftToOpenFirst", swipeLeftToOpenFirst)
        .put("silentNotifications", silentNotifications.id)
        .put("normalNotifications", normalNotifications.id)
        .put("singleLineNotificationPreviews", singleLineNotificationPreviews)
        .put("multipleAppNotificationPreviews", multipleAppNotificationPreviews)
        .put("reduceRepeatedSenders", reduceRepeatedSenders)
        .put("notificationActions", notificationActions)
        .put("notificationDirectReply", notificationDirectReply)
        .put("notificationSuggestedReplies", notificationSuggestedReplies)
        .put("notificationProgress", notificationProgress)
        .put("widerNotificationDetails", widerNotificationDetails)
        .put("centerNotificationIcons", centerNotificationIcons)
        .put("showAbsoluteNotificationTime", showAbsoluteNotificationTime)
        .put("showNotificationPopupButton", showNotificationPopupButton)
        .put("compactNotificationArrow", compactNotificationArrow)
        .put("popupSwipeDistanceDp", popupSwipeDistanceDp.coerceIn(0, 48))
        .put("popupSwipeAngleDegrees", popupSwipeAngleDegrees.coerceIn(10, 90)).toString()

    companion object {
        fun decode(value: String?): ShortcutsFoldersSettings = runCatching {
            val json = JSONObject(value ?: "{}")
            ShortcutsFoldersSettings(
                enabled = json.optBoolean("enabled", true),
                swipeLeftToOpenFirst = json.optBoolean("swipeLeftToOpenFirst", false),
                singleLineNotificationPreviews = json.optBoolean("singleLineNotificationPreviews", false),
                multipleAppNotificationPreviews = json.optBoolean("multipleAppNotificationPreviews", false),
                // 上游 1.3.x（D11）：optBoolean + 上游默认值，旧 JSON 缺键不抛（G5）
                reduceRepeatedSenders = json.optBoolean("reduceRepeatedSenders", true),
                notificationActions = json.optBoolean("notificationActions", true),
                notificationDirectReply = json.optBoolean("notificationDirectReply", true),
                notificationSuggestedReplies = json.optBoolean("notificationSuggestedReplies", true),
                notificationProgress = json.optBoolean("notificationProgress", true),
                widerNotificationDetails = json.optBoolean("widerNotificationDetails", false),
                centerNotificationIcons = json.optBoolean("centerNotificationIcons", true),
                showAbsoluteNotificationTime = json.optBoolean("showAbsoluteNotificationTime", false),
                showNotificationPopupButton = json.optBoolean("showNotificationPopupButton", true),
                compactNotificationArrow = json.optBoolean("compactNotificationArrow", false),
                popupSwipeDistanceDp = json.optInt("popupSwipeDistanceDp", 8).coerceIn(0, 48),
                popupSwipeAngleDegrees = json.optInt("popupSwipeAngleDegrees", 45).coerceIn(10, 90),
                silentNotifications = NotificationDisplay.entries.firstOrNull { it.id == json.optString("silentNotifications") }
                    ?: NotificationDisplay.Hidden,
                normalNotifications = NotificationDisplay.entries.firstOrNull { it.id == json.optString("normalNotifications") }
                    ?: NotificationDisplay.Normal,
            )
        }.getOrDefault(ShortcutsFoldersSettings())
    }
}
