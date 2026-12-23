# 距离目标版本（上游桌面 v1.2.4）的剩余差距

> 整理日期：2026-12-20 · 基线：GraceLauncher **v1.2.4**（`GraceLauncher-src/`，versionCode 16，245 个 `.kt`）
> 模块：`app/src/main/java/com/galaxyrio/gracelauncher/`（257 个 `.kt`）+ 适配层 `com/homemode4miui/`
> 目标（User 定）：把上游桌面完整移植到小米手机，拥有**原生桌面一般的体验**
> 方法：三方只读审计并行（缺失文件分类 / 功能面真差距 / 设置项可用性复核），全部结论带 `文件:行号` 证据

---

## 0. 一句话结论

**v1.2.4 已基本对齐**：设置项 57 个字段全部 5 落点齐全且消费侧已闭环（12-08 遗留的 7 项 + 2 个死按钮已全部修好）；缺失文件 23 个里只有 **4 个是真差距**。
**剩余工作集中在「功能深度」而非「界面搬迁」**：高影响的真差距 6 项（Tasks.org 任务链路、详情面板动作 no-op、抽屉分组/排序、通知图标与桥状态、日程小部件草稿、应用重命名不生效），中影响 5 项，低优先 5 项。另有 8 项属 **1.3.x 增量 / 需决策**，不在 v1.2.4 目标内。

---

## 1. 现状快照（2026-12-20）

| 项 | 值 |
| --- | --- |
| 代码基线 | `HEAD = c0aad49`（P9e）；工作区**未提交**：95 文件改动 / +3779 行 / 64 个新建文件 |
| 构建 | `./gradlew assembleRelease` ✅ 成功（含 12-09 的日历桥回推方案） |
| 最新产物 | `.build/out/HomeMode4Miui-v2.9.187-usage-via-module-203.apk`（10.5 MB） |
| 铁律 | `ModalBottomSheet` 实际使用 0 · 错误 `com.galaxyrio.gracelauncher.R` import 0 · 宿主进程 G1 违规 0 · `renderKey` 指纹 6 处 · `LocalFontAssetContext` 三处链路完整 · WidgetScreen 三文件 0（§6 排除） |

---

## 2. 总览

### 2.1 文件面

| 分类 | 数量 | 说明 |
| --- | --- | --- |
| 上游有、模块无的文件 | **23** | 较 12-08 的 34 个已减少（D13/D8-3 补齐了一批） |
| └ A 有意排除 | 4 | 负一屏 3 文件 + `WeatherAppSettings`（只认小米天气） |
| └ B 架构等价（不缺） | 11 | `LauncherScreen` / `LauncherViewModel` / `LauncherAppTheme` / `WidgetSetupActivity` / `MainActivity` / `SettingsActivity` … |
| └ **C 真差距** | **4** | 见下（部分与功能面重复，已合并） |
| └ D 低优先体验优化 | 3 | `LauncherAppCache` / `PrivateAppCache` / `RussianRomanization` |
| └ E 待决策 | 1 | `PinItemViewModel` |
| 共有文件有差异 | 169 | 绝大多数是「有意偏离」（hotfix / 1.3.x 增量 / 模块定制），逐项判定见 §5 |

### 2.2 功能面

| 分类 | 数量 |
| --- | --- |
| **高影响真差距** | **6**（G-1 ~ G-6） |
| 中影响真差距 | 5（G-7 ~ G-11） |
| 低优先 / 体验优化 | 6（G-12 ~ G-17） |
| 待决策（1.3.x / 冲突项） | 8（E-1 ~ E-8） |

### 2.3 设置项复核（12-08 问题是否还成立）

| 项 | 结论 |
| --- | --- |
| 旧 7 项「能存不生效」 | ✅ **7/7 已闭环**（6 项已接真消费，`preferNonAccessibility` 开关已删、行为恒 true） |
| 旧 2 个死按钮（选择壁纸 / 立即刷新） | ✅ 已实现且接通（「立即刷新」恒灰也修了） |
| 4 个占位页 | 只剩 `WallpaperDesigner` 1 个（**上游本身也是占位**，无批次可等） |
| 全量复扫「字段无消费方」 | ✅ 无新增漏网（57 个字段均有消费或属有意保留） |
| `TasksSettings` 页 | ❌ **有页无入口**（`SettingsPage` 枚举无 Tasks 项、全仓无路由）→ 并入 G-1 |

