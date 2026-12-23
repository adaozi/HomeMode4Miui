/*
 * D8-3（2026-12-08）：通知弹层条目 —— 移植自 GraceLauncher v1.3.1
 * （GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/overlays/NotificationPopupItem.kt（287 行）
 *
 * 【本批可编译子集 / 必要偏离，均在 PORTING 报告中登记】
 *   1. 上游的 actions / suggestedReplies / direct reply editor / progress / 手势解析
 *      依赖 AppNotificationAction、NotificationActionResult、PopupGestureActions 等
 *      本模块尚不存在的类型（D8-1/D8-2 未落地）。本文件不引用不存在的符号，
 *      保留上游的卡片结构、三段式 SwipeDismissContainer、图标回落、时间/标题投影、
 *      显式状态文案与动作按钮壳；动作执行以 onAction 回调外置。
 *   2. onAction 同步 -> unit 回调（无跨进程回执模型可用）；权限/过期状态由调用方
 *      通过 interactive / statusMessage 显式传入，禁止静默 getOrDefault(false)。
 *   3. 图标走 ImageBitmap? 参数（宿主 side-table notificationIcons），缺失回落 AppIcon（M6）。
 *   4. 契约 M4：文案用 com.homemode4miui.R；M5：颜色全部语义化；M7：外部调用由宿主侧兜底。
 */
package com.galaxyrio.gracelauncher.ui.overlays

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.ImageBitmap
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.LocalPopupGestureSettings
import com.galaxyrio.gracelauncher.ui.components.SwipeDismissContainer
import com.galaxyrio.gracelauncher.ui.components.notificationAge
import com.galaxyrio.gracelauncher.ui.theme.FontShadowText as Text

private const val NotificationDraftMaxLength = 4096

/** 上游 NotificationPopupItem 的同构条目；不可清除通知滑动时消耗事件但不消失。 */
@Composable
internal fun NotificationPopupItem(
    app: LauncherApp,
    notification: AppNotification,
    onOpen: () -> Unit,
    onDismiss: () -> Boolean,
    modifier: Modifier = Modifier,
    gesturesEnabled: Boolean = true,
    dismissResistance: Int = 75,
    dismissThresholdDp: Int = 72,
    icon: ImageBitmap? = null,
    interactive: Boolean = true,
    statusMessage: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val settings = LocalPopupGestureSettings.current
    val title = if (settings.reduceRepeatedSenders && isTitleRedundant(notification.title, notification.text))
        app.label else notification.title.ifBlank { app.label }
    val time = notificationAge(notification.postedAt)
    var acted by remember(notification.key, notification.revision) { mutableStateOf(false) }
    val canInteract = gesturesEnabled && interactive

    val body: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surface).padding(12.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().clickable(enabled = canInteract && notification.canOpen, onClick = onOpen),
            ) {
                Row(verticalAlignment = if (settings.widerNotificationDetails) Alignment.CenterVertically else Alignment.Top) {
                    if (icon != null) {
                        Image(icon, null, Modifier.size(36.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    } else {
                        // M6：通知大图标缺失（跨进程超预算/解码失败）必须回落 AppIcon。
                        AppIcon(app, size = 36.dp)
                    }
                    Spacer(Modifier.width(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "$title · $time", style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("notification_header:${notification.key}"),
                        )
                        if (notification.text.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                notification.text.take(NotificationDraftMaxLength).replace('\n', ' '),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (settings.widerNotificationDetails) Int.MAX_VALUE else 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("notification_body:${notification.key}"),
                            )
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = if (settings.widerNotificationDetails) 0.dp else 58.dp)) {
                if (actionLabel != null && onAction != null && settings.notificationActions) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        actionLabel,
                        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clickable(enabled = canInteract && !acted) { onAction(); acted = true }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("notification_action:${notification.key}"),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = if (canInteract && !acted) 1f else .38f),
                    )
                }
                // G4/G5：权限缺失 / 快照过期 / 解码失败由调用方显式传入文案，不静默折叠成 false。
                if (statusMessage != null) {
                    Text(
                        statusMessage,
                        Modifier.padding(top = 8.dp).testTag("notification_status:${notification.key}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    // 上游 :230-238 同构：key 携带 revision，更新即重置手势。reply editor 不存在时
    // 无需上游的「回复框打开时禁用滑动容器」分支。
    SwipeDismissContainer(
        Triple(notification.key, notification.revision, gesturesEnabled),
        onDismiss,
        modifier.fillMaxWidth().testTag("notification:${notification.key}"),
        enabled = canInteract,
        canDismiss = notification.canDismiss,
        resistance = dismissResistance,
        thresholdDp = dismissThresholdDp,
        content = body,
    )
}

/** 上游 AppNotificationStore.kt:57-59 逐字（模块尚无该扩展，局部等价以保持 1:1 投影）。 */
private fun isTitleRedundant(title: String, text: String): Boolean =
    title.isNotBlank() && (text == title || text.startsWith("$title: "))

/** 供设置预览/宿主侧统一展示「通知不可用」文案（契约 M4：使用现有独立 string）。 */
@Composable
internal fun notificationUnavailableMessage(): String = stringResource(R.string.notification_unavailable)
