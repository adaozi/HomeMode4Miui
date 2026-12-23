/*
 * P5b（2026-12-07，User 拍板回填）—— 应用详情面板 / 弹层编辑器动作的**真实实现**。
 *
 * 为什么单独成文件：`LauncherActions` 是 data class，其默认值拿不到 Context
 * （剪贴板 / startActivity / Room / SP 都要）。宿主弹层路径由
 * `LauncherSheets.kt` 的 `LauncherDetailsOverlays` 在组合期用 `LocalContext.current`
 * + 宿主 Context 构造本文件的实现，再 `actions.copy(...)` 整体覆盖默认值 —— 这样
 * 「声明 → 触发 → 执行 → 消费」四段闭环在宿主侧完整，且不往 grace 目录注入任何代码。
 *
 * G-2（2026-12-20）：在 P5b 六项（showShortcutInAppList / screenTime / storePage /
 * copyPackageName / appInfo / uninstall）之外，把 `LauncherDetailsOverlays` 子树
 * （AppDetailsSheet / CategoryPicker / PopupEditorScreen）仍为 no-op 的动作补齐：
 *   rename / hideApp / setHiddenApps / updatePopup / saveFolder / updateFolder /
 *   setFolderAutoHide / setFolderAppStack / deleteFolder / updateSettings /
 *   rememberShortcut / addPopupWidget / refreshApps / 应用类别四件套。
 *   - 写入一律走宿主 Room / SP（LauncherSettingsRepository / LauncherItemsRepository /
 *     LauncherPreferences），与桌面 VM 的观察流同源（SettingsSync / ShortcutSync），
 *     写后 UI 由 Room Flow 自动刷新；仅「应用改名」需再回调 `viewModel.refreshApps()`
 *     触发 AppsLoader 按 renames 重装饰；
 *   - 写库全在 Dispatchers.IO；调用方传入的 scope 是路由级长生命周期
 *     `rememberCoroutineScope`（弹层关闭不会取消在途写库）；
 *   - 每个动作 runCatching + ModLog，失败降级不抛（契约 M7：宿主进程零崩溃）。
 *
 * 两个 Context（hotfix：GraceHomeRoot 把 LocalContext 覆盖为模块包 Context 供
 * stringResource 解析，模块包数据目录宿主进程无权写）：
 *   - `resourceContext`（LocalContext = 模块资源 Context）：只用于取模块字符串（Toast）；
 *   - `hostContext`（LocalHostContext = 宿主 Context）：数据库 / SharedPreferences /
 *     HomeWidgetHost / startActivity / ClipboardManager 等宿主行为一律用它。
 *
 * 契约 M4：新增文案一律 grace_ 前缀 + com.homemode4miui.R（本文件未新增文案）。
 */
package com.galaxyrio.gracelauncher.ui.overlays

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.galaxyrio.gracelauncher.data.AppCategory
import com.galaxyrio.gracelauncher.data.BuiltInCategoryIds
import com.galaxyrio.gracelauncher.data.CategoryInclusion
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.LauncherItemsRepository
import com.galaxyrio.gracelauncher.data.LauncherPreferences
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.LauncherSettingsRepository
import com.galaxyrio.gracelauncher.data.LauncherShortcut
import com.galaxyrio.gracelauncher.data.PopupItem
import com.galaxyrio.gracelauncher.data.PrivateSpaceDefaultName
import com.galaxyrio.gracelauncher.data.PrivateSpaceFolderId
import com.galaxyrio.gracelauncher.data.RecentlyInstalledFolderId
import com.galaxyrio.gracelauncher.data.ShortcutRepository
import com.galaxyrio.gracelauncher.data.WorkProfileDefaultName
import com.galaxyrio.gracelauncher.data.WorkProfileFolderId
import com.galaxyrio.gracelauncher.data.migrateHomeCategories
import com.galaxyrio.gracelauncher.data.synchronizeCategoryPlacement
import com.galaxyrio.gracelauncher.platform.HomeWidgetHost
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.homemode4miui.R
import com.homemode4miui.util.ModLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 详情面板 / 弹层编辑器动作的真实实现工厂。
 *
 * 全部在宿主进程（com.miui.home）执行，只用宿主自身可用的能力：
 *  - [storePage] / [copyPackageName] / [screenTime] / [appInfo] / [uninstall] 只需宿主 Context；
 *  - 其余数据动作走宿主 Room（`LauncherDatabase.getInstance` 单例，与
 *    `GraceSettingsHostEngine` / `SettingsSync` / `ShortcutSync` 同路径）与宿主 SP（`LauncherPreferences`）。
 */