---

## 3. 真差距清单（按优先级）

### P1 · 高影响（影响「原生桌面体验」的核心）

| # | 功能 | 上游位置 | 模块现状 | 缺什么 | 成本 | 来源 |
| --- | --- | --- | --- | --- | --- | --- |
| **G-1** | **Tasks.org 任务链路** | `AgendaSheet.kt:78,89,91,123-124,143-152,200`；`LauncherSettingsScreen` 的 TasksOrg/TaskLists 页 | `AgendaSheet.kt:87-190` 无任务区；`LauncherSettingsScreen.kt:87-104` 无 Tasks 页；`CalendarSettings.kt:8-9` 裁掉 Tasks 分组；`TasksSettings.kt` 无路由；`GraceHomeUiState` 无 tasks 字段（`LauncherUiState.kt:91` 恒默认）；`TasksRepository` 只在模块进程用 | ① `TasksSettings` 路由 + 入口 ② `calendar.tasksOrg.enabled` 现有唯一写入点在 `TasksSettings.kt:71`，入口不可达 → **任务分支实际恒关** ③ 宿主侧任务状态跨进程 ④ Agenda/时钟任务行 ⑤ 任务动作 | 高 · ~500-700 行 | 功能 C-3 + 设置复核 |
| **G-2** | **应用详情面板动作在宿主是 no-op** | `LauncherSheets.kt:311-395` | `GraceLauncherRoute.kt:1335-1339` 的 `detailActions` 只覆盖了 3 项 + `removeShortcut`；`LauncherDetailsOverlays:546-566` 再补 6 项；**仍空**：`LauncherActions.kt:50 rename` / `:90 hideApp` / `:55 updatePopup` / `:92 saveFolder` / `:93 updateFolder` / `:97 deleteFolder` / `:71 updateSettings` | 详情面板里「重命名」「隐藏应用」「加入文件夹」「编辑弹层」「新建/移动/删除文件夹」「隐藏最近安装」**点了没反应** | 中 · ~250 行 | 功能 C-7 |
| **G-3** | **抽屉分组与排序缺失** | `AppListModel.kt:46-48,53,62-70,77,96-107,111-128`；`LauncherScreen.kt:691-706` | `AppListModel.kt:45-86` 只有 apps+folders+work；`Route:218-219` 只传 3 参；`AppCategorySettings.kt:207-209` 可设 `placement=AppList` 但**抽屉不渲染类别** | 抽屉缺：类别区 / 私密空间文件夹 / 最近安装 / Grace 分组 / `AppListLayout.order` 排序 / `usageRanking` 排序 | 高 · ~400 行 | 功能 C-5 + C-12 |
| **G-4** | **通知：图标与桥状态无写入方** | v1.2.4 `NotificationPopupItem.kt:37-55` | `GraceHomeUiState.kt:76 notificationIcons` 只有 `Route:1212` 读、**全仓无写入**；`GraceHomeUiState.kt:88 notificationBridgeStatus` 默认 `PermissionRequired`、**无写入** | ① 桥无 icon blob 通道 → 弹层 icon 恒回落 `AppIcon` ② `Stale`/`Error` 状态永远到不了 →「通知不可用」提示永不出现 | 中 · ~150 行 | 功能 C-1 + C-2 |
| **G-5** | **日程面板小部件草稿不提交** | `AgendaSheet.kt:78,123-124`；`LauncherSettingsRepository.kt:104-131` | `SettingsViewModel.kt:622-630`：`applyAgendaAppearance` 的 `widget != null` 分支**只记日志仍返回 true**（注释：bridge has no widget-commit command）；`AgendaWidgetKey` 只读不写；`AgendaSheet` 无 `agenda_widget` 渲染 | 日程外观页里选的 widget 草稿无法落库 + 旧 widgetId 不回收 + 日程面板不渲染 widget | 中 · ~80 行 | 功能 C-4 |
| **G-6** | **应用重命名桌面不生效** | `LauncherViewModel.kt:695-702`（用 `renames` 覆盖 label） | `GraceSettingsHostEngine.kt:216` 只写 SP、`:332` 只送设置页快照；宿主 `grace/` 无 `renames` 读取；`AppsLoader` 不碰 label；`RenamedApps` 无调用 | 设置页改名后桌面图标仍显示原名（含文件夹/搜索） | 低-中 · ~40 行 | 功能 C-8 |

