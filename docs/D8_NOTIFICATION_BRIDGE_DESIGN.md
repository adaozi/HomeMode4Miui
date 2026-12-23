# D8 前置设计：首页通知跨进程方案

> 设计者：d8-notif-design　日期：2026-12-07
> 依据：`docs/DESKTOP_SYNC_CONTRACT.md`（§0 双进程 / §1.1 G1~G7 / §1.3 跨进程不可传递对象）
> 上游基线：GraceLauncher v1.3.1（`.workbuddy/upstream/x-v1.3.1/`）
> **本文只做设计，不含实现代码。**

---

## 0. 侦察补充（team-lead 未覆盖的关键事实）

| # | 事实 | 证据 | 影响 |
| --- | --- | --- | --- |
| F1 | **宿主侧现存 G1 违规**：`BridgeInbox.refreshMediaAccess()` 在宿主进程调 `isNotificationListenerAccessGranted(模块component)` | `app/src/main/java/com/homemode4miui/grace/BridgeInbox.kt:78-84` | 按 G1 与 `PermissionGate.java:36-41` 实测注释，宿主查模块 component 恒 `SecurityException`→false → `hasMediaAccess` 恒 false。D8 必须前置修 |
| F2 | **模块完全没有通知弹层**：`ShortcutPopup.kt` 显式删除 `notifications / NotificationPopupItem` | `app/src/main/java/com/galaxyrio/gracelauncher/ui/overlays/ShortcutPopup.kt:10` | D8-3 是"新建移植"而非改造，宿主 `LauncherActions` 无任何 notification 成员 |
| F3 | 通知目前只以 `PopupEntry("notification_open"/"notification_dismiss")` 菜单项 + 收藏行/抽屉行预览消费 | `GraceLauncherRoute.kt:655-662 / 731 / 821 / 892` | 快照链路已通，D8 只需扩字段 |
| F4 | 模块 `ShortcutsFoldersSettings` **无** `notificationActions/DirectReply/SuggestedReplies/Progress/widerNotificationDetails` | 模块 `data/ShortcutsFoldersSettings.kt`（上游 `:78-82`） | 5 落点铁律，与 D11 有重叠 → 决策点 |
| F5 | 模块无 `LauncherSheetWindow.kt` / `LauncherSheets.kt` / `PopupAppRow.kt` / `PopupRowGestureInput.kt` | `ui/overlays/`、`ui/components/` 目录清单 | D8-3 挂载点依赖 D6/D7 |
| F6 | 缺 `ms_send` drawable；缺 7 个回复/进度 string | `app/src/main/res/drawable/`（仅 `ms_close.xml`）、`values/strings.xml` | M4：新增 string 必须独立命名 |
| F7 | `compileSdk 37` / `minSdk 33` / `targetSdk 34` | `app/build.gradle:10-16` | 上游 API 36/37 守卫分支可原样编译；`WEBP_LOSSY`(30) 可用 |
| F8 | 模块 `connected()` 缺 `context` 参数 | 模块 `AppNotificationStore.kt:63` vs 上游 `:113-115` | progress 的 `recoverBuilder` 需要 context |
| F9 | `onListenerDisconnected` **不发任何广播** | `GraceBridgeEngine.kt:194-201` | 宿主无法感知"快照过期" |
| F10 | `BridgeInbox.sameNotifications` 只比 `key + revision` | `BridgeInbox.kt:108-122` | icon 补发（同 key 同 rev）会被误判为"无变化"丢弃 |

---

## Q1. 通知动作 / 回复的跨进程协议

### Q1.1 宿主侧展示面（走快照，全部可序列化）

上游 `AppNotificationAction` / `NotificationReplyInput` / `NotificationSuggestedReply` 三者**全部是纯值类型**，可 1:1 上桥。宿主需要的全部信息：

| 宿主展示需求 | 来源字段 | 跨桥 |
| --- | --- | --- |
| 动作按钮文案 | `action.title`（上游已 `take(256)`） | ✅ |
| 是否可回复 | `action.reply != null` | ✅ |
| 回复框 placeholder | `action.reply.label`（`take(256)`） | ✅ |
| 是否允许自由输入 | `action.reply.allowFreeForm` | ✅ |
| 预置选项 / 建议回复 | `action.reply.choices`（≤8）、`suggestedReplies[].text`（≤8） | ✅ |
| 建议回复点击后是否进编辑框 | `suggestedReplies[].editBeforeSending` | ✅ |
| 主按钮强调样式 | `action.emphasized`（API 37） | ✅ |
| 需要解锁 | `action.requiresAuthentication`（API 31） | ✅ |
| 动作会开 Activity（点完关弹层） | `action.opensActivity` | ✅ |
| 动作图标 | 上游 `AppNotificationAction` **本身没有 icon 字段** | 不需要 |
| PendingIntent / RemoteInput | `NotificationActionBinding`（`internal`，同进程持有） | ❌ 契约 §1.3 |

**结论：宿主展示面零缺口**，唯一需要新增的是"回执"与"命令"两条通道。

### Q1.2 反向命令定义

```
Cmd.NOTIFICATION_ACTION = "notification_action"
  EXTRA_ARG1 = key            (String, 通知 key)
  EXTRA_ARG2 = revision       (String, Long.toString())
  EXTRA_JSON = payload        (String, 见下)
```

`payload` JSON schema（字段名短，控制字节）：

```json
{
  "rid": "n-1712-000042",     // String  宿主生成的单调请求号（幂等 + 回执关联）
  "a":   "app:0:-1234:key",   // String  actionId（上游 notificationInteractions 生成的 id）
  "r":   "好的，马上到",         // String|null  回复文本；非回复动作为 null
  "c":   false                // Boolean fromChoice（点建议回复 = true）
}
```

- 复用已存在的 `GraceBridge.EXTRA_JSON = "json"` 常量；`GraceBridge.command()` 需扩一个可选 `payload: String?` 形参（第 5 个 extra，不破坏现有 3 个命令的调用点）。
- **隐私红线**：`payload` 含用户回复正文，`GraceCommandReceiver` 的诊断打点**禁止**打印 `EXTRA_JSON`（现打点只打 `cmd/arg1/arg2`，其中 arg1=key 安全）。契约头注"通知正文仅进程内存与桥 JSON，从不落盘/上传"继续成立。

### Q1.3 模块进程执行

模块侧 `AppNotificationStore.performAction(context, key, revision, actionId, reply, fromChoice)` **逐字 take theirs**（上游 `AppNotificationStore.kt:176-206`），已完整包含：

1. `entries[key]` 存在 + `revision` 相等 + `classification(key).visible` → 否则 `Unavailable`（幂等/过期天然成立）
2. `binding = interactions.bindings.firstOrNull { it.display.id == actionId }`
3. `reply` 与 `input` 必须同时有或同时无
4. `reply` 长度 `1..4096`；`(!allowFreeForm || fromChoice) && !choice` → `Unavailable`
5. `requiresAuthentication || reply != null` 且 `KeyguardManager.isDeviceLocked` → `UnlockRequired`
6. `Intent().addFlags(FLAG_RECEIVER_FOREGROUND)` + `RemoteInput.addResultsToIntent(binding.inputs.toTypedArray(), intent, Bundle().putCharSequence(input.resultKey, text))` + `RemoteInput.setResultsSource(...)` + `binding.intent.send(context, 0, fillIn, null, null, null, mediaPlayerLaunchOptions().toBundle())` → `Sent`

**全部在模块进程内完成，宿主零参与** —— 契约 §1.3 红线满足（PendingIntent/RemoteInput 只在模块进程持有并 `send()`）。

### Q1.4 requiresAuthentication（需要解锁）—— 谁来发

**分工（与上游语义等价）**：

| 步骤 | 执行进程 | 说明 |
| --- | --- | --- |
| ① 预判是否锁屏 | **宿主**（可选优化） | 宿主读快照 `action.requiresAuthentication`，`reply != null` 或该位为 true 时用宿主自己的 `KeyguardManager.isDeviceLocked` 预判。命中则**先不 发命令**，直接走 ③ |
| ② 权威判定 | **模块** | 模块 `performAction` 内的 `isDeviceLocked` 检查是权威源（1:1 上游） |
| ③ 请求解锁 | **宿主** | `KeyguardManager.requestDismissKeyguard(activity, callback)` —— 宿主是 `com.miui.home` Activity，上游 `NotificationPopupItem.kt:114-127` 正是这条路（`context.notificationActivity()` + `requestDismissKeyguard`）。**宿主可以做，且必须做**（模块进程无前台 Activity） |
| ④ 解锁后重试 | **宿主 → 模块** | `onDismissSucceeded` 后用**同一 key/revision/actionId/reply**、**新 rid** 重发命令（上游注释："Reuse this exact revision/target; the store rejects a stale callback."） |

**必要偏离（模块架构导致）**：上游是 `store.performAction()` 同步返回 `UnlockRequired` → UI 立刻 `requestDismissKeyguard` → 回调里再同步调一次。跨进程后变成"回执 `UnlockRequired` → 宿主解锁 → 重发"，多一次 IPC 往返（约 50~200ms）。语义等价，仅时延增加。

### Q1.5 opensActivity —— 宿主能否代发

**不能，必须回传模块进程。** 理由：
- `PendingIntent` 引用只在模块进程内存（`NotificationActionBinding.intent`），宿主拿不到，无法 `send()`；
- 上游用 `intent.send(context, 0, fillIn, null, null, null, mediaPlayerLaunchOptions().toBundle())` 携带 **BAL（Background Activity Launch）options**，`send()` 由 PendingIntent 持有方调用才有效；
- 宿主若自行 `startActivity` 既无 Intent 也没权限语义。

**宿主的唯一职责**：`opensActivity == true` 且回执 `Sent` → `onDismiss()` 关闭弹层（上游 `ShortcutPopup.kt:278-280`：`if (it == Sent && action.opensActivity) onDismiss()`）。跨进程后弹层关闭时机从"同步"变为"收到回执后"，可接受。

### Q1.6 幂等与 revision

| 场景 | 处理 |
| --- | --- |
| **revision 漂移**（通知已被更新） | 命令带 `rev`；模块 `performAction` 首行 `takeIf { it.display.revision == revision }` 不成立 → `Unavailable` → 宿主显示 `notification_action_failed`（上游 1:1）。**注意**：progress 通知会高频 bump revision（上游 `publish()` 在 `interactions.sameTargets` 变化时 `++revision`），但 `sameTargets` 不变时 revision 保持 → 进度更新不会打断正在输入的回复 |
| **用户连点两次** | ① 宿主侧：`(key, actionId)` 维度的 in-flight rid 集合 —— 已有 in-flight 时丢弃新点击（UI 层 `replied`/`enabled` 也会置灰）；② 模块侧：`rid` 去重表（LRU 32 条）—— 同 rid 重投直接回放缓存回执，**不重复 `send()`**；③ 模块侧内容去重：`(key, rev, actionId, reply, fromChoice)` 在 1500ms 窗口内重复 → 回放缓存结果，不重复 `send()`（防"双击发出两条回复"） |
| **通知已被移除** | `entries[key]` 已删 → `Unavailable` 回执 → 宿主显示失败文案；下一次快照该行自然消失 |
| **命令广播丢失**（MIUI 省电） | 宿主侧 **1200ms 超时** → 视为 `Unavailable`；不无限等待（零卡死） |
| **模块进程未启动** | `GraceCommandReceiver` 动态注册随 `GraceBridgeEngine.start()`；未启动 → 收不到命令 → 宿主超时 → `Unavailable` |

### Q1.7 失败回执

**新增模块 → 宿主广播**：

```
GraceBridge.ACTION_NOTIFICATION_RESULT = "com.homemode4miui.ACTION_GRACE_NOTIFICATION_RESULT"
  EXTRA_JSON = {
    "rid": "n-1712-000042",   // String  宿主请求号
    "key": "...",             // String
    "rev": 1712,              // Long
    "a":   "app:0:...",       // String  actionId
    "res": "Sent",            // String  "Sent" | "Unavailable" | "UnlockRequired"（上游 NotificationActionResult 枚举名）
    "at":  98123456           // Long    模块侧 elapsedRealtime（诊断用）
  }
```

