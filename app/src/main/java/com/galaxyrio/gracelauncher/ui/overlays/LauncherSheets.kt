/*
 * P5a 弹层框架 —— 移植自 GraceLauncher v1.2.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/overlays/LauncherSheets.kt（544 行）
 *
 * 【本批范围】只建框架，不迁移任何现有 sheet。ui/overlays/ShortcutPopup.kt /
 *   AgendaSheet.kt / PopupWidgetEditor.kt / IconPackGrid.kt / ItemSelectionScreen.kt
 *   一律未改动，仍走各自现有的同窗口呈现路径。
 *
 * 【与上游的差异 —— 必须先读】
 *   上游 LauncherSheets.kt 的主体是 `LauncherOverlays` 分发器 + AppDetailsSheet /
 *   CategoryPicker / CategoryAppsSheet / TextEntryDialog / FolderPlacementDialog /
 *   DeleteFolderDialog / PanelAction，底层用 ModalBottomSheet（独立窗口）。
 *   本模块无法逐字移植，原因有三（均为硬约束，非取舍）：
 *
 *   1. 【符号冲突 · 不可解】上游该文件的顶层声明在本模块同包已存在：
 *        LauncherOverlay      → HomeSheets.kt:68
 *        LauncherPanelTheme   → HomeSheets.kt:84
 *        panelWindowHeight    → HomeSheets.kt:90
 *        PanelAction          → HomeSheets.kt:256（且模块版无 iconRotation/onClickLabel）
 *        LauncherOverlays     → HomeSheets.kt:100
 *        TextEntryDialog      → SettingsDialogs.kt:35
 *        FolderPlacementDialog→ SettingsDialogs.kt:53
 *        DeleteFolderDialog   → SettingsDialogs.kt:85
 *        FolderPlacementChoice→ SettingsDialogs.kt:75（private，同包亦冲突）
 *      同包重复声明 = 编译期 redeclaration 错误。本批禁止修改现有文件，
 *      故上述符号一律【不移植】，改由本文件提供新增符号 `LauncherSheetHost`。
 *
 *   2. 【hotfix2 实锤 · 不可用 ModalBottomSheet】HomeSheets.kt:15-19 记录：
 *      ModalBottomSheet 底层是 ModalBottomSheetPopup（独立窗口），Compose 1.12 会把
 *      该窗口子树的 LocalContext 重置为宿主 Context —— 模块 GraceHomeRoot.kt:125
 *      用 `LocalContext provides moduleContext` 覆盖的资源链被打断，stringResource
 *      解析到宿主资源（历史事故：按钮渲染成 "400"）。
 *      故本框架沿用模块既定的【同窗口底部面板】实现，几何常量逐字取自上游：
 *        顶部圆角 22dp / scrim Black 60% / 高度上限 windowHeight * 0.9f /
 *        contentInsets = layout.contentInsets（左/上/右，bottom=0）∪ IME /
 *        底部安全区由内容侧经 launcherSheetBottomInset() 补进滚动内容。
 *
 *   3. 【契约 M7】弹层涉及 Window / IME / insets，宿主进程零崩溃是底线：
 *      手势、动画、窗口设置全包 runCatching + ModLog，失败降级不抛。
 *
 * 【后续迁移批次须知】
 *   - `launcherSheetBottomInset()` 用 checkNotNull（上游逐字），只在
 *     LauncherSheetHost 的 content 槽内调用是安全的；在宿主树裸调会抛。
 *   - 拖拽关闭目前只挂在 sheet 顶部 28dp 的拖拽条上（LauncherSheetDragHandleHeight）。
 *     整面拖拽（上游 ModalBottomSheet 行为）需要 NestedScrollConnection 与列表滚动
 *     协同，本批未实现 —— 迁移批次若需要，按 sheet 逐个评估。
 */
package com.galaxyrio.gracelauncher.ui.overlays

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homemode4miui.R
import com.homemode4miui.util.ModLog
import com.galaxyrio.gracelauncher.data.FolderPlacement
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.PopupItem
import com.galaxyrio.gracelauncher.data.RecentlyInstalledFolderId
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

