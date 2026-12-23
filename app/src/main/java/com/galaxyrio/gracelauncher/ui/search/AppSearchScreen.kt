/*
 * 搜索页 —— 移植自 GraceLauncher v1.2.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/search/AppSearchScreen.kt
 *
 * G-8（2026-12-20，v1.2.4 搜索补齐）：恢复 P2 裁剪掉的三块能力 ——
 *   ① 联系人搜索：SearchContacts 索引 + 头像 + 点击拨号/联系人页（宿主进程 READ_CONTACTS 门禁，
 *      生命周期 ON_RESUME 重新判定，无权限时静默降级不显示联系人结果）。
 *   ② 网络搜索：结果列表底部「搜索网络」行 → SearchLauncher.internet（引擎/自定义 URL 取
 *      searchSettings；打开失败 Toast 降级）。
 *   ③ 别名检索与打分：rememberAppSearchNames → SearchNames(label/originalLabel/englishLabel)
 *      + SearchName 的 literal / transliterated 分级打分（SearchIndex.kt）；搜索栏尾部设置入口
 *      onSettings（Route 打开模块设置页 Search）。
 *
 * 模块适配（M1/M3）：
 *   - 上游经 uiState/actions 聚合取值；本模块保持显式小参数签名，新增 `searchSettings`
 *     （联系人/网络开关与搜索引擎配置）、`hostContext`（宿主 Context：联系人 provider /
 *     浏览器解析 —— 宿主进程里 LocalContext 是模块资源 Context，没有数据/包权限语义）、
 *     `onSettings`。
 *   - 联系人读取发生在宿主进程：SearchContacts.hasAccess() 判定宿主 UID 的 READ_CONTACTS
 *     授权态（唯一权威，G1/G3）；无权限 → 不 observe、无联系人行（G5）；权限恢复后回页
 *     ON_RESUME 自动生效，无需重开开关（G6）。
 *   - 文案：旧有 key（settings_search/search_no_results）沿用；G-8 新增文案走独立
 *     grace_search_ 前缀（res/values/strings_grace_search.xml，M4）。
 */
package com.galaxyrio.gracelauncher.ui.search

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.homemode4miui.R // P2：模块 namespace 为 com.homemode4miui，R 类随之（原版为 com.galaxyrio.gracelauncher.R）
import com.galaxyrio.gracelauncher.data.GraceButtonGesture
import com.galaxyrio.gracelauncher.data.IconDisplayStyle
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherAppOrder
import com.galaxyrio.gracelauncher.data.SearchContact
import com.galaxyrio.gracelauncher.data.SearchContacts
import com.galaxyrio.gracelauncher.data.SearchQuery
import com.galaxyrio.gracelauncher.data.SearchSettings
import com.galaxyrio.gracelauncher.platform.SearchLauncher
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherLayout
import com.galaxyrio.gracelauncher.ui.components.LauncherSearchBar
import com.galaxyrio.gracelauncher.ui.components.observeListGestures
import com.galaxyrio.gracelauncher.ui.components.rememberLauncherListGestureConnection
import com.galaxyrio.gracelauncher.ui.components.stableStatusBarInset
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance
import com.galaxyrio.gracelauncher.ui.theme.effectiveDisplay

// 上游 v1.2.4 原样形态（App / Contact / Internet 三类结果），G-8 恢复。
private sealed interface SearchResult {
    val key: String
    data class App(val app: LauncherApp) : SearchResult { override val key = "app:" + app.key }
    data class Contact(val contact: SearchContact) : SearchResult { override val key = "contact:" + contact.id }
    data object Internet : SearchResult { override val key = "search_internet_result" }
}

