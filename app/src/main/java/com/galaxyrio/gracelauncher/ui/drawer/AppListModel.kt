/*
 * P2 裁剪版 → G-3 完整版（2026-12-20）—— 移植自 GraceLauncher v1.2.4 / v1.3.1
 * （GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/drawer/AppListModel.kt
 *
 * 本批补齐（G-3 抽屉分组与排序 / G-10 usageRanking 排序 / G-16 应用列表开关）：
 *   - 类别区（CategoryPlacement.AppList + isVisible(headphones, minuteOfDay, dayOfWeek)）
 *     + AppListLayout.orderedKeys 区块排序（AllApps / BottomFolders / GraceLauncher / 类别）
 *   - 私密空间文件夹（privateFolder/privateExpanded/privateApps/PrivateStatus）
 *   - 最近安装文件夹（recentlyInstalledFolder，Grace 区）
 *   - Grace 区设置项（settingsApp：仅 appList.showGraceLauncher && showGraceSettings；
 *     模块 AppRepository 不产出 isLauncherSettings 项 → 恒 null，见交付报告）
 *   - usageRanking：字母区 eligible 应用按使用排名降序稳定排序（folder/profile/shortcut 保持原槽位）
 *   - 保留：FolderSection/GraceSection 常量、WorkStatus 工作资料空态、indexOfSection/letters
 */
package com.galaxyrio.gracelauncher.ui.drawer

import com.galaxyrio.gracelauncher.data.AppCategory
import com.galaxyrio.gracelauncher.data.AppListBlock
import com.galaxyrio.gracelauncher.data.AppListLayout
import com.galaxyrio.gracelauncher.data.CategoryIcon
import com.galaxyrio.gracelauncher.data.CategoryPlacement
import com.galaxyrio.gracelauncher.data.LauncherAlphabet
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherAppOrder
import com.galaxyrio.gracelauncher.data.LauncherFolder
import java.time.DayOfWeek
import java.time.LocalDate

const val FolderSection = "◇"
const val GraceSection = "grace-launcher"

sealed interface DrawerItem {
    val key: String
    val section: String

    data class Header(override val section: String) : DrawerItem {
        override val key = "header:$section"
    }

    data class App(val app: LauncherApp, override val section: String = app.section) : DrawerItem {
        override val key = if (section.startsWith("category:")) "$section:app:${app.key}" else app.key
    }
    data class Folder(val folder: LauncherFolder, override val section: String = FolderSection) : DrawerItem {
        override val key = if (section.startsWith("category:")) "$section:folder:${folder.id}" else "folder:${folder.id}"
    }
    data class PrivateApp(val app: LauncherApp) : DrawerItem {
        override val key = app.key
        override val section = FolderSection
    }
    data object PrivateStatus : DrawerItem {
        override val key = "private-space-status"
        override val section = FolderSection
    }

    /** 上游同步 v1.1.8 S8a：工作资料空态行（无应用时仍显示 setup 提示）。 */
    data object WorkStatus : DrawerItem {
        override val key = "work-profile-status"
        override val section = FolderSection
    }
}