internal object AppDetailsActions {

    // ---- 公共辅助 ----------------------------------------------------------

    /** 宿主数据层统一用宿主 Application Context（模块资源 Context 的 db/sp 目录宿主不可写）。 */
    private fun hostApp(context: Context): Context = context.applicationContext ?: context

    private fun logFailure(tag: String, error: Throwable) {
        if (error is CancellationException) throw error
        ModLog.e(tag, error)
    }

    /**
     * 写入统一入口：IO 执行 + runCatching + ModLog；成功回调回主线程。
     * [scope] 必须是宿主路由级长生命周期 scope（弹层关闭不取消在途写库）。
     */
    private fun CoroutineScope.launchWrite(tag: String, onSuccess: () -> Unit = {}, block: suspend () -> Unit) {
        launch {
            val result = withContext(Dispatchers.IO) { runCatching { block() } }
            result.onSuccess { onSuccess() }
                .onFailure { logFailure(tag, it) }
        }
    }

    private fun settingsRepository(context: Context): LauncherSettingsRepository =
        LauncherSettingsRepository(LauncherDatabase.getInstance(hostApp(context)))

    private fun itemsRepository(context: Context): LauncherItemsRepository =
        LauncherItemsRepository(LauncherDatabase.getInstance(hostApp(context)))

    /** 上游 `LauncherViewModel.rememberPopupItems`：快捷方式成员先落 saved_shortcuts 并 pin 住。 */
    private suspend fun rememberPopupItems(context: Context, apps: List<LauncherApp>) {
        val shortcuts = apps.filter { it.shortcut != null }.distinctBy { it.key }
        if (shortcuts.isEmpty()) return
        val repository = itemsRepository(context)
        shortcuts.forEach { repository.rememberShortcut(it) }
        pinShortcuts(context, shortcuts.mapNotNull { it.shortcut }.distinctBy { it.key })
    }

    private suspend fun pinShortcuts(context: Context, shortcuts: List<LauncherShortcut>) {
        if (shortcuts.isEmpty()) return
        runCatching {
            val repository = ShortcutRepository(hostApp(context))
            try {
                repository.pin(shortcuts)
            } finally {
                runCatching { repository.close() }
            }
        }.onFailure { logFailure("AppDetailsActions.pinShortcuts failed", it) }
    }

    /** 上游 `homeDialog`/`popup` 移除 widget 项后回收 host id（M7：逐个 runCatching）。 */
    private fun releaseWidgetIds(context: Context, ids: List<Int>) {
        if (ids.isEmpty()) return
        val host = runCatching { HomeWidgetHost(hostApp(context)) }
            .onFailure { ModLog.e("AppDetailsActions HomeWidgetHost unavailable", it) }
            .getOrNull() ?: return
        ids.forEach { id ->
            runCatching { host.deleteAppWidgetId(id) }
                .onFailure { ModLog.e("AppDetailsActions deleteAppWidgetId($id) failed", it) }
        }
    }

    // ---- 整体覆盖入口 ------------------------------------------------------