@Composable
internal fun AppSearchScreen(
    apps: List<LauncherApp>,
    recentAppKeys: List<String>,
    fuzzy: Boolean,
    suggestions: Boolean,
    // P5：onLaunch 透传结果行 iconBounds（Compose Rect，可空）——搜索启动同享图标动画
    onLaunch: (LauncherApp, Rect?) -> Unit,
    onDetails: (LauncherApp) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enterAlpha: Float = 1f,
    // 上游同步 v1.1.8 S3：下拉关闭灵敏度与桌面共享（上游经 uiState.settings 透传，
    // 本模块搜索屏为裁剪签名，改为显式参数由 Route 传入）
    swipeSensitivity: Int = 100,
    queryState: TextFieldState = rememberTextFieldState(),
    // G-8（v1.2.4）：联系人/网络开关 + 搜索引擎/自定义 URL 配置（Route 传 state.settings.searchSettings）
    searchSettings: SearchSettings = SearchSettings(),
    // G-8：宿主 Context（联系人 provider / 浏览器解析用；宿主进程里 LocalContext 是模块资源 Context）
    hostContext: Context = LocalContext.current,
    // G-8：搜索栏尾部设置按钮 → 模块设置页 Search（上游 onSettings）
    onSettings: () -> Unit = {},
) {
    val query = queryState.text.toString().trim()
    val keyboard = LocalSoftwareKeyboardController.current
    val appearance = LocalLauncherAppearance.current
    val unnamedContactLabel = stringResource(R.string.grace_search_unnamed_contact)
    val unavailableLabel = stringResource(R.string.grace_search_unavailable)
    // 上游 v1.2.4：联系人索引只在「搜索总开关 + 联系人开关 + 宿主已授权」同时成立时加载。
    // 权威判定 = SearchContacts.hasAccess()（宿主进程 UID 的 READ_CONTACTS；G1/G3）。
    val contactsSource = remember(hostContext, unnamedContactLabel) { SearchContacts(hostContext, unnamedContactLabel) }
    var hasContactsAccess by remember(contactsSource) {
        mutableStateOf(runCatching { contactsSource.hasAccess() }.getOrDefault(false))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, contactsSource) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasContactsAccess = runCatching { contactsSource.hasAccess() }.getOrDefault(false)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val contacts by produceState(emptyList<SearchContact>(), contactsSource, searchSettings.enabled,
        searchSettings.contacts, hasContactsAccess) {
        value = emptyList()
        if (searchSettings.enabled && searchSettings.contacts && hasContactsAccess) {
            contactsSource.observe().collect { value = it }
        }
    }
    // 上游 v1.2.4：多别名索引（label / originalLabel / englishLabel）后台构建，分级打分见 SearchIndex.kt。
    val names = rememberAppSearchNames(apps)
    val results: List<SearchResult> = remember(apps, names, contacts, query, fuzzy, suggestions,
        recentAppKeys, searchSettings, hasContactsAccess) {
        if (query.isEmpty()) {
            if (suggestions) {
                val byKey = apps.associateBy { it.key }
                recentAppKeys.mapNotNull(byKey::get).distinctBy { it.key }.take(5).map { SearchResult.App(it) }
            } else emptyList()
        } else {
            val term = SearchQuery(query, fuzzy)
            val matchedApps = apps.mapNotNull { app ->
                val score = names?.get(app.key)?.score(term) ?: return@mapNotNull null
                score to app
            }.sortedWith(compareBy<Pair<Int, LauncherApp>> { it.first }.thenComparator { a, b -> LauncherAppOrder.compare(a.second, b.second) })
            val matchedContacts = if (searchSettings.contacts && hasContactsAccess) contacts.mapNotNull { contact ->
                contact.score(term)?.let { it to contact }
            }.sortedBy { it.first } else emptyList()
            buildList {
                matchedApps.forEach { add(SearchResult.App(it.second)) }
                matchedContacts.forEach { add(SearchResult.Contact(it.second)) }
                if (searchSettings.internet) add(SearchResult.Internet)
            }
        }
    }
    fun open(result: SearchResult, bounds: Rect? = null) {
        keyboard?.hide()
        when (result) {
            is SearchResult.App -> {
                // 模块原生路径：先关搜索层，再走 Route 的 onLaunch（recordSearchApp + 启动动画）。
                onDismiss()
                onLaunch(result.app, bounds)
            }
            is SearchResult.Contact -> {
                val opened = runCatching { SearchLauncher.contact(hostContext, result.contact) }.getOrDefault(false)
                if (opened) onDismiss() else Toast.makeText(hostContext, unavailableLabel, Toast.LENGTH_SHORT).show()
            }
            SearchResult.Internet -> {
                val opened = runCatching { SearchLauncher.internet(hostContext, query, searchSettings) }.getOrDefault(false)
                if (opened) onDismiss() else Toast.makeText(hostContext, unavailableLabel, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val list = rememberLazyListState()
    // 上游同步 v1.1.8 S3（v1.1.7 特性）：结果列表顶部下拉关闭搜索页；
    // 与桌面共享 Lab 的 swipeSensitivity/距离/释放速度阈值。零消费观察，不抢行内手势。
    val searchOverscroll = rememberOverscrollEffect()
    val searchScrollConnection = rememberLauncherListGestureConnection(
        searchOverscroll, list, swipeSensitivity,
        canTrigger = { it == GraceButtonGesture.SwipeDown },
        onGesture = { keyboard?.hide(); onDismiss() },
    )
    LaunchedEffect(query) { list.requestScrollToItem(0) }
    val density = LocalDensity.current
    var searchBarHeight by remember { mutableStateOf(56.dp) }
    val listTop = 12.dp + searchBarHeight / 2
    // The IME resizes the viewport; navigation-bar space stays inside the list
    // so rows can draw behind the bar and still scroll fully above it.
    val bottomInset = WindowInsets.safeDrawing.exclude(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
    // Wallpaper tint and window blur are owned by the route, exactly as for the app list.
    Box(modifier.fillMaxSize().testTag("app_search")
        .nestedSearchGestures(searchScrollConnection)
        .graphicsLayer {
        alpha = enterAlpha
    }.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(top = stableStatusBarInset())
        .imePadding().padding(horizontal = 16.dp)) {
        // Clip at the field's widest part, where the overlaid pill conceals the
        // entire edge. Content padding preserves the first result's resting gap.
        LazyColumn(Modifier.fillMaxSize().padding(top = listTop).overscroll(searchOverscroll), state = list,
            contentPadding = PaddingValues(top = searchBarHeight / 2 + 16.dp, bottom = 24.dp + bottomInset)) {
            // 与上游一致：别名索引尚未构建完成（names == null）时不闪「无结果」。
            if (query.isNotEmpty() && names != null && results.isEmpty()) item {
                Text(stringResource(R.string.search_no_results), Modifier.padding(20.dp), color = appearance.text)
            }
            itemsIndexed(results, key = { _, result -> result.key }) { index, result ->
                val label = when (result) {
                    is SearchResult.App -> result.app.label
                    is SearchResult.Contact -> result.contact.name
                    SearchResult.Internet -> stringResource(R.string.grace_search_internet_result)
                }
                // 上游 v1.1.9：结果行图标支持圆点/隐藏显示
                val resultDisplay = (result as? SearchResult.App)?.app?.effectiveDisplay(appearance)
                SearchResultRow(label, result.key, first = index == 0,
                    hideIcon = resultDisplay?.style == IconDisplayStyle.Hidden,
                    onClick = { open(result, it) },
                    onLongClick = (result as? SearchResult.App)?.let { { keyboard?.hide(); onDetails(it.app) } }) { iconModifier ->
                    when (result) {
                        is SearchResult.App -> AppIcon(result.app, iconModifier, size = 40.dp, display = resultDisplay!!)
                        is SearchResult.Contact -> ContactAvatar(result.contact, contactsSource, iconModifier)
                        SearchResult.Internet -> Surface(modifier = iconModifier.size(40.dp), shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                            Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ms_travel_explore), null, Modifier.size(24.dp)) }
                        }
                    }
                }
            }
        }
        LauncherSearchBar(
            queryState, stringResource(R.string.settings_search), "app_search_query",
            modifier = Modifier.padding(top = 12.dp).onSizeChanged { searchBarHeight = with(density) { it.height.toDp() } },
            autoFocus = true,
            onSearch = { results.firstOrNull()?.let { open(it) } },
            trailingIcon = {
                IconButton(onClick = { keyboard?.hide(); onSettings() }, modifier = Modifier.testTag("app_search_settings")) {
                    Icon(painterResource(R.drawable.ms_more_vert), stringResource(R.string.grace_search_open_settings))
                }
            },
        )
    }
}

@Composable
private fun SearchResultRow(label: String, key: String, first: Boolean, hideIcon: Boolean = false, onClick: (Rect) -> Unit,
    onLongClick: (() -> Unit)?, icon: @Composable (Modifier) -> Unit) {
    val appearance = LocalLauncherAppearance.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Row(Modifier.fillMaxWidth().heightIn(min = LauncherLayout.RowMinHeight).testTag(key)
        .clip(LauncherLayout.RowShape).combinedClickable(onClick = { onClick(bounds) }, onLongClick = onLongClick)
        .semantics { selected = first }.padding(LauncherLayout.ContentInset), verticalAlignment = Alignment.CenterVertically) {
        if (!hideIcon) {
            icon(Modifier.onGloballyPositioned { bounds = it.boundsInWindow() })
            Spacer(Modifier.width(LauncherLayout.IconLabelGap))
        }
        Row(Modifier.weight(1f).then(if (hideIcon) Modifier.onGloballyPositioned { bounds = it.boundsInWindow() } else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f, fill = false).testTag(key + ":label"), color = appearance.text,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (first) FontWeight.Bold else FontWeight.Normal, shadow = appearance.textShadow),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (first) Box(Modifier.padding(start = 8.dp).size(5.dp).background(appearance.text, CircleShape).testTag("search_first_result_dot"))
        }
    }
}

/** G-8 联系人头像：SearchContacts.photo 异步加载，失败/无头像回落首字母占位（上游 v1.2.4 同构）。 */
@Composable
private fun ContactAvatar(contact: SearchContact, source: SearchContacts, modifier: Modifier) {
    val photo by produceState<ImageBitmap?>(null, contact.id, contact.photo, source) {
        // SearchContacts.photo 内部已 runCatching + 无权限/无 photo 直接 null（M7 降级）。
        value = source.photo(contact)
    }
    val image = photo
    if (image != null) Image(image, null, modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
    else Surface(modifier = modifier.size(40.dp), shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val name = contact.name.trim()
            Text(if (name.isEmpty()) "?" else String(Character.toChars(name.codePointAt(0))).uppercase(), style = MaterialTheme.typography.titleLarge)
        }
    }
}

// 上游同步 v1.1.8 S3：搜索页手势观察挂点（上游在 LauncherScreen 组合；本模块收进本文件）。
// nestedScroll 供连接器读取边界剩余动量；observeListGestures 负责手势开始/取消的武装与解除。
private fun Modifier.nestedSearchGestures(connection: com.galaxyrio.gracelauncher.ui.components.LauncherListGestureConnection): Modifier =
    this.nestedScroll(connection).observeListGestures(connection)