### P2 · 中影响

| # | 功能 | 上游位置 | 模块现状 | 缺什么 | 成本 | 来源 |
| --- | --- | --- | --- | --- | --- | --- |
| **G-7** | **编辑首页 / 应用列表编辑器** | `ItemSelectionScreen.kt:104-203 HomepageEditorScreen`、`:205-276 AppListEditorScreen` | `ItemSelectionScreen.kt:78-117` 只有 `FavoritesScreen`；`SettingsPage` 无 Homepage/AppList 项 | 首页内容编辑（加 widget/类别/应用堆、锁编辑、调高）+ 应用列表块 / 最近安装 / GraceLauncher 编辑 | 中高 · ~350 行 | 功能 C-6 |
| **G-8** | **搜索：联系人 / 网络 / 英文别名** | `AppSearchScreen.kt:58-79,120-155`；`SearchIndex.kt:69-80`；`AppSearchNames.kt`(32)；`EnglishLabelReader.kt`(65)；`RussianRomanization.kt`(18) | `AppSearchScreen.kt:4-13` 仅搜应用；`SearchSettingsScreen.kt:15-19` 裁掉联系人/网络/引擎；`SearchContacts.kt`/`SearchLauncher.kt` 存在但无调用；模块 `AppSearchScreen.kt:114-127` 只用 label+originalLabel | ① 联系人搜索 + 权限 ② 网络搜索/引擎/结果行设置入口 ③ `SearchNames` 多别名 + literal/transliterated 分级打分 + englishLabel | 中高 · ~500-600 行 | 功能 C-9 + C-10 + 缺失 C×3 |
| **G-9** | **列表外观：抽屉分区标题未对齐** | `AppListSectionHeader.kt`(49)；`ListAppearanceSettings.kt:154-156`（符号水平偏移） | 抽屉标题 `AppDrawerScreen.kt:129-147` 内联硬编码 18sp/24sp，不读 `symbolText`/`hideSymbol`/`symbolHorizontalOffset`；设置页也没暴露这三项；`LauncherLayout.kt:52 listLabelStyle` 无 `text` 参数 | 新 `AppListSectionHeader`（symbol 字号/行高/偏移/隐藏/类别图标）+ `listLabelStyle` 重载 + 设置页两行 + 两处调用替换（仅在 `ListAppearancePreview` 生效 → 真实抽屉不生效） | 低 · ~150 行 | 缺失 C + 功能 C-13 |
| **G-10** | **数字健康：使用时长标签 & 排序** | `LauncherComponents.kt:478-546`；`LauncherScreen.kt:691-706`；`HomeScreen.kt:425` | `UsageLabel.kt:12 favoriteUsageLabel` **无调用方**；`AppListModel` 无 usageRanking；`DigitalWellbeing.kt:21-22` 的 `showUsage`/`sortApps` 开关存在但桌面不消费 | 收藏行 `usageText` 未渲染；抽屉未按 `usageRanking` 排序 | 中 · ~120 行 | 功能 C-12 |
| **G-11** | **弹层/文件夹设置页缺两项** | `ShortcutsFoldersSettings.kt:123`（完整页）；`ShortcutsFoldersSettings.kt` 4 个通知动作 boolean | 模块 `ShortcutsFoldersSettingsScreen.kt:29-109` 旧版 | ① 4 个通知动作开关行（字段已在 `data/ShortcutsFoldersSettings.kt:27-33`，**无 UI 入口**）② 手势页 `PopupGestureSettingsScreen` + 两入口 —— 依赖缺失的 `data/PopupGestures.kt`(87)、`ui/PopupGestureActions.kt`(155) 及弹层消费端 | ① 低 ~40 行；② 中高 300+ 行 | 缺失 C + D-3 |