- 宿主 `GraceBridgeReceiver.intentFilter()` 增加该 action（`GraceBridgeReceiver.kt:72-76`）。
- 信任面：该广播只驱动 UI 反馈文案，伪造最多污染一行提示（与现有 `ACTION_NOTIFICATIONS` 同级，见 `GraceBridgeReceiver.kt:9-13` 信任面评估）。不需要令牌。
- 宿主 `BridgeInbox` 维护 `pendingActions: MutableMap<String /*rid*/, CompletableDeferred<NotificationActionResult>>`；收到回执 → `complete()`；`delay(1200)` 超时 → `complete(Unavailable)`。

### Q1.8 `onAction` 签名：同步 → suspend（必要偏离）

上游 `NotificationPopupItem.kt:69`：
```kotlin
onAction: (AppNotificationAction, String?, Boolean) -> NotificationActionResult
```
跨进程必须异步。**推荐方案 (B)**：

```kotlin
onAction: suspend (AppNotificationAction, String?, Boolean) -> NotificationActionResult
```
- `execute()` 改为 `scope.launch { ... }`，其余 UI 逻辑（`finish()` / `feedback` / `replied` / `closeReply()` / `requestDismissKeyguard` 回调内重试）**逐字保留**。
- `LauncherActions.performNotificationAction` 同步版（`LauncherActions.kt:117`）改为 `suspend`（或新增 `performNotificationActionAsync` 并在 Route 接线，保留旧同步签名给设置页预览用 —— 上游 `ListAppearancePreviewPopup.kt:198` 有另一处消费）。
- 备选方案 (A)「乐观返回 `Sent`」不推荐：模块执行失败时 UI 已显示"已发送"，与上游 `notification_action_failed` 语义冲突。

---

## Q2. icon 跨进程通道

### Q2.1 方案对比

| 方案 | 可行性 | 结论 |
| --- | --- | --- |
| ① ByteArray 编码（PNG/JPEG/WEBP） | ✅ 可行，契约 §1.3 明确给出此路（"传 ByteArray（PNG/JPEG 编码），带字节限幅"） | **推荐** |
| ② 宿主用包名 + key 自行查 | ❌ 不可行：宿主无 NLS，`StatusBarNotification` 只在模块进程可见 | 排除 |
| ③ 宿主只用 `AppIcon(app)` 降级 | ✅ 零成本，且**上游已有此回退**（`NotificationPopupItem.kt:139-140`：`if (icon != null) Image(...) else AppIcon(app, size = 36.dp)`） | **作为兜底，不作为主方案** |
| ④ `Icon` 走 Parcelable | ❌ `Icon` 是 Binder-backed（`Icon.mObj` 可为 `Bitmap`/`ParcelFileDescriptor`/binder），跨进程广播不可靠 | 排除 |

**推荐：① + ③ 组合** —— 传字节做主通道，字节缺失/超限/解码失败一律回落 `AppIcon(app, 36.dp)`（与上游 `icon == null` 分支 1:1，UI 永不空白）。

### Q2.2 编码规格与字节限幅

渲染尺寸需求（上游实测）：
- 弹层大图标：`Modifier.size(36.dp)`（`NotificationPopupItem.kt:139`）
- 进度三图标：`Modifier.size(24.dp)`（`NotificationProgressIndicator.kt:67/103/107`）
- 上游 `rememberNotificationImage` 统一 `toBitmap(120, 120)`（`NotificationProgressIndicator.kt:42`）

**编码建议**：

| 项 | 建议值 | 理由 |
| --- | --- | --- |
| 弹层大图标解码尺寸 | **96 × 96** | 覆盖 36dp @ 2.67x（HyperOS 3.x 密度），比上游 120 更省字节 |
| 进度图标解码尺寸 | **48 × 48** | 覆盖 24dp @ 2x |
| 格式（有 alpha） | **PNG** | 通知大图标常为圆形裁切/透明底 |
| 格式（无 alpha） | **JPEG q85** | 复用现有 `GraceBridge.encodeArtwork` 同一策略（`BridgeContract.kt:126-132`），体积 ≈ PNG 的 1/5 |
| 单图标上限 `ICON_MAX_BYTES_PER_ICON` | **24 KB** | 96×96 PNG 最坏约 30KB，超限即丢（回落 AppIcon） |
| 单快照图标总预算 `ICON_MAX_BYTES_PER_SNAPSHOT` | **128 KB** | 与 JSON 的 192KB **分开计**，互不挤占 |
| 单快照图标个数上限 `ICON_MAX_ICONS` | **8** | 每 app 3 条 × 重点 app；超出按 `postedAt` 新→旧优先 |
| 单 intent extras 总量 | **< 512 KB**（192KB JSON + 128KB 图标 = 320KB） | 广播 binder 事务共享 1MB 缓冲（`BridgeContract.kt:138-140` 实测注释），留 2/3 余量 |

### Q2.3 传输结构（单 extra + 偏移索引）

```
EXTRA_ICON_BLOB : ByteArray   // 所有图标字节首尾拼接
JSON item 内新增: "ih": "<iconHash>"    // 该通知大图标的 hash；无则省略
JSON 顶层新增:   "icons": [ {"h":"<hash>","o":0,"n":3120}, ... ]   // 偏移索引
```

- **不用 `Bundle<String, ByteArray>`**：多 ByteArray 各自一个 extra 会放大 binder 开销；拼接 + 索引最省。
- `iconHash` 算法（模块侧，**不能用 `Icon.hashCode()`** —— `Icon` 未重写 equals/hashCode，是对象身份，重建即变）：解码成目标尺寸 Bitmap 后，取 **8×8 降采样像素数组 + 字节长度** 算 32 位 hash，转 8 位十六进制字符串。代价 ~µs 级。
- 宿主侧 `NotificationIconCache`：LRU（**64 条 / 4 MB** 上限），key = hash，value = `ImageBitmap`；解码在 `Dispatchers.Default`，**永不在主线程**。

### Q2.4 缓存 / 去重策略（避免重复传）

| 层 | 策略 |
| --- | --- |
| **模块侧** | `iconHashCache: MutableMap<String /*key*/, String /*hash*/>`。每次 `publish()` 后比对：hash 未变 → **不重新编码、不放入 blob**（JSON 里仍带 `ih`，宿主命中缓存）。hash 变 → 编码并入 blob |
| **模块侧指纹** | `GraceBridgeEngine.lastNotificationsFingerprint` 基于 `encodeNotifications()` 的 JSON 串 → `ih` 在 JSON 内 → **图标变化会自动击穿指纹去重**（现有逻辑无需改） |
| **宿主侧相等判定** | **必须修 F10**：`BridgeInbox.sameNotifications`（`BridgeInbox.kt:108-122`）除 `key + revision` 外，**追加比较 `iconHash`**。否则"字节因预算被丢、后续快照补上"的同 key 同 rev 场景会被判为无变化而丢弃 |
| **宿主侧 GC** | 快照应用时按当前 `keys` 集合裁剪 `Map<key, hash>`；`NotificationIconCache` 按 LRU 自然淘汰 |

### Q2.5 宿主侧渲染需要什么（明确）

宿主 `AppNotification.icon: Icon?` **恒为 null**（桥不传 Icon）。宿主需要：

1. `GraceHomeUiState.notificationIcons: Map<String /*notification key*/, ImageBitmap>`（新增字段，宿主侧 side-table，**不改上游 `AppNotification`** → M1 合规）
2. 适配层 `grace/GraceNotificationIcons.kt`：`rememberNotificationImage(key: String?): ImageBitmap?`（宿主版，签名与上游 `Icon?` 版不同 → 移植 `NotificationPopupItem.kt` 时**唯一必要偏离**是把 `rememberNotificationImage(notification.icon)` 换成 `rememberNotificationImage(notification.key)`）
3. `NotificationPopupItem.kt:139-140` 的 `if (icon != null) Image(...) else AppIcon(app, size = 36.dp)` **逐字保留**（M6：回退必须走 `AppIcon`）
4. 进度三图标：`NotificationProgressIndicator` 的 `rememberNotificationImage(progress.startIcon/endIcon/trackerIcon)` 同理换成宿主 hash 版（若 Q3 决定传；否则恒 null，走 `if (start != null)` 假分支）

---

## Q3. progress 跨进程

### Q3.1 JSON schema

item 内新增字段 `pg`（无进度时省略）：

```json
"pg": {
  "v":   30,        // Int   value
  "m":   100,       // Int   max（上游已 coerceAtLeast(1)）
  "ind": false,     // Boolean indeterminate
  "st":  true,      // Boolean styled（API 36 Notification.ProgressStyle）
  "sbp": true,      // Boolean styledByProgress
  "seg": [[20, 0], [80, -16777216]],   // List<[length:Int, color:Int]>，≤128（上游已 take(128)）
  "pt":  [[50, 0]],                   // List<[position:Int, color:Int]>，≤128
  "si":  null,      // String|null startIcon hash（本批建议恒 null，见 Q3.2）
  "ei":  null,      // String|null endIcon hash
  "ti":  null       // String|null trackerIcon hash
}
```

- `NotificationProgress.fraction` 是计算属性（`value / max.coerceAtLeast(1)` coerce 0..1）→ **不序列化**，宿主侧 `NotificationProgress` 逐字 take theirs 后自动重算。
- `NotificationProgressSegment(length, color = 0)` / `NotificationProgressPoint(position, color = 0)` → 紧凑二元数组。**`color == 0` 语义必须 1:1 保留**：上游 `NotificationProgressIndicator.kt:76` `fun color(value: Int) = if (value == 0) tint else Color(value)` —— 0 表示"用主题色"，不是透明。
- 颜色是 ARGB `Int`，可能为负 → JSON Number 直接承载（`JSONObject.put(Int)` / `optInt`），不要转成 `#AARRGGBB` 字符串（避免解析面）。
- 限幅：单条 `pg` JSON ≈ 128×2×2 数字 ≈ **≤ 4 KB**；计入现有 `NOTIFICATIONS_TOTAL_BYTES_LIMIT = 192 KB`（`BridgeContract.kt:74`）。
- 解码侧全 `runCatching`，`pg` 缺字段 → 整条 `pg` 降级为 `null`（不崩、不空白）。

### Q3.2 三个 Icon 的处理建议：**本批降级不传**

**建议 `si/ei/ti` 恒传 `null`（不传字节）**，理由：

1. **上游对三者全 null 完全兼容**：`NotificationProgressIndicator.kt:67/101/103/107` 全部是 `if (start != null)` / `if (tracker == null) drawCircle(tint, 5.dp, ...)` 的空安全分支 → 视觉降级为"纯色分段进度条 + 主题色圆点"，无空白、无崩溃。
2. **图标预算会被击穿**：8 个通知 × (1 大图标 + 3 进度图标) = 32 个图标，远超 `ICON_MAX_ICONS = 8` / 128KB。
3. **收益极低**：`Notification.ProgressStyle` 是 API 36 专属，装机占比极低；且带 `startIcon/endIcon/trackerIcon` 的通知（外卖/打车/下载）通常**没有** actions，UI 价值有限。

**后续子批（D8-4）再开**：复用 Q2 的 hash + blob 机制，成本仅为 3 个 `String?` 字段 + 3 次缓存查询，不需要新通道。

### Q3.3 模块侧 context 依赖（F8）

上游 `notificationProgress(notification, context)`（`NotificationProgress.kt:26-48`）在 `SDK_INT >= 36` 时需要 `context` 做 `Notification.Builder.recoverBuilder(context, notification.clone())`。模块 `AppNotificationStore.connected()` **缺 `context` 形参**（模块 `:63` vs 上游 `:113-115`），`MediaNotificationListener.onListenerConnected` 调用点（`MediaNotificationListener.kt:85`）也要跟着传 `applicationContext`。→ **归入 D8-0**（纯签名对齐，零行为变化）。

---

## Q4. 权限门禁合规（G1~G7）

### Q4.1 能力位判定（G1 / G3）

| 能力 | 判定进程 | 权威函数 | 宿主侧用法 |
| --- | --- | --- | --- |
| 通知使用权 | **任意**（读 `Settings.Secure` 全局键） | `PermissionGate.notificationAccessReady(ctx)`（`app/src/main/java/com/homemode4miui/PermissionGate.java:43-63`，5s TTL + 正则精确段匹配防撞包） | 宿主**只**调这个 |
| 通知内容（actions / RemoteInput / progress） | **模块 App**（NLS 回调） | `MediaNotificationListener` → `appNotifications` | 经 `ACTION_NOTIFICATIONS` 快照 |
| 动作执行（`PendingIntent.send`） | **模块 App** | `AppNotificationStore.performAction` | 经 `NOTIFICATION_ACTION` 命令 |

