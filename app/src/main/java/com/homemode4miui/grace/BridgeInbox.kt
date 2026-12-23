/*
 * 桥快照摄入域（GraceHomeViewModel 拆分第 4 步，2026-11-15）。
 *
 * 从 GraceHomeViewModel 搬出的成员：
 *   字段：hostForeground / pendingNotifications / pendingMedia / snapshotFlushScheduled /
 *        graceUntilUptime / graceFlushJob / lastSnapshotPullUptime
 *   状态：homeMedia / notifications / hasMediaAccess（写 GraceHomeUiState）
 *   方法：refreshMediaAccess / onBridgeMedia / onBridgeNotifications / applyMedia /
 *        applyPendingSnapshots / scheduleSnapshotFlush / sameNotifications / inResumeGrace /
 *        onHostPaused / onHostResumed / sendBridgeCommand / controlMedia / dismissMedia /
 *        openNotification / dismissNotification
 *   常量：SNAPSHOT_COALESCE_MS / SNAPSHOT_GRACE_MS / SNAPSHOT_PULL_MIN_INTERVAL_MS
 *
 * 这一域的核心不是"存快照"，而是**抑制回放**：桌面后台期间模块进程逐条投递的通知
 * 变化，若每条都写 uiState，解冻后会看到历史整串闪一遍。三段时间窗（合并窗口 /
 * 后台 pending / 回前台宽限期）全部在类内，勿拆散到别处。
 *
 * 跨域：回前台顺带补读日程（后台期间日历可能被改），由 VM 注入 onReturnedToForeground。
 */
package com.homemode4miui.grace

import android.app.Application
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.ui.graphics.asImageBitmap
import com.galaxyrio.gracelauncher.data.media.MediaCommand
import com.galaxyrio.gracelauncher.data.media.NowPlaying
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.data.tasks.TaskCompletionResult
import com.galaxyrio.gracelauncher.data.tasks.TaskItem
import com.galaxyrio.gracelauncher.data.tasks.TasksPreferences
import com.galaxyrio.gracelauncher.data.tasks.TasksState
import com.galaxyrio.gracelauncher.data.tasks.TasksStatus
import com.homemode4miui.R
import com.homemode4miui.bridge.GraceBridge
import com.homemode4miui.bridge.NotificationSnapshot
import com.homemode4miui.util.ModLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