### P3 · 低优先 / 体验优化

| # | 项 | 说明 | 成本 |
| --- | --- | --- | --- |
| **G-12** | `LauncherAppCache` 磁盘首帧缓存 | 282 行 + `AppsLoader` 接线（自述首帧晚 1–2 秒）；需先补上游 `LauncherApp` 字段（`englishLabel`/`isWidgetStack`/`trayShadowDesign`）；`LauncherCatalogMemory.kt` 与上游逐字一致但全仓零引用 | 高 · ~400 行 |
| **G-13** | Pin 链路 | `GracePinItemHook.kt:205-214`：pinned shortcut 只写 `saved_shortcuts` 不进收藏/首页 → **pin 后首页看不到**（~30-50 行可补）；`GracePinItemHook.kt:138-157` 只处理 FW_TYPE_SHORTCUT，appwidget 框架链未覆盖（~40 行） | 低-中 |
| **G-14** | 图标包到期重试 / 目录刷新 | `IconPackRepository.kt:70,81` 的 `consumeDueRetries`/`cacheRevision` 零调用、无 `LauncherApps.Callback`（靠版本进缓存键兜底） | 低 · ~20 行 |
| **G-15** | 设置路由少量占位 | `WeatherApp`、`SearchAppearance`（`ThemeSettings:312 onSearch`）、`TabletsFoldables`/`FeedScreen`/`StatusScreen` 占位（基线 `:79-89` vs 模块 `:87-104`） | 低 · ~30 行 |
| **G-16** | `AppListLayout` 三个开关 | `alignWithHome`/`showGraceLauncher`/`showGraceSettings`（`AppListLayout.kt:12-14`）无设置入口也无消费 | 低 · ~30 行 |
| **G-17** | `PrivateAppCache` / `RussianRomanization` | 前者无消费方（模块无「私密空间应用列表」）；后者中文用户价值极低 | 低 |

---

## 4. 已闭环 / 不算差距

### 4.1 12-08 遗留已全部闭环（复核证据）

| 项 | 证据 |
| --- | --- |
| `allowScreenRotation` | `GraceHomeViewModel.kt:151-174` → `activity.requestedOrientation`；`GraceHomeView.kt:193` 调用 |
| `rememberScreenPosition` | `HomeScreen.kt:245-265` ON_STOP 存 / ON_START 恢复；`GraceHomeRoot.kt:135-156` 宿主 SP store |
| `preferNonAccessibility` | 开关已删（`LabSettings.kt` 无该字段）；`GraceSystemActions.kt:42-47` 恒 `preferNonAccessibility = true`（有意：保零授权原生锁屏） |
| `calendar.refreshMode` | `AgendaFeed.kt:99-122 updateRefreshPolicy()`；`GraceHomeViewModel.kt:307-310` 监听 |
| `calendar.appPackage` | `GraceLauncherRoute.kt:1292` → `AgendaSheet.kt:352-355 setPackage`，失败回落系统日历 |
| `calendar.deprioritizeAllDay` | `HomeScreen.kt:230` / `AgendaSheet.kt:95-122` / `WeatherAgenda.kt:15-17` |
| `singleLineNotificationPreviews` | `LauncherComponents.kt:462-464` 控正文 `maxLines` |
| 选择壁纸 | `SettingsViewModel.kt:530, 1079-1104`（`ACTION_SET_WALLPAPER` + 预检 + Toast） |
| 立即刷新 | `SettingsViewModel.kt:588, 230-268`（`checkPermission(READ_CALENDAR, 宿主包名)` + `notifyChange`），按钮不再恒灰 |
| CalendarAppearance / WeatherAppearance / CalendarSources | 均为真页（`LauncherSettingsScreen.kt:368/369/404`），`WallpaperDesigner` 仍占位（上游本身占位） |
| `applyAgendaAppearance` | 外观部分已实现（`SettingsViewModel.kt:622`）；仅 widget 草稿未提交 → G-5 |

### 4.2 有意排除（A 类，4 个文件）