**禁止项（红线）**：宿主**绝不**调 `NotificationManager.isNotificationListenerAccessGranted(MediaAccess.component(ctx))`。
- `MediaAccess.isGranted()`（`data/media/MediaAccess.kt:13-15`）**只能**在模块进程调（模块查自己包，合法）。
- **F1 现存违规必须修**：`BridgeInbox.kt:78-84` 改为 `PermissionGate.notificationAccessReady(application)`。附带建议：`PermissionGate` 加 `notificationAccessReady(ctx, force)` 重载 —— `onHostResumed` 刷新时绕过 5s TTL。

**G3 单一权威**：D8 新增的 `notificationsReady` 能力位**复用** `PermissionGate.notificationAccessReady`，不新写第二套判定。

### Q4.2 用户撤销通知使用权 → 宿主感知与降级（G4 / G5）

| 环节 | 方案 |
| --- | --- |
| **主动感知** | 宿主注册 `ContentObserver` 监听 `Settings.Secure` 的 `enabled_notification_listeners`（NMS 变更时系统会 notify）→ 回调内 `refreshMediaAccess()` + 发 `SNAPSHOT_REFRESH` 拉全量 |
| **被动兜底** | 已有：`BridgeInbox.onHostResumed()`（`BridgeInbox.kt:196-220`）回前台刷新能力位 + 拉全量 |
| **模块侧** | 已有：`onListenerDisconnected` → `appNotifications.disconnected(keepDisplay = MediaAccess.isGranted)`（`MediaNotificationListener.kt:117-128`）；授权撤销 → `keepDisplay=false` → 发**空快照** → 宿主清行 |
| **G4 显式状态** | `GraceHomeUiState` 新增 `notificationsReady: Boolean`（能力位）+ `notificationsStale: Boolean`（见 Q4.3）。**禁止**用 `runCatching{}.getOrDefault(false)` 静默吞 —— 两者语义必须可区分（"无权限" vs "权限在但快照过期"） |
| **G5 降级** | `notificationsReady == false` → 通知弹层整体不渲染（不是空白卡片）；收藏行/抽屉行预览由 `ShortcutsFoldersSettings.showsNotification` 决定隐藏。`notificationsStale == true` → 行保留但**动作/回复/建议回复全部置灰**（`interactive = false`），避免"点了必失败" |
| **零崩溃** | 所有 provider/binder/observer 调用 `runCatching` + `ModLog`（M7） |

### Q4.3 NLS 被 MIUI 强制 unbind → "快照已过期"（F9）

**现状问题**：`GraceBridgeEngine.onListenerDisconnected()`（`:194-201`）只清指纹 + `ensureListenerBound()`，**不发广播**。`keepDisplay=true` 时宿主保留最后已知行且**永远不知道已过期** → 用户点动作必然 `Unavailable`。

**方案：快照信封元数据 `meta`**

```json
{
  "meta": { "conn": false, "at": 98123456, "ver": 1 },
  "apps": [ { "pkg": "com.tencent.mm", "items": [ ... ] } ]
}
```

- `conn`：模块进程 `mediaNotifications.state.value.connected`（NLS 绑定态）；`at`：模块 `elapsedRealtime`；`ver`：wire 版本。
- 模块在 `onListenerDisconnected` **新增一次广播**：`conn=false` + 保留当前 items（`keepDisplay=true`）或空 items（`keepDisplay=false`）。
- 宿主：收到 `conn=false` → `notificationsStale = true` → 动作区置灰 + 打点；收到 `conn=true` → 解除。
- **G6（恢复无需重新开关）**：`notif7` 自愈链（`GraceBridgeEngine.ensureListenerBound` + 30s 看门狗 + component toggle 升级）重连成功 → `onListenerConnected` → `noteListenerConnected()` → 下一次快照 `conn=true` → 宿主自动解除置灰，用户无需任何操作。✓
- **wire 兼容性**：`encodeNotifications` 现返回 `JSONArray`；改为 `{meta, apps}` 对象。解码端做双分支（`json.trimStart().startsWith("[")` → 旧数组路径，`optJSONObject("meta")` 缺失 → `conn=true` 默认可用）。宿主与模块同 APK 升级，混装窗口极短，双分支足够。

### Q4.4 是否需要新权限（G7 核实）

**核实结论：不需要任何新权限，G7 不触发。** 逐项依据：

| 能力 | 依赖的 API | 权限要求 |
| --- | --- | --- |
| `Notification.Action.actionIntent` / `remoteInputs` / `dataOnlyRemoteInputs` / `allowGeneratedReplies` | `StatusBarNotification.notification.actions` | 已在 NLS 现有权限内 |
| `action.isAuthenticationRequired`（API 31） | `Notification.Action` 字段 | 同上 |
| `action.emphasisHint` / `EMPHASIS_PRIMARY`（API 37） | 同上 | 同上（`compileSdk 37` 已满足，模块 `build.gradle:10`） |
| `action.isContextual` / `allowSystemGeneratedContextualActions`（API 29） | 同上 | 同上 |
| `Ranking.smartActions` / `smartReplies` / `isSuspended` / `importance` | `NotificationListenerService.Ranking`（`getCurrentRanking()` / `onNotificationRankingUpdate`） | 同上（模块 `MediaNotificationListener.kt:105-116` 已在用 `getRanking`） |
| `Notification.ProgressStyle` / `EXTRA_TEMPLATE` / `recoverBuilder`（API 36 守卫） | `notification.extras` + 公开 `Notification.Builder.recoverBuilder` | 同上（无需权限；上游注释明确"Never inflate a RemoteViews or mutate the source"） |
| `PendingIntent.send()` / `RemoteInput.addResultsToIntent` | PendingIntent 自带授权 | 无需权限 |
| `KeyguardManager.isDeviceLocked` / `requestDismissKeyguard` | 公开 API | 无需权限 |

**G7 仍需落实的一处**：宿主侧能力位读取 —— 新增 `notificationsReady`（复用 `PermissionGate.notificationAccessReady`）。① manifest 无需改（无新权限）② 引导 UI 无需改（已有通知授权引导）③ 宿主能力位读取**要加**。

---

## Q5. 批次拆分建议（低风险 → 高风险）

| 子批 | 内容 | 依赖 | 风险 | 预估行数 | 可并行 |
| --- | --- | --- | --- | --- | --- |
| **D8-0** 前置修复 | ① 修 `BridgeInbox.refreshMediaAccess()` G1 违规 → `PermissionGate.notificationAccessReady`（F1/AP1）② 修 `GraceBridgeReceiver.kt:39-43` + `BridgeContract.decodeNotifications` 的 `getOrDefault(emptyMap())` 静默吞（AP2/AP3）→ 返回 `Result`，失败落 `Error` 且**保留上一份快照** ③ `AppNotificationStore.connected()` 加 `context` 形参 + `MediaNotificationListener:85` 传 `applicationContext`（F8）④ 补 `ms_send` drawable + 7 个独立命名 string（F6/M4）⑤ 新增 `NotificationBridgeStatus` 枚举 + `GraceHomeUiState` 字段（附录 A.4） | 无 | **低**（①③ 纯判定/签名修正；② 需回归"解码失败不清行"） | ~80 | **与 D1/D2/D4/D6/D7/D11 全部并行**（⚠️ ⑤ 需与 d1-uistate 协调落点） |
| **D8-1** 数据面：store + wire | ① 模块 `AppNotificationStore.kt` 对齐上游（+`actions`/`suggestedReplies`/`progress`/`silent`/`originalTitle`/`originalText`/`sourceLabel`/`badgeCount` + `performAction` + `notificationInteractions` + `dismissAll`）② 逐字 take theirs：`NotificationInteractions.kt`(96)、`NotificationProgress.kt`(48) ③ `MediaNotificationListener.updateAppRanking` 扩 `smartActions`/`smartReplies` ④ `BridgeContract.encode/decodeNotifications` 扩字段 + `pg` + `ih` + `meta` 信封 + 限幅 ⑤ 修 `BridgeInbox.sameNotifications` 加 `iconHash`（F10） | D8-0 | **低**（不改任何 UI；旧字段行为不变，收藏行/抽屉预览零变化） | ~450 | 与 D1/D2/D4/D6/D7/D11 并行 ⚠️ 需告知 d1-uistate：`GraceHomeUiState.notifications` **类型不变**，仅新增字段 |
| **D8-2** 反向命令 + 回执 | ① `Cmd.NOTIFICATION_ACTION` + `command()` 扩 `payload` 形参 ② `GraceCommandReceiver` 新分支 → `GraceBridgeEngine.performNotificationAction` + rid 去重表 ③ `ACTION_NOTIFICATION_RESULT` 回执广播 ④ `GraceBridgeReceiver.intentFilter()` 加 action ⑤ `BridgeInbox.requestNotificationAction(...)` + pending rid 表 + 1200ms 超时 ⑥ `LauncherActions` 加 suspend `performNotificationAction` | **D8-1**（依赖 wire 字段） | **中**（新增命令面 + 回执关联；鉴权沿用 `BridgeToken` 不变） | ~250 | **必须串行于 D8-1**；与 D6/D7/D11 并行 |
| **D8-3** 宿主 UI：通知弹层 | ① 移植 `NotificationPopupItem.kt`(287) + `NotificationProgressIndicator.kt`(110) + `PopupNotificationGesturePreview.kt`(48) ② 在模块 `ShortcutPopup` 的 `LazyColumn` 恢复 `items(notifications, key = { "notification:${it.key}" })`（F2）③ icon 通道：`EXTRA_ICON_BLOB` + `icons` 索引 + 宿主 `NotificationIconCache` + `rememberNotificationImage(key)` 适配 + `GraceHomeUiState.notificationIcons` ④ 手势接线（`SwipeDismissContainer` / `resolveGesture` / `performGesture`） | **D8-2** + **D6**（sheet 框架挂载点）+ **D7**（手势组件） | **高**（宿主 UI 首次引入通知弹层；Compose 状态 + 手势 + 异步回执 + 软键盘） | ~700 | **必须串行于 D8-2 + D6 + D7** |
| **D8-4** 指示器与外观（建议剥离） | ① `NotificationIndicators.kt`(164) + `NotificationShadeBlur.kt`(281) ② `ShortcutsFoldersSettings` 的 `NotificationIndicator`/`NotificationIndicatorStyle` + 5 个新 boolean（`notificationActions`/`DirectReply`/`SuggestedReplies`/`Progress`/`widerNotificationDetails`）+ `centerNotificationIcons`/`showAbsoluteNotificationTime`/`showNotificationPopupButton`/`compactNotificationArrow`（F4）③ `NotificationTextAppearance.kt`(86) + `NotificationAppearanceSettings.kt`(369) ④ 进度三 icon 通道（Q3.2 延后项） | **D11**（设置 5 落点）+ D8-1（`badgeCount`/`sourceLabel`）+ `LauncherComponents.kt`（深分叉，M2 嫁接）+ `ItemIconStore` | **中高**（动 `ShortcutsFoldersSettings` 与 D11 冲突；`LauncherComponents` 是深分叉文件） | ~900 | 建议**从 D8 主批剥离**，归 D11 或独立排期 |

**并行 / 串行矩阵**：

```
D8-0 ──┬── (全并行)
       │
D8-1 ──┤── 可与 D1/D2/D4/D6/D7/D11 并行（只碰 store/bridge/BridgeInbox）
       │
D8-2 ──┴── 串行于 D8-1；与 D6/D7/D11 并行
       │
D8-3 ────── 串行于 D8-2 + D6 + D7
       │
D8-4 ────── 串行于 D11 + D8-1
```

---

## Q6. 与其他批次的接口

### Q6.1 与 D6（弹层框架 `LauncherSheetWindow` / `LauncherSheets`）