    /**
     * 一次性用真实宿主实现覆盖 `LauncherActions` 默认空 lambda（保持 data class copy 单点，
     * 避免多处 copy 字段重复/顺序错乱）。
     *
     * @param resourceContext 模块资源 Context（`LocalContext.current`），仅取模块字符串。
     * @param hostContext 宿主 Context（`LocalHostContext.current`），所有数据/系统调用用。
     * @param scope 路由级长生命周期 scope（写库不被弹层关闭取消）。
     * @param uiState 当前投影（saveFolder 成员解析 / 类别收藏序用；按需读取）。
     * @param onDataChanged 需手动刷新桌面应用列表时的回调（路由接 `viewModel::refreshApps`）。
     * @param onRequestPopupWidgetPicker 弹层 widget 添加（`addPopupWidget`）→ 路由打开 WidgetPicker。
     */
    fun hostOverrides(
        resourceContext: Context,
        hostContext: Context,
        scope: CoroutineScope,
        base: LauncherActions,
        uiState: () -> LauncherUiState,
        onDataChanged: () -> Unit = {},
        onRequestPopupWidgetPicker: (String) -> Unit = {},
    ): LauncherActions {
        val favorites = {
            runCatching {
                val state = uiState()
                (state.favoriteOrder + state.favoriteItems.map(LauncherApp::key)).distinct()
            }.getOrDefault(emptyList())
        }
        return base.copy(
            rename = rename(hostContext, scope, onDataChanged),
            hideApp = hideApp(hostContext, scope),
            setHiddenApps = setHiddenApps(hostContext, scope),
            updatePopup = updatePopup(hostContext, scope),
            saveFolder = saveFolder(hostContext, scope, uiState),
            updateFolder = updateFolder(hostContext, scope),
            setFolderAutoHide = setFolderAutoHide(hostContext, scope),
            setFolderAppStack = setFolderAppStack(hostContext, scope),
            deleteFolder = deleteFolder(hostContext, scope),
            updateSettings = updateSettings(hostContext, scope),
            rememberShortcut = rememberShortcut(hostContext),
            addPopupWidget = addPopupWidget(hostContext, scope, onRequestPopupWidgetPicker),
            refreshApps = onDataChanged,
            saveAppCategory = saveAppCategory(hostContext, scope, favorites),
            updateAppCategory = updateAppCategory(hostContext, scope, favorites),
            deleteAppCategory = deleteAppCategory(hostContext, scope, favorites),
            toggleCategoryItem = toggleCategoryItem(hostContext, scope, favorites),
            showShortcutInAppList = showShortcutInAppList(hostContext, scope, onDataChanged),
            screenTime = screenTime(hostContext),
            storePage = storePage(hostContext),
            copyPackageName = copyPackageName(hostContext, resourceContext),
            appInfo = appInfo(hostContext),
            uninstall = uninstall(hostContext),
        )
    }

    // ---- G-2：数据类动作（宿主 Room / SP 真实落库）--------------------------

    /**
     * 上游 `LauncherViewModel.renameApp`（v1.2.4 `:1346-1375`）：
     *  - 最近安装 / 工作资料 / 私密空间文件夹 → 改设置模型名称（Room launcher_settings）；
     *  - 普通文件夹 → folders 表改名；
     *  - 应用 / 快捷方式 → `LauncherPreferences.rename`（SP `label:<key>`，空 = 清除回落原名）；
     *    快捷方式再 `rememberShortcut` 更新 saved_shortcuts 行；
     *    完成后 `onDataChanged()`（= `viewModel.refreshApps()`）让 AppsLoader 按 renames 重装饰。
     */
    fun rename(context: Context, scope: CoroutineScope, onDataChanged: () -> Unit = {}): (LauncherApp, String) -> Unit = { app, label ->
        val folderId = app.folderId
        scope.launchWrite(
            "AppDetailsActions.rename(${app.key})",
            // 应用/快捷方式改名要重装饰（renames SP 非 Room Flow）；三类内置档案/最近安装文件夹
            // 名落在 settings（folderApps 的已装饰 label 需重算）；普通文件夹名由 SettingsSync
            // 观察 folders 流自动触发轻量重装饰（G-6）。
            onSuccess = {
                if (folderId == null || folderId == RecentlyInstalledFolderId ||
                    folderId == WorkProfileFolderId || folderId == PrivateSpaceFolderId) onDataChanged()
            },
        ) {
            when (folderId) {
                RecentlyInstalledFolderId -> settingsRepository(context).mutateSettings { settings ->
                    settings.copy(listAppearance = settings.listAppearance.copy(
                        recentlyInstalledName = label.trim().takeIf(String::isNotEmpty)))
                }
                WorkProfileFolderId -> settingsRepository(context).mutateSettings { settings ->
                    settings.copy(workProfile = settings.workProfile.copy(
                        name = label.trim().ifBlank { WorkProfileDefaultName }))
                }
                PrivateSpaceFolderId -> settingsRepository(context).mutateSettings { settings ->
                    settings.copy(privateSpace = settings.privateSpace.copy(
                        name = label.trim().ifBlank { PrivateSpaceDefaultName }))
                }
                null -> {
                    LauncherPreferences(hostApp(context)).rename(app.key, label)
                    if (app.shortcut != null) itemsRepository(context).rememberShortcut(app)
                }
                else -> settingsRepository(context).updateFolder(folderId, name = label)
            }
        }
    }

