/*
 * 移植自 GraceLauncher v1.1.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/LauncherViewModel.kt
 *   （LauncherUiState + ScheduleStatus 两个顶层声明，原文件 851 行）
 * C 组移植（C1）—— 设置页（模块 App 进程 SettingsActivity）与宿主收藏编辑器
 *   （B4.3 解锁）共用同一个 LauncherUiState/LauncherActions 表面，设置面板零改签名。
 *
 * 填充方差异：
 *   - 模块进程 = grace/settings/SettingsViewModel（跨进程桥快照 + 模块本地查询）；
 *   - 宿主进程 = grace/GraceFavoritesShim（GraceHomeViewModel 适配，仅收藏编辑面）。
 *
 * 与原版的差异（裁剪登记）：
 *   - appLaunchTransition / 无关 VM 方法不搬（这里只有状态模型）；
 *   - 派生属性全量保留（findItem/allApps/favoriteItems/popupItems 等设置页全消费）；
 *   - LauncherApp 不带桌面动画上下文，与原版语义一致（纯数据）。
 */
package com.galaxyrio.gracelauncher.ui

import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.ItemIcon
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherAppOrder
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.PopupItem
import com.galaxyrio.gracelauncher.data.PrivateSpaceDisplay
import com.galaxyrio.gracelauncher.data.PrivateSpaceFolderId
import com.galaxyrio.gracelauncher.data.ProfileSettings
import com.galaxyrio.gracelauncher.data.RecentlyInstalledFolderId
import com.galaxyrio.gracelauncher.data.ScheduleEvent
import com.galaxyrio.gracelauncher.data.WallpaperTextMode
import com.galaxyrio.gracelauncher.data.icons.IconPackInfo
import com.galaxyrio.gracelauncher.data.icons.IconPackStatus
import com.galaxyrio.gracelauncher.data.media.MediaSnapshot
import com.galaxyrio.gracelauncher.data.media.NowPlaying
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.data.weather.WeatherState
import com.galaxyrio.gracelauncher.platform.PrivateSpaceState
import com.galaxyrio.gracelauncher.data.tasks.TasksState
import com.galaxyrio.gracelauncher.data.AppCategory
import com.galaxyrio.gracelauncher.data.CalendarSource
import com.galaxyrio.gracelauncher.data.CategoryDynamicRule
import com.galaxyrio.gracelauncher.data.CategoryInclusion
import com.galaxyrio.gracelauncher.data.CategoryNotificationLevel
import com.galaxyrio.gracelauncher.data.UsageSnapshot
import com.galaxyrio.gracelauncher.data.migrateHomeCategories
import com.galaxyrio.gracelauncher.data.orderedHomeItems
import com.galaxyrio.gracelauncher.data.notifications.NotificationAppId
import com.galaxyrio.gracelauncher.data.PrivateSpaceFolderKey
import com.galaxyrio.gracelauncher.data.WorkProfileFolderKey
import com.galaxyrio.gracelauncher.data.HomeContentKey
import com.galaxyrio.gracelauncher.data.FavoritesCategoryId
import androidx.compose.runtime.compositionLocalOf

enum class ScheduleStatus {
    PermissionRequired,
    Loading,
    Ready,
    Error,
}

/**
 * 上游 ScreenPositionEffect 适配：本模块无 LauncherScreen 分页，桌面"位置"= LazyColumn 锚点。
 * 与上游 rememberScreenPosition 语义一致：true 恢复上次位置，false 恒回第一页。
 */
data class HomeScrollPosition(val index: Int, val offset: Int)

/** 宿主进程 SP 持久化通道；null = 无存储（预览/降级场景，仅内存保持）。契约 M7：宿主零崩溃。 */
interface HomeScrollPositionStore {
    fun read(): HomeScrollPosition?
    fun write(position: HomeScrollPosition)
}

