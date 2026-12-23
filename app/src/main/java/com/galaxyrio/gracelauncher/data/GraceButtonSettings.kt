package com.galaxyrio.gracelauncher.data

import org.json.JSONObject

enum class GraceButtonAction {
    App, Shortcut, Folder, Settings, Search, Website, LockScreen, AppList, WidgetScreen, Notifications, QuickSettings, Assistant, Agenda, Disabled;

    val requiresAccessibility: Boolean get() = this == LockScreen || this == Notifications || this == QuickSettings

    /**
     * 上游 v1.2.4（P13）：是否走「非无障碍后端」。
     *
     * 模块适配（与上游的唯一差异）：上游只把 Notifications / QuickSettings 归入
     * StatusBarManager 通道，LockScreen 恒走无障碍（本仓上游作为第三方桌面没有原生锁屏）。
     * 本模块的原生层（platform/HostSystemActions）三个动作齐全 —— 锁屏 = MIUI
     * ExtraStatusBarManager toggle 广播（extra_TOGGLE_ID=10，OS2/OS3 逆向一致），
     * 通知栏 / 快捷设置 = StatusBarManager 反射，且全部无需任何授权。
     * 若照上游逐字实现，锁屏会被路由到无障碍层，丢掉零授权的原生实现 = 装机回退。
     * 故三个动作一并纳入。
     */
    fun usesStatusBarApi(preferNonAccessibility: Boolean): Boolean =
        preferNonAccessibility && (this == LockScreen || this == Notifications || this == QuickSettings)

    /** 上游 v1.2.4（P13）：按后端偏好收敛后的无障碍需求（供 platform/SystemActionRouting 选路）。 */
    fun requiresAccessibility(preferNonAccessibility: Boolean): Boolean =
        requiresAccessibility && !usesStatusBarApi(preferNonAccessibility)
}

enum class GraceButtonGesture(val storageKey: String) {
    Tap("tap"), LongPress("longPress"), DoubleTap("doubleTap"),
    SwipeUp("swipeUp"), SwipeDown("swipeDown"), SwipeLeft("swipeLeft"), SwipeRight("swipeRight"),
    // 上游同步 1.2.0：A-Z 字母条双击（不是 Grace Button 手势，单独归组）
    AlphabetDoubleTap("alphabetDoubleTap");

    companion object {
        val buttonGestures = entries.filterNot { it == AlphabetDoubleTap }
    }
}

data class GraceButtonTarget(
    val action: GraceButtonAction,
    val itemKey: String? = null,
    val enabled: Boolean = action != GraceButtonAction.Disabled,
    val url: String? = null,
) {
    val active: Boolean get() = enabled && action != GraceButtonAction.Disabled
}

