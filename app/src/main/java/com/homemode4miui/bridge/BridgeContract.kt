/*
 * P6（B6.1/B6.3/B6.2）跨进程桥契约 —— 新建文件（非搬运）。
 *
 * 背景：PORTING_GraceLauncher.md B6.1 规定媒体/通知的 NotificationListenerService
 * 跑在【模块 App 进程】（系统按 manifest 绑定，只能落在 com.homemode4miui 进程），
 * 而 GraceLauncher UI 运行在【宿主进程 com.miui.home】。两进程数据目录不互通
 * （原版是同进程单例 appNotifications/mediaNotifications 直接 collect）。
 *
 * 通道选型（广播桥，前作 SP 桥同思路的轻量进化版）：
 *   - 快照下发：模块 App 进程 → 宿主进程。显式包名广播（setPackage("com.miui.home")），
 *     宿主 GraceHomeView 挂载期动态注册 receiver 接收。JSON 字符串 extra +
 *     媒体封面独立 PNG bytes extra（binder 1MB 缓冲限制，封面限 512px JPEG/PNG ≈ 100KB）。
 *   - 命令上行：宿主进程 → 模块 App 进程。显式包名广播，模块 manifest receiver
 *     接收（exported=true，onReceive 内校验发送方 uid 必须是 com.miui.home）。
 *   - 时效性：通知监听服务被系统绑定的期间模块 App 进程常活，广播路径可靠；
 *     广播被 MIUI 拦截/服务被杀 = 快照过期 = 宿主侧组件自然空缺（隐藏），不阻塞主链路。
 *
 * 隐私红线（对齐原版 AppNotificationStore 注释）：通知正文/媒体元数据仅进程内存
 * 与本桥 JSON 快照，从不持久化落盘、从不上传。
 */
package com.homemode4miui.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.data.weather.WeatherCurrent
import com.galaxyrio.gracelauncher.data.weather.WeatherDay
import com.galaxyrio.gracelauncher.data.weather.WeatherHour
import com.galaxyrio.gracelauncher.data.weather.WeatherLocation
import com.galaxyrio.gracelauncher.data.weather.WeatherSnapshot
import com.galaxyrio.gracelauncher.data.weather.WeatherState
import com.galaxyrio.gracelauncher.data.weather.WeatherStatus
import com.galaxyrio.gracelauncher.data.weather.WeatherTemperature
import com.galaxyrio.gracelauncher.data.media.MediaCommand
import com.galaxyrio.gracelauncher.data.media.NowPlaying
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * D8（G-4）通知快照全量 wire（模块 App 进程 → 宿主进程）：
 * ```
 * { "meta": { "conn": true, "at": 98123456, "ver": 2 },
 *   "apps": [ { "pkg": "...", "items": [ { ..., "ih": "a3f91c02" } ] } ],
 *   "icons": [ { "h": "a3f91c02", "o": 0, "n": 3120 } ] }
 * ```
 * `iconBlob` 为 `EXTRA_ICON_BLOB` extra（可为 null）；`json` 即引擎去重指纹
 * （含 `ih`/`icons` → 仅图标变化也会击穿指纹重发）。
 */
class EncodedNotifications(val json: String, val iconBlob: ByteArray?)

/**
 * D8（G-4）宿主解码结果。
 * - [notifications]：pkg → 最新在前的通知（`AppNotification.iconHash` 来自 `ih`）
 * - [iconBytes]：hash → PNG/JPEG 原始字节（**未解码**，宿主在 Dispatchers.Default 解码）
 * - [connected]：模块进程 NLS 绑定态（`meta.conn`）；false → 宿主置 `Stale`（G4/G5）
 */
class NotificationSnapshot(
    val notifications: Map<String, List<AppNotification>>,
    val iconBytes: Map<String, ByteArray> = emptyMap(),
    val connected: Boolean = true,
    val wiredAt: Long = 0L,
    val wireVersion: Int = 2,
)

object GraceBridge {

    /** notif6：Java 互操作（HomeController.attach 每次挂载拉取快照）。 */
    @JvmStatic
    fun snapshotRefreshIntent(context: android.content.Context): android.content.Intent =
        command(context, Cmd.SNAPSHOT_REFRESH)

