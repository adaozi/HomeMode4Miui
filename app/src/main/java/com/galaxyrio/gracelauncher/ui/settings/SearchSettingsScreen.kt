/*
 * 搜索设置页 —— 移植自 GraceLauncher v1.2.4（GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/SearchSettingsScreen.kt
 *
 * G-8（2026-12-20，v1.2.4 搜索补齐）：恢复 P2 裁剪掉的三项 ——
 *   - 联系人搜索开关（SearchSettings.contacts）
 *   - 网络搜索开关（SearchSettings.internet）+ 搜索引擎选择（SearchEngine 7 项 + Custom 名称/URL 校验）
 * 模块适配（权限模型，G1/G3/G5/G6）：
 *   - 上游设置页与搜索同进程，所以直接 `requestPermission(READ_CONTACTS)`；本模块设置页在
 *     **模块 App 进程**，而联系人读取在 **宿主 com.miui.home 进程**（SearchContacts.hasAccess
 *     是唯一执行门禁）。模块无权替宿主弹框/授权，也不能在模块进程申请宿主权限。
 *   - 这里仅做只读探测（HostContactsAccess：checkPermission / getPackageInfo，仅展示与引导），
 *     宿主未授权时给出明确的「前往系统桌面应用设置」引导（失败 Toast，零崩溃 M7）；
 *     用户意愿仍写入 SearchSettings.contacts，宿主获权后即生效、无需回来重开（G6）。
 *   - 宿主清单未声明 READ_CONTACTS 时禁用开关并说明原因（不死链、不静默空写）。
 * 文案：旧有搜索设置文案沿用 strings.xml 现有 key（本页运行在模块进程，LocalContext =
 *   模块资源 Context）；G-8 新增文案走独立 grace_search_ 前缀（M4）。
 */
package com.galaxyrio.gracelauncher.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.homemode4miui.R
import com.galaxyrio.gracelauncher.data.HostContactsAccess
import com.galaxyrio.gracelauncher.data.SearchEngine
import com.galaxyrio.gracelauncher.data.SearchSettings
import com.galaxyrio.gracelauncher.platform.SearchLauncher
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState

