# 桌面全量同步：子 agent 共享契约（强制）

> 建立于 2026-12-07。上游基线 **GraceLauncher v1.3.1**（tag 2026-12-05，versionCode 18）。
> 上游源码已解压在 `.workbuddy/upstream/x-v1.3.1/GraceLauncher-1.3.1/`（v1.3.0 在 `x-v1.3.0/`）。
> 本仓模块 grace 树：`app/src/main/java/com/galaxyrio/gracelauncher/`（197 个 .kt）
> 上游 grace 树：`.workbuddy/upstream/x-v1.3.1/GraceLauncher-1.3.1/app/src/main/java/com/galaxyrio/gracelauncher/`（281 个 .kt）
> 模块适配层：`app/src/main/java/com/homemode4miui/grace/`（宿主进程侧）

## 项目目标与已拍板决策

**总体目标（User 2026-12-07 定案）**：把上游 GraceLauncher 桌面**完整移植**到小米手机，让第四模式桌面拥有**原生桌面一般的体验**。

这意味着：
- 功能完整性优先 —— 不做"挑功能"，上游桌面有什么就同步什么（唯一例外：负一屏，见 §6）
- 体验一致性优先 —— 图标形状/缩放/主题化、动画手感、弹层拖拽、列表滚动都要与上游一致
- **零崩溃是底线** —— 宿主 `com.miui.home` 崩不得，一切外部调用必须降级

### 已拍板决策

| # | 决策 | 结论 | 日期 |
| --- | --- | --- | --- |
| 1 | 同步范围 | **桌面全量同步**（D1~D15），不挑功能 | 2026-12-07 |
| 2 | 负一屏（Widget Screen） | **不同步** —— 与原生负一屏（`com.miui.personalassistant` overlay）功能重合 | 2026-12-07 |
| 3 | **引入 `androidx.media3`** | ✅ **引入** —— D9 媒体播放器必需（随机播放 / 多会话）。依赖隔离在音乐链路，异常全 catch 不影响桌面 | 2026-12-07 |
| 4 | 通知链路 | 先出跨进程协议设计，再实施（D8） | 2026-12-07 |
| 5 | 编排方式 | 主 agent 分配 + 子 agent 并行实施；构建由主 agent 串行统一执行（并发 gradle 毁增量缓存） | 2026-12-07 |

### 批次总览与依赖

```
D1 契约收口 ──→ D2 首页契约切换 ──→ D3 组件层 ──┬─→ D4 时钟 ──→ D5 文字阴影
                                              ├─→ D6 弹层框架 ──→ D7 长按弹层 ──→ D8 首页通知
                                              ├─→ D9 媒体播放器（media3）
                                              └─→ D10 Widget 堆叠
D2 ──→ D11 首页设置项
D3/D6 ──→ D12 应用列表 + 搜索
D6 ──→ D13 日程面板 + 天气
D1/D2 ──→ D14 备份 + 长尾 ──→ D15 系统动作 + 平台层
```

**关键路径**：D1 → D2 → D3 → D6 → D7 → D8


## 0. 架构前提（必须理解，否则做错）

本模块是 **LSPosed/Magisk 模块**，跑在两个进程：

| 进程 | 包名 | 角色 | 权限模型 |
| --- | --- | --- | --- |
| **宿主** | `com.miui.home` | 渲染桌面 UI（Compose 跑在这里） | 宿主自己的权限；**不能**用模块的权限 |
| **模块 App** | `com.homemode4miui` | NLS / root / 跨进程桥 / 设置页 Activity | 模块 manifest 声明的权限 |

**关键推论**：任何需要特殊权限的能力（通知监听、使用情况访问、root、快捷方式宿主）**只能在模块 App 进程执行**，宿主进程拿不到。数据必须经 `GraceBridge`（广播 + provider）跨进程传递。

## 1. 权限/能力门禁铁律（最高优先级）

### 1.1 禁止「有权限却仍要权限」

**问题定义**：功能开关已开启、权限实际已授予，但代码仍判定"无权限"导致功能静默失效或反复索要权限。历史已踩过 3 次（见 §1.4）。

**强制规则**：