**通知弹层必须跑在 sheet 框架上。** 上游证据链：
- `NotificationPopupItem` 的唯一调用点是 `ShortcutPopup.kt:267`（`LazyColumn` 内的 `items(notifications, ...)`）；
- `ShortcutPopup` 由 `LauncherSheetWindow` 承载（上游 `ShortcutPopup.kt:230-236`：`panelTag` / `title` / `onDismiss` / `edgeToEdgeContent = true` → 回调给 `maxListHeight`）；
- 弹层的拖拽/揭示动画、列表最大高度、edge-to-edge 内边距全部由 sheet 框架提供 —— 通知卡片（含回复输入框 + 软键盘 `bringIntoViewRequester`）**依赖 `maxListHeight` 与 IME inset 处理**。

**模块现状（F5）**：无 `LauncherSheetWindow.kt` / `LauncherSheets.kt`，只有 `HomeSheets.kt`(283) + `ShortcutPopup.kt`(342)。

**建议（D8-3 降风险）**：
1. D8-3 **只交付 `NotificationPopupItem` 本体 + 最小挂载点**（在模块现有 `ShortcutPopup` 的 `LazyColumn` 里恢复 `items(notifications, ...)`）；
2. sheet 框架升级（`LauncherSheetWindow`/`LauncherSheets`）由 **D6 独立完成**，D8-3 不阻塞于 D6 的完整实现；
3. **需 d6 负责人确认**：模块现有 `ShortcutPopup` 是否已具备 `maxListHeight` / `edgeToEdgeContent` 等价能力；若没有，D8-3 需要 D6 先提供最小 shim（否则回复输入框被软键盘遮挡）。

### Q6.2 与 D7（`ShortcutPopup` / `PopupAppRow` / `PopupRowGestureInput`）

| 组件 | 与 D8 的关系 | 结论 |
| --- | --- | --- |
| `PopupAppRow.kt`(79) | 快捷方式行。**`NotificationPopupItem` 不复用它** —— 上游 `NotificationPopupItem` 自带完整卡片结构（`Column` + `SwipeDismissContainer`），与 `PopupAppRow` 是两条独立渲染路径 | **无共用，不冲突** |
| `PopupRowGestureInput.kt`(96) | 行手势输入。**`NotificationPopupItem` 不用它**，用的是 `SwipeDismissContainer(Triple(key, revision, settings.insideGestures), onDismiss, ...)`（上游 `:232-238`）+ `resolveGesture/performGesture`（`PopupGestureActions`） | **间接共用 `PopupGestureActions`**；D7 若改手势解析会影响 D8 |
| `ShortcutPopup.kt` | **D8-3 的挂载点**（上游 `:267`）。模块版 342 行 vs 上游 495 行，深分叉（M2 嫁接） | **共用文件 → 必须串行**（D7 先或 D8-3 先，二选一） |
| `SwipeDismissContainer` | D8-3 直接消费（宿主已有：`ui/components/SwipeDismissContainer.kt`） | **约定：D7 不得改其签名**，否则 D8-3 编译破 |
| `LocalPopupGestureSettings` | D8-3 直接消费（`state.settings.shortcutsFolders`，Route 已 provide：`GraceLauncherRoute.kt:670-672`） | 需 D11 先补 5 个新 boolean 才能完整生效 |
| `PopupNotificationGesturePreview.kt`(48) | 设置页手势预览（`ListAppearancePreview`），非弹层本体 | 归 **D11**，不进 D8-3 |

### Q6.3 D8 依赖的前置批次（汇总）

| 依赖 | 必需性 | 说明 |
| --- | --- | --- |
| **D8-0**（自身前置） | **硬** | G1 修复 + context 形参 + 资源 |
| **D8-1** → D8-2 → D8-3 | **硬**（内部串行） | wire → 命令/回执 → UI |
| **D6** | **软→硬** | 只要 D8-3 的最小挂载点可用即可；完整 sheet 能力（`maxListHeight`/IME）缺失会降级回复输入体验 |
| **D7** | **硬（文件级）** | 共用 `ShortcutPopup.kt` → 必须错开；`SwipeDismissContainer` 签名冻结 |
| **D11** | **软** | 5 个新 boolean 缺失时，D8-3 用上游默认值（`notificationActions/DirectReply/SuggestedReplies/Progress = true`，`widerNotificationDetails = false`）；D8-4 硬依赖 |
| **D1**（UiState 契约） | **协调** | `GraceHomeUiState` 新增 `notificationIcons` / `notificationsReady` / `notificationsStale` 三字段 → 需 d1-uistate 确认落点与命名 |

---

## 完整协议定义（可直接实施）

### 命令字面量（`GraceBridge.Cmd`）

```kotlin
const val NOTIFICATION_ACTION = "notification_action"  // arg1=key, arg2=revision, json=payload
// 已有：MEDIA_COMMAND / MEDIA_DISMISS / NOTIFICATION_OPEN / NOTIFICATION_DISMISS / SNAPSHOT_REFRESH
```

### 广播 action（`GraceBridge`）

```kotlin
const val ACTION_NOTIFICATIONS        = "com.homemode4miui.ACTION_GRACE_NOTIFICATIONS"        // 已有（扩 wire）
const val ACTION_NOTIFICATION_RESULT  = "com.homemode4miui.ACTION_GRACE_NOTIFICATION_RESULT"  // 新增（模块→宿主回执）
const val ACTION_COMMAND              = "com.homemode4miui.ACTION_GRACE_COMMAND"              // 已有（扩 payload）
const val EXTRA_ICON_BLOB             = "icons"                                               // 新增（ByteArray）
```

### 快照 wire（模块 → 宿主，`ACTION_NOTIFICATIONS` 的 `EXTRA_JSON`）

```json
{
  "meta": { "conn": true, "at": 98123456, "ver": 2 },
  "apps": [
    {
      "pkg": "com.tencent.mm",
      "items": [
        {
          "key": "0|com.tencent.mm|1|null|10123",
          "title": "张三",
          "text": "在吗",
          "at": 1733539200000,
          "rev": 1712,
          "canDismiss": true,
          "canOpen": true,
          "silent": false,
          "oTitle": "张三",
          "oText": "张三: 在吗",
          "src": "微信",
          "badge": 3,
          "ih": "a3f91c02",
          "act": [
            {
              "id": "app:0:-1234567:reply_key",
              "t": "回复",
              "oa": false,
              "ra": false,
              "em": false,
              "rp": { "rk": "reply_key", "l": "输入回复", "ff": true, "ch": ["好的", "马上到"], "ec": false }
            }
          ],
          "sg": [ { "a": "app:0:-1234567:reply_key", "t": "好的", "e": false } ],
          "pg": { "v": 30, "m": 100, "ind": false, "st": true, "sbp": true,
                  "seg": [[20, 0], [80, -16777216]], "pt": [[50, 0]],
                  "si": null, "ei": null, "ti": null }
        }
      ]
    }
  ],
  "icons": [ { "h": "a3f91c02", "o": 0, "n": 3120 } ]
}
```

**字段对照表**：

| wire | Kotlin | 类型 | 限幅 |
| --- | --- | --- | --- |
| `meta.conn` | NLS 绑定态 | Boolean | — |
| `meta.at` | 模块 `elapsedRealtime` | Long | — |
| `meta.ver` | wire 版本 | Int | 当前 = 2 |
| `key/title/text/at/rev/canDismiss/canOpen` | 已有 7 字段 | — | title ≤256 / text ≤8192（上游已 take） |
| `silent` | `AppNotification.silent` | Boolean | — |
| `oTitle` / `oText` | `originalTitle` / `originalText` | String | ≤256 / ≤8192 |
| `src` | `sourceLabel` | String | ≤256 |
| `badge` | `badgeCount` | Int | ≥1（上游 `coerceAtLeast(1)`） |
| `ih` | 大图标 hash | String? | 8 位十六进制 |
| `act[]` | `actions` | Array | **≤16**（上游 `actions.take(16)`）；`t` ≤256；`rp.ch` ≤8 且 `distinct` |
| `act[].oa` / `ra` / `em` | `opensActivity` / `requiresAuthentication` / `emphasized` | Boolean | — |
| `act[].rp` | `reply` | Object? | `rk`=resultKey；`l`=label ≤256；`ff`=allowFreeForm；`ch`=choices；`ec`=editChoicesBeforeSending |
| `sg[]` | `suggestedReplies` | Array | **≤8**（上游 `.take(8)`）；`a`=actionId；`t`=text；`e`=editBeforeSending |
| `pg` | `progress` | Object? | `seg`/`pt` 各 ≤128 |
| `icons[]` | 图标索引 | Array | **≤8** 条；单条 `n` ≤ 24 KB；blob 总 ≤ 128 KB |

**限幅常量（新增，与现有两个并列）**：

```kotlin
private const val NOTIFICATIONS_PER_APP_LIMIT      = 3            // 已有
private const val NOTIFICATIONS_TOTAL_BYTES_LIMIT  = 192 * 1024   // 已有（JSON）
private const val ICON_MAX_ICONS                   = 8            // 新增
private const val ICON_MAX_BYTES_PER_ICON          = 24 * 1024    // 新增
private const val ICON_MAX_BYTES_PER_SNAPSHOT      = 128 * 1024   // 新增
private const val ACTION_REPLY_MAX_LENGTH          = 4096         // 上游已有（performAction 校验）
private const val ACTION_RESULT_TIMEOUT_MS         = 1200L        // 新增（宿主等回执）
private const val ACTION_DEDUPE_WINDOW_MS          = 1500L        // 新增（模块内容去重）
```

### 命令 wire（宿主 → 模块，`ACTION_COMMAND`）

```
EXTRA_CMD  = "notification_action"
EXTRA_ARG1 = key
EXTRA_ARG2 = revision.toString()
EXTRA_JSON = {"rid":"n-1712-000042","a":"app:0:-1234567:reply_key","r":"好的","c":false}
EXTRA_TOKEN= bridge_token        // 已有，BridgeToken 鉴权不变
```

### 回执 wire（模块 → 宿主，`ACTION_NOTIFICATION_RESULT`）

```json
{ "rid": "n-1712-000042", "key": "0|com.tencent.mm|1|null|10123", "rev": 1712,
  "a": "app:0:-1234567:reply_key", "res": "Sent", "at": 98123456 }
```
`res` ∈ `{"Sent", "Unavailable", "UnlockRequired"}`（上游 `NotificationActionResult` 枚举 `name`，1:1）。

### 双向时序（回复动作，happy path）

```
宿主进程 com.miui.home                          模块进程 com.homemode4miui
─────────────────────────                       ─────────────────────────
NLS 已投递 → ACTION_NOTIFICATIONS ──────────────▶ (已有链路)
  ◀─────────────── 快照 {act[], sg[], ih, pg}
用户点「回复」→ 弹输入框 → 输入 → 点发送
  rid = "n-1712-000042"
  in-flight[key+actionId] = rid
  sendBroadcast(ACTION_COMMAND, notification_action, key, rev, payload, token) ──▶
                                                  GraceCommandReceiver.onReceive
                                                    isAuthorized(token) ✓
                                                    GraceBridgeEngine.start()
                                                    rid 去重表 miss
                                                    appNotifications.performAction(
                                                      ctx, key, rev, actionId, reply, fromChoice)
                                                      ├ revision 不符 → Unavailable
                                                      ├ isDeviceLocked → UnlockRequired
                                                      └ addResultsToIntent + intent.send() → Sent
                                                    rid 表记 Sent
  ◀────────── ACTION_NOTIFICATION_RESULT {rid, res:"Sent"} ──┘
  complete(rid) → finish(Sent, isReply=true)
    feedback = notification_reply_sent
    replied = true; draft = ""; closeReply()
  in-flight 清除
（超时 1200ms 未收到 → complete(Unavailable) → feedback = notification_action_failed）
```

### 双向时序（需要解锁）

```
宿主                                              模块
用户点动作
  预判：requiresAuthentication||reply!=null 且宿主 isDeviceLocked==true
  → 不发命令，直接：
     feedback = notification_unlock_required
     unlocking = true
     keyguard.requestDismissKeyguard(activity, callback)
       onDismissSucceeded → unlocking=false
         rid2 = "n-1712-000043"（新 rid，同 key/rev/actionId/reply）
         sendBroadcast(notification_action, ...) ──▶ performAction → isDeviceLocked==false
  ◀────────── res:"Sent" ─────────────────────────┘
  finish(Sent, isReply) ; 若 action.opensActivity → onDismiss()
       onDismissCancelled / onDismissError → unlocking=false（保持提示，不重试）
（若宿主预判未命中而模块返回 UnlockRequired 回执 → 宿主同样走上面解锁链再重发）
```

