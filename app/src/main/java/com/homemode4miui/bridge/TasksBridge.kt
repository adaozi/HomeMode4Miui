/*
 * G-1（2026-12-20）：Tasks.org 任务链路跨进程桥 —— 新建文件。
 *
 * 权限模型（契约 §1 G1/G2/G3/G7）：`org.tasks.permission.READ_TASKS / WRITE_TASKS` 是
 * Tasks.org 定义的权限，只有 **模块 App 进程**（com.homemode4miui，manifest 已声明
 * uses-permission，且 `<queries>` 含 org.tasks / provider org.tasks.api）持有；
 * 宿主进程 com.miui.home **不能**直读 provider。因此：
 *   - 读 / 观察 / 完成写入全部在模块进程（本文件 [TasksBridge]，复用 data/tasks/TasksRepository）；
 *   - 快照经 `GraceBridge.ACTION_TASKS` 显式包名广播回宿主，宿主只投影状态（G2/G4）；
 *   - 回执经 `GraceBridge.ACTION_TASK_RESULT` 回传（失败文案显式，不静默，G4/G5）；
 *   - 开关 / 选表策略由宿主（Room 设置唯一来源）经 `TASKS_SYNC_POLICY` 命令下发，
 *     模块侧持久化到自己的 SP（进程被杀重启后恢复；宿主不可读模块 DB/SP）。
 *
 * 状态机对齐上游 LauncherViewModel.updateTasksPolicy/requestTasksRead：
 *   - enabled=false → 清仓储快照 + 推 `TasksState(Disabled)`；
 *   - enabled=true  → 注册 provider ContentObserver（changes().debounce(250ms)）自动重读，
 *                     首次推 Loading（无 Ready 缓存时）再推真实结果；
 *   - 读失败/无权限 → TasksState(Error/PermissionRequired/NotInstalled/UpdateRequired) 原样下发；
 *   - 全链 runCatching + ModLog（M7：任何异常不外抛，宿主零崩溃）。
 */
package com.homemode4miui.bridge

import android.content.Context
import android.content.Intent
import com.galaxyrio.gracelauncher.data.tasks.TaskCompletionResult
import com.galaxyrio.gracelauncher.data.tasks.TaskItem
import com.galaxyrio.gracelauncher.data.tasks.TaskList
import com.galaxyrio.gracelauncher.data.tasks.TaskPriority
import com.galaxyrio.gracelauncher.data.tasks.TasksPreferences
import com.galaxyrio.gracelauncher.data.tasks.TasksRepository
import com.galaxyrio.gracelauncher.data.tasks.TasksState
import com.galaxyrio.gracelauncher.data.tasks.TasksStatus
import com.homemode4miui.util.ModLog
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * G-1：任务快照 wire（模块进程编码 → 宿主进程解码）。
 * ```
 * { "v": 1, "status": "Ready",
 *   "tasks": [ { "id":1, "title":"…", "notes":"…", "due":<epochMillis|null>, "dueAllDay":false,
 *                "start":<epochMillis|null>, "startAllDay":false, "priority":"None",
 *                "listId":1, "listName":"…", "listColor":<int|null>, "readOnly":false } ],
 *   "lists": [ { "id":1, "title":"…", "color":<int|null>, "accountId":1, "accountName":"…" } ] }
 * ```
 * 解码容错（G5）：单条坏数据跳过（ModLog.e），未知枚举回落默认，整包坏 JSON 返回
 * `Result.failure` 由宿主标 Error 并保留上一份快照（不得伪装成空列表）。
 */
object TasksWire {
    private const val WIRE_VERSION = 1

    /** 广播事务安全区（与通知 JSON 192KB 分账，远低于 binder 1MB）。 */
    private const val MAX_JSON_BYTES = 192 * 1024
    private const val MAX_TASKS = 300
    private const val MAX_LISTS = 200