/** rememberScreenPosition 由宿主根组件从 GraceHomeSettings 下发，避免桌面 UI 直接引用宿主包。 */
val LocalRememberScreenPosition = compositionLocalOf { false }
val LocalHomeScrollPositionStore = compositionLocalOf<HomeScrollPositionStore?> { null }

/** 上游 1.2.2：最近安装（类别 dynamic rule + 最近安装文件夹共用）。 */
private fun recentInstallations(apps: List<LauncherApp>): List<LauncherApp> = apps.asSequence()
    .filter { it.shortcut == null && it.folderId == null && !it.isPrivateSpace && !it.isLauncherSettings }
    .sortedWith(compareByDescending<LauncherApp> { it.firstInstallTime }.then(LauncherAppOrder))
    .distinctBy { it.userSerial to it.packageName }.take(8).toList()

data class LauncherUiState(
    val apps: List<LauncherApp> = emptyList(),
    val favoriteKeys: Set<String> = emptySet(),
    val isLoadingApps: Boolean = true,
    val appLoadFailed: Boolean = false,
    val events: List<ScheduleEvent> = emptyList(),
    /** 上游 1.2.4：Tasks.org 任务（Agenda/时钟任务区域消费）。 */
    val tasks: TasksState = TasksState(),
    val completingTaskIds: Set<Long> = emptySet(),
    val scheduleStatus: ScheduleStatus = ScheduleStatus.PermissionRequired,
    val hasShortcutAccess: Boolean = false,
    val categories: Map<String, String> = emptyMap(),
    val textMode: WallpaperTextMode = WallpaperTextMode.Auto,
    val themedIcons: Boolean = true,
    val settings: LauncherSettings = LauncherSettings(),
    val hiddenAppKeys: Set<String> = emptySet(),
    val folders: List<LauncherFolder> = emptyList(),
    val isLoadingSettings: Boolean = false,
    val settingsLoadFailed: Boolean = false,
    val settingsSaveFailed: Boolean = false,
    /** 上游 1.3.1 契约补齐（D1）：备份/恢复进行中（设置页禁用按钮）。模块暂无填充方，恒 false。 */
    val backupInProgress: Boolean = false,
    val iconPacks: List<IconPackInfo> = emptyList(),
    val isLoadingIconPacks: Boolean = false,
    val iconPacksLoadFailed: Boolean = false,
    val iconPackStatus: IconPackStatus = IconPackStatus.System,
    val media: MediaSnapshot = MediaSnapshot(),
    val notifications: Map<String, List<AppNotification>> = emptyMap(),
    val favoriteOrder: List<String> = emptyList(),
    val weather: WeatherState = WeatherState(),
    val shortcutApps: List<LauncherApp> = emptyList(),
    val folderApps: List<LauncherApp> = emptyList(),
    val popups: Map<String, List<PopupItem>> = emptyMap(),
    val itemIcons: Map<String, ItemIcon> = emptyMap(),
    val itemRevision: Int = 0,
    val privateSpace: PrivateSpaceState = PrivateSpaceState(),
    val privateApps: List<LauncherApp> = emptyList(),
    val privateAppsLoading: Boolean = false,
    val privateAppsFailed: Boolean = false,
    val privateFolderApp: LauncherApp? = null,
    // 上游同步 v1.1.8 S8b：工作资料（设置侧；由 SettingsViewModel 从 AppRepository 枚举填充）
    val workProfiles: List<com.galaxyrio.gracelauncher.data.WorkProfile> = emptyList(),
    val workProfileApps: List<LauncherApp> = emptyList(),
    val shownShortcutKeys: Set<String> = emptySet(),
    /** 上游 1.3.1 契约补齐（D1）：saved_shortcuts 表的全量 key 集合（弹层判"是否已保存"用）。 */
    val savedShortcutKeys: Set<String> = emptySet(),
    // ---- 上游 1.2.4 契约补齐（P11a，纯新增；P11b 起被 HomeScreen 等上游 Composable 消费）----
    /** 上游 1.2.3：可选日历源（多日历选择页）。 */
    val calendarSources: List<CalendarSource> = emptyList(),
    val calendarSourcesStatus: ScheduleStatus = ScheduleStatus.Loading,
    /** null = 尚未查询，避免首帧闪"设为默认"横幅。 */
    val isDefaultHome: Boolean? = null,
    /** 上游 1.2.2：类别派生通知（按应用 + 通知重要级）。 */
    val categoryNotifications: Map<NotificationAppId, Set<CategoryNotificationLevel>> = emptyMap(),
    /** 上游 1.2.3：应用使用时长（数字健康 / 常用应用类别）。 */
    val usage: UsageSnapshot = UsageSnapshot(),
    /** 上游 1.2.0：工作资料文件夹的展示项（装饰后回填）。 */
    val workFolderApp: LauncherApp? = null,
    // 上游同步 v1.1.8 S8b（LauncherViewModel.kt:254/460）：Grace 按钮虚拟项。
    // designer-only 身份——IconDesignerSettings 依赖 findItem 解析它进入按钮特化面
    // （Suggestion 行/圆形锁定/iconSize=100），从未命中时按钮设计页退化为普通应用面。
    val graceButtonApp: LauncherApp? = null,
) {
    // 上游同步 v1.1.9：文件夹成员派生隐藏（autoHideApps），与手动隐藏表求并集。
    val folderHiddenAppKeys: Set<String> get() = com.galaxyrio.gracelauncher.data.hiddenAppsFromFolders(folders)
    val effectiveHiddenAppKeys: Set<String> get() = hiddenAppKeys + folderHiddenAppKeys

    // ---- 上游 1.3.1 契约收口（D1）：通知面逐字移植（LauncherViewModel.kt:250-291）----
    fun ownNotificationsFor(app: LauncherApp, expanded: Boolean, includeHidden: Boolean = false): List<AppNotification> =
        if (app.shortcut != null || app.user != null || app.folderId != null) emptyList()
        else notifications[app.packageName].orEmpty().filter {
            includeHidden || settings.shortcutsFolders.showsNotification(it.silent, expanded)
        }

    /** An outer row previews its own notifications and those of the apps shown inside it. */
    fun notificationsFor(app: LauncherApp, expanded: Boolean, includeHidden: Boolean = false): List<AppNotification> {
        if (app.shortcut != null || app.user != null || notifications.isEmpty()) return emptyList()
        return buildList {
            addAll(ownNotificationsFor(app, expanded, includeHidden))
            // Use the same contents/privacy filtering as the panel. Shortcuts and widget
            // providers do not stand for app rows; nested pop-ups are not expanded here.
            popupItems(app, emptyList()).filter { it.widget == null }.forEach { entry ->
                findItem(entry.key)?.let { addAll(ownNotificationsFor(it, expanded, includeHidden)) }
            }
        }.distinctBy { it.key }.sortedByDescending { it.postedAt }
    }

    /** A folder row mixes apps, so each preview also names the app it came from. */
    fun notificationPreviewsFor(app: LauncherApp): List<AppNotification> =
        settings.shortcutsFolders.previewNotifications(notificationsFor(app, expanded = false)).let { previews ->
            if (app.folderId == null) previews
            else previews.map { it.copy(sourceLabel = sourceLabelFor(it.packageName)) }
        }

    private fun sourceLabelFor(packageName: String): String =
        apps.firstOrNull { it.packageName == packageName && it.user == null && it.shortcut == null && it.folderId == null }
            ?.label?.takeIf { it.isNotBlank() } ?: packageName

    /** Resolve the exact first configured item, without skipping an unavailable item. */
    fun firstPopupApp(owner: LauncherApp, defaults: List<LauncherApp>): LauncherApp? {
        val first = popupItems(owner, defaults).firstOrNull() ?: return null
        val widget = first.widget
        if (widget != null) {
            val packageName = widget.widgetProvider?.let(android.content.ComponentName::unflattenFromString)?.packageName ?: return null
            // Hosted widgets currently belong to the personal profile. Never launch a
            // same-package work/private app or a saved shortcut in its place.
            return apps.firstOrNull { it.packageName == packageName && it.user == null && it.shortcut == null && it.folderId == null }
        }
        return findItem(first.key) ?: defaults.firstOrNull { it.key == first.key }
    }

    /** 上游同步 v1.1.8 S8b：工作资料文件夹载体（work 面）。 */
    val workFolder: LauncherFolder?
        get() = if (workProfiles.isEmpty()) null
        else settings.workProfile.folder(
            settings.workProfile.orderedApps(workProfileApps), com.galaxyrio.gracelauncher.data.WorkProfileFolderId)

    fun findItem(key: String): LauncherApp? = apps.firstOrNull { it.key == key }
        ?: shortcutApps.firstOrNull { it.key == key && (!it.isPrivateSpace || privateContentVisible) }
            ?.let { if (it.isPrivateSpace) it.copy(showPrivateIndicator = settings.privateSpace.showIndicator) else it }
        ?: privateSpaceApps.firstOrNull { it.key == key }
        ?: privateFolder.takeIf { it.key == key }?.let(::folderItem)
        ?: folders.firstOrNull { it.key == key }?.let(::folderItem)
        // 上游同步 v1.1.8（LauncherViewModel.kt:140）：Grace 按钮虚拟项兜底。
        ?: graceButtonApp?.takeIf { it.key == key }

    val privateFolder: LauncherFolder get() = settings.privateSpace.folder(privateSpaceApps)
    val privateContentVisible: Boolean get() = !isLoadingSettings && !settingsLoadFailed && settings.privateSpace.enabled &&
        privateSpace.user != null && (settings.privateSpace.exposesApps || (privateSpace.accessible && !privateSpace.locked))
    val privateSpaceApps: List<LauncherApp> get() = if (privateContentVisible)
        settings.privateSpace.orderedApps(privateApps).map { it.copy(showPrivateIndicator = settings.privateSpace.showIndicator) } else emptyList()
    private val publicPrivateShortcuts: List<LauncherApp> get() = if (settings.privateSpace.exposesApps && privateContentVisible)
        shortcutApps.filter { it.isPrivateSpace && it.key in shownShortcutKeys }.map { it.copy(showPrivateIndicator = settings.privateSpace.showIndicator) } else emptyList()
    /** Public surfaces include private apps only after the user opts out of launcher protection. */
    val allApps: List<LauncherApp> get() = (apps + (if (settings.privateSpace.exposesApps) privateSpaceApps else emptyList()) + publicPrivateShortcuts)
        .distinctBy(LauncherApp::key).sortedWith(LauncherAppOrder)

    // Hidden apps remain available in folders. Profile-protected apps and saved
    // shortcuts are not installations in this personal-profile collection.
    val recentlyInstalledApps: List<LauncherApp> get() = apps.asSequence()
        .filter { it.shortcut == null && it.folderId == null && !it.isPrivateSpace && !it.isLauncherSettings }
        .sortedWith(compareByDescending<LauncherApp> { it.firstInstallTime }.then(LauncherAppOrder))
        .distinctBy(LauncherApp::packageName).take(8).toList()

    // 审计修缮（2026-10-16）：删除 recentlyInstalledFolder() —— 全仓零调用
    // P5b（2026-12-07，User 拍板回填）：AppDetailsSheet（上游 LauncherSheets.kt:263/301）
    // 与 CategoryAppsSheet 落地后重新有真实消费点，故按上游 LauncherViewModel.kt:213 逐字补回。
    fun recentlyInstalledFolder(name: String) = LauncherFolder(
        RecentlyInstalledFolderId, settings.listAppearance.recentlyInstalledName ?: name,
        recentlyInstalledApps.map(LauncherApp::key), FolderPlacement.AppList,
    )

    // ---- 上游 1.2.4 契约补齐（P11a）：派生 getter ----
    // Locking/pausing a profile does not remove its pinned folder; only its contents are protected.
    val canFavoritePrivateSpace: Boolean get() = !isLoadingSettings && !settingsLoadFailed &&
        settings.privateSpace.enabled && privateSpace.supported && privateSpace.user != null
    val canFavoriteWorkProfile: Boolean get() = !isLoadingSettings && !settingsLoadFailed &&
        settings.workProfile.enabled && workProfiles.isNotEmpty()

    /** User folders use placement; built-in profile folders use stable favorite keys. */
    val favoriteFolders: List<LauncherFolder>
        get() {
            if (isLoadingSettings || settingsLoadFailed) return emptyList()
            return buildList {
                addAll(folders.filter { it.placement.inFavorites })
                if (canFavoritePrivateSpace && PrivateSpaceFolderKey in favoriteKeys) add(privateFolder)
                if (canFavoriteWorkProfile && WorkProfileFolderKey in favoriteKeys) workFolder?.let { add(it) }
            }
        }

    /** 上游 1.2.2：应用类别（首次读取时把旧收藏顺序迁移成"全部"类别）。 */
    val appCategories: List<AppCategory> get() = settings.appCategories
        ?: requireNotNull(migrateHomeCategories(settings, favoriteOrder.ifEmpty { favoriteKeys.toList() }).appCategories)

    /** 首页内容（区块 + 类别 + 收藏文件夹），顺序由 homeOrder 驱动。 */
    val homeItems: List<PopupItem> get() {
        val migrated = migrateHomeCategories(settings, favoriteOrder.ifEmpty { favoriteKeys.toList() })
        return orderedHomeItems(migrated,
            (if (isLoadingSettings || settingsLoadFailed) emptyList() else appCategories.filter { it.showOnHome }.map { it.key }) +
                favoriteFolders.map { it.key },
            popups[HomeContentKey].orEmpty())
    }

    /** 有"常用应用"类动态类别时，需要读使用时长（性能开关）。 */
    val needsCategoryOpenCounts: Boolean get() = appCategories.any {
        it.inclusion == CategoryInclusion.Dynamic && it.dynamicRule == CategoryDynamicRule.FrequentlyOpened
    }

    /**
     * 上游 1.2.2：类别成员解析（手动 / 通知 / 最近安装 / 常用应用四种规则）。
     * 成员资格与放置、显示条件无关，编辑器与首页看到同一结果。
     */
    fun categoryItems(category: AppCategory): List<String> {
        if (isLoadingSettings || settingsLoadFailed) return emptyList()
        fun available(app: LauncherApp) = !app.isPrivateSpace || (settings.privateSpace.exposesApps && privateContentVisible)
        // 内置「收藏」类别：成员恒等于收藏列表本身。
        // 上游靠 toggleCategoryItem(FavoritesCategoryId, …) 与收藏双写保持同步；模块暂无
        // 收藏增删的桥命令，改为**读取时直接派生** —— 否则该类别 itemKeys 一直是空，
        // 类别列表显示「0 个项目」（2026-11-16 用户实测）。
        if (category.id == FavoritesCategoryId) return (favoriteOrder + favoriteKeys.filterNot { it in favoriteOrder })
            .filter { key -> findItem(key)?.let(::available) == true }
            .distinct()
        if (category.inclusion == CategoryInclusion.Manual) return category.itemKeys.filter { key ->
            findItem(key)?.let(::available) == true
        }
        val candidates = allApps.filter { app -> available(app) && app.key !in effectiveHiddenAppKeys &&
            app.shortcut == null && app.folderId == null && !app.isLauncherSettings }
        return when (category.dynamicRule) {
            CategoryDynamicRule.Notifications -> candidates.filter { app ->
                categoryNotifications[NotificationAppId(app.packageName, app.user ?: android.os.Process.myUserHandle())]
                    .orEmpty().any { it in category.notificationLevels }
            }.sortedWith(LauncherAppOrder)
            CategoryDynamicRule.RecentlyInstalled -> recentInstallations(candidates)
            CategoryDynamicRule.FrequentlyOpened -> if (!settings.digitalWellbeing.enabled || !usage.hasAccess) emptyList() else
                candidates.filter { it.user == null && (usage.openCounts[it.packageName] ?: 0) > 0 }
                    .sortedWith(compareByDescending<LauncherApp> { usage.openCounts[it.packageName] ?: 0 }.then(LauncherAppOrder))
                    .distinctBy { it.packageName }.take(category.appLimit)
        }.map(LauncherApp::key)
    }

    /** 首页最终内容：类别按条件展开后的条目序列（HomeScreen 的唯一内容来源）。 */
    internal fun visibleHomeContent(headphones: Boolean, minuteOfDay: Int, dayOfWeek: java.time.DayOfWeek) =
        com.galaxyrio.gracelauncher.data.expandHomeCategories(homeItems, appCategories, headphones, minuteOfDay, dayOfWeek,
            categoryItems = ::categoryItems) { key ->
            findItem(key)?.let { !it.isPrivateSpace || (settings.privateSpace.exposesApps && privateContentVisible) } == true
        }

    fun folderItem(folder: LauncherFolder): LauncherApp = ((if (folder.id == PrivateSpaceFolderId) privateFolderApp
        else folderApps.firstOrNull { it.folderId == folder.id })
        ?: folder.asApp()).copy(label = folder.name, originalLabel = folder.name)

    fun popupItems(owner: LauncherApp, defaults: List<LauncherApp>): List<PopupItem> {
        if (owner.folderId == RecentlyInstalledFolderId) return recentlyInstalledApps.map { PopupItem(it.key) }
        val items = popups[owner.key].takeUnless { owner.folderId == PrivateSpaceFolderId }
            ?: (if (owner.folderId == PrivateSpaceFolderId) privateSpaceApps.map { it.key }
                else if (owner.folderId == null) defaults.map { it.key }
                else folders.firstOrNull { it.id == owner.folderId }?.appKeys.orEmpty()).distinct().map { PopupItem(it) }
        return if (owner.folderId != PrivateSpaceFolderId && !settings.privateSpace.exposesApps)
            items.filterNot { it.key.startsWith("profile:") } else items
    }
    val homeMedia: NowPlaying?
        get() = media.nowPlaying.takeIf {
            settings.mediaPlayer && media.hasAccess && !isLoadingSettings && !settingsLoadFailed
        }

    /** Hide Apps affects only the alphabetical app list, not other launcher surfaces. */
    val appListApps: List<LauncherApp>
        get() = if (isLoadingSettings || settingsLoadFailed) emptyList()
        else (if (settings.privateSpace.display == PrivateSpaceDisplay.NormalApp) allApps else apps + publicPrivateShortcuts)
            .filterNot { it.key in hiddenAppKeys }

    val favoriteApps: List<LauncherApp>
        get() {
            if (isLoadingSettings || settingsLoadFailed) return emptyList()
            val favorites = (allApps + shortcutApps.filter { !it.isPrivateSpace || (settings.privateSpace.exposesApps && privateContentVisible) })
                .filter { it.key in favoriteKeys }.associateBy(LauncherApp::key)
            return (favoriteOrder + favorites.keys).distinct().mapNotNull(favorites::get)
        }

    /** Folder placement owns membership; the shared order only determines position. */
    val favoriteItems: List<LauncherApp>
        get() {
            if (isLoadingSettings || settingsLoadFailed) return emptyList()
            val items = (favoriteApps + folders.filter { it.placement.inFavorites }.map(::folderItem))
                .associateBy(LauncherApp::key)
            // Existing folders keep their old position at the end until reordered.
            return (favoriteOrder + items.keys).distinct().mapNotNull(items::get)
        }
}