    // ---- 快照下发（模块 App 进程 → 宿主进程）----
    const val ACTION_MEDIA = "com.homemode4miui.ACTION_GRACE_MEDIA"
    const val ACTION_NOTIFICATIONS = "com.homemode4miui.ACTION_GRACE_NOTIFICATIONS"
    /**
     * G-1（2026-12-20）：Tasks.org 任务快照（模块 App 进程 TasksBridge → 宿主进程）。
     * JSON = `TasksWire.encodeTasks`；宿主解码失败保留上一份快照并置 Error（G4/G5）。
     */
    const val ACTION_TASKS = "com.homemode4miui.ACTION_GRACE_TASKS"
    /** G-1：任务完成回执（模块 App 进程 → 宿主；`{"id":..,"result":"Success|..."}`）。 */
    const val ACTION_TASK_RESULT = "com.homemode4miui.ACTION_GRACE_TASK_RESULT"
    // ACTION_WEATHER 废止：天气读取上移宿主进程（GraceWeatherHostEngine），不走广播

    // ---- 命令上行（宿主进程 → 模块 App 进程）----
    const val ACTION_COMMAND = "com.homemode4miui.ACTION_GRACE_COMMAND"

    const val PACKAGE_HOST = "com.miui.home"
    const val PACKAGE_MODULE = "com.homemode4miui"

    const val EXTRA_JSON = "json"
    const val EXTRA_ART = "art"
    /** D8（G-4）：通知大图标字节 blob（所有图标首尾拼接，索引在工作 JSON 的 icons[] 内）。 */
    const val EXTRA_ICON_BLOB = "icons"

    // 命令字段
    const val EXTRA_CMD = "cmd"
    const val EXTRA_ARG1 = "arg1"
    const val EXTRA_ARG2 = "arg2"
    /** 能力令牌（见 BridgeToken）：跨进程命令鉴权，第三方应用无法获取。 */
    const val EXTRA_TOKEN = "bridge_token"

    /** 通知快照限幅（hotfix1）：每 app 条数 / 总字节（广播 binder 事务安全区）。 */
    private const val NOTIFICATIONS_PER_APP_LIMIT = 3
    private const val NOTIFICATIONS_TOTAL_BYTES_LIMIT = 192 * 1024

    /**
     * D8（G-4）通知图标通道限幅（与 JSON 192KB **分账**，总额 320KB << binder 1MB 安全区）：
     * 单快照最多 8 个图标（按 postedAt 新→旧优先）、单图标 ≤24KB、blob 总 ≤128KB。
     * 超限的图标只丢字节（item 仍带 `ih` hash，宿主回落 AppIcon = M6/上游 icon==null 分支）。
     */
    private const val ICON_MAX_ICONS = 8
    private const val ICON_MAX_BYTES_PER_ICON = 24 * 1024
    private const val ICON_MAX_BYTES_PER_SNAPSHOT = 128 * 1024
    private const val ICON_MAX_DECODE_ATTEMPTS = 16
    private const val ICON_SIZE_PX = 96
    private const val NOTIFICATIONS_WIRE_VERSION = 2

    /** 命令字面量（对齐 MediaSessionRepository.command / dismiss / AppNotificationStore）。 */
    object Cmd {
        const val MEDIA_COMMAND = "media_command"      // arg1=sessionId, arg2=command.name
        const val MEDIA_DISMISS = "media_dismiss"      // arg1=sessionId, arg2=revision
        const val NOTIFICATION_OPEN = "notification_open"   // arg1=key, arg2=revision
        const val NOTIFICATION_DISMISS = "notification_dismiss" // arg1=key, arg2=revision
        // WEATHER_REFRESH 废止：天气读取上移宿主，设置页刷新走 SETTINGS_COMMAND 通道
        // notif1：宿主挂载拉取快照（无参数）。引擎指纹去重是持久单例 —— 宿主桌面重启后
        // （装新 APK / 桌面进程被杀），重启前发出的通知/媒体快照不会重发，必须显式拉取。
        const val SNAPSHOT_REFRESH = "snapshot_refresh"
        // G-1（2026-12-20）：Tasks.org 命令面（全部在模块 App 进程执行 —— READ/WRITE_TASKS
        // 由模块 manifest 声明并由模块进程持有，宿主进程不可直读 provider）。
        /** EXTRA_JSON = TasksPreferences.json()（enabled / selectedListIds / sortMode / undatedFirst）。 */
        const val TASKS_SYNC_POLICY = "tasks_sync_policy"
        /** 无参数：模块按已保存策略重读 provider 并强制重发快照（补发/回前台/手动刷新）。 */
        const val TASKS_REFRESH = "tasks_refresh"
        /** arg1 = task id；模块以 WRITE_TASKS 调 provider completion，再回 ACTION_TASK_RESULT + 新快照。 */
        const val TASK_COMPLETE = "task_complete"
        // SYSTEM_ACTION 废止（hotfix）：全仓零发送方 —— Route 直接进程内调
        // GraceSystemActions（原生 → root → 无障碍三层链在宿主进程本地完成），
        // 跨进程委派路径连同 receiver 分支一并删除（导出 receiver 崩溃面收敛）。
    }