/** 上游 ModalBottomSheet 几何：顶部圆角 22dp。 */
private val LauncherSheetTopRadius = 22.dp

/** 上游 ModalBottomSheet 几何：scrimColor = Color.Black.copy(alpha = 0.6f)。 */
private const val LauncherSheetScrimAlpha = 0.6f

/** 上游 ModalBottomSheet 几何：content 高度上限 = windowHeight * 0.9f。 */
private const val LauncherSheetMaxHeightFraction = 0.9f

/** 上游 sheet 面板阴影（模块既有同窗口面板一致：8dp）。 */
private val LauncherSheetElevation = 8.dp

/** 拖拽条高度 —— 唯一挂载下拉关闭手势的区域，避免与列表/横向滑动冲突。 */
private val LauncherSheetDragHandleHeight = 28.dp

/** 下拉超过行程该比例即关闭（ModalBottomSheet 的 settled/expanded 阈值近似）。 */
private const val LauncherSheetDismissFraction = 0.35f

private const val LauncherSheetEnterMillis = 260
private const val LauncherSheetExitMillis = 200

/**
 * P5a 统一弹层容器 —— 上游 `LauncherOverlays` 中 ModalBottomSheet 段（v1.2.4
 * LauncherSheets.kt:236-280）的同窗口等价实现。
 *
 * 呈现：同窗口 scrim（Black 60%，随下拉渐隐）+ 贴底 Surface（顶部圆角 22dp，阴影 8dp）。
 * 关闭手感：scrim 点按 / 系统返回 / 顶部拖拽条下拉（超 35% 行程关闭，否则回弹）。
 * insets：向 content 槽提供 [LocalLauncherSheetLayout]，内容侧用
 *   [launcherSheetBottomInset] 把底部安全区补进滚动内容（上游同语义）。
 *
 * @param hideStatusBar 透传 [launcherSheetLayout] / [LauncherSheetSystemBars]。
 * @param onDismissRequest 关闭回调 —— 在退场动画【结束后】触发（协程被取消时亦保证触发，
 *   不会卡住半关状态）。
 * @param sheetTag 根节点 testTag，默认沿用模块既有的 "launcher_sheet"。
 * @param containerColor 默认 surface；日程面板等上游用 surfaceContainer 的场景可覆盖。
 * @param maxHeightFraction 上游固定 0.9f，仅在确有需要时覆盖。
 * @param dragToDismiss 关掉后只保留 scrim 点按 / 返回键关闭。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LauncherSheetHost(
    hideStatusBar: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetTag: String = "launcher_sheet",
    containerColor: Color = MaterialTheme.colorScheme.surface,
    maxHeightFraction: Float = LauncherSheetMaxHeightFraction,
    dragToDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layout = launcherSheetLayout(hideStatusBar)
    val density = LocalDensity.current
    val windowHeightPx = with(density) { layout.windowHeight.toPx() }
    val maxHeight = layout.windowHeight * maxHeightFraction
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val scope = rememberCoroutineScope()

    // 0 = 完全呈现；正值 = 已向底边下拉的距离（px）。
    val offset = remember { Animatable(windowHeightPx) }
    // 显式持有状态对象（不用 `by` 委托）—— close()/settleBack() 是普通局部函数，
    // 捕获状态对象而非捕获委托值，避免闭包读到陈旧值。
    val sheetHeight = remember { mutableFloatStateOf(0f) }
    val closing = remember { mutableStateOf(false) }

    // 关闭行程：优先用实测面板高度，尚未测量时回落窗口高度（保证退场动画有终点）。
    val travel = if (sheetHeight.floatValue > 0f) sheetHeight.floatValue else windowHeightPx

    fun settleBack() {
        scope.launch { runCatching { offset.animateTo(0f, tween(LauncherSheetExitMillis)) } }
    }

    fun close() {
        if (closing.value) return
        closing.value = true
        scope.launch {
            // finally 保证：即便动画被取消（父层提前摘除）也必定回调，不留半关状态。
            try {
                offset.animateTo(travel, tween(LauncherSheetExitMillis))
            } catch (t: Throwable) {
                ModLog.e("LauncherSheetHost exit animation failed", t)
            } finally {
                currentOnDismiss()
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { offset.animateTo(0f, tween(LauncherSheetEnterMillis)) }
        // 兜底：动画被打断时把面板拉回可见位置，绝不留下"有 scrim 没面板"的空屏。
        if (offset.value != 0f) runCatching { offset.snapTo(0f) }
    }

    BackHandler(enabled = !closing.value) { close() }

    Box(modifier.fillMaxSize().testTag(sheetTag)) {
        // Scrim —— 上游 ModalBottomSheet scrimColor = Black 60%，随下拉渐隐。
        Box(
            Modifier.matchParentSize()
                .drawBehind {
                    val progress = (1f - (offset.value / travel)).coerceIn(0f, 1f)
                    drawRect(Color.Black, alpha = LauncherSheetScrimAlpha * progress)
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { close() },
                )
                .clearAndSetSemantics {},
        )
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                // 上游：Box(Modifier.fillMaxWidth().heightIn(max = maxHeight + layout.bottomInset))
                // —— 限内容高度而非对话框锚定窗口，面板必须始终贴到物理底边。
                .heightIn(max = maxHeight + layout.bottomInset)
                .graphicsLayer { translationY = offset.value }
                .onGloballyPositioned { sheetHeight.floatValue = it.size.height.toFloat() },
            shape = RoundedCornerShape(topStart = LauncherSheetTopRadius, topEnd = LauncherSheetTopRadius),
            color = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = LauncherSheetElevation,
        ) {
            CompositionLocalProvider(LocalLauncherSheetLayout provides layout) {
                LauncherSheetSystemBars(hideStatusBar)
                Column(
                    Modifier.fillMaxWidth()
                        // 上游 contentWindowInsets = { layout.contentInsets.union(WindowInsets.ime) }
                        .windowInsetsPadding(layout.contentInsets)
                        .imePadding(),
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(LauncherSheetDragHandleHeight)
                            .testTag("$sheetTag:drag_handle")
                            .pointerInput(dragToDismiss, travel) {
                                if (!dragToDismiss) return@pointerInput
                                detectVerticalDragGestures(
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        val next = (offset.value + dragAmount).coerceAtLeast(0f)
                                        scope.launch { runCatching { offset.snapTo(next) } }
                                    },
                                    onDragEnd = {
                                        if (offset.value > travel * LauncherSheetDismissFraction) close()
                                        else settleBack()
                                    },
                                    onDragCancel = { settleBack() },
                                )
                            },
                    )
                    content()
                }
            }
        }
    }
}

/** 上游 LauncherSheets.kt:435 逐字（模块同包无同名声明，可直接新增）。 */
@Composable
internal fun PanelTitle(title: String) {
    Text(title, Modifier.padding(top = 26.dp, bottom = 24.dp), fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium)
}