| 文件 | 行数 | 理由 |
| --- | --- | --- |
| `ui/home/WidgetScreen.kt` | 453 | 契约 §6 负一屏排除（模块改唤 MIUI 原生负一屏） |
| `ui/home/WidgetGridState.kt` | 206 | 同上 |
| `ui/settings/WidgetScreenSettings.kt` | 47 | 同上 |
| `ui/settings/WeatherAppSettings.kt` | 26 | User 定只用小米天气（`MiuiWeatherRepository` 唯一源） |

### 4.3 架构等价（B 类，11 个文件 —— 「看着缺其实不缺」）

| 上游文件 | 行数 | 模块等价物 |
| --- | --- | --- |
| `MainActivity.kt` | 96 | `home/GraceHomeView.kt:190,201`（手动建 VM+Compose 根）；旋转 `GraceHomeViewModel.kt:151-173`；Home 复位 `:509-520` |
| `SettingsActivity.kt` | 32 | `com/homemode4miui/SettingsActivity.kt:64` + `:37-61 GraceSettingsTheme.LauncherAppTheme` |
| `WidgetSetupActivity.kt` | 321 | `WidgetPicker.kt:1-13` 头注 + `GraceLauncherRoute.kt:1157-1178` 全屏浮层 + `grace/WidgetController.kt:46-158` + `platform/WidgetConfigurationRouting.kt:37`（无 startActivityForResult 往返，配置 fire-and-forget） |
| `ui/LauncherScreen.kt` | 1436 | `grace/GraceLauncherRoute.kt:118-1396` 同构编排（文件不需要；**函数级缺口**已拆进 §3） |
| `ui/LauncherViewModel.kt` | 1770 | `grace/GraceHomeViewModel.kt:1-27` 重写版 + 委托 AppsLoader/WidgetSlot/ShortcutSync/GraceSettingsHostEngine/BridgeInbox/AgendaFeed/WidgetController |
| `ui/LauncherAppTheme.kt` | 30 | `grace/GraceHomeRoot.kt:92-114` + `SettingsActivity.kt:37-61` |
| `data/CatalogRefreshState.kt` | 26 | 装载管线重写：`AppsLoader.kt:104,217-219,299-306`（decorateMutex + 代际） |
| `ui/overlays/AgendaPanel.kt` | 94 | `AgendaSheet.kt:124-145` 同窗口面板（仅「滚动增高到最大高」未等价，小体验差） |
| `ui/overlays/HomeWidgetSheet.kt` | 115 | `HomeSheets.kt:209-280 HomeWidgetPanel` + 路由 `GraceLauncherRoute.kt:1225-1253` |
| `ui/settings/ProfileSettings.kt` | 186 | `ProfileSettingsScreen.kt:41,136`（仅缺「设为默认桌面」行 ~7 行，`requestDefaultHome` 已可用） |
| `PinItemActivity.kt` | 84 | 模块非默认 HOME，无法承接系统 Activity；等价 = MIUI 原生确认 UI + `hook/GracePinItemHook.kt:43-162`（见 G-13） |

### 4.4 已确认「差异大但有意偏离」的高差异文件（不算差距）

`AppRepository.kt`(976) MIUI enumerateApps/workProfiles 定制 · `LauncherSheets.kt vs HomeSheets.kt`(950) hotfix2 禁 ModalBottomSheet 双实现 · `HomeScreen.kt`(737) 显式参数签名 fork · `ItemSelectionScreen.kt`(489) 真缺口见 G-7 · `ShortcutPopup.kt`(423) 通知已由 D8-3 恢复 · `FontSettings.kt`(299) AppFont 重命名 + FontLibrarySettings 拆分 · `LauncherFonts.kt`(232)/`LauncherAppearance.kt`(159) `LocalFontAssetContext` 宿主必需 · `ItemIconStore.kt`(177) renderKey 指纹 + applicationContext null 修复 · `MediaSessionRepository.kt` hotfix7/8 · `LauncherSettingsScreen.kt`(254) 路由增删 · `LauncherDatabase.kt`(125) 列无漏（版本号冲突见 E-4）· `ProductivitySettings.kt`(233) 模块新增 HomeOrderSettings 等

---

## 5. 待决策（E 类 —— 多为 1.3.x 增量或冲突项，不在 v1.2.4 目标内）