    /** 上游 `LauncherViewModel.hideApp`：hidden_apps 表插入（桌面 SettingsSync 观察流即时生效）。 */
    fun hideApp(context: Context, scope: CoroutineScope): (LauncherApp) -> Unit = { app ->
        scope.launchWrite("AppDetailsActions.hideApp(${app.key})") {
            settingsRepository(context).hideApp(app.key)
        }
    }

    /** 上游 `LauncherViewModel.setHiddenApps`：hidden_apps 全量替换（保留用户手动隐藏集合语义）。 */
    fun setHiddenApps(context: Context, scope: CoroutineScope): (Set<String>) -> Unit = { keys ->
        scope.launchWrite("AppDetailsActions.setHiddenApps") {
            settingsRepository(context).setHiddenApps(keys)
        }
    }

    /**
     * 上游 `LauncherViewModel.updatePopup`（v1.2.4 `:1447-1452`）：
     * 1) `rememberPopupItems(defaults + owner)` 保证快捷方式成员可解析；
     * 2) `LauncherItemsRepository.updatePopup(owner.key, defaults, transform)` 落 app_popups
     *    （module 侧自带应用堆只收应用的过滤 + 返回被移除的 widgetId）；
     * 3) 被移除的 widget host id 逐个 `deleteAppWidgetId` 回收。
     * 写后 `popups`/`folders` 的 Room 观察流（SettingsSync）自动刷新弹层与桌面。
     */
    fun updatePopup(
        context: Context,
        scope: CoroutineScope,
    ): (LauncherApp, List<LauncherApp>, (List<PopupItem>) -> List<PopupItem>) -> Unit = { owner, defaults, transform ->
        scope.launchWrite("AppDetailsActions.updatePopup(${owner.key})") {
            rememberPopupItems(context, defaults + listOf(owner))
            val removed = itemsRepository(context).updatePopup(
                owner.key,
                defaults.map { PopupItem(it.key) },
                transform,
            )
            releaseWidgetIds(context, removed)
        }
    }

    /**
     * 上游 `LauncherViewModel.saveFolder`（v1.2.4 `:1649-1655`）：成员快捷方式先记住/pin，
     * 再 `LauncherSettingsRepository.saveFolder`（folders 行 + `folder:<id>` 成员行）。
     * 成员解析在调用线程（主线程）从当前 `uiState` 快照取，IO 只做写库。
     */
    fun saveFolder(context: Context, scope: CoroutineScope, uiState: () -> LauncherUiState): (LauncherFolder) -> Unit = { folder ->
        val snapshot = folder.copy(appKeys = folder.appKeys.toList())
        val members = snapshot.appKeys.mapNotNull { key -> uiState().findItem(key) }
        scope.launchWrite("AppDetailsActions.saveFolder(${snapshot.id})") {
            rememberPopupItems(context, members)
            settingsRepository(context).saveFolder(snapshot)
        }
    }

    /** 上游 `LauncherViewModel.updateFolder`：name/placement/appListAtBottom 的局部更新（null = 保持原值）。 */
    fun updateFolder(
        context: Context,
        scope: CoroutineScope,
    ): (String, String?, FolderPlacement?, Boolean?) -> Unit = { id, name, placement, appListAtBottom ->
        scope.launchWrite("AppDetailsActions.updateFolder($id)") {
            settingsRepository(context).updateFolder(
                id, name = name, placement = placement, appListAtBottom = appListAtBottom)
        }
    }