---

## 风险清单与缓解

| # | 风险 | 等级 | 缓解 |
| --- | --- | --- | --- |
| R1 | **G1 违规现存**（`BridgeInbox.kt:78-84`）→ `hasMediaAccess` 恒 false，授权引导 UI 永久误报"未授权" | **高** | D8-0 必修；改 `PermissionGate.notificationAccessReady(application)`；加 `force` 重载绕 5s TTL |
| R2 | **binder 1MB 溢出** → `TransactionTooLargeException` 被 `runCatching` 静默吞 → 快照整体丢失 | 高 | JSON 192KB 与图标 128KB **分账**；单 intent 总量 ≤512KB；图标超预算按 `postedAt` 新→旧丢弃（丢图标不丢文本）；发送前打点 `len` + `blobSize` |
| R3 | **命令广播丢失**（MIUI 省电，模块进程被冻结/被杀） | 高 | 宿主 1200ms 超时 → `Unavailable`，UI 报"不再可用"；不无限等；已有 `notif7` 自愈链 + `RootKeepAlive` 兜底 |
| R4 | **双击 / 重投导致重复回复** | 中 | 宿主 in-flight `(key, actionId)` 集合 + UI `replied` 置灰；模块 rid 去重表（LRU 32）+ `(key,rev,actionId,reply,fromChoice)` 1500ms 内容去重；去重命中**回放缓存回执**，不重复 `send()` |
| R5 | **progress 通知高频 bump revision** → 正在输入的回复被打断 | 中 | 上游 `publish()` 只在 `interactions.sameTargets()` 变化时 `++revision`（`AppNotificationStore.kt:223`）→ 进度变化**不**改 revision，天然不打断；`draft` 用 `remember(key)` 不带 revision（上游已是）；宿主 UI 不得额外引入 revision 依赖 |
| R6 | **隐私泄漏**：回复正文 / 通知正文进日志 | 中 | `GraceCommandReceiver` 打点**禁止**打印 `EXTRA_JSON`（现只打 cmd/arg1/arg2）；`ModLog` 全链不落 payload；快照/回执不写 SP、不落盘（契约头注隐私红线） |
| R7 | **宿主零崩溃**（M7） | 中 | 回执解码 / 图标解码 / `ContentObserver` / `Settings.Secure` 读全 `runCatching` + `ModLog`；图标解码失败 → 回落 `AppIcon(app, 36.dp)`；`pg` 字段缺失 → 整条 `pg=null` |
| R8 | **M4 string 撞名 + 缺 drawable** | 中 | 7 个新 string 用 `grace_` 前缀独立名（`grace_notification_reply_hint/send/close/sent`、`grace_notification_action_failed`、`grace_notification_unlock_required`、`grace_notification_progress_label`）；补 `ms_send.xml`（或复用宿主安全符号） |
| R9 | **`recoverBuilder` 需要 context**（F8） | 低 | D8-0 补 `connected(..., context)` 形参 + 调用点传 `applicationContext`；`SDK_INT >= 36` 守卫已在上游 |
| R10 | **wire 信封破坏性变更**（JSONArray → `{meta, apps}`） | 低 | 宿主/模块同 APK 升级；解码端做数组/对象双分支；`meta` 缺失时 `conn` 默认 true（保守不置灰） |
| R11 | **`sameNotifications` 漏判图标补发**（F10） | 低 | D8-1 追加 `iconHash` 比较 |
| R12 | **API 37 守卫分支**（`emphasisHint`）| 低 | `compileSdk 37` 已满足（`app/build.gradle:10`）；`SDK_INT >= 37` 守卫原样保留 |
| R13 | **D7 改 `SwipeDismissContainer` / `ShortcutPopup` 签名** → D8-3 编译破 | 中 | 与 d7 约定：`SwipeDismissContainer` 签名冻结；`ShortcutPopup.kt` 由 D7 先落地，D8-3 只做增量嫁接（M2） |
| R14 | **通知使用权撤销 / NLS 解绑后 UI 空白、崩溃或陈旧**（G4/G5） | 中 | `NotificationBridgeStatus` 五态枚举（附录 A.4）：`PermissionRequired`→弹层整体不渲染；`Stale`→行保留 + 动作区置灰；`Error`→保留上一份快照 + `ModLog.e`。**禁止** `getOrDefault(false)` / `getOrDefault(emptyMap())`（现存 3 处反模式 AP1/AP2/AP3 必修） |
| R15 | **`requestDismissKeyguard` 在宿主不可用**（无前台 Activity） | 低 | 复用上游 `Context.notificationActivity()` 递归（`NotificationPopupItem.kt:279-283`）；`activity == null` → 只显示 `notification_unlock_required` 提示，不重试（上游同分支） |

---

## 需要主 agent 拍板的决策点

| # | 决策点 | 选项 | 推荐 |
| --- | --- | --- | --- |
| **P1** | `onAction` 同步性 | (A) 乐观返回 `Sent`，失败再改文案；(B) **suspend + 回执 + 1200ms 超时** | **(B)** —— 与上游 `notification_action_failed` 语义 1:1，代价是 `execute()` 改 `scope.launch`（1 处必要偏离） |
| **P2** | icon 通道是否进 D8-3 | (A) 进（+~200 行，含 blob/索引/LRU/`notificationIcons`）；(B) D8-3 只做 `AppIcon` 降级，icon 延到 D8-4 | **(A)** —— 弹层没有通知大图标是明显观感缺口；且 blob 机制一次做对，D8-4 的进度三 icon 零成本复用 |
| **P3** | progress 三 icon 是否本批传 | (A) 传；(B) **恒 null 降级** | **(B)** —— 上游空安全分支完全兼容；32 个图标会击穿 8 条/128KB 预算；`ProgressStyle` 是 API 36 专属 |
| **P4** | `GraceHomeUiState` 新增字段的落点与形态 | (A) D8 自己加；(B) **交 D1（UiState 契约收口）统一加** | **(B)** —— 需与 d1-uistate 约定：**1 个枚举** `notificationBridgeStatus: NotificationBridgeStatus`（`PermissionRequired/Connecting/Ready/Stale/Error`，见附录 A.4）替代原设计的 3 个 Boolean（`notificationIcons` 仍需保留为 `Map<String, ImageBitmap>`）。⚠️ **不要用 Boolean 对**：G4 要求 `Stale`（NLS 解绑）与 `PermissionRequired`（真无权限）必须可区分 |
| **P5** | `ShortcutsFoldersSettings` 的 5 个新 boolean + `NotificationIndicator`/`IndicatorStyle` 归谁 | (A) D8；(B) **D11**（设置 5 落点） | **(B)** —— 5 落点铁律（契约 §2）+ 与 D11 避免抢同一文件；D8-3 用上游默认值，D8-4 再接 |
| **P6** | wire 信封破坏性变更是否接受 | (A) 接受 `{meta, apps}` + 解码双分支；(B) 保持 JSONArray，meta 走独立广播 | **(A)** —— meta 与快照必须原子（`conn=false` 与 items 同包），独立广播会乱序 |
| **P7** | D8-4（指示器/外观 ~900 行）是否从 D8 主批剥离 | (A) 留在 D8；(B) **剥离独立排期** | **(B)** —— 动 `ShortcutsFoldersSettings` + `LauncherComponents`（深分叉）+ `ItemIconStore`，与 D11 强冲突；剥离后 D8 主批收敛到 ~1430 行、风险可控 |
| **P8** | D8-3 是否必须等 D6 完整落地 | (A) 等；(B) **只等"最小挂载点"（现有 `ShortcutPopup` 可用即可）** | **(B)** —— 需 d6 负责人确认现有 `ShortcutPopup` 是否已具备 `maxListHeight`/IME inset 等价能力；若无则请 D6 先提供 shim |

---

## 偏离分类（契约允许的两类）

### 上游行为必须 1:1 复现（不得改）

- `AppNotificationAction` / `NotificationReplyInput` / `NotificationSuggestedReply` / `NotificationProgress` / `NotificationProgressSegment` / `NotificationProgressPoint` 全部字段与默认值
- `notificationInteractions()` 的 id 生成规则（`"$id:${intent.hashCode()}:${input?.resultKey.orEmpty()}"`）、`take(16)` / `take(8)` / `distinct`、`useAssistant` 优先级（app suggestions > assistant）、`dataOnlyRemoteInputs` 排除规则
- `performAction()` 的全部校验顺序与 `NotificationActionResult` 三态语义
- `RemoteInput.addResultsToIntent` + `setResultsSource(SOURCE_CHOICE / SOURCE_FREE_FORM_INPUT)` + `FLAG_RECEIVER_FOREGROUND` + `mediaPlayerLaunchOptions().toBundle()`
- `publish()` 的 revision bump 规则（`sameTargets` 不变则 revision 不变）
- `NotificationProgressIndicator` 的 `color(0) → tint` 语义、`styledByProgress` 分段 alpha（`.28f` / `.4f`）、RTL 处理
- `NotificationPopupItem` 的 UI 结构、手势、`feedback` / `replied` / `unlocking` 状态机、`requestDismissKeyguard` 回调链
- `AppIcon(app, size = 36.dp)` 回落（M6）

### 模块架构导致的必要偏离（须在 PORTING.md 记录根因）

| # | 偏离 | 根因 | 位置 |
| --- | --- | --- | --- |
| D1 | `onAction` 同步 → **suspend + 回执 + 超时** | 契约 §1.3：PendingIntent/RemoteInput 不可跨进程，执行结果必须异步回传 | `NotificationPopupItem.kt`（新移植文件，1 处） |
| D2 | `rememberNotificationImage(notification.icon)` → **`rememberNotificationImage(notification.key)`**（宿主 side-table） | `Icon` 不可序列化（§1.3） | `NotificationPopupItem.kt:74`、`NotificationProgressIndicator.kt:60-62` |
| D3 | 弹层关闭时机：`opensActivity && Sent` 由同步改为**收到回执后** | 回执异步 | `ShortcutPopup` 挂载点 |
| D4 | 解锁链：模块权威判 `isDeviceLocked`，宿主 `requestDismissKeyguard` | 模块进程无前台 Activity；PendingIntent 在模块 | 双向时序（Q1.4） |
| D5 | 快照新增 `meta` 信封 + `ih` + `icons` 索引 + `EXTRA_ICON_BLOB` | 跨进程需感知 NLS 绑定态（§1.1 G4）与图标字节（§1.3） | `BridgeContract.kt` |
| D6 | `performAction` 之前插入 **rid 去重 + 1500ms 内容去重** | 广播可重投/双击；上游同进程无此面 | `AppNotificationStore.performAction` 外层（不改上游函数体） |
| D7 | 快照限幅新增 3 个图标常量；`act[]`/`sg[]` 计入 192KB | 广播 binder 1MB（`BridgeContract.kt:138-140` 实测） | `BridgeContract.kt` |
| D8 | 宿主 `refreshMediaAccess()` 改用 `PermissionGate.notificationAccessReady()` | **G1**（F1 现存违规修复） | `BridgeInbox.kt:78-84` |

---

# 附录 A：通知能力的权限门禁完整链路（G1~G7 逐条落地）

> 本附录回应 User 2026-12-07 拍板要求：**杜绝「有权限结果开启功能还是需要权限」**。
> 契约 §1.1 G1~G7 逐条对应；每条给出「判定在哪一侧 / 权威函数 / 宿主侧代码路径 / 反模式禁令」。

## A.0 门禁链路总览（端到端）

```
【系统层】Settings.Secure["enabled_notification_listeners"]  ← NMS 授权变更时同步维护（唯一真值）
   │
   ├──▶ 宿主进程（任意进程可读，无 binder 守卫）
   │      PermissionGate.notificationAccessReady(ctx)   ← G1/G3 唯一权威
   │      └─ false → NotificationBridgeStatus.PermissionRequired
   │      └─ true  → 继续看快照信封
   │
   └──▶ 模块进程（NLS 绑定态）
          MediaNotificationListener.onListenerConnected / Disconnected
          └─ 快照信封 meta.conn  ← G2 跨进程回传
          └─ meta.conn=false → NotificationBridgeStatus.Stale
```