| # | 规则 | 说明 |
| --- | --- | --- |
| **G1** | **能力判定必须在权限所在的进程执行** | 宿主进程**绝不能**自己判 `NotificationManager.isNotificationListenerAccessGranted(模块component)` —— 该 API 有 `checkCallerIsSystemOrSameApp` 守卫，宿主查模块 component 恒 `SecurityException` → false。正确做法：读 `Settings.Secure["enabled_notification_listeners"]` 全局键（任意进程可读），见 `PermissionGate.notificationAccessReady()` |
| **G2** | **已授权状态必须能跨进程回传** | 模块 App 进程判定结果 → 经桥写宿主 SP 标志或快照字段 → 宿主只读标志。参照 `KEY_ROOT_READY` / `KEY_AUTOSTART_READY` / `hasMediaAccess` 模式 |
| **G3** | **每个能力必须有单一权威判定函数** | 禁止在多处各写一遍判定逻辑（会产生不一致）。已有权威源：`PermissionGate`（通知/root/自启）、`MediaAccess.isGranted()`（模块进程）、`UsageRepository.hasAccess()`、`ShortcutRepository.hasAccess()`、`SearchContacts.hasAccess()` |
| **G4** | **权限状态必须进 UI 状态，不得靠异常兜底** | 用显式状态枚举（`ScheduleStatus.PermissionRequired/Loading/Ready/Error` 模式），不要用 `runCatching{}.getOrDefault(false)` 静默吞掉 —— 静默 false 与"真无权限"不可区分 |
| **G5** | **无权限时必须降级而非崩溃或空白** | 宿主进程**零崩溃**是最高铁律。provider 不可用 / 权限被撤 → 返回空数据 + 状态标记，UI 显示占位或隐藏该行 |
| **G6** | **权限恢复后无需重新开关** | SP 记住用户意愿，能力位决定是否实际生效。参照 `customModeAllowed` 与第四模式开关解耦的设计 |
| **G7** | **新增权限必须同时改 3 处** | ① 模块 `AndroidManifest.xml` 声明 ② 权限引导 UI（模块首页/设置页） ③ 宿主侧能力位读取。漏任何一处 = "有权限但功能仍要权限" |

### 1.2 权限能力对照表

| 能力 | 权限 | 判定进程 | 权威判定 | 跨进程通道 |
| --- | --- | --- | --- | --- |
| 通知监听 | `BIND_NOTIFICATION_LISTENER_SERVICE` | 任意（读 Secure 全局键） | `PermissionGate.notificationAccessReady()` | 无需（宿主可直读） |
| 通知内容 | 同上 | **模块 App**（NLS 回调） | `MediaNotificationListener` | `ACTION_NOTIFICATIONS` 广播 |
| 媒体会话 | 同上 | **模块 App** | `MediaAccess.isGranted()` | `ACTION_MEDIA` 广播 |
| 使用情况访问 | `PACKAGE_USAGE_STATS` | **模块 App**（宿主被 MIUI 拒） | `UsageRepository.hasAccess()` | `PUSH_USAGE` 桥命令 |
| root | su | **模块 App**（su 探测） | `ModePrefs.isRootKeepAliveReady()` | 广播写宿主 SP |
| MIUI 自启动 | AppOps 10008 | **模块 App** | `ModePrefs.isAutoStartReady()` | 广播写宿主 SP |
| 快捷方式宿主 | `hasShortcutHostPermission()` | 宿主 | `ShortcutRepository.hasAccess()` | 无需 |
| 日历 | `READ_CALENDAR` | 宿主（provider 白名单） | `AgendaFeed` → `ScheduleStatus` | 无需 |
| 联系人 | `READ_CONTACTS` | 宿主 | `SearchContacts.hasAccess()` | 无需 |

### 1.3 跨进程不可传递对象（设计红线）

以下对象**不能**经广播/JSON 跨进程，方案设计时必须绕开：

| 对象 | 原因 | 正确做法 |
| --- | --- | --- |
| `PendingIntent` | Binder 不可跨进程传递 | 宿主只发 **标识符**（actionId / key），模块进程侧持有并 `send()` |
| `RemoteInput` | 同上 | 宿主发"回复文本 + actionId"，模块进程侧 `RemoteInput.addResultsToIntent()` |
| `Icon` / `Drawable` | 不可序列化 | 传 `ByteArray`（PNG/JPEG 编码），带字节限幅 |
| `MediaSession.Token` | Binder 对象 | 模块进程侧持有 controller，宿主只发命令字面量 |

### 1.4 历史踩坑（必须避免重犯）

| 事故 | 根因 | 教训 |
| --- | --- | --- |
| 宿主侧"未读到通知使用权" Toast | 宿主调 `isNotificationListenerAccessGranted(模块component)` → SecurityException | 用 `Settings.Secure` 全局键（G1） |
| P9e 使用时长恒空 | `refreshUsageRanking` 发 `REFRESH_USAGE` 给宿主，宿主无 `PACKAGE_USAGE_STATS` | 能力执行必须在权限所在进程（G1/G2） |
| 「常用应用」类别恒空 | 上游隐私开关 `DigitalWellbeingSettings.enabled` 默认 false → `refreshUsage` 直接 return，且该设置页未移植 | 门禁链上每个环节都要打通（G7） |

## 2. 新增设置字段：5 落点铁律

**任何新增设置字段必须同时改完 5 处，漏一处 = "设置页能改、桌面不变"**（已实锤 3 次）：