    /** 上游 `LauncherViewModel.setFolderAutoHide`：文件夹成员派生隐藏（hidden_apps 表不动）。 */
    fun setFolderAutoHide(context: Context, scope: CoroutineScope): (String, Boolean) -> Unit = { id, enabled ->
        scope.launchWrite("AppDetailsActions.setFolderAutoHide($id)") {
            settingsRepository(context).updateFolder(id, autoHideApps = enabled)
        }
    }

    /** 上游同步 1.2.0：文件夹切换为横向应用堆或改回普通文件夹。 */
    fun setFolderAppStack(context: Context, scope: CoroutineScope): (String, Boolean) -> Unit = { id, enabled ->
        scope.launchWrite("AppDetailsActions.setFolderAppStack($id)") {
            settingsRepository(context).updateFolder(id, isAppStack = enabled)
        }
    }

    /**
     * 上游 `LauncherViewModel.deleteFolder`（v1.2.4 `:1674-1680`）：删除 folder 行 + `folder:<id>`
     * 成员行 + 图标设计，回收成员 widget host id。
     *
     * module 的 `LauncherSettingsRepository.deleteFolder` 未做上游的「其它弹层 / 类别里的
     * folder:<id> 引用清理」（data 目录本批禁改），故在此补偿，避免应用堆被删后首页/
     * 类别残留幽灵引用。
     */
    fun deleteFolder(context: Context, scope: CoroutineScope): (String) -> Unit = { id ->
        scope.launchWrite("AppDetailsActions.deleteFolder($id)") {
            val key = "folder:$id"
            val removed = settingsRepository(context).deleteFolder(id)
            val itemsDao = LauncherDatabase.getInstance(hostApp(context)).itemsDao()
            itemsDao.readPopups().forEach { popup ->
                val items = PopupItem.decode(popup.itemsJson)
                if (items.any { it.key == key }) {
                    itemsDao.savePopup(popup.copy(itemsJson = PopupItem.encode(items.filterNot { it.key == key })))
                }
            }
            settingsRepository(context).mutateSettings { settings ->
                val categories = settings.appCategories ?: return@mutateSettings settings
                if (categories.none { key in it.itemKeys }) settings
                else settings.copy(appCategories = categories.map { it.copy(itemKeys = it.itemKeys - key) })
            }
            releaseWidgetIds(context, removed)
        }
    }

    /**
     * 上游 `LauncherViewModel.updateSettings`：Room `launcher_settings` read-modify-write。
     * `SettingsSync` 观察 `observeSettings` → `GraceHomeUiState.settings` 自动刷新桌面/弹层
     * （例：详情面板「隐藏最近安装」→ `listAppearance.showRecentlyInstalled = false`）。
     */
    fun updateSettings(context: Context, scope: CoroutineScope): ((LauncherSettings) -> LauncherSettings) -> Unit = { transform ->
        scope.launchWrite("AppDetailsActions.updateSettings") {
            settingsRepository(context).mutateSettings(transform)
        }
    }

    /**
     * 上游 `LauncherViewModel.rememberShortcut`：suspend，供 `PopupEditorScreen` 的
     * ShortcutPicker onSelect 在协程里 await 后决定是否继续 `updatePopup`。
     * 落 saved_shortcuts（Room 流刷新）并 pin 动态快捷方式。
     */
    fun rememberShortcut(context: Context): suspend (LauncherApp) -> Boolean = { app ->
        withContext(Dispatchers.IO) {
            runCatching {
                if (app.shortcut != null) rememberPopupItems(context, listOf(app))
                true
            }.getOrElse { error ->
                logFailure("AppDetailsActions.rememberShortcut(${app.key})", error)
                false
            }
        }
    }