| # | 项 | 现状 / 决策点 | 成本 / 影响 |
| --- | --- | --- | --- |
| **E-1** | 通知动作 / 直接回复 / 建议回复 / 进度（1.3.x D8-1/D8-2） | 模块 `AppNotificationStore.kt:19-37` 仅 1.2.4 字段；`BridgeContract.kt:76-85` 只有 OPEN/DISMISS；`Route:1220` 动作按钮降级为 dismiss。需反向桥命令 + 回执 + RemoteInput 转发 | 高 ~700 行 · 影响高 |
| **E-2** | 通知外观整页 + 指示器（1.3.x D8-4） | `NotificationAppearanceSettings.kt`(369)、`NotificationIndicators.kt`、`NotificationShadeBlur.kt` 全无 | ~900 行 · 中 |
| **E-3** | 备份 / 恢复（1.3.0） | `LauncherBackup.kt`(354) 等全无；`LauncherActions.kt:36-37` 仅占位；`LauncherUiState.kt:105 backupInProgress` 空字段 | ~550 行 · 中 |
| **E-4** | Widget 堆叠 + **DB 版本号冲突** ⚠️ | 上游 1.3.1 `LauncherDatabase version=37`（34→35 widgetStackJson、35→36 fontShadow、36→37 rememberScreenPosition）；模块 `version=36`（34→35 rememberScreenPosition、35→36 fontShadow）—— **同号不同义**。后续同步任何 1.3.x DB 改动前必须先重排迁移号，否则已装机用户升级会 `Migration didn't properly handle` | 影响中 |
| **E-5** | 弹层手势定制（1.3.x） | `PopupGestureActions` + `PopupGestureSettingsScreen`（列表/弹层内两套手势可勾选排序）；模块只有 `swipeLeftToOpenFirst` + Lab 灵敏度 | 中-高 |
| **E-6** | `preferNonAccessibility` | 开关已删、行为恒 true；若要恢复上游语义需补 UI + 消费（会丢零授权原生锁屏 → 不建议） | — |
| **E-7** | 天气源 / 温度单位 | 模块已改 MIUI 天气单源（`MiuiWeatherRepository`）；上游温度单位/Gadgetbridge 模式是否维持单源 | — |
| **E-8** | 手势返回桌面图标归位动画（`LauncherAppTransitions` 差异 236 行） | 上游 `HomeReturnAnimation` 经 `GestureNavContract.sendEndPosition` 上报模块图标为动画终点，与 `hook/AppCloseAnim`（2026-11-15 统一方案：自定义桌面下 `setResult(null)` → 统一缩至屏幕中部）**直接冲突**；P13 判定不对齐。若要改，需重新设计动画归属 | 中高 |

---

## 6. 建议推进顺序

| 波次 | 内容 | 说明 |
| --- | --- | --- |
| **第 1 波（小成本、用户可感知）** | G-6 应用重命名（~40）· G-5 日程小部件草稿（~80）· G-2 详情面板动作补齐（~250）· G-13 Pin 快捷方式进收藏（~30-50） | 全部是「点了没反应 / 改了不生效」类，修复后立刻可见 |
| **第 2 波（中等）** | G-9 列表外观分区标题（~150）· G-10 数字健康标签与排序（~120）· G-4 通知图标 + 桥状态写入（~150）· G-8 搜索联系人/网络/英文别名（~500-600） | 补齐设置→渲染的最后一公里 |
| **第 3 波（大项）** | G-1 Tasks.org 任务链路（~500-700）· G-7 首页/应用列表编辑器（~350）· G-3 抽屉分组与排序（~400）· G-11② 弹层手势（300+）· G-12 启动缓存（~400） | 需成批设计与回归 |
| **决策波** | E-1 ~ E-8（1.3.x 增量 / 冲突项） | 建议先拍板 E-4（DB 版本冲突）与 E-8（动画冲突），避免后续同步踩坑 |

---

## 7. 审计方法与证据索引

- 三个并行只读审计（2026-12-20）：
  1. **缺失文件分类**：23 个缺失文件逐一读上游代码定性（A/B/C/D/E）
  2. **功能面真差距**：169 个共有差异文件的高差异前 35 个 + 已知未闭环 7 项抽查 + 按功能域端到端核查
  3. **设置项复核**：57 个 `LauncherSettings` 字段 × 5 落点 + 消费侧；旧 7 项 / 2 死按钮 / 占位页 / 漏网 / Tasks 入口