**判定分层原则**：
- **「有没有权限」= 宿主直读 `Settings.Secure`**（不依赖 IPC，不会因模块进程死而误判）
- **「数据新不新鲜」= 模块经快照信封 `meta.conn` 回传**（G2）
- 两者**正交**，必须分离（G4）—— 静默 false 与"真无权限"不可区分是历史事故根因

---

## A.1 G1：能力判定在哪一侧

### 结论

| 能力 | 判定进程 | 权威函数 | 宿主侧代码路径 |
| --- | --- | --- | --- |
| 通知使用权（能否用通知功能） | **宿主**（直读全局键） | `PermissionGate.notificationAccessReady(Context)` | `app/src/main/java/com/homemode4miui/PermissionGate.java:43-63` |
| 通知内容（actions / progress / 图标） | **模块 App**（NLS 回调） | `MediaNotificationListener` → `appNotifications` | 经 `ACTION_NOTIFICATIONS` 快照 |
| 动作执行（`PendingIntent.send` / `RemoteInput`） | **模块 App** | `AppNotificationStore.performAction` | 经 `NOTIFICATION_ACTION` 命令 |
| NLS 绑定态（数据新鲜度） | **模块 App** | `mediaNotifications.state.value.connected` | 经快照 `meta.conn` |

### 宿主侧判定代码路径（唯一允许的写法）

```
宿主进程 com.miui.home
  GraceHomeViewModel.refreshNotificationStatus()        // 新增（替代 refreshMediaAccess 的通知部分）
    └─ BridgeInbox.refreshNotificationStatus()
         └─ PermissionGate.notificationAccessReady(application)   ← 读 Settings.Secure 全局键
              ├─ 5s TTL 缓存（NOTIF_TTL_MS = 5000）
              ├─ 正则精确段匹配 "(^|:)[^:]*com\\.homemode4miui/"（防 "xx.com.homemode4miui/" 撞包）
              └─ 读失败 → ModLog.e + granted=false（**必须留痕**，不是静默）
```

### 禁止项（红线，违反即历史事故重演）

| 禁止 | 原因 |
| --- | --- |
| ❌ 宿主调 `NotificationManager.isNotificationListenerAccessGranted(MediaAccess.component(ctx))` | 该 API 有 `checkCallerIsSystemOrSameApp` 守卫，只能查**自己包**的 component；宿主（`com.miui.home`）查模块 component 恒 `SecurityException` → false。**历史事故「宿主侧未读到通知使用权 Toast」的根因**（`PermissionGate.java:36-41` 实测注释） |
| ❌ 宿主调 `MediaAccess.isGranted(ctx)` | 同上（`data/media/MediaAccess.kt:13-15` 内部就是该 API），**只在模块进程合法** |
| ❌ 宿主把「收到快照」当作「有权限」的唯一依据 | 模块进程死后宿主收不到快照，会误判为"无权限"→ 反复索要权限 |
| ❌ 宿主把「有权限」当作「数据可用」 | 权限在但 NLS 被 MIUI unbind 时，宿主会显示陈旧数据 |

### 现存违规（**D8-0 必修**）

`app/src/main/java/com/homemode4miui/grace/BridgeInbox.kt:78-84`：
- **违规 1（G1）**：宿主调 `isNotificationListenerAccessGranted(MediaAccess.component(application))` → 恒 false → `hasMediaAccess` 永假 → 授权引导 UI 永久误报"未授权"（`GraceLauncherRoute.kt:1142` `if (enabled && !state.hasMediaAccess) openMediaAccessSettings()`）。
- **违规 2（G4）**：`runCatching { ... }.getOrDefault(false)` 把 `SecurityException` 静默吞成 false —— 与"真无权限"不可区分。
- **修法**：改为 `PermissionGate.notificationAccessReady(application)`；`PermissionGate` 增 `notificationAccessReady(ctx, force)` 重载（`onHostResumed` / `ContentObserver` 回调时绕过 5s TTL）。

---

## A.2 G2：已授权状态必须能跨进程回传

| 状态 | 跨进程通道 | 宿主读取方式 |
| --- | --- | --- |
| 通知使用权 | **无需通道**（宿主直读 `Settings.Secure`） | `PermissionGate.notificationAccessReady()` |
| NLS 绑定态（`conn`） | 快照信封 `meta.conn` | `ACTION_NOTIFICATIONS` 的 `EXTRA_JSON` |
| 快照时间戳 | 快照信封 `meta.at`（模块 `elapsedRealtime`） | 同上 |
| 动作执行结果 | 回执广播 `ACTION_NOTIFICATION_RESULT` | `res` 字段 |

**与既有模式对齐**：`KEY_ROOT_READY` / `KEY_AUTOSTART_READY` 是"模块写宿主 SP 标志"模式（root/自启只能模块进程探测）；通知使用权**不需要**这个模式，因为 `Settings.Secure` 全局键任意进程可读 —— 这是通知链路相对 root/自启的**优势**，必须利用它（避免"模块进程死 → 宿主误判无权限"）。

---

## A.3 G3：单一权威判定函数

| 能力 | 唯一权威 | 禁止 |
| --- | --- | --- |
| 通知使用权 | `PermissionGate.notificationAccessReady()` | 禁止在 `BridgeInbox` / `GraceHomeViewModel` / `GraceLauncherRoute` 各自再写一遍 `Settings.Secure` 读取 |
| 通知内容可用性 | `MediaNotificationListener`（模块） | 禁止宿主自查 |
| 动作可执行性 | `AppNotificationStore.performAction`（模块） | 禁止宿主预判"能不能发"（除 `isDeviceLocked` 预判外，见 Q1.4） |

**D8 新增能力位一律复用 `PermissionGate.notificationAccessReady()`**，不引入第二套判定。

---

## A.4 G4：权限状态必须进 UI 状态 —— 显式枚举（禁止静默 false）

### 新增状态枚举（参照 `ScheduleStatus` 模式）

`ScheduleStatus` 现有定义：`app/src/main/java/com/galaxyrio/gracelauncher/ui/LauncherUiState.kt:54-59`（`PermissionRequired / Loading / Ready / Error`）。D8 照此定义宿主侧状态：

```kotlin
/** 宿主侧通知桥状态（GraceHomeUiState 字段）。五个状态语义互斥，禁止折叠成 Boolean。 */
enum class NotificationBridgeStatus {
    /** Settings.Secure 无模块 component —— 真无权限。UI 隐藏通知弹层 + 预览。 */
    PermissionRequired,
    /** 权限在，但尚未收到任何快照（首次挂载 / SNAPSHOT_REFRESH 在途）。UI 显示骨架/空态。 */
    Connecting,
    /** meta.conn == true —— 数据新鲜，动作可执行。 */
    Ready,
    /** meta.conn == false —— NLS 被 MIUI unbind。保留最后快照，动作区置灰（点了必失败）。 */
    Stale,
    /** 快照/回执解码失败、桥异常。保留上一份快照 + ModLog.e，不清行不崩。 */
    Error,
}
```

### 状态转移

```
                     ┌── Settings.Secure 无模块 component ──▶ PermissionRequired
                     │
（挂载）──▶ Connecting ── 收到快照 meta.conn=true ──▶ Ready
                     │                              │
                     │                              ├─ 收到 meta.conn=false ──▶ Stale
                     │                              └─ 解码失败 ──▶ Error
                     │
                     └── 解码失败 ──▶ Error

PermissionRequired ── 用户重新授权（ContentObserver / onHostResumed 探测）──▶ Connecting ──▶ Ready
Stale ── notif7 自愈链重绑成功（模块 onListenerConnected → conn=true 快照）──▶ Ready   ← G6 自动恢复
Stale ── 超过 STALE_HIDE_AFTER_MS(5min) 仍无 conn=true ──▶ 保留行但动作区隐藏（不空白）
Error ── 下一次快照解码成功 ──▶ Ready
```

### 五个状态各自的 UI 表现（G5：降级不崩不空白）

| 状态 | 通知弹层 | 收藏行/抽屉行预览 | 动作/回复/建议回复 | 进度条 |
| --- | --- | --- | --- | --- |
| `PermissionRequired` | **整体不渲染** | 隐藏（`showsNotification` 已由 settings 驱动） | — | — |
| `Connecting` | 渲染骨架（不闪） | 隐藏 | 置灰 | 置灰 |
| `Ready` | 正常 | 正常 | 可用 | 可用 |
| `Stale` | **保留行**（不清） | 保留（标记过期） | **置灰**（`interactive=false`） | 保留显示但置灰 |
| `Error` | **保留上一份快照**（不清行） | 保留 | 置灰 | 保留 |

### 反模式禁令（**现存 3 处必须修**）

| # | 位置 | 反模式 | 后果 | 修法 |
| --- | --- | --- | --- | --- |
| **AP1** | `BridgeInbox.kt:79-82` | `runCatching { isNotificationListenerAccessGranted(...) }.getOrDefault(false)` | `SecurityException` 与"真无权限"不可区分；且违反 G1 | 换 `PermissionGate.notificationAccessReady()`，失败落 `ModLog.e` |
| **AP2** | `GraceBridgeReceiver.kt:39-43` | `runCatching { decodeNotifications(json) }.getOrDefault(emptyMap())` | **解码失败被当成"真没有通知"→ 宿主静默清空所有通知行**（用户视角 = 通知凭空消失） | 改为返回 `Result`；失败 → `NotificationBridgeStatus.Error` + **保留上一份快照** + `ModLog.e` |
| **AP3** | `BridgeContract.kt:167-191` | `decodeNotifications` 内部 `runCatching { ... }.getOrDefault(emptyMap())` | 同 AP2，且**丢掉失败原因** | 返回 `Result<Map<...>>` 或带 `error` 字段的解码结果；调用方必须能区分"空快照"与"解码失败" |

**铁律**：`emptyMap()` 只能表示"模块明确告知没有通知"，**永远不能**表示"我解码失败了"。

---

## A.5 G5：NLS 被 MIUI 强制 unbind 的感知（不能陈旧、不能空白、不能崩）

### 问题

现状（`GraceBridgeEngine.kt:194-201`）：`onListenerDisconnected()` 只清指纹 + `ensureListenerBound()`，**不发任何广播**。`keepDisplay=true`（授权仍在，MIUI 省电解绑）时宿主保留最后已知行且**永远不知道已过期** → 用户点动作必然失败 → 用户以为"功能坏了"。

### 方案（三层）

| 层 | 机制 | 触发 |
| --- | --- | --- |
| **① 主动告知** | 模块 `onListenerDisconnected` **新增一次 `ACTION_NOTIFICATIONS` 广播**，`meta.conn = false`，items 按 `keepDisplay` 保留或清空 | NLS 解绑即刻 |
| **② 被动兜底** | 宿主 `onHostResumed()`（`BridgeInbox.kt:196-220`）回前台发 `SNAPSHOT_REFRESH` 拉全量；模块 `refreshSnapshots()` 重新 publish（`conn` 反映当前真实绑定态） | 回桌面 / 挂载 |
| **③ 超时降级** | 宿主记录 `lastSnapshotAt`（模块 `meta.at`）；`Ready/Stale` 状态下超过 `STALE_HIDE_AFTER_MS = 5 min` 无新快照 → 动作区隐藏（**行仍保留**，不空白） | 定时/回前台检查 |

### 为什么不能用「超时自动清行」

MIUI 省电解绑是**常态**（notif7 自愈链会重绑）。若超时清行，用户会看到通知"闪一下全没了"再回来 —— 比保留陈旧行更糟。**保留行 + 置灰动作**是正确的降级（G5）。

### 与 notif7 自愈链的关系

`GraceBridgeEngine` 已有：① 断连即刻 `requestRebind`；② 30s 看门狗；③ 连续 3 次无效 → component toggle（disable→enable, `DONT_KILL_APP`）强制系统重绑。**D8 不改动这条链**，只在链的两端加状态可见性：模块端发 `conn=false`，宿主端落 `Stale`。

---

## A.6 G6：权限恢复后自动生效（无需重新开关）

### 参照的解耦设计

`PermissionGate.java:20-22`：`customModeAllowed = 通知授权 && root 就绪 && 自启就绪`，**第四模式开关（SP 标志）与 `allowed` 解耦** —— SP 记住用户意愿，`allowed` 决定是否实际生效；权限补齐后无需重新开关，自动恢复（`MainHook.java:614/637`：`on && PermissionGate.customModeAllowed(c)`）。