    /**
     * 上游 `LauncherViewModel.addPopupWidget`（v1.2.4 `LauncherScreen.kt:472-478`）：
     * 先 `ensurePopup(owner, defaults)` 把默认成员行落库（否则首次加 widget 时
     * `WidgetController.addPopupTo` 的 `updatePopup(ownerKey, emptyList())` 会把默认成员丢失），
     * 再请求路由打开弹层模式 WidgetPicker。
     */
    fun addPopupWidget(
        context: Context,
        scope: CoroutineScope,
        onRequestPopupWidgetPicker: (String) -> Unit,
    ): (LauncherApp, List<LauncherApp>) -> Unit = { owner, defaults ->
        // 先落库再开 picker（onSuccess 回主线程）：避免 WidgetController.addPopupTo 的
        // updatePopup(ownerKey, emptyList()) 与 ensurePopup 并发写同一行互相覆盖。
        scope.launchWrite(
            "AppDetailsActions.addPopupWidget(${owner.key})",
            onSuccess = { onRequestPopupWidgetPicker(owner.key) },
        ) {
            rememberPopupItems(context, defaults + listOf(owner))
            itemsRepository(context).updatePopup(owner.key, defaults.map { PopupItem(it.key) }) { it }
        }
    }

    // ---- 应用类别（AppCategory）动作（上游 mutateAppCategories 宿主等价）----

    /**
     * 上游 `LauncherSettingsRepository.mutateAppCategories`（v1.2.4 `:147-152`）的宿主实现：
     * module 的 `LauncherSettingsRepository` 未搬该方法，用其 `mutateSettings` 事务 +
     * 同 module 的 `migrateHomeCategories` / `synchronizeCategoryPlacement` 组合还原。
     */
    private suspend fun mutateCategories(
        context: Context,
        favorites: List<String>,
        transform: (List<AppCategory>) -> List<AppCategory>,
    ) {
        settingsRepository(context).mutateSettings { current ->
            val migrated = migrateHomeCategories(current, favorites)
            val categories = transform(requireNotNull(migrated.appCategories))
            synchronizeCategoryPlacement(migrated, migrated.copy(appCategories = categories))
        }
    }

    fun saveAppCategory(
        context: Context,
        scope: CoroutineScope,
        favorites: () -> List<String>,
    ): (AppCategory) -> Unit = { category ->
        val favoriteKeys = favorites()
        scope.launchWrite("AppDetailsActions.saveAppCategory(${category.id})") {
            mutateCategories(context, favoriteKeys) { categories ->
                if (categories.any { it.id == category.id }) categories else categories + category
            }
        }
    }

    fun updateAppCategory(
        context: Context,
        scope: CoroutineScope,
        favorites: () -> List<String>,
    ): (String, (AppCategory) -> AppCategory) -> Unit = { id, transform ->
        val favoriteKeys = favorites()
        scope.launchWrite("AppDetailsActions.updateAppCategory($id)") {
            mutateCategories(context, favoriteKeys) { categories ->
                categories.map { if (it.id == id) transform(it).copy(id = id) else it }
            }
        }
    }

    fun deleteAppCategory(
        context: Context,
        scope: CoroutineScope,
        favorites: () -> List<String>,
    ): (String) -> Unit = { id ->
        if (id !in BuiltInCategoryIds) {
            val favoriteKeys = favorites()
            scope.launchWrite("AppDetailsActions.deleteAppCategory($id)") {
                mutateCategories(context, favoriteKeys) { categories -> categories.filterNot { it.id == id } }
            }
        }
    }

    /** 上游 `LauncherViewModel.toggleCategoryItem`：仅手动类别可增删成员；快捷方式先记住/pin。 */
    fun toggleCategoryItem(
        context: Context,
        scope: CoroutineScope,
        favorites: () -> List<String>,
    ): (String, LauncherApp) -> Unit = { id, app ->
        val favoriteKeys = favorites()
        scope.launchWrite("AppDetailsActions.toggleCategoryItem($id, ${app.key})") {
            rememberPopupItems(context, listOf(app))
            mutateCategories(context, favoriteKeys) { categories ->
                categories.map { category ->
                    if (category.id != id || category.inclusion != CategoryInclusion.Manual) category
                    else category.copy(
                        itemKeys = if (app.key in category.itemKeys) category.itemKeys - app.key
                        else category.itemKeys + app.key,
                    )
                }
            }
        }
    }

    // ---- P5b 既有六项（保留）-----------------------------------------------