@Composable
internal fun SearchSettingsScreen(uiState: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val settings = uiState.settings.search
    val context = LocalContext.current
    // 只读探测宿主 com.miui.home 的 READ_CONTACTS 声明/授权态（展示与引导用；执行门禁仍在宿主）。
    var hostHasContacts by remember { mutableStateOf(HostContactsAccess.granted(context)) }
    var hostDeclaresContacts by remember { mutableStateOf(HostContactsAccess.declared(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hostHasContacts = HostContactsAccess.granted(context)
                hostDeclaresContacts = HostContactsAccess.declared(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var engineDialog by rememberSaveable { mutableStateOf<String?>(null) }
    fun update(change: (SearchSettings) -> SearchSettings) = actions.updateSettings { it.copy(search = change(it.search)) }
    fun openHostAppSettings() {
        val launched = runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", HostContactsAccess.HOST_PACKAGE, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!launched) {
            Toast.makeText(context, R.string.grace_search_contacts_permission_unavailable_toast, Toast.LENGTH_SHORT).show()
        }
    }
    val hostCanDeclareContacts = hostDeclaresContacts != false
    // 权限引导行：宿主未授权时需要帮助（用户已开启联系人开关，或宿主根本不声明该权限时始终说明）。
    val showContactsHelp = !hostHasContacts && (settings.contacts || hostDeclaresContacts == false)
    val rows = if (showContactsHelp) 7 else 6
    val filesIndex = if (showContactsHelp) 3 else 2
    val fuzzyIndex = if (showContactsHelp) 4 else 3
    val internetIndex = if (showContactsHelp) 5 else 4
    val hiddenIndex = if (showContactsHelp) 6 else 5
    SettingsScaffold(stringResource(R.string.settings_search), "settings_search", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.search_enable), settings.enabled, "search_enabled") { value ->
                    update { it.copy(enabled = value) }
                }
            }
            item {
                SettingsToggleItem(stringResource(R.string.search_suggestions), stringResource(R.string.search_suggestions_summary),
                    settings.suggestions, 0, rows, "search_suggestions", enabled = settings.enabled) { value -> update { it.copy(suggestions = value) } }
            }
            item {
                // 用户意愿落 SearchSettings.contacts（G6）；宿主无权限/未声明时由下方引导行说明。
                SettingsToggleItem(stringResource(R.string.search_contacts), stringResource(R.string.search_contacts_summary),
                    settings.contacts, 1, rows, "search_contacts", enabled = settings.enabled && hostCanDeclareContacts) { value ->
                    update { it.copy(contacts = value) }
                }
            }
            if (showContactsHelp) item {
                val summary = stringResource(when (hostDeclaresContacts) {
                    true -> R.string.grace_search_contacts_permission_missing
                    false -> R.string.grace_search_contacts_permission_unsupported
                    null -> R.string.grace_search_contacts_permission_unknown
                })
                SettingsActionItem(stringResource(R.string.grace_search_contacts_permission_title), summary,
                    2, rows, "search_contacts_permission", enabled = hostCanDeclareContacts,
                    onClick = { openHostAppSettings() })
            }
            item {
                SettingsActionItem(stringResource(R.string.search_files), stringResource(R.string.settings_coming_soon),
                    filesIndex, rows, "search_files", enabled = false, onClick = {})
            }
            item {
                SettingsToggleItem(stringResource(R.string.search_fuzzy), stringResource(R.string.search_fuzzy_summary),
                    settings.fuzzy, fuzzyIndex, rows, "search_fuzzy", enabled = settings.enabled) { value -> update { it.copy(fuzzy = value) } }
            }
            item {
                val title = stringResource(R.string.search_internet_setting)
                val engineLabel = if (settings.engine == SearchEngine.Custom && settings.customEngineName.isNotBlank()) {
                    settings.customEngineName
                } else settings.engine.label()
                SettingsActionItem(title, engineLabel, internetIndex, rows, "search_internet", enabled = settings.enabled,
                    onClick = { engineDialog = "select" },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            VerticalDivider(Modifier.height(32.dp))
                            Switch(settings.internet, onCheckedChange = { value -> update { it.copy(internet = value) } },
                                enabled = settings.enabled && LocalSettingsStorageState.current.canEdit,
                                modifier = Modifier.padding(start = 16.dp).testTag("search_internet_switch")
                                    .semantics { contentDescription = title })
                        }
                    })
            }
            item {
                SettingsToggleItem(stringResource(R.string.search_hidden_apps), stringResource(R.string.search_hidden_apps_summary),
                    settings.hiddenApps, hiddenIndex, rows, "search_hidden_apps", enabled = settings.enabled) { value -> update { it.copy(hiddenApps = value) } }
            }
        }
    }
    when (engineDialog) {
        "select" -> SettingsSelectionDialog(
            title = stringResource(R.string.search_engine), items = SearchEngine.entries,
            selectedItem = settings.engine, tag = "search_engine", itemKey = { it.id }, itemLabel = { it.label() },
            onSelect = { engine ->
                if (engine == SearchEngine.Custom) engineDialog = "custom"
                else {
                    update { it.copy(engine = engine) }
                    engineDialog = null
                }
            },
            onDismiss = { engineDialog = null },
        )
        "custom" -> CustomSearchEngineDialog(settings,
            onSave = { name, url ->
                update { it.copy(engine = SearchEngine.Custom, customEngineName = name, customEngineUrl = url) }
                engineDialog = null
            },
            onDismiss = { engineDialog = "select" },
        )
    }
}

@Composable
private fun SearchEngine.label(): String = stringResource(when (this) {
    SearchEngine.Google -> R.string.search_engine_google
    SearchEngine.Bing -> R.string.search_engine_bing
    SearchEngine.Sogou -> R.string.search_engine_sogou
    SearchEngine.DuckDuckGo -> R.string.search_engine_duckduckgo
    SearchEngine.Qwant -> R.string.search_engine_qwant
    SearchEngine.Startpage -> R.string.search_engine_startpage
    SearchEngine.Custom -> R.string.search_engine_custom
})

@Composable
private fun CustomSearchEngineDialog(settings: SearchSettings, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(settings.customEngineName) }
    var url by rememberSaveable { mutableStateOf(settings.customEngineUrl) }
    val canEdit = LocalSettingsStorageState.current.canEdit
    val validUrl = remember(url) { SearchLauncher.isValidSearchUrl(url) }
    fun save() { if (canEdit && validUrl) onSave(name.trim(), url.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.search_engine_custom)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(name, onValueChange = { name = it.take(80) }, enabled = canEdit, singleLine = true,
                    label = { Text(stringResource(R.string.search_engine_name)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().testTag("search_engine_custom_name"))
                OutlinedTextField(url, onValueChange = { url = it.take(2048) }, enabled = canEdit, singleLine = true,
                    label = { Text(stringResource(R.string.search_engine_url)) },
                    placeholder = { Text(stringResource(R.string.search_engine_url_example)) },
                    supportingText = { Text(stringResource(if (url.isNotBlank() && !validUrl) R.string.search_engine_url_error else R.string.search_engine_url_hint)) },
                    isError = url.isNotBlank() && !validUrl,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.fillMaxWidth().testTag("search_engine_custom_url"))
            }
        },
        confirmButton = {
            TextButton(onClick = ::save, enabled = canEdit && validUrl, modifier = Modifier.testTag("search_engine_custom_save")) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}