### D8 的对应设计

| 层 | 存什么 | 作用 |
| --- | --- | --- |
| **意愿层（SP / Room，不变）** | `shortcutsFolders.enabled`、`notificationActions`、`notificationDirectReply`、`notificationSuggestedReplies`、`notificationProgress`、`widerNotificationDetails` | 用户想不想显示通知/动作/回复/进度。**权限撤销时绝不改写这些值** |
| **能力层（实时，不落盘）** | `NotificationBridgeStatus` | 决定功能是否实际生效 |

**渲染判定**：`显示 = 意愿层 && (status == Ready || status == Stale)`；`动作可点 = 意愿层 && status == Ready`。

### 恢复链（撤销 → 恢复，全程零用户操作）

```
① 用户在系统设置关掉通知使用权
   Settings.Secure 变更
     ├─ 宿主 ContentObserver（新增）→ refreshNotificationStatus(force=true)
     │    → PermissionRequired → 弹层隐藏 / 预览隐藏（意愿层 SP 不动）
     └─ 模块 NLS onListenerDisconnected
          MediaAccess.isGranted() == false → keepDisplay = false
          → disconnected(keepDisplay=false) → publish 空 → 引擎发快照 {conn:false, apps:[]}
          → 宿主清行（真失效语义）

② 用户重新打开通知使用权
   Settings.Secure 变更
     ├─ 宿主 ContentObserver → refreshNotificationStatus(force=true)
     │    → granted=true → status = Connecting
     │    → 发 SNAPSHOT_REFRESH（加速；见下方"够用性分析"）
     └─ 系统自动重绑 MediaNotificationListener（manifest 静态声明 service）
          → onListenerConnected → GraceBridgeEngine.start() → appNotifications.connected(activeNotifications)
          → publish → 引擎 observe collect → 广播 {conn:true, apps:[...]}
          → 宿主 status = Ready → 弹层/预览/动作全部自动恢复
   ★ 意愿层 SP 从未被改写 → 无需用户重新开关任何功能开关 ✓
```

### `SNAPSHOT_REFRESH` 够用性分析（**结论：够用作加速，不能作唯一依赖**）

| 场景 | `SNAPSHOT_REFRESH` 是否有效 | 实际恢复源 |
| --- | --- | --- |
| 模块进程存活、NLS 已重绑 | ✅ 有效（动态注册的 `GraceCommandReceiver` 收到命令 → `refreshSnapshots()` 清指纹重发） | 命令 |
| **模块进程已被 MIUI 杀死** | ❌ **无效** —— `GraceCommandReceiver` 是 `GraceBridgeEngine.start()` 里**动态注册**的（`GraceBridgeEngine.kt:94-104`，因 manifest 静态注册被 MIUI 省电拦截才改动态），进程死则 receiver 不存在，命令静默丢失 | **NLS 重绑**（系统行为）→ `onListenerConnected` → `GraceBridgeEngine.start()` → `appNotifications.connected()` → publish → 引擎 observe 发快照 |
| 权限在但 NLS 未绑定（系统懒绑定） | ⚠️ `refreshSnapshots()` 内会调 `ensureListenerBound()`（`GraceBridgeEngine.kt:299`）→ 触发 `requestRebind` / component toggle | notif7 自愈链 |

**设计要求**：
1. 宿主**不得**把 `SNAPSHOT_REFRESH` 当作恢复的唯一触发；`Connecting` 状态必须有超时（`CONNECTING_TIMEOUT_MS = 3000`）→ 超时落 `Stale`（而非 `PermissionRequired`，因为权限确实在）。
2. 宿主 `ContentObserver`（监听 `Settings.Secure` 变更）+ 既有 `onHostResumed` 双通道刷新能力位。
3. 宿主在 `PermissionRequired → granted` 翻转时**主动发一次 `SNAPSHOT_REFRESH`**（加速路径），但状态机不依赖它。

---

## A.7 G7：新增权限需求核实（明确结论）

### 结论：**不需要任何新权限。G7 的 3 处改动中，manifest 与引导 UI 无需改；仅"宿主侧能力位读取"需新增。**

逐项核实依据：

| D8 新增能力 | 依赖的 API | 权限要求 | 证据 |
| --- | --- | --- | --- |
| 动作按钮（`actions`） | `StatusBarNotification.notification.actions` | 已在 `BIND_NOTIFICATION_LISTENER_SERVICE` 内 | 模块 manifest 已声明：`app/src/main/AndroidManifest.xml:73-79` |
| 回复（`RemoteInput`） | `Notification.Action.remoteInputs` / `dataOnlyRemoteInputs` / `allowGeneratedReplies` | 同上 | 同上 |
| `RemoteInput.addResultsToIntent` / `setResultsSource` | 公开静态 API | **无需权限** | PendingIntent 自带授权 |
| `PendingIntent.send(ctx, 0, fillIn, ..., mediaPlayerLaunchOptions().toBundle())` | 公开 API | **无需权限**（BAL options 由 PendingIntent 授权链承载） | 上游 `AppNotificationStore.kt:202` |
| `action.isAuthenticationRequired`（API 31） | `Notification.Action` 字段 | 同 NLS | — |
| `action.emphasisHint` / `EMPHASIS_PRIMARY`（API 37） | 同上 | 同 NLS | `compileSdk 37`（`app/build.gradle:10`）满足编译 |
| `action.isContextual` / `allowSystemGeneratedContextualActions`（API 29） | 同上 | 同 NLS | — |
| 智能回复/智能动作 | `NotificationListenerService.Ranking.smartActions` / `smartReplies` | 同 NLS | 模块已在用 `rankingMap.getRanking`（`MediaNotificationListener.kt:105-116`） |
| 进度条（`ProgressStyle`） | `notification.extras[EXTRA_TEMPLATE]` + `Notification.Builder.recoverBuilder`（API 36 守卫） | 同 NLS（读 extras + 公开 API） | 上游注释"Never inflate a RemoteViews or mutate the source" |
| 进度三图标 | `style.progressStartIcon/EndIcon/TrackerIcon` | 同 NLS | 本批降级不传（Q3.2） |
| 图标字节编码 | `Icon.loadDrawable(ctx)` + `Bitmap.compress` | **无需权限** | 模块进程内 |
| 解锁（`requestDismissKeyguard` / `isDeviceLocked`） | `KeyguardManager` 公开 API | **无需权限** | — |

### G7 三处改动清单

| # | 落点 | 是否需改 |
| --- | --- | --- |
| ① | 模块 `AndroidManifest.xml` 权限声明 | **无需改** —— `BIND_NOTIFICATION_LISTENER_SERVICE` 已在 `AndroidManifest.xml:76` |
| ② | 权限引导 UI（模块首页/设置页） | **无需改** —— 通知授权引导已存在（`MediaAccess.settingsIntent` + `GraceLauncherRoute.kt:1142`） |
| ③ | 宿主侧能力位读取 | **需新增** —— `NotificationBridgeStatus`（复用 `PermissionGate.notificationAccessReady()`，不新写判定逻辑） |

### 唯一需要留意的非权限前提

- `Notification.Builder.recoverBuilder(context, notification.clone())` 需要 **`context`** → 模块 `AppNotificationStore.connected()` 缺 `context` 形参（F8）→ **D8-0 补**（`MediaNotificationListener.kt:85` 调用点传 `applicationContext`）。这不是权限问题，是签名缺失。

---

## A.8 动作执行失败的显式回执与 UI 表现（禁止静默无反应）

### 失败原因 → 回执 → UI 完整映射

| # | 失败原因 | 模块侧判定点 | 回执 `res` | 宿主 UI 表现 | 上游对应 |
| --- | --- | --- | --- | --- | --- |
| 1 | 通知已被移除 | `entries[key]` 为空（`AppNotificationStore.kt:178`） | `Unavailable` | `grace_notification_action_failed` 文案；行随下一快照消失 | 1:1 |
| 2 | revision 已变（通知被更新） | `takeIf { it.display.revision == revision }` 失败 | `Unavailable` | 同上 | 1:1 |
| 3 | `actionId` 不存在 | `bindings.firstOrNull { it.display.id == actionId }` 为 null | `Unavailable` | 同上 | 1:1 |
| 4 | **PendingIntent 已 cancel** | `intent.send()` 抛 `CanceledException` → `runCatching` | `Unavailable` | 同上 | 1:1（上游 `getOrDefault(Unavailable)`） |
| 5 | 回复文本非法（空 / >4096 / 非选项且不允许自由输入） | `performAction` 校验（`:185-188`） | `Unavailable` | 同上 | 1:1 |
| 6 | `reply` 与 `input` 不匹配（有回复无输入 / 有输入无回复） | `:183` | `Unavailable` | 同上 | 1:1 |
| 7 | **NLS 已 unbind** | `entries` 保留但动作仍可能 `send()` 成功 | `Sent` 或 `Unavailable` | **宿主预防**：`status == Stale` 时动作区**预先置灰**，根本不让点 → 不存在"点了才失败" | 必要偏离（上游无此状态） |
| 8 | **命令广播丢失 / 模块进程死** | 无回执 | 宿主 **1200ms 超时** → `Unavailable` | 同 #1 文案 + `ModLog.e("notification action timeout rid=...")` | 必要偏离 |
| 9 | 设备锁屏 | `KeyguardManager.isDeviceLocked`（`:189-192`） | `UnlockRequired` | `grace_notification_unlock_required` + `requestDismissKeyguard` → 成功后新 rid 重发 | 1:1 |
| 10 | 回执解码失败 | 宿主侧 | — | `Error` 状态 + `ModLog.e` + 动作区置灰（不崩） | 必要偏离 |
| 11 | 快照解码失败 | 宿主侧 | — | `Error` + **保留上一份快照**（不清行） | 必要偏离 |

### 铁律

1. **每一条失败路径都必须落到显式 UI 反馈**（`feedback` 文案），禁止"点了没反应"。上游 `NotificationPopupItem.finish()` 已有三态映射（`Sent → notification_reply_sent` / `Unavailable → notification_action_failed` / `UnlockRequired → notification_unlock_required`），D8 逐字保留。
2. **`replied` 标志只在收到 `Sent` 回执后置位**（上游 `finish(Sent, isReply=true)` 才 `replied = true`）→ `Unavailable` 时用户可重试。**禁止**在发出命令时乐观置 `replied = true`（否则失败后无法重试，与上游语义不符）。防双击用**独立的 in-flight `(key, actionId)` 集合**，不用 `replied`。
3. **超时必须存在**（1200ms）：无超时 = 命令丢失时 UI 永久转圈/无反应 = 用户以为功能坏了。
4. **失败必须留痕**：`ModLog.e` 打 `rid` / `key` / `rev` / `actionId` / `res`（**不打 `reply` 正文** —— 隐私红线 R6）。

---

# 附录 B：体验一致性（1:1 复现 vs 必要偏离）

> 回应 User 要求：「原生桌面一般的体验」= 通知弹层手感（下滑关闭 / 滑动回复 / 进度条动画 / 指示器样式）必须与上游 1:1。
> 契约只允许两类偏离：**上游行为必须 1:1 复现** / **模块架构导致的必要偏离**。

## B.0 前置事实：手势组件已就绪

`app/src/main/java/com/galaxyrio/gracelauncher/ui/components/SwipeDismissContainer.kt` 已于 2026-12-07 由 D3 组件层同步到上游 v1.3.1（文件头注："手势整体重写，弃用 Material3 SwipeToDismissBox，改用 DismissDragPhysics 的「阻尼 → 弹簧脱手 → 1:1 手指跟踪」三段式手感"），**签名与上游完全一致**：

`itemKey / onDismiss / modifier / enabled / canDismiss / swipeLeft / swipeRight / onSwipe / resistance / thresholdDp / backgroundColor / contentColor / clipContent / content`

→ **D8-3 可 1:1 移植 `NotificationPopupItem.kt:232-238` 的 `SwipeDismissContainer(Triple(key, revision, settings.insideGestures), ...)` 调用，无需任何适配。**

⚠️ **协调点（D5）**：该文件有两处 D5 待办 —— `:14` 与 `:190` 注释「上游此处为 `FontShadowText as Text` / `WithoutFontShadow { Text(...) }`」。D8-3 的 `NotificationPopupItem` 大量使用 `com.galaxyrio.gracelauncher.ui.theme.FontShadowText as Text`（上游 `:54`），**需与 d5-fontshadow 确认 `FontShadowText` 就绪时间**，否则 D8-3 只能暂用原生 `Text`（观感差异 = 文字阴影缺失）。