// ---------------------------------------------------------------------------
// P5b：上游 LauncherSheets.kt 中「依赖已全部在模块存在」的符号补齐。
// 上游这三个符号是 private（同文件内由 LauncherOverlays 分发器消费）；模块的分发器
// 在 HomeSheets.kt（另一文件），故此处放宽为 internal，否则永不可挂载。
// 函数体逐字取自上游 v1.2.4，仅此可见性一处偏离（M1）。
// AppDetailsSheet 因依赖 4 个已裁剪 action + 6 个模块缺失的 LauncherOverlay 分支，
// 本批**不补**，依赖清单见交付报告。
// ---------------------------------------------------------------------------

/** 上游 LauncherSheets.kt:283-285 逐字。 */
private val DetailsContentInset = 12.dp
private val DetailsIconColumnWidth = 34.dp
private val DetailsIconTextSpacing = 20.dp

/** 上游 LauncherSheets.kt:397 逐字（依赖 PanelAction，本批已对齐 iconRotation/onClickLabel）。 */
@Composable
internal fun DetailsAction(symbol: LauncherSymbol, label: String, tag: String = label, iconRotation: Float = 0f, onClick: () -> Unit) {
    PanelAction(symbol, label, tag, iconColumnWidth = DetailsIconColumnWidth, iconTextSpacing = DetailsIconTextSpacing,
        iconRotation = iconRotation, onClick = onClick)
}