    // ================= 媒体快照 =================

    /**
     * B2（P8 媒体批次收口）：全量 wire —— 旧 10 字段之外补齐 v1.2.4 `NowPlaying`
     * 的进度/能力/专辑/封面取色字段。缺这些字段时宿主解码出的 NowPlaying 全取默认：
     * durationMs=0 → 进度条恒空；canSeek/canShuffle=false → 拖动与随机按钮不可用；
     * artworkSeedColor=null → 封面取色走 fallback。
     *
     * 向后兼容（G5）：新增键全部走 `opt*` + 默认值解码，旧 wire（10 字段）仍能解析。
     */
    fun encodeMedia(np: NowPlaying, art: ByteArray?): JSONObject = JSONObject()
        .put("id", np.sessionId)
        .put("player", np.playerName)
        .put("title", np.title ?: JSONObject.NULL)
        .put("artist", np.artist ?: JSONObject.NULL)
        .put("playing", np.playing)
        .put("canT", np.canToggle)
        .put("canP", np.canPrevious)
        .put("canN", np.canNext)
        .put("rev", np.revision)
        // ---- B2 新增（P8 v1.2.4 NowPlaying 完整字段集）----
        .put("album", np.album ?: JSONObject.NULL)
        .put("dur", np.durationMs)
        .put("pos", np.positionMs)
        .put("posAt", np.positionUpdatedAtMs)
        .put("speed", np.playbackSpeed.toDouble())
        .put("canS", np.canSeek)
        .put("canSh", np.canShuffle)
        .put("shuf", np.shuffleEnabled)
        .put("seed", np.artworkSeedColor ?: JSONObject.NULL)