internal class BridgeInbox(
    private val application: Application,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<GraceHomeUiState>,
    /** 从后台回前台时执行的跨域补充动作（VM 传 refreshAgenda）。 */
    private val onReturnedToForeground: () -> Unit = {},
) {
    /**
     * 宿主桌面是否在前台（GraceHomeView.onHomeAttached / onHomePaused 同步）。
     *
     * 装机实锤症状：长时间不打开桌面后突然回桌面，通知预览会把这期间的历史整批
     * 逐条回放一遍。根因：模块进程在桌面后台期间每有一条通知变化就发一次广播
     * （指纹去重只挡内容相同的重复），宿主侧 onReceive 又逐条直写 uiState ——
     * 桌面进程被 MIUI 冻结/限流时这批广播在主线程排队，解冻（回桌面）后逐条
     * deliver，每条都触发一次重组/布局 → 视觉上就是"回放"。
     * 修复：后台只把最新一份滚动进 pending（不产生任何 state 变更），回前台一次性
     * 应用；前台则做 80ms 合并窗口，把同一批投递压成一次更新。
     * hook 5b 未命中的宿主版本上本标志恒 true，行为等同旧版（安全降级）。
     */
    private var hostForeground = true
    /**
     * 后台期间/合并窗口内到达的最新通知快照（滚动覆盖，只保留最后一份）。
     * D8（G-4）：类型升级为 [NotificationSnapshot] —— 通知行、图标字节、`meta.conn`
     * 是**同一原子快照**，pending/宽限期合并时必须一起应用（避免状态与图标错位）。
     */
    private var pendingNotifications: NotificationSnapshot? = null
    /** 最近一次「已接受（pending 或已应用）」快照的 meta.conn，用于同内容+同 conn 短路。 */
    private var lastNotificationConnected: Boolean? = null
    /** D8（G-4）：宿主侧图标 LRU（64 条 / 4MB，hash → ImageBitmap）。 */
    private val iconCache = NotificationIconCache()
    /** 正在 Dispatchers.Default 解码的图标 hash 集合（防重复解码；Default 线程会移除）。 */
    private val pendingIconDecodes: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 最近一次应用快照的 notification.key → iconHash（图标异步解码完成后据此重建 side-table）。 */
    @Volatile private var currentIconHashes: Map<String, String> = emptyMap()
    /** 同上，媒体快照（含 artChanged，应用时仍要按 revision 沿用旧封面）。 */
    private var pendingMedia: Pair<NowPlaying?, Boolean>? = null
    /**
     * G-1：任务快照（与通知/媒体同一套合并窗口/后台 pending/回桌面宽限期；
     * 宿主后台期间模块推送的任务变化不逐条重组，回前台/宽限收尾应用最后一份）。
     */
    private var pendingTasks: TasksState? = null
    /** G-1：完成中任务 id → 超时兜底 job（结果回执/超时/再次点击时替换）。 */
    private val taskCompleteTimeouts = mutableMapOf<Long, Job>()
    private var snapshotFlushScheduled = false
    /** 回前台宽限期截止时刻（uptimeMillis）：系统可能正在把冻结期间积压的广播逐条投递。 */
    private var graceUntilUptime = 0L
    private var graceFlushJob: Job? = null
    /** 上次向模块进程拉全量的时刻（uptimeMillis），防可见性抖动反复拉取。 */
    private var lastSnapshotPullUptime = 0L

    private companion object {
        /** 桥快照合并窗口：同批广播（回桌面后逐条 deliver / 通知风暴）压成一次更新。 */
        const val SNAPSHOT_COALESCE_MS = 80L
        /** 回桌面宽限期：冻结期积压的投递通常在这段时间内排空，期间只应用最后一份。 */
        const val SNAPSHOT_GRACE_MS = 700L
        /** 回前台拉全量的最小间隔（可见性抖动/连续 onResume 去重）。 */
        const val SNAPSHOT_PULL_MIN_INTERVAL_MS = 3_000L
        /**
         * G-1：完成任务等待模块回执的上限（模块进程被冻结/广播丢失时兜底解锁勾选框，
         * 避免恒灰；正常回执 [onTaskResult] 会提前取消）。
         */
        const val TASK_COMPLETE_TIMEOUT_MS = 8_000L
    }

    /**
     * 通知监听权限探测（契约 G1/G3/G4）。
     *
     * G1 修复（2026-12-07）：**禁止**在宿主进程调
     * `NotificationManager.isNotificationListenerAccessGranted(模块component)` ——
     * 该 API 有 `checkCallerIsSystemOrSameApp` 守卫，宿主（com.miui.home）查模块
     * component（com.homemode4miui）恒抛 SecurityException → false，导致
     * `hasMediaAccess` 永久为 false（授权引导 UI 误报"未授权"的根因）。
     * 改走唯一权威判定 `PermissionGate.notificationAccessReady()`：读
     * `Settings.Secure["enabled_notification_listeners"]` 全局键（NMS 授权变更时
     * 同步维护，任意进程可读），内部已带 5s TTL 缓存 + 正则精确段匹配 + try-catch
     * + `ModLog.e` 记录失败。
     *
     * G4 修复：原实现 `runCatching{}.getOrDefault(false)` 把"权限被守卫拒绝"与
     * "用户真没授权"混为一谈（静默 false）。现改为：权威判定返回 boolean 是判定
     * 结果而非兜底；若权威判定本身抛出（理论上不会，内部已 catch），只 ModLog 记录
     * 并**保留上一次状态**，绝不静默写 false。
     */
    fun refreshMediaAccess() {
        val granted = try {
            com.homemode4miui.PermissionGate.notificationAccessReady(application)
        } catch (t: Throwable) {
            ModLog.e("BridgeInbox refreshMediaAccess: authoritative gate threw, keeping previous state", t)
            null
        }
        // granted == null ⇒ 判定不可用，不写状态（G4：不静默 false）。
        if (granted == null) return
        uiState.update { current ->
            // D8（G4）：能力位同时写显式状态枚举 —— 无权限 → PermissionRequired；
            // 由无权限恢复为有权限 → Connecting（等待模块进程重绑后的 conn=true 快照，
            // 状态机不依赖宿主主动刷新；G6 恢复无需用户重新开关任何功能）。
            val nextStatus = when {
                !granted -> NotificationBridgeStatus.PermissionRequired
                current.notificationBridgeStatus == NotificationBridgeStatus.PermissionRequired ->
                    // 恢复授权后按「最近一次已接受快照的 meta.conn」续态：
                    // 尚无快照 → Connecting；旧快照 conn=true → Ready；conn=false → Stale（保持置灰）
                    when (lastNotificationConnected) {
                        true -> NotificationBridgeStatus.Ready
                        false -> NotificationBridgeStatus.Stale
                        null -> NotificationBridgeStatus.Connecting
                    }
                else -> current.notificationBridgeStatus
            }
            if (current.hasMediaAccess == granted && current.notificationBridgeStatus == nextStatus) current
            else current.copy(hasMediaAccess = granted, notificationBridgeStatus = nextStatus)
        }
    }

    // ---- 桥快照摄入（GraceBridgeReceiver 转发）----

    fun onMedia(media: NowPlaying?, artChanged: Boolean) {
        pendingMedia = media to artChanged
        if (!hostForeground) return          // 后台：只滚动 pending，零重组
        if (inResumeGrace()) return          // 回桌面宽限期：由宽限收尾统一应用最后一份
        scheduleSnapshotFlush()
    }

    /**
     * D8（G-4）通知快照摄入（`ACTION_NOTIFICATIONS`：`EXTRA_JSON` 信封 + `EXTRA_ICON_BLOB`）。
     *
     * 短路条件必须同时满足：通知行相等（key+rev+**iconHash**，F10）、`meta.conn` 相等、
     * 且本快照没有「当前引用但缓存缺失/未在解码」的图标字节 —— 否则仅图标补发或
     * 仅 conn 翻转（Stale ↔ Ready）的快照会被误判为无变化丢弃。
     */
    fun onNotifications(snapshot: NotificationSnapshot) {
        val target = pendingNotifications
        val targetNotifications = target?.notifications ?: uiState.value.notifications
        val targetConnected = target?.connected ?: lastNotificationConnected
        // 已落 Error 态时不得被「与当前相同的成功快照」短路 —— 否则解码失败后永远停在 Error。
        val errorRecovering = target == null &&
            uiState.value.notificationBridgeStatus == NotificationBridgeStatus.Error
        if (!errorRecovering &&
            sameNotifications(targetNotifications, snapshot.notifications) &&
            snapshot.connected == targetConnected &&
            !hasMissingIconBytes(snapshot)) return
        pendingNotifications = snapshot
        if (!hostForeground) return          // 后台：只滚动 pending，零重组
        if (inResumeGrace()) return          // 回桌面宽限期：同上
        scheduleSnapshotFlush()
    }

    /**
     * D8（G-4）通知快照解码失败（G4 / AP2 / AP3）：不得静默清行。
     * 置 `Error` + 保留上一份快照/图标 + ModLog.e；下一次成功快照自动恢复 Ready/Stale。
     */
    fun onNotificationError(error: Throwable? = null) {
        pendingNotifications = null // 丢弃未应用的旧 pending，保证 Error 态不被过期快照覆盖
        uiState.update { current ->
            // G4：真无权限（能力位 false）时保持 PermissionRequired，不把 Error 叠成「其它错误」
            val status = if (!current.hasMediaAccess) NotificationBridgeStatus.PermissionRequired
            else NotificationBridgeStatus.Error
            if (current.notificationBridgeStatus == status) current
            else current.copy(notificationBridgeStatus = status)
        }
        ModLog.e("BridgeInbox notification snapshot decode failed (status=Error, keeping last snapshot)", error)
    }

    // ---- G-1：Tasks.org 任务（模块 App 进程 TasksBridge 推快照/回执；命令上行同桥）----

    /**
     * 策略下发（宿主设置流 → 模块 TasksBridge）：`TASKS_SYNC_POLICY` + EXTRA_JSON
     * （enabled / selectedListIds / sortMode / undatedFirst）。模块据此决定是否观察 provider。
     */
    fun syncTasksPolicy(preferences: TasksPreferences) {
        runCatching { preferences.normalized().json().toString() }
            .onSuccess { json -> sendBridgeCommand(GraceBridge.Cmd.TASKS_SYNC_POLICY, json = json) }
            .onFailure { ModLog.e("BridgeInbox syncTasksPolicy encode failed", it) }
    }

    /** 手动/回前台刷新：模块按已保存策略重读 provider 并强制重发快照。 */
    fun refreshTasks() = sendBridgeCommand(GraceBridge.Cmd.TASKS_REFRESH)

    /**
     * 任务快照摄入（`ACTION_TASKS` 解码成功）。与通知/媒体共用 80ms 合并窗口 +
     * 后台 pending + 回桌面宽限期；同内容短路避免无意义重组。
     */
    fun onTasks(state: TasksState) {
        if (pendingTasks == null && state == uiState.value.tasks) return
        pendingTasks = state
        if (!hostForeground) return
        if (inResumeGrace()) return
        scheduleSnapshotFlush()
    }

    /**
     * G-1：整包解码失败（G4/G5）—— 不得清空旧任务/伪装成「没有任务」：
     * 保留上一份 tasks 列表，只把状态置 `Error`（TasksConnectionNotice 显示重试）。
     */
    fun onTasksError(error: Throwable? = null) {
        pendingTasks = null
        uiState.update { current ->
            if (current.tasks.status == TasksStatus.Error) current
            else current.copy(tasks = current.tasks.copy(status = TasksStatus.Error))
        }
        ModLog.e("BridgeInbox tasks snapshot decode failed (status=Error, keeping last snapshot)", error)
    }

    /**
     * 完成任务（勾选框）：上游 LauncherViewModel.completeTask 的跨进程版 ——
     * 宿主只做前置校验/置灰，**写 provider 必须在模块进程**（WRITE_TASKS），
     * 结果由 `ACTION_TASK_RESULT` 回执；超时兜底避免勾选框永久置灰。
     */
    fun completeTask(task: TaskItem) {
        val state = uiState.value
        if (!state.settings.calendar.tasksOrg.enabled) return
        if (task.id in state.completingTaskIds) return
        if (task.isReadOnly) {
            showTaskToast(R.string.tasks_read_only, Toast.LENGTH_LONG)
            return
        }
        uiState.update { it.copy(completingTaskIds = it.completingTaskIds + task.id) }
        taskCompleteTimeouts.remove(task.id)?.cancel()
        taskCompleteTimeouts[task.id] = scope.launch {
            delay(TASK_COMPLETE_TIMEOUT_MS)
            taskCompleteTimeouts.remove(task.id)
            uiState.update { it.copy(completingTaskIds = it.completingTaskIds - task.id) }
            ModLog.e("BridgeInbox task complete timeout id=${task.id}", null)
        }
        sendBridgeCommand(GraceBridge.Cmd.TASK_COMPLETE, task.id.toString())
    }

    /** 模块回执（`ACTION_TASK_RESULT`）：解锁勾选框 + 失败显式 Toast（G4/G5，不静默）。 */
    fun onTaskResult(id: Long, result: TaskCompletionResult) {
        taskCompleteTimeouts.remove(id)?.cancel()
        uiState.update { it.copy(completingTaskIds = it.completingTaskIds - id) }
        val message = when (result) {
            TaskCompletionResult.Success -> return
            TaskCompletionResult.PermissionRequired -> R.string.tasks_write_permission_required
            TaskCompletionResult.ReadOnly -> R.string.tasks_read_only
            TaskCompletionResult.NotFound -> R.string.tasks_task_unavailable
            TaskCompletionResult.Error -> R.string.tasks_complete_error
        }
        showTaskToast(message, Toast.LENGTH_LONG)
    }

    private fun showTaskToast(resId: Int, duration: Int) {
        runCatching { Toast.makeText(application, resId, duration).show() }
            .onFailure { ModLog.e("BridgeInbox task toast failed res=$resId", it) }
    }

    private fun applyTasks(next: TasksState) {
        uiState.update { current ->
            // 快照就绪后清掉已完成（从列表消失）任务的置灰位；周期任务同 id 由回执/超时清理
            val completing: Set<Long> = if (next.status == TasksStatus.Ready) {
                val ids = next.tasks.mapTo(HashSet<Long>()) { it.id }
                current.completingTaskIds.filterTo(HashSet<Long>()) { it in ids }
            } else current.completingTaskIds
            if (current.tasks == next && current.completingTaskIds == completing) current
            else current.copy(tasks = next, completingTaskIds = completing)
        }
    }

    /**
     * 通知快照语义相等（key + revision + **iconHash**）。
     *
     * F10 修复：只比 key+revision 时，「同 key 同 rev、仅图标字节/哈希变化（或后补）」
     * 的快照会被判为无变化丢弃（onNotifications 直接 return / applyPendingSnapshots
     * 不写 state），图标永远补不上来。`AppNotification.iconHash` 在宿主解码期由 wire
     * `ih` 填入，此处追加比较即可。
     */
    private fun sameNotifications(
        a: Map<String, List<AppNotification>>,
        b: Map<String, List<AppNotification>>,
    ): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for ((pkg, left) in a) {
            val right = b[pkg] ?: return false
            if (left.size != right.size) return false
            for (i in left.indices) {
                val l = left[i]
                val r = right[i]
                if (l.key != r.key || l.revision != r.revision || l.iconHash != r.iconHash) return false
            }
        }
        return true
    }

    /** 本快照是否带来「当前通知引用、但缓存里没有且未在解码」的图标字节（F10 补发场景）。 */
    private fun hasMissingIconBytes(snapshot: NotificationSnapshot): Boolean {
        if (snapshot.iconBytes.isEmpty()) return false
        return snapshot.notifications.values.asSequence().flatten().any { n ->
            val hash = n.iconHash ?: return@any false
            iconCache.get(hash) == null && hash !in pendingIconDecodes
        }
    }

    /** 是否处于"刚回桌面"的宽限期（见 SNAPSHOT_GRACE_MS 注释）。 */
    private fun inResumeGrace(): Boolean =
        graceUntilUptime > 0L && android.os.SystemClock.uptimeMillis() < graceUntilUptime

    /**
     * 快照合并落状态（前台路径）。
     *
     * 同一批广播（回桌面后主线程序列 deliver、或通知风暴）在 [SNAPSHOT_COALESCE_MS]
     * 窗口内只应用最后一份 —— 逐条应用会让通知预览把历史整串闪一遍。80ms 对通知
     * 预览的观感不可感知（远低于一次通知切换的人类可辨阈值），但足以把一整批投递
     * 压成一次 uiState 变更。
     */
    private fun scheduleSnapshotFlush() {
        if (snapshotFlushScheduled) return
        snapshotFlushScheduled = true
        scope.launch {
            delay(SNAPSHOT_COALESCE_MS)
            snapshotFlushScheduled = false
            applyPendingSnapshots()
        }
    }

    /** 立即应用 pending（回前台路径：不等待合并窗口，首帧就要最新内容）。 */
    private fun applyPendingSnapshots() {
        pendingNotifications?.let { next ->
            pendingNotifications = null
            applyNotifications(next)
        }
        pendingMedia?.let { (media, artChanged) ->
            pendingMedia = null
            applyMedia(media, artChanged)
        }
        // G-1：任务快照与通知/媒体同批应用（后台滚动的最后一份在此落 state）
        pendingTasks?.let { next ->
            pendingTasks = null
            applyTasks(next)
        }
    }

    /**
     * D8（G-4）通知快照原子应用：通知行 + 桥状态 + 图标 side-table 一次落 state。
     *
     * 状态写入规则（与 Route 的 `notificationPopupStatus` 推导对齐）：
     *   - `meta.conn == true`  → `Ready`
     *   - `meta.conn == false` → `Stale`（保留行；动作/回复区由 Route 置灰）
     *   - 解码失败（不经此处）→ [onNotificationError] 写 `Error`
     *   - 无权限 → [refreshMediaAccess] 写 `PermissionRequired`（Route 按能力位优先隐藏）
     *
     * 图标：`currentIconHashes` = 本快照 key → hash（裁剪过期 key）；位图只从 LRU 同步
     * 取已有项，缺的字节交给 [scheduleIconDecode] 在 Dispatchers.Default 解码后二次回填
     * （主线程绝不 PNG 解码）。缺失/解码失败的 key 不进 map → UI 回落 `AppIcon`（M6）。
     */
    private fun applyNotifications(next: NotificationSnapshot) {
        lastNotificationConnected = next.connected
        val connStatus = if (next.connected) NotificationBridgeStatus.Ready else NotificationBridgeStatus.Stale
        currentIconHashes = next.notifications.values.asSequence().flatten().mapNotNull { n ->
            n.iconHash?.takeIf { it.isNotBlank() }?.let { n.key to it }
        }.toMap()
        val icons = resolveIcons()
        uiState.update { current ->
            // G4：能力位 false（真无权限）时状态恒为 PermissionRequired（Route 也据此隐藏弹层）
            val status = if (!current.hasMediaAccess) NotificationBridgeStatus.PermissionRequired else connStatus
            val sameNotes = sameNotifications(current.notifications, next.notifications)
            if (sameNotes && current.notificationBridgeStatus == status &&
                current.notificationIcons == icons) current
            else current.copy(
                // 相等时沿用旧表引用（避免无意义重组）；不同才换新快照
                notifications = if (sameNotes) current.notifications else next.notifications,
                notificationBridgeStatus = status,
                notificationIcons = icons,
            )
        }
        scheduleIconDecode(next.iconBytes)
    }

    /** 按当前快照的 key→hash 映射从 LRU 组装 `notificationIcons`（未命中/未解码的 key 缺席）。 */
    private fun resolveIcons(): Map<String, androidx.compose.ui.graphics.ImageBitmap> {
        val hashes = currentIconHashes
        if (hashes.isEmpty()) return emptyMap()
        val out = HashMap<String, androidx.compose.ui.graphics.ImageBitmap>(hashes.size)
        for ((key, hash) in hashes) iconCache.get(hash)?.let { out[key] = it }
        return out
    }

    /**
     * 把本快照携带、缓存缺失且未在解码的图标字节放到 Dispatchers.Default 解码，
     * 完成后回填 `uiState.notificationIcons`（从 Default 线程经 StateFlow.update 写）。
     * 全链 runCatching：单片失败只丢该图标（回落 AppIcon），不崩（M7）。
     */
    private fun scheduleIconDecode(iconBytes: Map<String, ByteArray>) {
        if (iconBytes.isEmpty()) return
        val missing = HashMap<String, ByteArray>()
        for ((hash, bytes) in iconBytes) {
            if (iconCache.get(hash) == null && pendingIconDecodes.add(hash)) missing[hash] = bytes
        }
        if (missing.isEmpty()) return
        scope.launch(Dispatchers.Default) {
            runCatching {
                for ((hash, data) in missing) {
                    runCatching {
                        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                            ?: throw IllegalArgumentException("decodeByteArray returned null")
                        iconCache.put(hash, bitmap.asImageBitmap())
                    }.onFailure {
                        ModLog.e("BridgeInbox notification icon decode failed hash=$hash len=${data.size}", it)
                    }
                }
            }.onFailure { ModLog.e("BridgeInbox notification icon batch failed", it) }
            pendingIconDecodes.removeAll(missing.keys)
            runCatching {
                val icons = resolveIcons()
                uiState.update { current ->
                    if (current.notificationIcons == icons) current else current.copy(notificationIcons = icons)
                }
            }.onFailure { ModLog.e("BridgeInbox notification icon apply failed", it) }
        }
    }

    /** 媒体快照应用（原 onBridgeMedia 主体：封面未随包变化时沿用旧封面）。 */
    private fun applyMedia(media: NowPlaying?, artChanged: Boolean) {
        uiState.update { current ->
            // 封面未随包变化时沿用旧封面（artKey = sessionId+revision 的引擎侧去重约定）
            val merged = if (media != null && !artChanged && media.artwork == null) {
                val previous = current.homeMedia
                if (previous?.sessionId == media.sessionId && previous.revision == media.revision) {
                    media.copy(artwork = previous.artwork)
                } else media
            } else media
            current.copy(homeMedia = merged)
        }
    }

    /**
     * 宿主桌面退后台（GraceHomeView.onHomePaused → Launcher.onPause，perf3 同链）。
     * 之后到达的桥快照只进 pending：后台不产生重组，也避免冻结解冻后整批回放。
     */
    fun onHostPaused() {
        if (!hostForeground) return          // 幂等（visibility 与 onPause 双通道都会打进来）
        hostForeground = false
        ModLog.i("host paused: bridge snapshots now coalesced (no recompose)")
    }

    /**
     * 宿主桌面回前台（GraceHomeView.onHomeAttached 复用分支 / onVisibilityAggregated）。
     *
     * 处理顺序：
     * ① 立即应用后台期间已滚动到 pending 的最新一份（冻结前收到的最后状态）；
     * ② 开一个 [SNAPSHOT_GRACE_MS] 宽限期 —— 冻结期间积压的广播通常在解冻后紧接着
     *    逐条 deliver，宽限期内只滚动 pending 不落 state，收尾时一次性应用最后一份，
     *    视觉上直接停在最新通知，不再"整段回放"；
     * ③ 向模块进程拉一次全量（长时间后台可能被省电策略冻结甚至杀进程，期间的通知
     *    变化根本没送达，只靠 pending 会停在旧内容）。引擎侧 refreshSnapshots 清指纹
     *    重发，内容相同则被相等短路，无 UI 抖动。
     */
    fun onHostResumed() {
        val wasBackground = !hostForeground
        hostForeground = true
        applyPendingSnapshots()
        if (!wasBackground) return
        ModLog.i("host resumed: grace=${SNAPSHOT_GRACE_MS}ms (stale burst suppressed)")
        // 回桌面补读日程：后台期间日历可能被改（ContentObserver 之外的兜底 ——
        // 宿主进程被冻结时 observer 回调同样会排队/丢失）。静默刷新不闪。
        onReturnedToForeground()
        graceUntilUptime = android.os.SystemClock.uptimeMillis() + SNAPSHOT_GRACE_MS
        graceFlushJob?.cancel()
        graceFlushJob = scope.launch {
            delay(SNAPSHOT_GRACE_MS)
            graceUntilUptime = 0L
            applyPendingSnapshots()
            ModLog.i("host resume grace flush: apps=" +
                uiState.value.notifications.size + " entries=" +
                uiState.value.notifications.values.sumOf(List<*>::size))
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastSnapshotPullUptime >= SNAPSHOT_PULL_MIN_INTERVAL_MS) {
                lastSnapshotPullUptime = now
                requestSnapshot()
            }
        }
    }

    // ---- 命令上行（宿主 → 模块 App 进程；命令在持有 token 的进程内执行）----

    /** 向模块进程拉全量快照（挂载 / 回前台拉取）。 */
    fun requestSnapshot() {
        sendBridgeCommand(GraceBridge.Cmd.SNAPSHOT_REFRESH)
        // G-1：任务策略 + 刷新命令随每次拉快照幂等重发（模块进程经 GraceKeepAliveService
        // 懒启动，可能晚于宿主挂载/回前台的首轮命令；模块侧同策略短路、refresh 强制重发，
        // 重发无副作用且无需用户重开任务开关即可自愈）。
        runCatching { uiState.value.settings.calendar.tasksOrg }.getOrNull()?.let { syncTasksPolicy(it) }
        sendBridgeCommand(GraceBridge.Cmd.TASKS_REFRESH)
    }

    private fun sendBridgeCommand(
        cmd: String,
        arg1: String? = null,
        arg2: String? = null,
        json: String? = null,
    ) {
        runCatching {
            // 2026-11-15：命令附带能力令牌（GraceCommandReceiver 校验，见 BridgeToken）
            application.sendBroadcast(GraceBridge.command(application, cmd, arg1, arg2, json))
        }.onFailure { ModLog.e("BridgeInbox sendBridgeCommand($cmd) failed", it) }
    }

    /** B6.1：媒体控制（上一首/播放暂停/下一首/打开播放器）。 */
    fun controlMedia(sessionId: String, command: MediaCommand) {
        sendBridgeCommand(GraceBridge.Cmd.MEDIA_COMMAND, sessionId, GraceBridge.mediaCommandName(command))
    }

    /** B6.1：本地划走（原版 dismiss 语义：只影响本桌面显示，不取消系统通知）。 */
    fun dismissMedia(sessionId: String, revision: Long): Boolean {
        sendBridgeCommand(GraceBridge.Cmd.MEDIA_DISMISS, sessionId, revision.toString())
        // 原版立即本地消失由 store 状态驱动；跨进程简化为命令发出后 UI 等快照更新
        return true
    }

    /** B6.3：打开通知（contentIntent 由模块 App 进程以 BAL 选项发送）。 */
    fun openNotification(key: String, revision: Long): Boolean {
        sendBridgeCommand(GraceBridge.Cmd.NOTIFICATION_OPEN, key, revision.toString())
        return true
    }

    /** B6.3：清除通知（系统侧 cancel，原版"等 onNotificationRemoved"语义经快照回流）。 */
    fun dismissNotification(key: String, revision: Long): Boolean {
        sendBridgeCommand(GraceBridge.Cmd.NOTIFICATION_DISMISS, key, revision.toString())
        return true
    }

    /** VM shutdown 调用：取消宽限期收尾 job（VM 每次 attach 新建，dispose 即终态）。 */
    fun dispose() {
        graceFlushJob?.cancel()
        graceFlushJob = null
        pendingNotifications = null
        pendingMedia = null
        pendingTasks = null
        taskCompleteTimeouts.values.forEach { it.cancel() }
        taskCompleteTimeouts.clear()
        snapshotFlushScheduled = false
        // D8：释放图标 side-table（VM 每次 attach 新建，dispose 即终态；重挂载会拉全量快照重建）
        pendingIconDecodes.clear()
        currentIconHashes = emptyMap()
        lastNotificationConnected = null
        iconCache.clear()
    }
}