/**
 * 上游 LauncherSheets.kt:440 逐字。
 * 依赖：actions.updatePopup ✅ / actions.saveFolder ✅ / uiState.folders ✅ /
 *   uiState.folderItem ✅ / PopupItem ✅ / LauncherFolder ✅ / PanelTitle ✅ /
 *   PanelAction ✅ / TextEntryDialog ✅ / launcherSheetBottomInset() ✅
 * 必须挂进 [LauncherSheetHost] 的 content 槽（launcherSheetBottomInset 依赖其 CompositionLocal）。
 */
@Composable
internal fun CategoryPicker(app: LauncherApp, uiState: LauncherUiState, actions: LauncherActions, onDone: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp)) {
        PanelTitle(stringResource(R.string.add_to_folder))
        Text(app.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        uiState.folders.filterNot { it.isAppStack }.forEach { folder ->
            val isMember = app.key in folder.appKeys
            PanelAction(if (isMember) LauncherSymbol.Check else LauncherSymbol.Folder, folder.name) {
                actions.updatePopup(uiState.folderItem(folder), listOf(app)) { current ->
                    if (current.any { it.key == app.key }) current.filterNot { it.key == app.key } else current + PopupItem(app.key)
                }
                onDone()
            }
        }
        PanelAction(LauncherSymbol.Plus, stringResource(R.string.create_app_folder)) { creating = true }
        Spacer(Modifier.height(24.dp + launcherSheetBottomInset()))
    }
    if (creating) TextEntryDialog(stringResource(R.string.create_app_folder), "", { creating = false }, {
        actions.saveFolder(LauncherFolder(UUID.randomUUID().toString(), it, listOf(app.key), FolderPlacement.AppList))
        creating = false; onDone()
    })
}

/**
 * 上游 LauncherSheets.kt:464 逐字。
 * 依赖：uiState.allApps ✅ / uiState.categories ✅ / PanelTitle ✅ /
 *   panelWindowHeight() ✅(HomeSheets.kt:90) / launcherSheetBottomInset() ✅ / AppIcon ✅
 * 必须挂进 [LauncherSheetHost] 的 content 槽（launcherSheetBottomInset 依赖其 CompositionLocal）。
 */