    /**
     * 上游 `LauncherSheets.kt:372` —— 跳应用商店详情页。
     * 先试 `market://`（各家商店通用 scheme），再回落 `ACTION_VIEW` https 详情页。
     */
    fun storePage(context: Context): (LauncherApp) -> Unit = { app ->
        runCatching {
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = market.resolveActivity(context.packageManager) != null
            context.startActivity(if (resolved) market else Intent(Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ModLog.e("AppDetailsActions.storePage failed: ${app.packageName}", it) }
    }

    /**
     * 上游 `LauncherSheets.kt:376` —— 复制包名到剪贴板。
     * 剪贴板用宿主 Context（前台归属正确），Toast 文案取模块资源（M4：独立 `grace_` 名）。
     */
    fun copyPackageName(context: Context, resourceContext: Context = context): (LauncherApp) -> Unit = { app ->
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching
            clipboard.setPrimaryClip(ClipData.newPlainText(app.label, app.packageName))
            Toast.makeText(context, resourceContext.getString(R.string.grace_package_copied, app.packageName),
                Toast.LENGTH_SHORT).show()
        }.onFailure { ModLog.e("AppDetailsActions.copyPackageName failed: ${app.packageName}", it) }
    }

    /**
     * 上游 `LauncherSheets.kt:349` —— 该应用的数字健康/使用时长页。
     *
     * 两级降级（契约 G5：无能力时降级而非崩溃或空白）：
     *  1. 先按上游逐字发 `Settings.ACTION_APP_USAGE_SETTINGS` + EXTRA_PACKAGE_NAME
     *     （系统「应用使用时长」页）。**启动该页不需要 PACKAGE_USAGE_STATS**
     *     —— 宿主只 startActivity，不读用量，故 G1 不冲突。
     *  2. 系统页不可解析（部分 MIUI 版本）→ 转发到模块进程的 DigitalWellbeing 设置页，
     *     由模块进程用 `UsageRepository` 读真实数据（`PUSH_USAGE` 桥回推宿主）。
     */
    fun screenTime(context: Context): (LauncherApp) -> Unit = { app ->
        runCatching {
            val usage = Intent(Settings.ACTION_APP_USAGE_SETTINGS)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, app.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (android.os.Build.VERSION.SDK_INT >= 29 && usage.resolveActivity(context.packageManager) != null) {
                context.startActivity(usage)
            } else {
                openGraceSettingsInModule(context, page = "DigitalWellbeing")
            }
        }.onFailure { ModLog.e("AppDetailsActions.screenTime failed: ${app.packageName}", it) }
    }

    /**
     * 上游 `LauncherSheets.kt:338` —— 切换已保存快捷方式的 `showInAppList`。
     *
     * 复用既有落库入口 `LauncherItemsRepository.rememberShortcut(app, showInAppList)`：
     * 它按 key upsert 并保留其余字段（LauncherItems.kt:164），无需新增 DAO（data 目录本批禁改）。
     * Room 写操作挂到 IO 协程，不阻塞宿主主线程。
     *
     * @param onChanged 落库成功后回调。**消费段必需**：宿主 `shownShortcutKeys` 由
     *   `AppsLoader.decorate()` 一次性 `readShortcuts()` 派生，非 Flow 观察 ——
     *   不触发重装饰则开关翻转后 UI 恒不变（"写了但看不见"）。
     */
    fun showShortcutInAppList(context: Context, scope: CoroutineScope, onChanged: () -> Unit = {}): (LauncherApp, Boolean) -> Unit = { app, show ->
        scope.launchWrite("AppDetailsActions.showShortcutInAppList(${app.key})", onSuccess = onChanged) {
            itemsRepository(context).rememberShortcut(app, showInAppList = show)
        }
    }

    /**
     * 上游 `LauncherSheets.kt:352` 的卸载入口 —— 宿主可直接发
     * `ACTION_DELETE`（系统卸载确认框），无需模块权限。
     */
    fun uninstall(context: Context): (LauncherApp) -> Unit = { app ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_DELETE,
                Uri.fromParts("package", app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ModLog.e("AppDetailsActions.uninstall failed: ${app.packageName}", it) }
    }

    /** 上游 `LauncherSheets.kt:347` 的应用信息入口 —— 系统应用详情页。 */
    fun appInfo(context: Context): (LauncherApp) -> Unit = { app ->
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ModLog.e("AppDetailsActions.appInfo failed: ${app.packageName}", it) }
    }
}