    fun encodeTasks(state: TasksState): String {
        var truncated = 0
        var bytes = 0
        val tasks = JSONArray()
        for (task in state.tasks) {
            if (tasks.length() >= MAX_TASKS) {
                truncated++
                continue
            }
            val item = encodeTask(task)
            val size = item.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + size > MAX_JSON_BYTES) {
                truncated++
                continue
            }
            bytes += size
            tasks.put(item)
        }
        if (truncated > 0) {
            ModLog.i("TasksWire.encodeTasks: truncated=$truncated mirrored=${tasks.length()} total=${state.tasks.size}")
        }
        val lists = JSONArray()
        for (list in state.lists.take(MAX_LISTS)) lists.put(encodeList(list))
        return JSONObject()
            .put("v", WIRE_VERSION)
            .put("status", state.status.name)
            .put("tasks", tasks)
            .put("lists", lists)
            .toString()
    }

    private fun encodeTask(task: TaskItem): JSONObject = JSONObject()
        .put("id", task.id)
        .put("title", task.title)
        .put("notes", task.notes)
        .put("due", task.dueAt?.toEpochMilli() ?: JSONObject.NULL)
        .put("dueAllDay", task.dueAllDay)
        .put("start", task.startsAt?.toEpochMilli() ?: JSONObject.NULL)
        .put("startAllDay", task.startAllDay)
        .put("priority", task.priority.name)
        .put("listId", task.listId)
        .put("listName", task.listName)
        .put("listColor", task.listColor ?: JSONObject.NULL)
        .put("readOnly", task.isReadOnly)

    private fun encodeList(list: TaskList): JSONObject = JSONObject()
        .put("id", list.id)
        .put("title", list.title)
        .put("color", list.color ?: JSONObject.NULL)
        .put("accountId", list.accountId)
        .put("accountName", list.accountName)

    fun decodeTasks(json: String?): Result<TasksState> = runCatching {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty()) throw IllegalArgumentException("empty tasks payload")
        val root = JSONObject(raw)
        val statusName = root.optString("status")
        val parsedStatus = TasksStatus.entries.firstOrNull { it.name == statusName }
        if (parsedStatus == null) ModLog.e("TasksWire.decodeTasks: unknown status '$statusName'", null)
        val tasks = root.optJSONArray("tasks")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                runCatching { decodeTask(array.getJSONObject(index)) }
                    .onFailure { ModLog.e("TasksWire.decodeTasks bad task #$index", it) }
                    .getOrNull()
            }
        } ?: emptyList()
        val lists = root.optJSONArray("lists")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                runCatching { decodeList(array.getJSONObject(index)) }
                    .onFailure { ModLog.e("TasksWire.decodeTasks bad list #$index", it) }
                    .getOrNull()
            }
        } ?: emptyList()
        TasksState(
            status = parsedStatus ?: TasksStatus.Error,
            tasks = tasks.distinctBy { it.id },
            lists = lists.distinctBy { it.id },
        )
    }.onFailure {
        ModLog.e("TasksWire.decodeTasks failed: ${json?.take(160)}", it)
    }

    private fun decodeTask(o: JSONObject): TaskItem = TaskItem(
        id = o.getLong("id"),
        title = o.optString("title", ""),
        notes = o.optString("notes", ""),
        dueAt = o.optInstant("due"),
        dueAllDay = o.optBoolean("dueAllDay", false),
        startsAt = o.optInstant("start"),
        startAllDay = o.optBoolean("startAllDay", false),
        priority = TaskPriority.entries.firstOrNull { it.name.equals(o.optString("priority"), ignoreCase = true) }
            ?: TaskPriority.None,
        listId = o.optLong("listId", 0L),
        listName = o.optString("listName", ""),
        listColor = (o.opt("listColor") as? Number)?.toInt(),
        isReadOnly = o.optBoolean("readOnly", false),
    )

    private fun decodeList(o: JSONObject): TaskList = TaskList(
        id = o.getLong("id"),
        title = o.optString("title", ""),
        color = (o.opt("color") as? Number)?.toInt(),
        accountId = o.optLong("accountId", 0L),
        accountName = o.optString("accountName", ""),
    )

    private fun JSONObject.optInstant(key: String): Instant? {
        if (!has(key) || isNull(key)) return null
        return optLong(key).takeIf { it != 0L }?.let(Instant::ofEpochMilli)
    }

    // ---- 完成回执 ----

    fun encodeTaskResult(id: Long, result: TaskCompletionResult): String =
        JSONObject().put("id", id).put("result", result.name).toString()

    fun decodeTaskResult(json: String?): Pair<Long, TaskCompletionResult>? = runCatching {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty()) throw IllegalArgumentException("empty task result payload")
        val o = JSONObject(raw)
        val id = o.getLong("id")
        val result = TaskCompletionResult.entries.firstOrNull { it.name == o.optString("result") }
            ?: TaskCompletionResult.Error
        id to result
    }.onFailure {
        ModLog.e("TasksWire.decodeTaskResult failed: ${json?.take(120)}", it)
    }.getOrNull()
}