    /** art == null 表示封面未变化（宿主沿用上次缓存）。 */
    fun decodeMedia(json: String?, art: ByteArray?): NowPlaying? = runCatching {
        val v = JSONObject(json ?: return null)
        val artwork = art?.let { bytes ->
            runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
        NowPlaying(
            sessionId = v.getString("id"),
            playerName = v.getString("player"),
            title = v.opt("title") as? String,
            artist = v.opt("artist") as? String,
            artwork = artwork,
            playing = v.getBoolean("playing"),
            canToggle = v.getBoolean("canT"),
            canPrevious = v.getBoolean("canP"),
            canNext = v.getBoolean("canN"),
            revision = v.getLong("rev"),
            // ---- B2 新增：opt* + 默认值，旧 wire 缺键即回落 NowPlaying 默认 ----
            album = v.opt("album") as? String,
            durationMs = v.optLong("dur", 0L).coerceAtLeast(0L),
            positionMs = v.optLong("pos", 0L).coerceAtLeast(0L),
            positionUpdatedAtMs = v.optLong("posAt", 0L),
            playbackSpeed = (v.opt("speed") as? Number)?.toFloat() ?: 0f,
            canSeek = v.optBoolean("canS", false),
            canShuffle = v.optBoolean("canSh", false),
            shuffleEnabled = v.optBoolean("shuf", false),
            artworkSeedColor = (v.opt("seed") as? Number)?.toInt(),
        )
    }.onFailure {
        // G4：解码失败不得静默吞掉 —— 记录后由调用方按 null 降级（宿主零崩溃，M7）
        com.homemode4miui.util.ModLog.e("GraceBridge.decodeMedia failed: ${json?.take(120)}", it)
    }.getOrNull()

    fun encodeArtwork(bitmap: Bitmap?): ByteArray? = runCatching {
        bitmap ?: return null
        val out = ByteArrayOutputStream()
        // JPEG：封面无透明需求，体积 ≈ PNG 的 1/5，稳居广播 extra 安全区。
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        out.toByteArray()
    }.getOrNull()

    // ================= 通知快照 =================

    /**
     * D8（G-4）：通知快照全量 wire（`{meta, apps, icons}` + 独立 [EXTRA_ICON_BLOB]）。
     *
     * - hotfix1 限幅保留：每 app 最多 3 条、JSON 总字节 ≤192KB（超限即终止外层）。
     * - 图标通道（D8-1）：item 内 `ih` = 图标 hash（8 位十六进制）；顶层 `icons[]` 为
     *   blob 偏移索引；字节走 [EXTRA_ICON_BLOB]。按 postedAt 新→旧优先，最多 8 个、
     *   单图标 ≤24KB、blob ≤128KB。**超限只丢字节、保留 `ih`** —— 宿主侧同 key/rev
     *   的「字节后补」快照必须靠 `iconHash` 比较才能击穿去重（F10）。
     * - `meta.conn` = 模块进程 NLS 绑定态（G4/G5：false → 宿主 Stale，保留行+置灰）；
     *   `meta.at` = 模块 elapsedRealtime；`meta.ver` = wire 版本。
     * - 图标 hash 仅在本进程按**像素**计算（`Icon` 对象身份 hash 每次重建即变，不可用）：
     *   96×96 解码位图 → PNG（有透明）/ JPEG q85（不透明）→ 8×8 降采样像素 + 字节长度
     *   算 32 位 FNV-1a → 8 位十六进制。
     */
    fun encodeNotifications(
        map: Map<String, List<AppNotification>>,
        context: Context? = null,
        connected: Boolean = true,
    ): EncodedNotifications {
        val apps = JSONArray()
        val placed = ArrayList<Pair<JSONObject, AppNotification>>()
        var totalBytes = 0
        // hotfix：超限后直接终止外层 —— 旧实现 return@forEach 只跳过当前条目，
        // 同 app 剩余条目与后续 app 仍逐条构造/序列化/计字节，白做 CPU
        outer@ for ((pkg, list) in map) {
            val items = JSONArray()
            for (n in list.take(NOTIFICATIONS_PER_APP_LIMIT)) {
                val item = JSONObject()
                    .put("key", n.key)
                    .put("title", n.title)
                    .put("text", n.text)
                    .put("at", n.postedAt)
                    .put("rev", n.revision)
                    .put("canDismiss", n.canDismiss)
                    .put("canOpen", n.canOpen)
                val itemBytes = item.toString().toByteArray(Charsets.UTF_8).size + pkg.length + 16
                if (totalBytes + itemBytes > NOTIFICATIONS_TOTAL_BYTES_LIMIT) break@outer
                totalBytes += itemBytes
                items.put(item)
                placed.add(item to n)
            }
            if (items.length() > 0) apps.put(JSONObject().put("pkg", pkg).put("items", items))
        }

        val icons = JSONArray()
        var blob: ByteArray? = null
        if (context != null) {
            val blobOut = ByteArrayOutputStream()
            val index = LinkedHashMap<String, Pair<Int, Int>>() // hash → (offset, length)
            var attempts = 0
            for ((item, n) in placed.sortedByDescending { it.second.postedAt }) {
                if (index.size >= ICON_MAX_ICONS || attempts >= ICON_MAX_DECODE_ATTEMPTS) break
                if (n.icon == null) continue
                attempts++
                val encoded = encodeNotificationIcon(context, n) ?: continue
                item.put("ih", encoded.first)
                if (index.containsKey(encoded.first)) continue // 同 hash 共用一份 blob 字节
                val bytes = encoded.second ?: continue        // 超 24KB：只带 hash，回落 AppIcon
                if (blobOut.size() + bytes.size > ICON_MAX_BYTES_PER_SNAPSHOT) continue
                index[encoded.first] = blobOut.size() to bytes.size
                blobOut.write(bytes)
            }
            for ((hash, offLen) in index) {
                icons.put(JSONObject().put("h", hash).put("o", offLen.first).put("n", offLen.second))
            }
            if (index.isNotEmpty()) blob = blobOut.toByteArray()
        }

        val root = JSONObject()
            .put("meta", JSONObject()
                .put("conn", connected)
                .put("at", SystemClock.elapsedRealtime())
                .put("ver", NOTIFICATIONS_WIRE_VERSION))
            .put("apps", apps)
        if (icons.length() > 0) root.put("icons", icons)
        return EncodedNotifications(root.toString(), blob)
    }

    /**
     * D8（G-4）通知快照解码（宿主进程）。
     *
     * **G4/AP2/AP3**：返回 `Result`，失败由调用方落 `NotificationBridgeStatus.Error`
     * 并保留上一份快照 —— 禁止 `getOrDefault(emptyMap())` 把解码失败伪装成「真没通知」。
     * 兼容旧 wire（顶层 JSONArray）与新版对象信封（`meta` 缺失时 `conn=true` 保守不置灰）；
     * 图标字节只做边界校验与切片，**不在主线程解码位图**（调用方放 Dispatchers.Default）。
     */
    fun decodeNotifications(json: String?, iconBlob: ByteArray? = null): Result<NotificationSnapshot> = runCatching {
        val raw = json?.trimStart().orEmpty()
        if (raw.isEmpty()) throw IllegalArgumentException("empty notifications payload")
        if (raw.startsWith("[")) {
            // 旧 wire（v1）：JSONArray [{pkg, items:[...]}]，无 meta 无图标；conn 缺省 true
            return@runCatching NotificationSnapshot(notifications = decodeNotificationApps(JSONArray(raw)))
        }
        val root = JSONObject(raw)
        val meta = root.optJSONObject("meta")
        val apps = root.optJSONArray("apps") ?: throw IllegalArgumentException("missing apps array")
        val notifications = decodeNotificationApps(apps)
        val iconBytes = LinkedHashMap<String, ByteArray>()
        val icons = root.optJSONArray("icons")
        if (icons != null && iconBlob != null) {
            for (i in 0 until icons.length()) {
                runCatching {
                    val entry = icons.getJSONObject(i)
                    val hash = entry.getString("h")
                    val offset = entry.getInt("o")
                    val length = entry.getInt("n")
                    if (hash.isNotEmpty() && offset >= 0 && length > 0 &&
                        length <= ICON_MAX_BYTES_PER_ICON && offset + length <= iconBlob.size) {
                        iconBytes[hash] = iconBlob.copyOfRange(offset, offset + length)
                    }
                }.onFailure { com.homemode4miui.util.ModLog.e("GraceBridge.decodeNotifications bad icon entry #$i", it) }
            }
        }
        NotificationSnapshot(
            notifications = notifications,
            iconBytes = iconBytes,
            connected = meta?.optBoolean("conn", true) ?: true,
            wiredAt = meta?.optLong("at", 0L) ?: 0L,
            wireVersion = meta?.optInt("ver", NOTIFICATIONS_WIRE_VERSION) ?: NOTIFICATIONS_WIRE_VERSION,
        )
    }.onFailure {
        com.homemode4miui.util.ModLog.e(
            "GraceBridge.decodeNotifications failed: ${json?.take(160)}", it)
    }

    private fun decodeNotificationApps(array: JSONArray): Map<String, List<AppNotification>> = buildMap {
        for (i in 0 until array.length()) {
            val pkgObj = array.getJSONObject(i)
            val pkg = pkgObj.getString("pkg")
            val items = pkgObj.getJSONArray("items")
            this[pkg] = (0 until items.length()).mapNotNull { j ->
                runCatching {
                    val n = items.getJSONObject(j)
                    AppNotification(
                        key = n.getString("key"),
                        packageName = pkg,
                        title = n.getString("title"),
                        text = n.getString("text"),
                        postedAt = n.getLong("at"),
                        revision = n.getLong("rev"),
                        canDismiss = n.getBoolean("canDismiss"),
                        canOpen = n.getBoolean("canOpen"),
                        iconHash = n.optString("ih").takeIf { it.isNotBlank() },
                    )
                }.getOrNull()
            }
        }
    }

    // ---- D8：模块侧图标编码（解码 → 96×96 位图 → hash + 压缩字节，带 LRU 编码缓存）----

    private val iconCacheLock = Any()
    /** key = notifKey|revision|Icon 对象身份 → (hash, bytes?)。避免每次 publish 重复解码/压缩。 */
    private val iconEncodeCache = object : LinkedHashMap<String, Pair<String, ByteArray?>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, ByteArray?>>?): Boolean =
            size > 128
    }

    /** @return (hash, bytes?)。bytes == null 表示超 24KB 上限（仍带 hash，宿主回落 AppIcon）。 */
    private fun encodeNotificationIcon(context: Context, n: AppNotification): Pair<String, ByteArray?>? {
        val icon = n.icon ?: return null
        val cacheKey = "${n.key}|${n.revision}|${System.identityHashCode(icon)}"
        synchronized(iconCacheLock) { iconEncodeCache[cacheKey]?.let { return it } }
        val result = runCatching {
            val drawable = icon.loadDrawable(context) ?: return@runCatching null
            val raw = drawable.toBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
            val bitmap = if (raw.width == ICON_SIZE_PX && raw.height == ICON_SIZE_PX) raw else {
                val scaled = Bitmap.createScaledBitmap(raw, ICON_SIZE_PX, ICON_SIZE_PX, true)
                if (scaled !== raw) raw.recycle()
                scaled
            }
            try {
                // 有 alpha → PNG（保圆形裁切/透明底）；不透明 → JPEG q85（体积 ≈ PNG 的 1/5）
                val transparent = hasTransparency(bitmap)
                val out = ByteArrayOutputStream()
                bitmap.compress(
                    if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                    if (transparent) 100 else 85,
                    out,
                )
                val bytes = out.toByteArray()
                val hash = notificationIconHash(bitmap, bytes.size)
                hash to bytes.takeIf { it.size <= ICON_MAX_BYTES_PER_ICON }
            } finally {
                bitmap.recycle()
            }
        }.onFailure {
            com.homemode4miui.util.ModLog.e(
                "GraceBridge.encodeNotifications icon decode failed key=${n.key}", it)
        }.getOrNull() ?: return null
        synchronized(iconCacheLock) { iconEncodeCache[cacheKey] = result }
        return result
    }

    /** 8×8 降采样像素 + 字节长度 → 32 位 FNV-1a → 8 位十六进制（D8 Q2.3）。 */
    private fun notificationIconHash(bitmap: Bitmap, encodedLength: Int): String {
        val sampled = if (bitmap.width == 8 && bitmap.height == 8) bitmap
        else Bitmap.createScaledBitmap(bitmap, 8, 8, true)
        val pixels = IntArray(64)
        sampled.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        if (sampled !== bitmap) sampled.recycle()
        var h = -2128831035 // FNV-1a offset basis 0x811c9dc5
        h = (h xor encodedLength) * 16777619
        for (p in pixels) h = (h xor p) * 16777619
        return String.format(java.util.Locale.US, "%08x", h)
    }

    private fun hasTransparency(bitmap: Bitmap): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (p in row) if ((p ushr 24) != 0xFF) return true
        }
        return false
    }

    // ================= 天气快照（含 locations 的全量 wire 版） =================

    /**
     * 全量 wire：status + snapshot（UI 消费面）+ locations（设置页地点选择器）。
     * 天气读取在宿主进程（com.miui.home 被天气 provider 白名单放行）后，
     * 该 wire 有两个去向：随 GraceSettingsBridge.Snapshot 回带设置页（wthr 字段），
     * 以及宿主进程内 GraceWeatherHostEngine 的指纹去重。
     */
    fun encodeWeatherWire(state: WeatherState): String = JSONObject()
        .put("status", state.status.name)
        .put("snapshot", state.snapshot?.let(::encodeWeatherSnapshot) ?: JSONObject.NULL)
        .put("locs", JSONArray().apply {
            state.locations.forEach { l ->
                put(JSONObject()
                    .put("id", l.id)
                    .put("name", l.name)
                    .put("cur", l.isCurrentPosition))
            }
        })
        .toString()

    private fun encodeWeatherSnapshot(s: WeatherSnapshot): JSONObject = JSONObject()
        .put("locId", s.location.id)
        .put("locName", s.location.name)
        .put("tz", s.location.timeZone.id)
        .put("cur", s.current?.let { JSONObject()
            .put("t", it.temperature?.value ?: JSONObject.NULL)
            .put("u", it.temperature?.unit ?: JSONObject.NULL)
            .put("c", it.condition.name)
            .put("d", it.isDaylight)
            .put("desc", it.description ?: JSONObject.NULL) } ?: JSONObject.NULL)
        .put("hourly", JSONArray().apply {
            s.hourly.forEach { h ->
                put(JSONObject()
                    .put("at", h.at.toEpochMilli())
                    .put("t", h.temperature?.value ?: JSONObject.NULL)
                    .put("u", h.temperature?.unit ?: JSONObject.NULL)
                    .put("c", h.condition.name)
                    .put("d", h.isDaylight)
                    .put("desc", h.description ?: JSONObject.NULL))
            }
        })
        .put("daily", JSONArray().apply {
            s.daily.forEach { d ->
                put(JSONObject()
                    .put("date", d.date.toString())
                    .put("hi", d.high?.let { JSONObject().put("v", it.value).put("u", it.unit) } ?: JSONObject.NULL)
                    .put("lo", d.low?.let { JSONObject().put("v", it.value).put("u", it.unit) } ?: JSONObject.NULL)
                    .put("c", d.condition.name)
                    .put("desc", d.description ?: JSONObject.NULL))
            }
        })
        .put("upd", s.updatedAt?.toEpochMilli() ?: JSONObject.NULL)
        .put("attr", s.attribution)

    fun decodeWeatherWire(json: String?): WeatherState = runCatching {
        val v = JSONObject(json ?: return WeatherState(WeatherStatus.Disabled))
        val status = WeatherStatus.entries.firstOrNull { it.name == v.optString("status") } ?: WeatherStatus.Disabled
        val locations = v.optJSONArray("locs")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                runCatching {
                    val l = arr.getJSONObject(i)
                    WeatherLocation(
                        id = l.optString("id"),
                        name = l.optString("name", "—"),
                        timeZone = ZoneId.systemDefault(),
                        isCurrentPosition = l.optBoolean("cur", false),
                    )
                }.getOrNull()
            }
        } ?: emptyList()
        val snapshot = v.optJSONObject("snapshot")?.let { s ->
            fun temp(o: JSONObject?, keyV: String = "t", keyU: String = "u"): WeatherTemperature? {
                val unit = o?.opt(keyU) as? String ?: return null
                val value = (o.opt(keyV) as? Number)?.toDouble() ?: return null
                return WeatherTemperature(value, unit)
            }
            fun condition(name: String?) = com.galaxyrio.gracelauncher.data.weather.WeatherCondition.entries
                .firstOrNull { it.name == name } ?: com.galaxyrio.gracelauncher.data.weather.WeatherCondition.Unknown
            WeatherSnapshot(
                location = WeatherLocation(
                    id = s.optString("locId", "host"),
                    name = s.optString("locName", "MIUI Weather"),
                    timeZone = runCatching { ZoneId.of(s.getString("tz")) }.getOrDefault(ZoneId.systemDefault()),
                ),
                current = s.optJSONObject("cur")?.let { c ->
                    WeatherCurrent(
                        temperature = temp(c),
                        condition = condition(c.optString("c")),
                        isDaylight = c.optBoolean("d", true),
                        description = (c.opt("desc") as? String),
                    )
                },
                hourly = s.optJSONArray("hourly")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        runCatching {
                            val h = arr.getJSONObject(i)
                            WeatherHour(
                                at = Instant.ofEpochMilli(h.getLong("at")),
                                temperature = temp(h),
                                condition = condition(h.optString("c")),
                                isDaylight = h.optBoolean("d", true),
                                description = h.opt("desc") as? String,
                            )
                        }.getOrNull()
                    }
                } ?: emptyList(),
                daily = s.optJSONArray("daily")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        runCatching {
                            val d = arr.getJSONObject(i)
                            WeatherDay(
                                date = LocalDate.parse(d.getString("date")),
                                high = temp(d.optJSONObject("hi"), "v", "u"),
                                low = temp(d.optJSONObject("lo"), "v", "u"),
                                condition = condition(d.optString("c")),
                                description = d.opt("desc") as? String,
                            )
                        }.getOrNull()
                    }
                } ?: emptyList(),
                updatedAt = (s.opt("upd") as? Number)?.toLong()?.let(Instant::ofEpochMilli),
                attribution = s.optString("attr", ""),
            )
        }
        WeatherState(
            status = status,
            snapshot = snapshot,
            locations = locations,
            selectedLocationId = snapshot?.location?.id,
        )
    }.getOrDefault(WeatherState(WeatherStatus.Disabled))

    // ================= 命令构造 =================

    /**
     * 宿主 → 模块命令。必须携带能力令牌：模块侧 GraceCommandReceiver 校验不过即丢弃
     * （广播拿不到真实发送方 uid，令牌是唯一可靠的调用方凭证，见 BridgeToken 头注）。
     */
    fun command(
        context: android.content.Context,
        cmd: String,
        arg1: String? = null,
        arg2: String? = null,
        json: String? = null,
    ): android.content.Intent {
        val intent = android.content.Intent(ACTION_COMMAND)
            .setPackage(PACKAGE_MODULE)
            .putExtra(EXTRA_CMD, cmd)
            .putExtra(EXTRA_ARG1, arg1)
            .putExtra(EXTRA_ARG2, arg2)
            .putExtra(EXTRA_TOKEN, BridgeTokenClient.current(context))
        // G-1：可选 EXTRA_JSON 载荷（TASKS_SYNC_POLICY 的策略 JSON）；旧调用点不传时行为逐字不变
        if (json != null) intent.putExtra(EXTRA_JSON, json)
        return intent
    }

    /**
     * B1（P8 媒体批次收口）：媒体命令 wire。
     *
     * 无载荷命令沿用 `command.name` 字面量（TogglePlayback/Previous/Next/OpenPlayer/
     * ToggleShuffle）—— 与旧宿主完全一致（G5 向后兼容）。
     * `MediaCommand.Seek(positionMs, revision)` 带载荷，桥只有 2 个字符串 arg
     * （arg1=sessionId、arg2=命令名），故把载荷编进 arg2：
     *
     *     "Seek:<positionMs>:<revision>"     例： "Seek:12345:7"
     *
     * 解码侧先按字面量精确匹配旧命令，再按 `Seek:` 前缀解析载荷；
     * 载荷格式非法（缺段/非数字）时**记录日志并返回 null**（G4 禁止静默吞掉），
     * 由 GraceCommandReceiver 的 `?: return` 安全丢弃（宿主零崩溃，M7）。
     */
    private const val SEEK_PREFIX = "Seek:"

    fun mediaCommandName(command: MediaCommand): String = when (command) {
        is MediaCommand.Seek -> "$SEEK_PREFIX${command.positionMs}:${command.revision}"
        else -> command.name
    }

    fun mediaCommand(name: String?): MediaCommand? {
        if (name.isNullOrEmpty()) return null
        // 旧格式：无载荷命令字面量精确匹配（entries 不含 Seek，见 MediaPlayback 垫片注释）
        MediaCommand.entries.firstOrNull { it.name == name }?.let { return it }
        if (!name.startsWith(SEEK_PREFIX)) {
            com.homemode4miui.util.ModLog.i("GraceBridge.mediaCommand: unknown command literal '$name'")
            return null
        }
        val parts = name.split(':')
        if (parts.size != 3) {
            com.homemode4miui.util.ModLog.e(
                "GraceBridge.mediaCommand: malformed Seek wire '$name' (expect Seek:<positionMs>:<revision>)", null)
            return null
        }
        val positionMs = parts[1].toLongOrNull()
        val revision = parts[2].toLongOrNull()
        if (positionMs == null || revision == null) {
            com.homemode4miui.util.ModLog.e(
                "GraceBridge.mediaCommand: non-numeric Seek payload '$name'", null)
            return null
        }
        return MediaCommand.Seek(positionMs, revision)
    }
}