- 相关文档：`docs/DESKTOP_SYNC_CONTRACT.md`（契约）· `docs/D8_NOTIFICATION_BRIDGE_DESIGN.md`（通知设计）· `docs/UPSTREAM_1.2.4_PLAN.md`（原 P0~P13 计划）· `docs/PORTING.md`（移植记录）
- 本文件为**只读审计结果**，未修改任何代码；工作区 95 文件改动尚未提交。


---

## 8. 闭环状态（2026-12-20 实施批 v2.9.188-gap-v1.2.4 之后）

> 本轮按本文件 §3/§6 波次实施，产物 `.build/out/HomeMode4Miui-v2.9.188-gap-v1.2.4-204.apk`；详录见 `docs/PORTING.md` 同名节。

| 项 | 状态 | 落点摘要 |
| --- | --- | --- |
| G-1 Tasks.org 链路 | ✅ 闭环 | `bridge/TasksBridge.kt`（模块进程 READ/WRITE）+ `ACTION_TASKS/ACTION_TASK_RESULT` + 策略同步；`AgendaSheet` 任务区/时钟任务行；设置路由 `TasksOrg/TaskLists` + `CalendarSettings` 入口 |
| G-2 详情面板动作 | ✅ 闭环 | `AppDetailsActions.hostOverrides` 23 个 action 真实落库；`LauncherDetailsOverlays`/Route details 接缝注入 |
| G-3 抽屉分组排序 | ✅ 闭环（私密空间成员受宿主数据所限为空成员文件夹） | `AppListModel` 上游完整版 + `AppDrawerScreen` 类别/私有/最近安装渲染 + Route 参数 + 内置文件夹弹层解析修复 |
| G-4 通知图标/桥状态 | ✅ 闭环 | `BridgeContract` icon blob/meta 信封 + `BridgeInbox` 五态状态机 + `NotificationIconCache`；Route 既有消费无需改 |
| G-5 日程 widget 草稿 | ✅ 闭环 | `LauncherSettingsRepository.saveAgendaAppearance/discardAgendaWidgetDraft` + `SAVE_AGENDA_APPEARANCE` 桥命令 + `SettingsViewModel` 原子提交与校验 + `AgendaSheet` 渲染 |
| G-6 应用重命名 | ✅ 闭环 | `AppsLoader` decorate 套 renames + `SettingsSync` 变更触发 `refreshDecorations` |
| G-7 首页/应用列表编辑器 | ✅ 闭环 | `HomepageEditorScreen`/`AppListEditorScreen` + 设置路由 `Homepage/AppList` + `ProductivitySettings` 入口 + `SettingsViewModel` toggle/reorder 补齐 |
| G-8 搜索联系人/网络/别名 | ✅ 闭环 | `EnglishLabelReader/RussianRomanization/AppSearchNames/SearchNames/englishLabel` + 搜索页联系人/网络/设置 + 设置页 6+行与引擎校验/权限引导 |
| G-9 列表分区标题 | ✅ 闭环 | `AppListSectionHeader` + `listLabelStyle(text)` + 抽屉/预览共用 + 设置页符号 5 控件 |
| G-10 数字健康 | ✅ 闭环 | 收藏行 usage 标签 + 抽屉 usageRanking 排序 |
| G-11 ① 通知四开关 | ✅ 闭环 | `ShortcutsFoldersSettingsScreen` 通知操作分组 4 行 |
| G-11 ② 弹层手势定制页 | ⏳ 未做 | 实为上游 1.3.x（PopupGestures/PopupGestureActions），与 E-5 同源，建议随 E-5 排期 |
| G-12 LauncherAppCache | ⏳ 未做 | 磁盘首帧缓存高成本，涉及启动链路稳定性，本批未动 |
| G-13 Pin 链路 | ✅ 闭环 | pin 快捷方式入收藏 + `ACTION_PIN_SAVED` 刷新；框架 APPWIDGET pin 链共用 `adoptPinnedWidget` |
| G-14 图标包重试/回调 | ✅ 闭环 | `consumeDueRetries` 接入 refreshApps/回桌面；`LauncherApps.Callback` + packageReceiver 失效图标包缓存 |
| G-15 设置路由占位 | ✅ 闭环 | `WeatherApp/SearchAppearance/TabletsFoldables/FeedScreen/StatusScreen` 路由 + 搜索外观入口行 |
| G-16 AppListLayout 三开关 | ✅ 闭环 | 设置页 3 开关 + AppListModel/Route 消费 |
| G-17 RussianRomanization | ✅（随 G-8） | `PrivateAppCache` 仍无消费方，保留 |
| E-1 ~ E-8 | 📌 已拍板（见 §9） | E-4 已重排迁移号并实施（DB v37）；E-6/E-7 维持现状；E-8 暂不同步；E-1/E-2/E-3/E-5 待同步 1.3.x 时再考虑 |