| # | 落点 | 文件 |
| --- | --- | --- |
| ① | 模型 data class | `data/LauncherSettings.kt`（模块侧）+ `grace/GraceHomeSettings.kt`（桌面 SP 模型） |
| ② | Room entity + 迁移 | `data/LauncherDatabase.kt`（`LauncherSettingsEntity` + `MigrationNXToNY`） |
| ③ | 模块 → 宿主 encode | `bridge/GraceSettingsBridge.kt`（`encodeRow` / `diffRow` / `applyDelta`） |
| ④ | 桌面 SP 模型 + KEY + load/save + Repository 三处映射 | `grace/GraceHomeSettings.kt` + `grace/settings/GraceSettingsRepository.kt`（`toEntity` / `seed` / `toGraceSettings`） |
| ⑤ | 适配层 | `grace/GraceLauncherUiStateAdapter.kt`（`toLauncherSettings()` + `toLauncherUiState()`） |

**第 ④⑤ 条最易漏** —— 前三条做完编译能过、设置页能改，但桌面恒读默认值。

**自检**：改完后 grep 该字段名，必须在上述 5 类文件中都出现。

## 3. 模块化适配原则

| # | 原则 | 说明 |
| --- | --- | --- |
| M1 | **上游文件原样保留，适配逻辑外置** | 上游 `.kt` 尽量逐字 take theirs；所有模块定制放适配层（`grace/`），不要往上游文件里塞 if-else |
| M2 | **深分叉文件用嫁接不用覆盖** | 模块有本地定制的文件（`AppRepository` / `ShortcutPopup` / `ItemIconStore` / `HomeScreen` / `LauncherDatabase`）必须逐块比对，禁止整文件覆盖 |
| M3 | **宿主适配集中在 3 个接缝** | ① `grace/GraceLauncherUiStateAdapter.kt`（状态适配）② `grace/GraceLauncherRoute.kt`（路由接线）③ `bridge/`（跨进程）。桌面 UI 文件内不应出现 `com.homemode4miui` 引用 |
| M4 | **新增 UI 文案必须独立 string 名** | 模块 string id 会撞宿主 `com.miui.home` 资源 id（历史：`R.string.cancel` = 0x7f0b002b = 宿主 `integer/config_itemShakeTime` → 按钮渲染成 "400"） |
| M5 | **语义化颜色，禁硬编码** | 用 `LocalLauncherAppearance.current.*` / `MaterialTheme.colorScheme.*` |
| M6 | **桌面图标必须走 AppIcon / LauncherAppRow** | 直接 `Image(bitmap)` 会绕过形状/缩放/主题化/字母回退 → 与收藏行不一致 |
| M7 | **宿主进程零崩溃** | 一切外部调用（provider / binder / 反射）全 `runCatching` + `ModLog`；失败降级不抛 |

## 4. 三方合并方法学（上游同步标准流程）

```bash
# 1. LF 归一化（工作区 CRLF / 上游 LF → 不归一化会整文件假冲突）
sed -i 's/\r$//' <文件>

# 2. 三方合并（需要 v1.2.4 基线作 base；无基线时用 diff 手工比对）
git merge-file -p --diff3 <模块版> <v1.2.4基线> <v1.3.1上游>

# 3. 逐文件校验（diff3 曾因路径错静默空写 104 文件两次）
#    - 非空
#    - 体积收缩保护（< 原 1/3 判异常）
#    - 无冲突标记（<<<<<<< / ======= / >>>>>>>）
```

**takeall 陷阱**：`merge-file` 的非冲突区仍含对侧变更 → 若判定"模块无独有声明"，直接 `git checkout HEAD` 保持模块版，不要盲目 take theirs。

**判定顺序**：先看模块相对基线有无「独有声明」→ 无则 take theirs，有则手工叠加。

## 5. 交付纪律

| 步 | 动作 |
| --- | --- |
| 1 | 侦察：`git ls-files` 确认文件是否已存在（踩过：覆盖了已有的 `LauncherUiState`） |
| 2 | 合并：按 §4 |
| 3 | **自检 5 落点**（§2）+ **权限门禁 G1~G7**（§1） |
| 4 | 构建：`./gradlew assembleRelease` 必须无 `e:` |
| 5 | 产物拷 `.build/out/HomeMode4Miui-v<versionName>-<versionCode>.apk` |
| 6 | 文档：`docs/PORTING.md` 记根因/修法/验证证据 |
| 7 | 提交：commit → tag → push（代理端口先 `env | grep -i proxy` 探测） |

**禁止事项**：
- 禁止写开机脚本（`/data/adb/service.d`、`post-fs-data.d`、`init.d`）—— 曾致整机反复重启
- 禁止在宿主进程做权限判定（G1）
- 禁止整文件覆盖深分叉文件（M2）
- 禁止新增硬编码颜色 / 复用宿主同名 string（M4/M5）

## 6. 范围排除（User 已定）

| 排除项 | 原因 |
| --- | --- |
| `ui/home/WidgetScreen.kt`(614) | 与原生负一屏（`com.miui.personalassistant` overlay）功能重合 |
| `ui/home/WidgetGridState.kt`(199) | 同上 |
| `ui/settings/WidgetScreenSettings.kt`(47) | 同上 |
| `data/WidgetScreen.kt`(108) | **模块已有，保留**（序列化兼容，无 UI 消费） |