/**
 * G-1：模块 App 进程 Tasks.org 任务桥（单例，仅模块进程持有权限）。
 *
 * 启动：`GraceBridgeEngine.start()`（NLS 绑定 / 命令到达懒启动）与
 * `GraceCommandReceiver` 的 TASKS_* 命令分支都会调 [start]；恢复 SP 中上次策略。
 * 运行在模块进程主线程协程作用域（provider 读写由 [TasksRepository] 切 IO）。
 */
object TasksBridge {
    private const val PREFS_NAME = "grace_tasks_bridge"
    private const val KEY_POLICY = "policy"
    private const val CHANGE_DEBOUNCE_MS = 250L

    private val lock = Any()

    @Volatile private var started = false
    @Volatile private var context: Context? = null
    @Volatile private var policy: TasksPreferences? = null
    private var scope: CoroutineScope? = null
    private var repository: TasksRepository? = null
    private var observeJob: Job? = null
    private var readJob: Job? = null
    private var readPending = false
    private var lastPublished: TasksState? = null

    /** 懒启动（幂等）。由 GraceBridgeEngine.start / GraceCommandReceiver 调用。 */
    fun start(appContext: Context) {
        if (started) return
        val app = appContext.applicationContext
        var restored: TasksPreferences? = null
        synchronized(lock) {
            if (started) return
            context = app
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            repository = runCatching { TasksRepository(app) }
                .onFailure { ModLog.e("TasksBridge TasksRepository init failed", it) }
                .getOrNull()
            restored = readStoredPolicy(app)
            started = true
            ModLog.i("TasksBridge started (module process, savedPolicy=${restored?.enabled})")
        }
        // 恢复上次宿主下发的策略（进程被省电杀掉重启后无需等宿主重新下发即可继续跟随）
        restored?.takeIf { it.enabled }?.let { applyPolicy(it) }
    }

    /**
     * 宿主设置流 → 模块：`TASKS_SYNC_POLICY`（EXTRA_JSON = TasksPreferences.json()）。
     * 先持久化（模块自己的 SP），再应用；解码失败只记日志并保持原策略（G4/G5）。
     */
    fun syncPolicy(appContext: Context, json: String?) {
        start(appContext)
        val prefs = runCatching {
            val raw = json?.trim().orEmpty()
            if (raw.isEmpty()) throw IllegalArgumentException("empty tasks policy payload")
            TasksPreferences.decode(JSONObject(raw))
        }.onFailure { ModLog.e("TasksBridge syncPolicy decode failed", it) }.getOrNull() ?: return
        storePolicy(appContext.applicationContext, prefs)
        applyPolicy(prefs)
    }

    /**
     * 显式刷新（宿主挂载/回前台/设置页刷新/手动重试）：重挂 ContentObserver（无权限时
     * 首挂不会注册，授权后需重挂）并按当前策略重读、强制重发快照（宿主重启后可恢复）。
     */
    fun refresh() {
        val current = policy ?: return
        if (!current.enabled || !started) return
        restartObservation()
        requestRead(force = true)
    }

    /** 完成任务（`TASK_COMPLETE`，arg1 = id）：WRITE_TASKS 仅模块进程持有。 */
    fun completeTask(id: Long) {
        val s = scope ?: return
        s.launch {
            val result = runCatching { repository?.completeTask(id) ?: TaskCompletionResult.Error }
                .onFailure { ModLog.e("TasksBridge completeTask($id) failed", it) }
                .getOrDefault(TaskCompletionResult.Error)
            ModLog.i("TasksBridge completeTask(id=$id) -> $result")
            send(GraceBridge.ACTION_TASK_RESULT, TasksWire.encodeTaskResult(id, result))
            if (result == TaskCompletionResult.Success || result == TaskCompletionResult.NotFound) {
                // 上游语义：完成后立刻重读（周期任务可能保留同一 id 并推进到下一日期）
                requestRead(force = true)
            }
        }
    }

