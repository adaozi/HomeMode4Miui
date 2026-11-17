/*
 * P9c（2026-11-16）：桌面「应用类别」行。
 *
 * 对齐上游 1.2.2 的实现方式（上游 HomeScreen.kt:409 起）：
 *   - 一个类别 = 一个可排序的首页条目，但**渲染成若干行**
 *     （上游注释："A category remains one sortable homepage item even though it renders several rows"）
 *   - 每一行就是普通的 `LauncherAppRow`，与收藏行的图标形状/缩放/名字/手势完全同源
 *   - **没有标题行**、没有成员计数、不截断成员（数量由类别自身的 appLimit / 成员集决定）
 *
 * 模块差异：上游把这一逻辑内联在 HomeScreen 的 entries 渲染里；模块 HomeScreen 仍是
 * 「区块 + 收藏」两段式，所以抽成独立组件，由 blockOrder 的 "category:<id>" 分支调用。
 */
package com.galaxyrio.gracelauncher.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.galaxyrio.gracelauncher.data.AppCategory
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.ui.components.LauncherAppRow

@Composable
internal fun CategoryRowBlock(
    category: AppCategory,
    members: List<LauncherApp>,
    onLaunch: (LauncherApp) -> Unit,
    onLongPress: (LauncherApp) -> Unit,
    showLabel: Boolean,
    modifier: Modifier = Modifier,
) {
    if (members.isEmpty()) return
    Column(modifier.fillMaxWidth().testTag("category_row:${category.id}")) {
        members.forEach { app ->
            LauncherAppRow(
                app = app,
                onClick = { onLaunch(app) },
                onLongClick = { onLongPress(app) },
                showLabel = showLabel,
                modifier = Modifier.testTag("category_member:${app.key}"),
            )
        }
    }
}