data class GraceButtonSettings(
    val enabled: Boolean = true,
    val tap: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search),
    val longPress: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Settings),
    val doubleTap: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search, enabled = false),
    val swipeUp: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search, enabled = false),
    val swipeDown: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search, enabled = false),
    val swipeLeft: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search, enabled = false),
    val swipeRight: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.Search, enabled = false),
    /** 上游同步 1.2.0：A-Z 字母条双击默认动作为锁屏，默认关闭 */
    val alphabetDoubleTap: GraceButtonTarget = GraceButtonTarget(GraceButtonAction.LockScreen, enabled = false),
    val animationsEnabled: Boolean = true,
    val searchAnimationDurationMs: Int = 500,
    val appListAnimationDurationMs: Int = 500,
    /** 100 keeps the normal distance and velocity thresholds. Higher is easier. */
    val swipeSensitivity: Int = 100,
    /** null follows the system double-tap timeout. */
    val doubleTapIntervalMs: Int? = null,
    val layout: GraceButtonLayout = GraceButtonLayout(),
) {
    fun isVisible(appList: Boolean): Boolean = enabled && layout.showOn.includes(appList)

    fun target(gesture: GraceButtonGesture): GraceButtonTarget = when (gesture) {
        GraceButtonGesture.Tap -> tap
        GraceButtonGesture.LongPress -> longPress
        GraceButtonGesture.DoubleTap -> doubleTap
        GraceButtonGesture.SwipeUp -> swipeUp
        GraceButtonGesture.SwipeDown -> swipeDown
        GraceButtonGesture.SwipeLeft -> swipeLeft
        GraceButtonGesture.SwipeRight -> swipeRight
        GraceButtonGesture.AlphabetDoubleTap -> alphabetDoubleTap
    }

    fun withTarget(gesture: GraceButtonGesture, target: GraceButtonTarget): GraceButtonSettings = when (gesture) {
        GraceButtonGesture.Tap -> copy(tap = target)
        GraceButtonGesture.LongPress -> copy(longPress = target)
        GraceButtonGesture.DoubleTap -> copy(doubleTap = target)
        GraceButtonGesture.SwipeUp -> copy(swipeUp = target)
        GraceButtonGesture.SwipeDown -> copy(swipeDown = target)
        GraceButtonGesture.SwipeLeft -> copy(swipeLeft = target)
        GraceButtonGesture.SwipeRight -> copy(swipeRight = target)
        GraceButtonGesture.AlphabetDoubleTap -> copy(alphabetDoubleTap = target)
    }

    fun withEnabled(gesture: GraceButtonGesture, enabled: Boolean): GraceButtonSettings {
        val current = target(gesture)
        val action = if (current.action != GraceButtonAction.Disabled) current.action
            else when (gesture) {
                GraceButtonGesture.LongPress -> GraceButtonAction.Settings
                GraceButtonGesture.AlphabetDoubleTap -> GraceButtonAction.LockScreen
                else -> GraceButtonAction.Search
            }
        return withTarget(gesture, current.copy(action = action, enabled = enabled))
    }

    fun encode(): String = JSONObject().apply {
        put("enabled", enabled)
        put("animationsEnabled", animationsEnabled)
        put("searchAnimationDurationMs", searchAnimationDurationMs.coerceIn(100, 1500))
        put("appListAnimationDurationMs", appListAnimationDurationMs.coerceIn(100, 1500))
        put("swipeSensitivity", swipeSensitivity.coerceIn(50, 200))
        put("doubleTapIntervalMs", doubleTapIntervalMs?.coerceIn(150, 700))
        val placement = layout.normalized()
        put("layout", JSONObject().put("alignment", placement.alignment.name)
            .put("sideMargin", placement.sideMargin).put("bottomMargin", placement.bottomMargin).put("size", placement.size)
            .put("showOn", placement.showOn.name))
        GraceButtonGesture.entries.forEach { gesture ->
            val target = target(gesture)
            put(gesture.storageKey, JSONObject().put("action", target.action.name).put("key", target.itemKey)
                .put("enabled", target.active).put("url", target.url))
        }
    }.toString()

    companion object {
        fun homeDefaults() = GraceButtonSettings(
            tap = GraceButtonTarget(GraceButtonAction.Disabled),
            longPress = GraceButtonTarget(GraceButtonAction.Disabled),
            swipeUp = GraceButtonTarget(GraceButtonAction.Search),
            swipeDown = GraceButtonTarget(GraceButtonAction.Notifications),
        )

        fun decode(json: String?, defaults: GraceButtonSettings = GraceButtonSettings()): GraceButtonSettings = runCatching {
            val data = JSONObject(json ?: "{}")
            val layout = data.optJSONObject("layout")
            var settings = defaults.copy(
                enabled = data.optBoolean("enabled", defaults.enabled),
                animationsEnabled = data.optBoolean("animationsEnabled", defaults.animationsEnabled),
                searchAnimationDurationMs = data.optInt("searchAnimationDurationMs", defaults.searchAnimationDurationMs).coerceIn(100, 1500),
                appListAnimationDurationMs = data.optInt("appListAnimationDurationMs", defaults.appListAnimationDurationMs).coerceIn(100, 1500),
                swipeSensitivity = data.optInt("swipeSensitivity", defaults.swipeSensitivity).coerceIn(50, 200),
                doubleTapIntervalMs = if (data.has("doubleTapIntervalMs") && !data.isNull("doubleTapIntervalMs"))
                    data.optInt("doubleTapIntervalMs", 300).coerceIn(150, 700) else defaults.doubleTapIntervalMs,
                layout = if (layout == null) defaults.layout else GraceButtonLayout(
                    alignment = GraceButtonAlignment.entries.firstOrNull { it.name == layout.optString("alignment") } ?: defaults.layout.alignment,
                    sideMargin = layout.optDouble("sideMargin", defaults.layout.sideMargin.toDouble()).toFloat(),
                    bottomMargin = layout.optDouble("bottomMargin", defaults.layout.bottomMargin.toDouble()).toFloat(),
                    size = layout.optDouble("size", defaults.layout.size.toDouble()).toFloat(),
                    showOn = GraceButtonVisibility.entries.firstOrNull { it.name == layout.optString("showOn") } ?: defaults.layout.showOn,
                ).normalized(),
            )
            GraceButtonGesture.entries.forEach { gesture ->
                val saved = data.optJSONObject(gesture.storageKey) ?: return@forEach
                val fallback = settings.target(gesture)
                val action = GraceButtonAction.entries.firstOrNull { it.name == saved.optString("action") } ?: fallback.action
                settings = settings.withTarget(gesture, GraceButtonTarget(action,
                    saved.optString("key").takeIf { it.isNotBlank() && it != "null" },
                    // Old tap/long-press targets had no enabled field.
                    saved.optBoolean("enabled", action != GraceButtonAction.Disabled),
                    saved.optString("url").takeIf { it.isNotBlank() && it != "null" }))
            }
            settings
        }.getOrDefault(defaults)
    }
}