---

## 9. 待决策项拍板记录（2026-12-20）

| # | 结论 | 说明 / 落点 |
| --- | --- | --- |
| **E-4** | ✅ **已实施：重排迁移号对齐上游 v37** | 模块 DB `version 36 → 37`，迁移号改为上游 1.3.1 编号：`34→35 folders.widgetStackJson`（`LauncherFolderEntity` 补列）、`35→36 launcher_settings.fontShadowJson`、`36→37 launcher_settings.rememberScreenPosition`。为兼容已装机旧库（旧 v35/v36 已有 rememberScreenPosition 但缺 widgetStackJson，旧 v35/v36 由不同路径建列），新增 `ensureColumn()`（`PRAGMA table_info` 幂等补列），`Migration36To37` 自愈补齐三列；`LauncherSettingsRepository.saveFolder` 保留既有 `widgetStackJson` 值不覆盖。最终 schema（`app/schemas/.../37.json`，hash `214b7988eeaa7f0773b9c433c39e58c7`）与上游 v37 列集合一致（folders 7 列 / launcher_settings 55 列）。**Widget 堆叠功能本身未实现**（随 1.3.x 同步再做）。产物 `HomeMode4Miui-v2.9.189-e4-db-migrations-205.apk`。 |
| **E-8** | ❌ **暂不同步（保持现状）** | 评估：上游 `LauncherAppTransitions` 的 `HomeReturnAnimation` 依赖 Quickstep `GestureNavContract`（`gesture_nav_contract_v1`）驱动图标 SurfaceView 回位；模块当前由 `hook/AppCloseAnim` 在自定义桌面下抑制 MIUI `CloseShortcutIconUtils.getCloseShortcutIcon` → MIUI 两条关闭路径统一用 `DeviceConfig.getClosingAppDefaultDisappearRect()`（缩至屏幕中部）。**共存风险**：MIUI 宿主进程自身的关闭动画无法关闭；若 HOME Intent 携带 contract（是否携带无真机实测证据），模块会同时启动自己的图标回位 SurfaceView + MIUI 自身窗口关闭动画 → 两种返回动画叠加。不满足「不出现两种返回动画同时存在」的前提，故本批不启用；`GestureNavContract.kt` 保留、`LauncherAppTransitions.kt` 维持裁剪版、Route 不接 `homeIntentRequests`。后续若真机实测（logcat `GraceTransitions` / 抓 HOME Intent extras）确认 MIUI 不注入 contract，可再评估（届时启用也只是休眠、无新增动画）；若确认注入且能证明 MIUI 自身关闭动画不执行，需重新设计动画归属后再做。 |
| **E-6** | ✅ **维持现状** | `preferNonAccessibility` 开关保持已删、行为恒 true（保零授权原生锁屏）。 |
| **E-7** | ✅ **维持现状** | 天气保持 MIUI 天气单源（`MiuiWeatherRepository`），不引入上游温度单位 / Gadgetbridge 模式。 |
| **E-1 / E-2 / E-3 / E-5** | ⏸ **暂不实施** | 用户明确：其余 1.3.x 增量（通知动作/回复/进度、通知外观整页、备份恢复、弹层手势定制）待要同步 1.3.x 版本时再统一考虑。G-11② 与此同源（E-5），一并留待。 |
