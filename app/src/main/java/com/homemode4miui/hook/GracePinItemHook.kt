/*
 * 上游同步 v1.1.8 S8b —— pin item 接收链（HomeMode4Miui 专属）。
 *
 * MIUI 原生 pin 链路（逆向实锤，MiuiHomeOS3）：
 *   应用 requestPinShortcut → 系统 ACTION_CONFIRM_PIN_SHORTCUT →
 *   com.miui.home.launcher.AddItemActivity（确认 UI）→
 *   com.miui.launcher.common.PinItemRequestCompat.accept()（反射封装）。
 *
 * 本 hook 在 accept() 成功后（after），把 shortcut 转存进模块 Room saved_shortcuts
 * （showInAppList = true → 抽屉主列表显示），并写入 FavoritesStore 收藏序 + 同进程
 * 自广播通知桌面 VM 刷新（G-13：pin 的快捷方式同时进首页收藏，对齐上游
 * PinItemViewModel.addShortcut 语义）。MIUI 原生确认 UI/流程完全不动
 * （hook 原版桌面角色——只旁路旁听，不改变宿主行为）。
 *
 * 范围：REQUEST_TYPE_SHORTCUT（PWA/应用快捷方式）经 compat after + 框架 after 双链落库。
 * REQUEST_TYPE_APPWIDGET（应用生成小组件）：compat before 与框架 before 两链共用
 * adoptPinnedWidget —— 模块 widget host 单槽：槽空 → allocate→bind→accept(Bundle)→写
 * homeLayout 并拦截原 accept；槽占用/失败/异常 → 放行宿主原流程（框架兜底链覆盖 = G-13）。
 *
 * 崩溃面：runCatching 全兜底 + 落库/收藏/广播在后台线程（不复用 accept 回调线程，
 * 该回调可能是 UI 线程）绝不阻塞主线程（桌面零崩溃铁律）。
 */
package com.homemode4miui.hook

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.galaxyrio.gracelauncher.data.FavoritesStore
import com.galaxyrio.gracelauncher.data.HomeLayout
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.LauncherSettingsRepository
import com.galaxyrio.gracelauncher.platform.HomeWidgetHost
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import com.homemode4miui.util.ModLog
import de.robv.android.xposed.callbacks.XC_LoadPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

object GracePinItemHook {
    private const val TAG = "GracePinItemHook"
    /** LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT = 0（APPWIDGET = 1）。 */
    private const val TYPE_SHORTCUT = 0
    private const val TYPE_APPWIDGET = 1
    /**
     * 框架层 android.content.pm.LauncherApps$PinItemRequest 的类型常量与 MIUI compat 不同：
     * REQUEST_TYPE_SHORTCUT = 1 / REQUEST_TYPE_APPWIDGET = 2（AOSP 定义）。
     * 用 compat 的 0 去比对框架值会永久 skip（装机实测：框架兜底 hook 装了但一条都没落库）。
     */
    private const val FW_TYPE_SHORTCUT = 1
    private const val FW_TYPE_APPWIDGET = 2
    /**
     * G-13：pin 钩子落库 + 写收藏后发给宿主桌面 VM 的同进程自广播
     * （setPackage 宿主自身；消费端 ShortcutSync 以 RECEIVER_NOT_EXPORTED 注册，只收同 UID）。
     */
    const val ACTION_PIN_SAVED = "com.homemode4miui.ACTION_GRACE_PIN_SAVED"
    const val EXTRA_PIN_KEY = "pin_key"