## B.1 必须 1:1 复现的手感清单（不得改）

### 下滑关闭 / 左右滑动回复

| 项 | 上游位置 | 要求 |
| --- | --- | --- |
| 三段式手感（阻尼 → 弹簧脱手 → 1:1 手指跟踪） | `SwipeDismissContainer`（已同步） | 参数 `resistance = dismissResistance`（来自 `uiState.settings.dismissResistance`）、`thresholdDp = dismissThresholdDp` **必须从设置传入**，不得硬编码 |
| `itemKey = Triple(notification.key, notification.revision, settings.insideGestures)` | `NotificationPopupItem.kt:232` | 1:1（revision 变化即重置手势，防"进程死后恢复的偏移量误删新通知"） |
| `enabled = interactive`（`gesturesEnabled && !unlocking`） | `:232-234` | 1:1 —— **解锁中禁用全部手势** |
| `canDismiss = notification.canDismiss` | `:234` | 1:1 —— 不可清除的通知滑动时消耗事件但不 dismiss（"Also consume non-clearable swipes, so they cannot turn into a message tap"） |
| `swipeLeft/swipeRight = resolveGesture(...).cardSwipe()` | `:235-236` + `:241-246` | 1:1 —— `DismissNotification/DismissFirstNotification → CardSwipeAction.Dismiss`；`DismissAllNotifications/OpenFirstNotification → CardSwipeAction.Activate` |
| `onSwipe = { right -> performGesture(...) }` | `:237` | 1:1 |
| 回复框打开时**禁用滑动容器**（防文本选择/光标拖拽冲突） | `:231` `if (replyTarget != null) Box(...) { body() } else SwipeDismissContainer(...)` | **1:1（关键手感）** —— 注释："Keep text selection and cursor drags out of the card's horizontal dismiss recognizer" |
| 双击手势 `PopupGesture.DoubleTap` | `:134-137` | 1:1（仅 `replyTarget == null` 时可用） |
| 卡片形状/内边距 `RoundedCornerShape(18.dp)` + `padding(12.dp)` | `:131-132` | 1:1 |
| `animateItem()` 列表增删动画 | `ShortcutPopup.kt:272` | 1:1 |
| 滑走背景文案 `notification_dismiss` + `ms_close` 图标 | `SwipeDismissContainer.kt:79/193` | 1:1 |

### 回复输入

| 项 | 上游位置 | 要求 |
| --- | --- | --- |
| 自动聚焦 + 弹软键盘 `focus.requestFocus(); keyboard?.show()` | `:262` | 1:1 |
| IME 弹出时 `bringIntoView()` | `:263` `LaunchedEffect(ime) { if (ime > 0) bringIntoView.bringIntoView() }` | **1:1（关键手感）** —— 否则输入框被软键盘遮挡 |
| `OutlinedTextField` minLines=2 / maxLines=4 / `RoundedCornerShape(16.dp)` | `:265-267` | 1:1 |
| `KeyboardOptions(capitalization = Sentences, imeAction = Send)` + `KeyboardActions(onSend)` | `:268-269` | 1:1 |
| `draft.take(4096)` 输入限长 | `:220` | 1:1（与 `performAction` 的 4096 校验对齐） |
| `BackHandler(replyTarget != null) { closeReply() }` | `:98` | 1:1 |
| 建议回复 `editBeforeSending` → 预填 draft + 进编辑态 | `:178-180` | 1:1 |
| `closeReply()` = 清 `replyId` + `focusManager.clearFocus()` + `keyboard?.hide()` | `:86-90` | 1:1 |
| `enabled = interactive && !replied` | `:219` | 1:1 |
| 发送按钮 `FilledIconButton(enabled = enabled && value.isNotBlank())` | `:272` | 1:1 |

### 进度条动画

| 项 | 上游位置 | 要求 |
| --- | --- | --- |
| `indeterminate` → `LinearProgressIndicator`（M3 动画） | `NotificationProgressIndicator.kt:55-56` | 1:1 |
| 非 styled → `LinearProgressIndicator(progress = { progress.fraction })` | `:57-58` | 1:1（M3 新版 lambda 签名） |
| styled → `Canvas` 手绘分段 + 圆点 | `:68-102` | **1:1（不得简化）** —— 含 `styledByProgress` 的 `.28f` / `.4f` alpha 分支、`gap = 1.dp`、`height = 6.dp`、圆点 `5.dp` |
| `color(0) → MaterialTheme.colorScheme.primary`（0 = 用主题色，非透明） | `:76` | **1:1（语义关键）** |
| RTL 处理 `rtl = LocalLayoutDirection.current == LayoutDirection.Rtl` | `:65/72` | 1:1 |
| tracker 图标偏移 `(maxWidth - 24.dp) * progress.fraction` | `:104` | 1:1（若 Q3 决定不传 tracker，则走 `tracker == null → drawCircle(tint, 5.dp, ...)` 分支，同样 1:1） |
| 无障碍 `progressBarRangeInfo` / `contentDescription` | `:50-54` | 1:1 |

### 指示器样式（D8-4）

| 项 | 上游位置 | 要求 |
| --- | --- | --- |
| `NotificationIndicator` 集合（`Dot`/`Outline`/`Shade`）+ `NotificationIndicatorStyle` | `NotificationIndicators.kt`、`ShortcutsFoldersSettings.kt:13-54` | 1:1 |
| `dotOutlineShape()`（`IconShape` → `GenericShape`） | `NotificationIndicators.kt:52-60` | 1:1 |
| 计数徽标 `showCount` / `useAppColor` / `shadeOpacity` | `:63/83/111` | 1:1 |
| `NotificationShadeBlurSurface`（`CINNAMON_BUN` 守卫 + `blurShadeBackground` + `shadeBlurRadius`） | `NotificationShadeBlur.kt:55-56` | 1:1（含 API 守卫） |

### 外观 / 文本

| 项 | 上游位置 | 要求 |
| --- | --- | --- |
| `NotificationTextLocation.Popup` 的 `displayStyle` | `NotificationPopupItem.kt:144-145/250-251` | 1:1（需 `NotificationTextAppearance.kt` 就绪） |
| `notificationTime(notification.postedAt)` 相对时间 | `:146` | 1:1（模块已有 `notification_now/minutes/hours/days` string） |
| `header()` 的 `isTitleRedundant` 判定 | `:285-287` | 1:1 |
| `forDisplay(reduceRepeatedSenders)` 双投影 | `:73` | 1:1 |
| `emphasized` → `Button` vs 普通 `Box` 文字按钮 | `:202-212` | 1:1（含 `minWidth/minHeight = 48.dp` 触控目标） |
| 语义化颜色（M5） | 全文 | 1:1，禁硬编码 |
| 图标回落 `AppIcon(app, size = 36.dp)`（M6） | `:140` | 1:1 |

## B.2 模块架构导致的必要偏离（仅这 8 项，须在 PORTING.md 记根因）

| # | 偏离 | 根因（契约条款） | 手感影响 | 缓解 |
| --- | --- | --- | --- | --- |
| **D1** | `onAction` 同步 → **suspend + 回执 + 1200ms 超时** | §1.3 PendingIntent/RemoteInput 不可跨进程 | 点击后 ~50–200ms 才出现"已发送"文案 | 超时兜底 + in-flight 置灰（避免重复点击）；`replied` 仍只在 `Sent` 后置位（保 1:1 重试语义） |
| **D2** | `rememberNotificationImage(notification.icon)` → `rememberNotificationImage(notification.key)` | §1.3 `Icon` 不可序列化 | 无（宿主侧 `ImageBitmap` 渲染等价） | 字节缺失/超预算/解码失败 → 回落 `AppIcon(app, 36.dp)`（上游 `icon == null` 同款分支） |
| **D3** | `opensActivity && Sent` → 弹层关闭由同步改为**收到回执后** | 回执异步 | 弹层关闭延迟 ~50–200ms | 仅此一处；`onOpen`（`canOpen`）仍走已有 `NOTIFICATION_OPEN` 命令，行为不变 |
| **D4** | 解锁链：模块判 `isDeviceLocked`（权威）+ 宿主 `requestDismissKeyguard` | §1.3 + 模块进程无前台 Activity | 多一次 IPC 往返（~50–200ms） | 宿主**预判** `isDeviceLocked` 命中时直接走解锁链，省一次往返 |
| **D5** | 快照新增 `meta` 信封 + `ih` + `icons` 索引 + `EXTRA_ICON_BLOB` | §1.1 G4（显式状态）+ §1.3（Icon 字节） | 无（对用户不可见） | 解码端数组/对象双分支兼容 |
| **D6** | `performAction` 外层插入 **rid 去重 + 1500ms 内容去重** | 广播可重投 / 用户双击 | 无（防重复回复） | 去重命中**回放缓存回执**，不重复 `send()` |
| **D7** | 快照限幅新增 3 个图标常量（8 个 / 24KB / 128KB） | 广播 binder 1MB（`BridgeContract.kt:138-140` 实测） | 极端场景（>8 个通知有图标）部分通知回落 `AppIcon` | 按 `postedAt` 新→旧优先；打点监控丢图标率 |
| **D8** | 宿主 `refreshMediaAccess()` → `PermissionGate.notificationAccessReady()` + `NotificationBridgeStatus` | **§1.1 G1/G4**（F1/AP1/AP2/AP3 现存违规修复） | **改善**（不再误报"未授权"） | — |

### 明确**不是**允许偏离的（伪优化，禁做）

| 禁止 | 原因 |
| --- | --- |
| ❌ 简化 `NotificationProgressIndicator` 的 Canvas 分段绘制为单一 `LinearProgressIndicator` | 上游 1:1 行为，非架构必需 |
| ❌ 回复框打开时仍允许左右滑动关闭 | 上游 `:231` 明确为防文本选择冲突，是手感的一部分 |
| ❌ 用 `replied = true` 乐观置灰代替 in-flight 集合 | 会破坏上游 `Unavailable` 可重试语义 |
| ❌ 硬编码 `resistance` / `thresholdDp` | 必须从 `uiState.settings` 传入（1:1） |
| ❌ 失败时静默无反应 / 只打日志不显示文案 | 违反 A.8 铁律 |
| ❌ 解码失败时清空通知行 | 违反 G5（AP2/AP3 现存反模式） |
| ❌ 超时后自动清行 | MIUI 解绑是常态，清行会造成"通知闪一下全没"（A.5） |
| ❌ 进度三 icon 本批"顺手"传 | 会击穿图标预算（Q3.2），且非体验关键 |
| ❌ 把 `NotificationBridgeStatus` 折叠成 `Boolean` | 违反 G4（`Stale` 与 `PermissionRequired` 必须可区分） |

## B.3 手感验收清单（D8-3 交付前自检）

- [ ] 通知卡片左右滑动：三段式阻尼/弹簧脱手/1:1 跟踪，`resistance`/`thresholdDp` 来自设置
- [ ] 不可清除通知（`canDismiss=false`）滑动时消耗事件但不消失，且不会变成"点击打开"
- [ ] 回复框打开时左右滑动不触发关闭，文本可选择、光标可拖拽
- [ ] 软键盘弹出时输入框自动 `bringIntoView`，不被遮挡
- [ ] 发送后 `replied=true` 置灰；失败（`Unavailable`）时**可重试**
- [ ] 进度条：indeterminate 动画 / 普通进度 / styled 分段+圆点三种形态均正确；`color=0` 用主题色
- [ ] RTL 布局下进度条方向正确
- [ ] 图标缺失（超预算/解码失败）时回落 `AppIcon`，形状/缩放/主题化与收藏行一致（M6）
- [ ] 解锁中（`unlocking=true`）全部手势与按钮禁用
- [ ] 撤销通知使用权 → 弹层隐藏（不空白不崩）；恢复 → **无需任何操作**自动恢复
- [ ] NLS 被 unbind → 行保留、动作区置灰（不清行）；重绑 → 自动恢复可点
- [ ] 快照解码失败 → 保留上一份快照 + `ModLog.e`（不清行）
- [ ] 动作失败 11 种场景（A.8 表）均有显式文案反馈，无"点了没反应"