@Composable
internal fun CategoryAppsSheet(name: String, uiState: LauncherUiState, onLaunch: (LauncherApp) -> Unit) {
    val bottomPadding = 24.dp + launcherSheetBottomInset()
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
        PanelTitle(name)
        LazyColumn(Modifier.heightIn(max = panelWindowHeight() * 0.65f + bottomPadding),
            contentPadding = PaddingValues(bottom = bottomPadding)) {
            items(uiState.allApps.filter { uiState.categories[it.key] == name }, key = LauncherApp::key) { app ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) { onLaunch(app) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(app, size = 36.dp)
                    Spacer(Modifier.width(20.dp))
                    Text(app.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// D7（2026-12-07）：AppDetailsSheet + 详情面分发器。
//
// 上游 LauncherSheets.kt:292-430 的 AppDetailsSheet 逐字移植，偏离仅 4 处（均为
// 模块硬约束，非取舍）：
//   1. 【不可解】上游用 ModalBottomSheet（独立窗口）承载 → 本模块用 P5a 的
//      [LauncherSheetHost]（同窗口）。hotfix2 实锤：ModalBottomSheet 会把子树
//      LocalContext 重置为宿主 Context，打断 GraceHomeRoot.kt:125 的模块 Context
//      覆盖，stringResource 解析到宿主资源（历史事故：按钮渲染成 "400"）。
//   2. 【模块无此字段】`folder.isWidgetStack` → 只判 `isAppStack`
//      （模块 LauncherFolder 只有 isAppStack，LauncherSettings.kt:124）。
//   3. 【模块无此字段】`app.shortcut.isPinned` → 只判 `app.key in uiState.savedShortcutKeys`
//      （模块 LauncherShortcut 无 isPinned；saved_shortcuts 表是"已保存"的权威集合）。
//   4. 【契约 M4】`R.string.uninstall` 模块无（会撞宿主资源 id）→ 用 `grace_uninstall`；
//      `remove_shortcut*` 三条同理新增 `grace_remove_shortcut*`。
//
// 上游 8 处 onChange(LauncherOverlay.Xxx) 已由 HomeSheets.kt:84-94 的分支补齐承接。
// ---------------------------------------------------------------------------

/**
 * 上游 LauncherSheets.kt:292-430 逐字（偏离见上方文件段注释）。
 * 必须挂进 [LauncherSheetHost] 的 content 槽（launcherSheetBottomInset 依赖其 CompositionLocal）。
 */
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun AppDetailsSheet(
    app: LauncherApp,
    actions: LauncherActions,
    onChange: (LauncherOverlay?) -> Unit,
    popupOwner: LauncherApp?,
    uiState: LauncherUiState,
    returnTo: LauncherOverlay.Folder?,
    fromAppList: Boolean,
) {
    var advanced by remember(app.key) { mutableStateOf(false) }
    val advancedRotation by animateFloatAsState(
        targetValue = if (advanced) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "advancedArrow",
    )
    var rename by remember(app.key) { mutableStateOf(false) }
    var confirmDelete by remember(app.key) { mutableStateOf(false) }
    var placement by remember(app.key) { mutableStateOf(false) }
    val isRecent = app.folderId == RecentlyInstalledFolderId
    val folder = if (isRecent) uiState.recentlyInstalledFolder(stringResource(R.string.recently_installed))
        else uiState.folders.firstOrNull { it.id == app.folderId }
    if (app.folderId != null && folder == null) {
        LaunchedEffect(app.key) { onChange(null) }
        return
    }
    if (folder != null && folder.isAppStack) {
        LaunchedEffect(folder.id) { onChange(LauncherOverlay.FolderSettings(folder.id)) }
        return
    }
    val renameTitle = stringResource(if (folder != null) R.string.rename_folder else R.string.rename_app)
    val editIconDescription = stringResource(R.string.icon_designer_title)
    // Extend touch surfaces into the gutter, keeping their inset content on the
    // same two columns as the header (icon center and text leading edge).
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp + launcherSheetBottomInset()).testTag("app_details")) {
        Row(Modifier.padding(horizontal = DetailsContentInset).padding(bottom = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app, modifier = Modifier.testTag("app_details_icon").clip(RoundedCornerShape(12.dp))
                .semantics { contentDescription = editIconDescription }
                .clickable(role = Role.Button, onClickLabel = editIconDescription) { onChange(LauncherOverlay.IconDesigner(app, popupOwner, returnTo, fromAppList)) }, size = DetailsIconColumnWidth)
            Spacer(Modifier.width(DetailsIconTextSpacing))
            Text(app.label, modifier = Modifier.weight(1f).testTag("app_details_title")
                .clickable(onClickLabel = renameTitle) { rename = true }.padding(vertical = 8.dp),
                fontSize = 25.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val owner = popupOwner?.let { uiState.findItem(it.key) ?: it } ?: app
        val privateRestricted = app.isPrivateSpace && !uiState.settings.privateSpace.exposesApps
        if (isRecent) {
            DetailsAction(LauncherSymbol.VisibilityOff, stringResource(R.string.hide_recently_installed), "hide_recently_installed") {
                actions.updateSettings { it.copy(listAppearance = it.listAppearance.copy(showRecentlyInstalled = false)) }
                onChange(null)
            }
        } else {
            if (app.shortcut != null) {
                val shown = app.key in uiState.shownShortcutKeys
                PanelAction(LauncherSymbol.Apps, stringResource(R.string.popup_show_in_app_list), "show_in_app_list",
                    iconColumnWidth = DetailsIconColumnWidth, iconTextSpacing = DetailsIconTextSpacing,
                    trailing = { Switch(shown, onCheckedChange = null) }) { actions.showShortcutInAppList(app, !shown) }
            }
            if (!privateRestricted) DetailsAction(LauncherSymbol.Home, stringResource(R.string.edit_homepage), "edit_favorites") {
                onChange(LauncherOverlay.Homepage(initialAppKey = app.key.takeIf { fromAppList && folder == null }))
            }
            if (folder != null) {
                DetailsAction(LauncherSymbol.Folder, stringResource(R.string.settings_folder_placement)) { placement = true }
                DetailsAction(LauncherSymbol.Delete, stringResource(R.string.settings_folder_delete), "folder_delete") { confirmDelete = true }
            } else {
                DetailsAction(LauncherSymbol.Info, stringResource(R.string.app_info)) { onChange(null); actions.appInfo(app) }
                if (!privateRestricted) {
                    DetailsAction(LauncherSymbol.Hourglass, stringResource(R.string.screen_time)) { onChange(null); actions.screenTime(app) }
                    DetailsAction(LauncherSymbol.Folder, stringResource(R.string.add_to_folder)) { onChange(LauncherOverlay.Categories(app, fromAppList)) }
                }
                if (app.shortcut == null) {
                    DetailsAction(LauncherSymbol.Delete, stringResource(R.string.grace_uninstall)) { onChange(null); actions.uninstall(app) }
                } else if (app.key in uiState.savedShortcutKeys) {
                    DetailsAction(LauncherSymbol.Delete, stringResource(R.string.grace_remove_shortcut), "remove_shortcut") { confirmDelete = true }
                }
            }
        }
        DetailsAction(LauncherSymbol.Chevron, stringResource(R.string.advanced), "advanced", iconRotation = advancedRotation) { advanced = !advanced }
        AnimatedVisibility(advanced) {
            Column {
                DetailsAction(LauncherSymbol.Edit, renameTitle) { rename = true }
                DetailsAction(LauncherSymbol.DesignServices, stringResource(R.string.icon_designer_title)) { onChange(LauncherOverlay.IconDesigner(app, popupOwner, returnTo, fromAppList)) }
                if (!isRecent && !privateRestricted) DetailsAction(LauncherSymbol.Outbound, stringResource(R.string.edit_app_popup, owner.label), "edit_popup") {
                    onChange(owner.folderId?.let { LauncherOverlay.FolderSettings(it) } ?: LauncherOverlay.EditPopup(owner, fromAppList))
                }
                if (folder == null) {
                    DetailsAction(LauncherSymbol.VisibilityOff, stringResource(R.string.hide_app), "app_details_hide") {
                        actions.hideApp(app); onChange(null)
                    }
                    val storeDescription = stringResource(R.string.store_page)
                    PanelAction(LauncherSymbol.Android, app.packageName, "app_details_package",
                        iconColumnWidth = DetailsIconColumnWidth, iconTextSpacing = DetailsIconTextSpacing,
                        onClickLabel = stringResource(R.string.copy_package_name),
                        trailing = {
                            IconButton(onClick = { onChange(null); actions.storePage(app) },
                                modifier = Modifier.testTag("app_details_store").semantics { contentDescription = storeDescription }) {
                                LauncherIcon(LauncherSymbol.Launch)
                            }
                        }) { actions.copyPackageName(app) }
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = DetailsContentInset).padding(top = 6.dp, bottom = 8.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        DetailsAction(LauncherSymbol.Settings, stringResource(R.string.grace_settings), "grace_settings") { onChange(LauncherOverlay.Settings) }
    }
    if (rename) TextEntryDialog(
        title = renameTitle, initial = app.label,
        onDismiss = { rename = false }, onSave = { actions.rename(app, it); rename = false },
        onReset = if (folder == null || isRecent) ({ actions.rename(app, ""); rename = false }) else null,
    )
    if (placement && folder != null) FolderPlacementDialog(folder.placement, folder.appListAtBottom, { placement = false }) { selected, atBottom ->
        actions.updateFolder(folder.id, null, selected, atBottom); placement = false
    }
    if (confirmDelete && folder != null) DeleteFolderDialog(folder.name, { confirmDelete = false }) {
        actions.deleteFolder(folder.id); onChange(null)
    }
    if (confirmDelete && app.shortcut != null) {
        val scope = rememberCoroutineScope()
        var removing by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!removing) confirmDelete = false },
            shape = RoundedCornerShape(40.dp),
            title = { Text(stringResource(R.string.grace_remove_shortcut)) },
            text = { Text(if (failed) stringResource(R.string.grace_remove_shortcut_failed)
                else stringResource(R.string.grace_remove_shortcut_confirmation, app.label)) },
            confirmButton = {
                TextButton(enabled = !removing, modifier = Modifier.testTag("shortcut_confirm_remove"), onClick = {
                    removing = true
                    scope.launch {
                        if (actions.removeShortcut(app)) {
                            confirmDelete = false
                            onChange(returnTo)
                        } else {
                            removing = false
                            failed = true
                        }
                    }
                }) { Text(stringResource(R.string.grace_remove_shortcut), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !removing, onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * D7 详情面分发器 —— 上游 `LauncherOverlays`（LauncherSheets.kt:265-281）中
 * ModalBottomSheet 段的同窗口等价实现，承接 HomeSheets.kt `details` 槽。
 *
 * G-2（2026-12-20）：AppDetailsSheet / CategoryPicker / PopupEditorScreen 子树用到的全部
 * 动作在此经 [AppDetailsActions.hostOverrides] 一次性整体覆盖 `LauncherActions` 默认值
 * （data class 默认 lambda 拿不到 Context）。契约 M7：全 runCatching + ModLog。
 *
 * @param onLaunchApp CategoryAppsSheet 点击成员时启动（上游 onChange(null); onLaunchApp(it)）。
 * @param onShortcutVisibilityChanged 写库后触发宿主重装饰的刷新回调（路由层接
 *   `viewModel::refreshApps`）：showInAppList 翻转、应用改名（SP renames）消费段必需。
 * @param hostContext 宿主 Context（路由层 `LocalHostContext.current`）：Room/SP/系统服务用。
 *   缺省回落 [LocalContext]（模块资源 Context，仅兼容非路由调用；模块包目录宿主不可写）。
 * @param hostScope 写库用长生命周期 scope（路由层 `rememberCoroutineScope`）：动作常在
 *   `actions.xxx(); onChange(null)` 后立即关闭弹层，用本组件内 rememberCoroutineScope 会被
 *   组合取消导致写库半途回滚 —— 必须由路由传入不随弹层关闭而取消的 scope。
 * @param onRequestPopupWidgetPicker `addPopupWidget`（弹层编辑器「添加小组件」）回调：
 *   路由层打开 WidgetPicker 弹层模式（同 `addPopupWidgetRequests` 既有流程）。
 */
@Composable
internal fun LauncherDetailsOverlays(
    overlay: LauncherOverlay,
    uiState: LauncherUiState,
    actions: LauncherActions,
    onChange: (LauncherOverlay?) -> Unit,
    onLaunchApp: (LauncherApp) -> Unit,
    onShortcutVisibilityChanged: () -> Unit = {},
    hostContext: Context = LocalContext.current,
    hostScope: CoroutineScope = rememberCoroutineScope(),
    onRequestPopupWidgetPicker: (String) -> Unit = {},
) {
    val context = LocalContext.current
    // 回调/状态用 rememberUpdatedState 留最新引用：remember 只需 context/hostContext/scope/actions，
    // 避免路由每次重组传入新 lambda 导致 real 重建。
    val uiStateRef = rememberUpdatedState(uiState)
    val dataChangedRef = rememberUpdatedState(onShortcutVisibilityChanged)
    val pickerRequestRef = rememberUpdatedState(onRequestPopupWidgetPicker)
    val real = remember(context, hostContext, hostScope, actions) {
        AppDetailsActions.hostOverrides(
            resourceContext = context,
            hostContext = hostContext,
            scope = hostScope,
            base = actions,
            uiState = { uiStateRef.value },
            onDataChanged = { dataChangedRef.value() },
            onRequestPopupWidgetPicker = { ownerKey -> pickerRequestRef.value(ownerKey) },
        )
    }
    val hideStatusBar = uiState.settings.hideStatusBar
    when (overlay) {
        is LauncherOverlay.AppDetails -> LauncherSheetHost(hideStatusBar, { onChange(overlay.returnTo) }) {
            AppDetailsSheet(
                app = if (overlay.app.folderId == RecentlyInstalledFolderId)
                    uiState.folderItem(uiState.recentlyInstalledFolder(stringResource(R.string.recently_installed)))
                    else uiState.findItem(overlay.app.key) ?: overlay.app,
                actions = real, onChange = onChange, popupOwner = overlay.popupOwner, uiState = uiState,
                returnTo = overlay.returnTo, fromAppList = overlay.fromAppList,
            )
        }
        is LauncherOverlay.Categories -> LauncherSheetHost(hideStatusBar, { onChange(null) }) {
            CategoryPicker(overlay.app, uiState, real) { onChange(LauncherOverlay.AppDetails(overlay.app, fromAppList = overlay.fromAppList)) }
        }
        is LauncherOverlay.CategoryApps -> LauncherSheetHost(hideStatusBar, { onChange(null) }) {
            CategoryAppsSheet(overlay.name, uiState) { onChange(null); onLaunchApp(it) }
        }
        is LauncherOverlay.EditPopup -> {
            // 上游 LauncherSheets.kt:141-146 逐字（模块 PopupEditorScreen 签名一致）。
            val back = { onChange(LauncherOverlay.AppDetails(overlay.app, fromAppList = overlay.fromAppList)) }
            BackHandler(onBack = back)
            PopupEditorScreen(uiState.findItem(overlay.app.key) ?: overlay.app, uiState, real, back)
        }
        // ---- 以下三类在模块没有宿主内可渲染的等价页：统一转发到模块 App 进程设置页 ----
        // 契约 M3（宿主适配集中在接缝）+ M7（零崩溃）：openGraceSettingsInModule 内部
        // 已 runCatching + ModLog（HomeSheets.kt:244）。
        // 用 LaunchedEffect 而非组合期直接调，避免在 composition 里 startActivity。
        is LauncherOverlay.IconDesigner -> LaunchedEffect(overlay) {
            openGraceSettingsInModule(context, page = "IconDesigner")
            onChange(LauncherOverlay.AppDetails(overlay.app, overlay.popupOwner, overlay.returnTo, overlay.fromAppList))
        }
        is LauncherOverlay.FolderSettings -> LaunchedEffect(overlay) {
            openGraceSettingsInModule(context, page = "folders")
            onChange(null)
        }
        LauncherOverlay.Settings -> LaunchedEffect(overlay) {
            openGraceSettingsInModule(context)
            onChange(null)
        }
        // Homepage 由 HomeSheets.kt 的 `favorites` 槽承载（模块 Favorites == 上游 Homepage），
        // 不会落到本分发器；此处仅为 when 穷尽。
        is LauncherOverlay.Homepage, is LauncherOverlay.Shortcuts, is LauncherOverlay.Folder,
        LauncherOverlay.Agenda, LauncherOverlay.IconPacks, LauncherOverlay.HomeWidgetMenu,
        LauncherOverlay.CustomWidgetMenu, is LauncherOverlay.Favorites -> Unit
    }
}