    fun hook(lpp: XC_LoadPackage.LoadPackageParam, cl: ClassLoader) {
        val compat = XposedHelpers.findClass("com.miui.launcher.common.PinItemRequestCompat", cl)
        XposedBridge.hookAllMethods(compat, "accept", object : de.robv.android.xposed.XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    // 带 Bundle 的 accept 是模块自身发起的回调用（appwidget 绑定后通知系统），直接放行防递归
                    if (!param.args.isNullOrEmpty()) return
                    val compat = param.thisObject ?: return
                    val valid = XposedHelpers.callMethod(compat, "isValid") as? Boolean ?: return
                    if (!valid) return
                    val type = XposedHelpers.callMethod(compat, "getRequestType") as? Int ?: return
                    if (type != TYPE_APPWIDGET) return  // SHORTCUT 走 after 转存
                    val context = hostContext() ?: return
                    val info = runCatching {
                        XposedHelpers.callMethod(compat, "getAppWidgetProviderInfo", context) as? AppWidgetProviderInfo
                    }.getOrNull() ?: return
                    // 模块 widget host 单槽 adopt（与框架 APPWIDGET 兜底链共用 adoptPinnedWidget）：
                    // 槽占用/绑定失败/异常 → false 放行 MIUI 原流程；成功 → 拦截原 accept（避免宿主重复 allocate）
                    if (adoptPinnedWidget(context, info, requireAcceptAck = false) { bundle ->
                            XposedHelpers.callMethod(compat, "accept", bundle)
                        }) {
                        param.result = true
                    }
                } catch (t: Throwable) {
                    ModLog.e("GracePinItemHook beforeHookedMethod failed", t)
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    val success = (param.result as? Boolean) ?: return
                    if (!success) return
                    val compat = param.thisObject ?: return
                    val valid = XposedHelpers.callMethod(compat, "isValid") as? Boolean ?: return
                    if (!valid) return
                    val type = XposedHelpers.callMethod(compat, "getRequestType") as? Int ?: return
                    if (type != TYPE_SHORTCUT) return  // APPWIDGET 随 P5/P6 widget 链路另做
                    val info = XposedHelpers.callMethod(compat, "getShortcutInfo") ?: return
                    persist(info)
                } catch (t: Throwable) {
                    ModLog.e("GracePinItemHook afterHookedMethod failed", t)
                }
            }
        })
        XposedBridge.log("[$TAG] hooked PinItemRequestCompat.accept (host ${lpp.packageName})")

        // 兜底（装机实锤：pin 后 saved_shortcuts 无行 → 抽屉看不到快捷方式）：
        // MIUI 在部分版本/部分 request 类型下不经 PinItemRequestCompat，直接调框架
        // LauncherApps.PinItemRequest.accept()。框架层再挂一次，两链都覆盖；
        // 同一 itemKey upsert 幂等，双触发无副作用。
        try {
            val requestClass = XposedHelpers.findClass("android.content.pm.LauncherApps\$PinItemRequest", cl)
            XposedBridge.hookAllMethods(requestClass, "accept", object : de.robv.android.xposed.XC_MethodHook() {
                /**
                 * G-13：框架级 APPWIDGET（REQUEST_TYPE_APPWIDGET = 2）兜底链 —— 与 compat before
                 * 对称（共用 adoptPinnedWidget）。只拦无参 accept()；带 Bundle 的 accept 是
                 * 「分配好 widget id 的通知回执」（我方或 MIUI 自己发起），直接放行防递归。
                 * 槽占用 / 取 provider 失败 / bind 失败 / ack 非 true / 任何异常 → 不设 result，
                 * 放行框架原流程兜底（零崩溃）。
                 */
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (!param.args.isNullOrEmpty()) return
                        val request = param.thisObject ?: return
                        val type = requestTypeOf(request) ?: return
                        if (type != FW_TYPE_APPWIDGET) return
                        val valid = runCatching {
                            XposedHelpers.callMethod(request, "isValid") as? Boolean
                        }.getOrNull() ?: return
                        if (!valid) return
                        val context = hostContext() ?: return
                        val info = runCatching {
                            XposedHelpers.callMethod(request, "getAppWidgetProviderInfo", context)
                                as? AppWidgetProviderInfo
                        }.getOrNull() ?: return
                        // 框架链要求 accept(Bundle) 明确返回 true 才算接管（否则回滚 id 放行原流程）
                        if (adoptPinnedWidget(context, info, requireAcceptAck = true) { bundle ->
                                XposedHelpers.callMethod(request, "accept", bundle)
                            }) {
                            param.result = true
                            XposedBridge.log("[$TAG] framework appwidget pin adopted (accept intercepted)")
                        }
                    } catch (t: Throwable) {
                        ModLog.e("GracePinItemHook framework accept beforeHook failed", t)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        if ((param.result as? Boolean) != true) return
                        val request = param.thisObject ?: return
                        val type = requestTypeOf(request) ?: return
                        XposedBridge.log("[$TAG] framework accept ok, type=$type")
                        if (type != FW_TYPE_SHORTCUT) return  // APPWIDGET 走 before adopt 链
                        val info = XposedHelpers.callMethod(request, "getShortcutInfo") ?: return
                        persist(info)
                    } catch (t: Throwable) {
                        ModLog.e("GracePinItemHook framework accept afterHook failed", t)
                    }
                }
            })
            XposedBridge.log("[$TAG] hooked LauncherApps\$PinItemRequest.accept (fallback)")
        } catch (t: Throwable) {
            XposedBridge.log("[$TAG] framework PinItemRequest hook skipped: $t")
        }
    }

    /** 宿主 Application（hidden 类反射；hook 回调线程安全）。 */
    private fun hostContext(): android.content.Context? = runCatching {
        (XposedHelpers.callStaticMethod(
            XposedHelpers.findClass("android.app.ActivityThread", GracePinItemHook::class.java.classLoader),
            "currentApplication") as? android.content.Context)?.applicationContext
    }.getOrNull()

    /** 框架 PinItemRequest 的类型读取（getType → getRequestType 反射兜底，版本漂移容错）。 */
    private fun requestTypeOf(request: Any): Int? =
        runCatching { XposedHelpers.callMethod(request, "getType") as? Int }.getOrNull()
            ?: runCatching { XposedHelpers.callMethod(request, "getRequestType") as? Int }.getOrNull()

    /**
     * 模块 widget host 单槽 adopt —— compat / 框架两条 APPWIDGET pin 链共用（G-13）。
     *
     * 流程（原 compat 内联实现逐字同语义）：读 Room homeLayout → 槽已占用返回 false（放行宿主）
     * → HomeWidgetHost.allocateAppWidgetId → bindAppWidgetIdIfAllowed（持 BIND_APPWIDGET，直接成功）
     * → accept(Bundle{EXTRA_APPWIDGET_ID}) 通知系统该 id 已被采用 → 写模块 homeLayout
     * （上游 addWidget 语义；不启动 configure —— 上游注释：Pin requests are already configured
     * by the requesting app）。
     *
     * @param requireAcceptAck false = compat 旧语义（忽略 accept 返回值）；true = 框架链
     *        （accept(Bundle) 必须明确返回 true 才算接管，否则回滚 widget id 并放行原流程）。
     * @return true = 已由模块接管（调用方须拦截原 accept：param.result = true）；
     *         false = 槽占用 / 取 provider 失败 / 绑定失败 / ack 失败 / 异常 → 放行宿主原流程。
     */
    private fun adoptPinnedWidget(
        context: Context,
        info: AppWidgetProviderInfo?,
        requireAcceptAck: Boolean,
        acceptWithBundle: (Bundle) -> Any?,
    ): Boolean {
        if (info == null) return false
        val database = runCatching { LauncherDatabase.getInstance(context) }.getOrNull() ?: return false
        val settingsRepo = runCatching { LauncherSettingsRepository(database) }.getOrNull() ?: return false
        // 槽位判定：直读 settings 行（toSettings 为 Repository 文件内 private 扩展，故解码 homeLayoutJson）
        val entity = runCatching {
            runBlocking { withContext(Dispatchers.IO) { database.settingsDao().readSettings() } }
        }.getOrNull()
        // 解码异常按"已占用"处理 → 放行宿主，绝不抢槽
        val hasWidget = runCatching { HomeLayout.decode(entity?.homeLayoutJson).hasWidget }.getOrDefault(true)
        if (hasWidget) {
            XposedBridge.log("[$TAG] appwidget pin: home widget slot occupied, letting host handle")
            return false
        }
        val host = runCatching { HomeWidgetHost(context) }.getOrNull() ?: return false
        val id = runCatching { host.allocateAppWidgetId() }.getOrNull() ?: return false
        val options = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,
                AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        }
        val manager = AppWidgetManager.getInstance(context)
        val bound = runCatching {
            manager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, options)
        }.onFailure { ModLog.e("GracePinItemHook bind failed", it) }.getOrDefault(false)
        if (!bound) {
            runCatching { host.deleteAppWidgetId(id) }
            XposedBridge.log("[$TAG] appwidget bind rejected, letting host handle")
            return false
        }
        // accept(Bundle) 通知系统该 id 已被采用（compat 链忽略返回值；框架链要求 ack=true）
        val ack = runCatching {
            acceptWithBundle(Bundle().apply { putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id) })
        }.onFailure { ModLog.e("GracePinItemHook accept(bundle) failed", it) }.getOrNull()
        if (requireAcceptAck && ack != true) {
            runCatching { host.deleteAppWidgetId(id) }
            XposedBridge.log("[$TAG] appwidget accept ack rejected, letting host handle")
            return false
        }
        val label = runCatching { info.loadLabel(context.packageManager).toString() }
            .getOrDefault(info.provider.className)
        runCatching {
            runBlocking {
                withContext(Dispatchers.IO) {
                    settingsRepo.mutateSettings { cur -> cur.copy(
                        homeLayout = cur.homeLayout.copy(
                            widgetId = id, widgetProvider = info.provider.flattenToString(),
                            widgetLabel = label, widgetHeightDp = 0,
                        )) }
                }
            }
        }.onFailure { ModLog.e("GracePinItemHook write homeLayout failed", it) }
        XposedBridge.log("[$TAG] appwidget pin adopted: id=$id provider=${info.provider.flattenToString()}")
        return true
    }

    /**
     * ShortcutInfo → 模块 saved_shortcuts（showInAppList=true，抽屉主列表显示）。
     *
     * 2026-11-15：改为后台线程 + fire-and-forget。此前直接在 hook 回调里 runBlocking ——
     * 注释假设回调在 binder 线程，但 accept() 实际由 AddItemActivity 确认按钮触发，
     * 调用线程是 UI 线程，runBlocking 会把宿主主线程卡到 DB 写完（几十~几百 ms，
     * 生成/首次建库时更久）。本方法无返回值，不需要同步等待。
     */
    private fun persist(info: Any) {
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    val context = hostContext() ?: return@runBlocking
                    val id = XposedHelpers.callMethod(info, "getId") as? String ?: return@runBlocking
                    val pkg = XposedHelpers.callMethod(info, "getPackage") as? String ?: return@runBlocking
                    val label = runCatching {
                        (XposedHelpers.callMethod(info, "getShortLabel") as? CharSequence)?.toString()
                    }.getOrNull().orEmpty().ifBlank {
                        (XposedHelpers.callMethod(info, "getLongLabel") as? CharSequence)?.toString().orEmpty()
                    }
                    val activity = runCatching {
                        (XposedHelpers.callMethod(info, "getActivity") as? android.content.ComponentName)
                            ?.flattenToString().orEmpty()
                    }.getOrDefault("")
                    val user = runCatching {
                        XposedHelpers.callMethod(info, "getUserHandle") as? android.os.UserHandle
                    }.getOrNull()
                    val myUser = android.os.Process.myUserHandle()
                    val serial = if (user == null || user == myUser) null else runCatching {
                        context.getSystemService(android.os.UserManager::class.java)
                            ?.getSerialNumberForUser(user)
                    }.getOrNull()?.takeIf { it >= 0 }
                    // key 与本仓 LauncherShortcut 逐字一致：profile:<serial>:shortcut:<pkg>/<id>
                    val itemKey = (serial?.let { "profile:$it:" } ?: "") + "shortcut:$pkg/${Uri.encode(id)}"
                    val entity = com.galaxyrio.gracelauncher.data.SavedShortcutEntity(
                        itemKey = itemKey,
                        packageName = pkg,
                        shortcutId = id,
                        activity = activity,
                        label = label,
                        showInAppList = true,
                    )
                    val database = LauncherDatabase.getInstance(context)
                    database.itemsDao().saveShortcut(entity)
                    // G-13（上游 PinItemViewModel.addShortcut 语义）：pin 的快捷方式同时进首页收藏。
                    // 钩子在宿主进程内，FavoritesStore 与桌面 VM 同一 SP（grace_launcher_preferences）。
                    // profile 前缀 key：宿主 buildForRows 解析出的 LauncherApp.key 不含 profile 前缀，
                    // 写进收藏也解析不到（脏 key），仅当前用户 key 写入收藏（仍进抽屉/搜索）。
                    val favoriteAdded = if (!itemKey.startsWith("profile:")) runCatching {
                        FavoritesStore(context).addPinnedKey(itemKey)
                    }.onFailure { ModLog.e("GracePinItemHook favorite add failed", it) }.isSuccess else false
                    XposedBridge.log("[$TAG] pinned shortcut saved: $itemKey label=$label activity=$activity favorite=$favoriteAdded")
                    // 通知桌面 VM（同进程自广播；桌面未挂载时无接收者 —— DB/SP 已落盘，下次装载自愈）
                    runCatching {
                        context.sendBroadcast(
                            android.content.Intent(ACTION_PIN_SAVED)
                                .setPackage(context.packageName)
                                .putExtra(EXTRA_PIN_KEY, itemKey)
                        )
                    }.onFailure { ModLog.e("GracePinItemHook pin notify failed", it) }
                }
            }.onFailure { ModLog.e("GracePinItemHook persist failed", it) }
        }.apply {
            name = "grace-pin-persist"
            isDaemon = true
        }.start()
    }

}