class AppListModel(apps: List<LauncherApp>, folders: List<LauncherFolder> = emptyList(),
    privateFolder: LauncherFolder? = null, privateExpanded: Boolean = false, privateApps: List<LauncherApp> = emptyList(),
    recentlyInstalledFolder: LauncherFolder? = null,
    // 上游同步 v1.1.8 S8a：工作资料文件夹（抽屉底部区；无 managed profile 时恒 null 零变化）
    workFolder: LauncherFolder? = null, workExpanded: Boolean = false, workApps: List<LauncherApp> = emptyList(),
    usageRanking: Map<String, Long> = emptyMap(),
    appList: AppListLayout = AppListLayout(), categories: List<AppCategory> = emptyList(),
    categoryItems: Map<String, List<LauncherApp>> = emptyMap(), headphones: Boolean = false, minuteOfDay: Int = 0,
    dayOfWeek: DayOfWeek = LocalDate.now().dayOfWeek) {
    private val settingsApp = (apps.firstOrNull { it.isLauncherSettings && it.user == null }
        ?: apps.firstOrNull(LauncherApp::isLauncherSettings))
        .takeIf { appList.showGraceLauncher && appList.showGraceSettings }
    private val inlineFolders = folders.filter { it.placement.inAppList && !it.appListAtBottom }.associateBy(LauncherFolder::key)
    // Use exactly the same name/pinyin ordering and alphabet sections as apps.
    private val grouped = (apps.filterNot { it.key == settingsApp?.key } + inlineFolders.values.map(LauncherFolder::asApp))
        .sortedWith(LauncherAppOrder).groupBy(LauncherApp::section)
    private val appLetters = LauncherAlphabet.filter { it != "#" && it in grouped } +
        grouped.keys.filter { it !in LauncherAlphabet }.sorted() +
        if ("#" in grouped) listOf("#") else emptyList()
    private val drawerFolders = folders.filter { it.placement.inAppList && it.appListAtBottom }
    private val foldersByKey = (folders + listOfNotNull(privateFolder, workFolder, recentlyInstalledFolder))
        .associateBy(LauncherFolder::key)
    private val activeCategories: Map<String, AppCategory> = categories.asSequence()
        .filter { it.placement == CategoryPlacement.AppList && it.isVisible(headphones, minuteOfDay, dayOfWeek) }
        .map { if (it.icon == CategoryIcon.None) it.copy(icon = CategoryIcon.Circle) else it }
        .associateBy(AppCategory::key)
    val items: List<DrawerItem> = buildList {
        val categoryKeys = mutableSetOf<String>()
        appList.orderedKeys(categories).forEach { key ->
            when (key) {
                AppListBlock.AllApps.key -> appLetters.forEach { letter ->
                    add(DrawerItem.Header(letter))
                    val original = grouped.getValue(letter)
                    // Keep inline folders, profiles and shortcuts in their original slots.
                    fun eligible(app: LauncherApp) = app.user == null && app.folderId == null && app.shortcut == null
                    val sorted = original.filter(::eligible).sortedByDescending { usageRanking[it.packageName] ?: 0 }.iterator()
                    original.map { if (eligible(it)) sorted.next() else it }.forEach { app ->
                        val folder = inlineFolders[app.key]
                        add(if (folder == null) DrawerItem.App(app) else DrawerItem.Folder(folder, letter))
                    }
                }
                AppListBlock.BottomFolders.key -> {
                    if (drawerFolders.isNotEmpty() || privateFolder != null || workFolder != null) {
                        add(DrawerItem.Header(FolderSection))
                        drawerFolders.forEach { add(DrawerItem.Folder(it)) }
                        // 上游同步 v1.1.8 S8a：工作资料文件夹跟随用户文件夹之后（原版顺序）
                        if (workFolder != null) {
                            add(DrawerItem.Folder(workFolder))
                            if (workExpanded) {
                                workApps.forEach { add(DrawerItem.App(it, FolderSection)) }
                                if (workApps.isEmpty()) add(DrawerItem.WorkStatus)
                            }
                        }
                        // Profile contents stay with this group when the group is reordered.
                        if (privateFolder != null) {
                            add(DrawerItem.Folder(privateFolder))
                            if (privateExpanded) {
                                privateApps.forEach { add(DrawerItem.PrivateApp(it)) }
                                if (privateApps.isEmpty()) add(DrawerItem.PrivateStatus)
                            }
                        }
                    }
                }
                AppListBlock.GraceLauncher.key -> {
                    if (appList.showGraceLauncher && (recentlyInstalledFolder != null || settingsApp != null)) {
                        add(DrawerItem.Header(GraceSection))
                        recentlyInstalledFolder?.let { add(DrawerItem.Folder(it, GraceSection)) }
                        settingsApp?.let { add(DrawerItem.App(it, GraceSection)) }
                    }
                }
                else -> activeCategories[key]?.let { category ->
                    // Categories deduplicate among themselves; All apps remains complete.
                    val members = categoryItems[category.key].orEmpty().filter { categoryKeys.add(it.key) }
                    // Empty results, including duplicates claimed by earlier categories,
                    // have no heading or alphabet target. Their configured order is retained.
                    if (members.isNotEmpty()) {
                        add(DrawerItem.Header(category.key))
                        members.forEach { app ->
                            val folder = foldersByKey[app.key]
                            add(if (folder == null) DrawerItem.App(app, category.key) else DrawerItem.Folder(folder, category.key))
                        }
                    }
                }
            }
        }
    }
    val categorySections: Map<String, AppCategory> = items.asSequence().filterIsInstance<DrawerItem.Header>()
        .mapNotNull { activeCategories[it.section] }.associateBy(AppCategory::key)
    // Keep the rail in sync with every section, including launcher utilities.
    val letters: List<String> = items.filterIsInstance<DrawerItem.Header>().map { it.section }
    private val sectionIndices = items.mapIndexedNotNull { index, item ->
        (item as? DrawerItem.Header)?.let { it.section to index }
    }.toMap()

    /** Every index refers to the same complete list, even while other groups are hidden. */
    fun indexOfSection(letter: String): Int =
        sectionIndices[letter] ?: 0
}