    // ---- 策略应用（上游 LauncherViewModel.updateTasksPolicy 同构）----

    private fun applyPolicy(raw: TasksPreferences) {
        val prefs = raw.normalized()
        if (prefs == policy) return
        policy = prefs
        observeJob?.cancel(); observeJob = null
        readJob?.cancel(); readJob = null
        readPending = false
        if (!prefs.enabled) {
            runCatching { repository?.clearSnapshot() }
                .onFailure { ModLog.e("TasksBridge clearSnapshot failed", it) }
            publish(TasksState(TasksStatus.Disabled), force = true)
            return
        }
        if (lastPublished?.status != TasksStatus.Ready) {
            publish(TasksState(TasksStatus.Loading), force = true)
        }
        restartObservation()
        requestRead(force = true)
    }

    @OptIn(FlowPreview::class)
    private fun restartObservation() {
        val s = scope ?: return
        val repo = repository ?: return
        observeJob?.cancel()
        observeJob = s.launch {
            try {
                // provider 一次编辑会通知多个端点：250ms 尾合并成一次读取（上游同款）
                repo.changes().debounce(CHANGE_DEBOUNCE_MS).collect { requestRead(force = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ModLog.e("TasksBridge observe changes failed", error)
            }
        }
    }

    private fun requestRead(force: Boolean) {
        val current = policy ?: return
        if (!current.enabled) return
        val s = scope ?: return
        if (readJob?.isActive == true) {
            readPending = true
            return
        }
        val load = s.launch(start = CoroutineStart.LAZY) {
            var forceFirst = force
            try {
                do {
                    readPending = false
                    val active = policy ?: break
                    if (!active.enabled) break
                    if (lastPublished?.status != TasksStatus.Ready) {
                        publish(TasksState(TasksStatus.Loading), force = false)
                    }
                    val snapshot = runCatching { repository?.refresh(active.selectedListIds) }
                        .onFailure { ModLog.e("TasksBridge refresh failed", it) }
                        .getOrNull()
                    if (snapshot == null) {
                        // 仓储代际被清（策略切换/禁用）→ 由 applyPolicy 接管，不再发旧数据
                        break
                    }
                    publish(snapshot.state, force = forceFirst)
                    forceFirst = false
                } while (readPending)
            } finally {
                // 旧读取被 applyPolicy 取消时，其 finally 异步执行不得清掉新读取的引用
                if (readJob === kotlin.coroutines.coroutineContext[Job]) readJob = null
            }
        }
        readJob = load
        load.start()
    }

    // ---- 下发 ----

    private fun publish(state: TasksState, force: Boolean) {
        if (!force && state == lastPublished) return
        val json = runCatching { TasksWire.encodeTasks(state) }
            .onFailure { ModLog.e("TasksBridge encode tasks failed", it) }
            .getOrNull() ?: return
        lastPublished = state
        send(GraceBridge.ACTION_TASKS, json)
    }

    private fun send(action: String, json: String) {
        val app = context ?: return
        runCatching {
            val intent = Intent(action)
                .setPackage(GraceBridge.PACKAGE_HOST)
                .putExtra(GraceBridge.EXTRA_JSON, json)
            app.sendBroadcast(intent)
            ModLog.i("TasksBridge send $action len=${json.length}")
        }.onFailure { ModLog.e("TasksBridge send $action failed", it) }
    }

    // ---- 策略持久化（模块 App 进程自己的 SP；宿主不读）----

    private fun storePolicy(app: Context, prefs: TasksPreferences) {
        runCatching {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_POLICY, prefs.normalized().json().toString())
                .apply()
        }.onFailure { ModLog.e("TasksBridge storePolicy failed", it) }
    }

    private fun readStoredPolicy(app: Context): TasksPreferences? = runCatching {
        val raw = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_POLICY, null)
            ?: return@runCatching null
        TasksPreferences.decode(JSONObject(raw))
    }.onFailure { ModLog.e("TasksBridge readStoredPolicy failed", it) }.getOrNull()
}
