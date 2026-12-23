/*
 * P1 精简设置模型（新建文件，非搬运）—— PORTING_GraceLauncher.md B1.4 偏好落地。
 *
 * 原版 LauncherSettings（data/LauncherSettings.kt）依赖 ItemIcon / ProfileSettings /
 * SearchSettings / GraceButtonSettings 等 P4/P6 资产，且由 Room（LauncherSettingsRepository）
 * 持久化——整体留待 P3。本类只承载首页渲染面用到的字段，走 SP 持久化：
 *   - clockStyle 用原版 ClockStyle.encode()/decode() JSON 格式落盘，P3 切 Room 时
 *     字节级兼容，直接迁移进 LauncherSettings.clockStyle。
 *   - SP 文件名带 grace_ 前缀（grace_launcher_settings），落在 com.miui.home 进程
 *     shared_prefs，与宿主偏好隔离；切回原生模式不清理（用户数据保留）。
 *
 * P6（B6.x）扩展：附属特性开关面全部补齐 —— 字段名与原版 LauncherSettings 一一
 * 对应，全部命中 Room launcher_settings 表 v18 已有列（P3 一次到位策略），零 migration：
 *   calendarAgenda / calendarAboveClock / showBatteryPercentage（B6.2 日程 + 头部行）
 *   mediaPlayer / mediaAlwaysVisible（B6.1 媒体；mediaAppKey 属 C 组媒体兜底应用）
 *   weatherEnabled / weatherForecastDays（B6.2 天气；weatherLocationId 固定首地点，C 组配）
 *   iconPackPackages（B6.4 图标包；iconDesignJson/iconPackPackage 旧单包字段仅历史兼容）
 *   privateSpace（B6.5；完整 UI 载体等 folders 阶段）
 */
package com.galaxyrio.gracelauncher.data

import android.content.Context
import androidx.core.content.edit
import com.materialkolor.PaletteStyle
import com.galaxyrio.gracelauncher.data.weather.WeatherConnectionPreferences

data class GraceHomeSettings(
    val clockEnabled: Boolean = true,
    val clockStyle: ClockStyle = ClockStyle(),
    val hideFavoriteNames: Boolean = false,
    /** P2：搜索设置（最近应用建议落盘；原版由 Room 承载，P3 迁入 LauncherSettings.search）。 */
    val searchSettings: SearchSettings = SearchSettings(),
    /** P4：首页布局（widgetId/provider/label/height + topOffset），原版 JSON 格式，Room launcher_settings.homeLayoutJson。 */
    val homeLayout: HomeLayout = HomeLayout(),
    // ---- P6（B6.x）附属特性开关 ----
    /** B6.2：首页下一事件行 + Agenda 面板（原版默认 true）。 */
    val calendarAgenda: Boolean = true,
    /** B6.2：日程行置于时钟上方（原版默认 false）。 */
    val calendarAboveClock: Boolean = false,
    /** 日期行尾电量百分比（原版默认 true；原版只在 calendarAgenda 时渲染）。 */
    val showBatteryPercentage: Boolean = true,
    /** 上游 1.2.3：日历偏好（预报天数 / 选中的日历源 / 全天事件降权）。 */
    val calendar: CalendarPreferences = CalendarPreferences(),
    /**
     * 上游 1.2.2：应用类别（JSON 列 appCategoriesJson）。
     * null = 尚未迁移，读取侧用 migrateHomeCategories 生成内置类别（收藏/音乐/固定/通知）。
     * 此前缺这个字段导致桌面侧永远拿不到用户创建的类别（类别行不显示）。
     */
    val appCategories: List<AppCategory>? = null,
    /**
     * 上游 1.2.3：数字健康（应用使用时长）。类别「常用应用」动态规则的前置开关。
     * 同 appCategories：桌面 SP 模型必须有这个字段，否则桌面侧永远读到默认值（关闭）。
     */
    val digitalWellbeing: DigitalWellbeingSettings = DigitalWellbeingSettings(),
    /** B6.1：媒体控制（原版默认 true；实际显示还需通知监听权限，无权限自然隐藏）。 */
    val mediaPlayer: Boolean = true,
    /** B6.1：无播放会话时常驻占位播放器（原版默认 false）。 */
    val mediaAlwaysVisible: Boolean = false,
    /** B6.1：无播放会话时点击播放器打开的应用（launcher_settings.mediaAppKey 列；null = 桥默认行为）。 */
    val mediaAppKey: String? = null,
    /**
     * 上游 1.2.4（DB v27）：播放中保持显示（下滑仅回弹不移除）。
     * 桌面 SP 模型必须有这个字段，否则设置页改完桌面恒读默认 true（契约 §2 第 ④ 落点）。
     */
    val mediaKeepWhilePlaying: Boolean = true,
    /** 上游 1.2.4（DB v27）：播放器下滑关闭阻力 0..90（桌面 HomeMediaPlayer 参数）。 */
    val dismissResistance: Int = 75,
    /** 上游 1.2.4（DB v27）：播放器下滑关闭阈值 dp 24..160。 */
    val dismissThresholdDp: Int = 72,
    /** 上游 1.2.4（DB v32）：媒体组件样式（JSON 列 mediaStyleJson）。 */
    val mediaStyle: MediaPlayerStyle = MediaPlayerStyle(),
    /** 原版 clockAppKey：点击时钟打开的应用（launcher_settings.clockAppKey 列；null = 标准 SHOW_ALARMS）。 */
    val clockAppKey: String? = null,
    /** 原版 allowHapticFeedback：桌面触感反馈（行内拖拽/widget 把手等，宿主渲染接线）。 */
    val allowHapticFeedback: Boolean = true,
    /** B6.2：天气（原版默认 false；实际显示还需模块 App 读到小米天气 provider 快照）。 */
    val weatherEnabled: Boolean = false,
    /** B6.2：Agenda 面板预报天数（原版默认 7，clamp 1..14）。 */
    val weatherForecastDays: Int = 7,
    /** B6.4：启用的图标包（fallback 顺序；原版 iconPackPackages JSON 列）。 */
    val iconPackPackages: List<String> = emptyList(),
    /** B6.5：Private Space 设置（JSON 列 privateSpaceJson；完整 UI 载体等 folders 阶段）。 */
    val privateSpace: ProfileSettings = ProfileSettings(),
    // ---- C 组（hotfix3）：外观字段接通宿主渲染（原版 LauncherSettings 同名列）----
    /** 原版 hideStatusBar：状态栏 autoHide（hotfix6 接通，LauncherSystemBars）。 */
    val hideStatusBar: Boolean = true,
    /** 原版 hideAlphabet：隐藏抽屉字母索引 rail。 */
    val hideAlphabet: Boolean = false,
    /** 原版 dimWallpaper：抽屉/搜索时壁纸加深色遮罩（强度 wallpaperDimAmount/100）。 */
    val dimWallpaper: Boolean = false,
    /** 原版 blurWallpaper：抽屉/搜索时壁纸模糊（半径 wallpaperBlurRadius）。 */
    val blurWallpaper: Boolean = true,
    /** 原版 wallpaperDimAmount：遮罩强度 0..100（默认 20）。 */
    val wallpaperDimAmount: Int = 20,
    /** 原版 wallpaperBlurRadius：模糊半径（默认 16）。 */
    val wallpaperBlurRadius: Int = 16,
    // ---- 上游同步 v1.1.8（S2）：列表外观 + 弹层/文件夹/通知显示策略 ----
    /** 原版 listAppearance：行距/边距/字号/名字可见性/A-Z rail 外观（JSON 列 listAppearanceJson）。 */
    val listAppearance: ListAppearance = ListAppearance(),
    /** 原版 shortcutsFolders：弹层/文件夹设置 + 通知显示策略（JSON 列 shortcutsFoldersJson）。 */
    val shortcutsFolders: ShortcutsFoldersSettings = ShortcutsFoldersSettings(),
    /** 上游同步 v1.1.8 S3：桌面手势模型（JSON 列 homeGesturesJson；默认 = homeDefaults）。 */
    val homeGestures: GraceButtonSettings = GraceButtonSettings.homeDefaults(),
    /** 上游同步 v1.1.8 S4：Grace Button 模型（JSON 列 graceButtonJson；schema v17 已有列）。 */
    val graceButton: GraceButtonSettings = GraceButtonSettings(),
    /** 上游同步 v1.1.8 S5：字体库（JSON 列 fontLibraryJson；decode 兼容 appFontId 旧选择）。 */
    val fontLibrary: FontLibrary = FontLibrary(),
    /** 上游 1.2.2：逐元素字体颜色（JSON 列 fontColorsJson；桌面主题层 provide LocalFontColors）。 */
    val fontColors: FontColors = FontColors(),
    /** 上游 1.3.0：文字阴影（JSON 列 fontShadowJson；桌面主题层 provide LocalFontShadow）。 */
    val fontShadow: FontShadow = FontShadow(),
    /** hotfix（appFont 桌面接线）：字体选择（launcher_settings.appFontId 列；设置页经桥落库）。 */
    val appFontId: String? = null,
    /** hotfix（iconSize 桌面接线）：全局图标设计（launcher_settings.iconDesignJson 列；design.iconSize = 图标显示尺寸 80..150）。 */
    val iconDesign: ItemIcon? = null,
    // ---- hotfix（darkMode/amoledMode/themeColor 桌面接线，C 组登记补漏尾批）----
    /** 原版 useDynamicColors：true = 壁纸动态取色，false = 用 themeColor 种子色。 */
    val useDynamicColors: Boolean = true,
    /** 原版 themeColor：种子色 ARGB（useDynamicColors=false 时生效）。 */
    val themeColor: Int = LauncherSettings.DEFAULT_THEME_COLOR,
    /** 上游同步 v1.1.9：调色板风格（TonalSpot/Vibrant/…，动态取色分支同样生效）。 */
    val paletteStyle: PaletteStyle = PaletteStyle.TonalSpot,
    /** 原版 darkMode：主题三态（System 跟随系统）。 */
    val darkMode: ThemeMode = ThemeMode.System,
    /** 原版 amoledMode：深色下纯黑表面。 */
    val amoledMode: Boolean = false,
    /** 上游同步 v1.1.8 S8a：工作资料模型（JSON 列 workProfileJson；schema v19 已有列）。 */
    val workProfile: ProfileSettings = ProfileSettings.workDefaults(),
    /**
     * 上游 1.3.0：记住桌面位置 / 熄屏后总是回第一页。
     * 桌面 SP 模型必须有这个字段，否则桌面侧恒读默认值（= 总是回第一页）。
     */
    val rememberScreenPosition: Boolean = false,
    // ---- 遗留 5 落点补齐（契约 §2 第 ④ 落点）----
    // entity 列与桥 wire 键此前已由 B3/D 批补通，但桌面 SP 模型缺字段 → 桌面恒读默认值。
    /** 上游 1.2.4（DB v33）：允许屏幕旋转（launcher_settings.allowScreenRotation；默认允许）。 */
    val allowScreenRotation: Boolean = true,
    /** 上游：天气地点 id（launcher_settings.weatherLocationId；null = 未选地点）。 */
    val weatherLocationId: String? = null,
    /** 上游：天气连接偏好（JSON 列 weatherConnectionJson；Gadgetbridge / 位置更新通知器）。 */
    val weatherConnection: WeatherConnectionPreferences = WeatherConnectionPreferences(),
    /** 上游 1.2.4（DB v34）：Agenda 页外观（JSON 列 agendaAppearanceJson）。 */
    val agendaAppearance: AgendaAppearance = AgendaAppearance(),
    /** 上游 1.2.4：设置页套用全局字体（launcher_settings.applyFontToSettings；默认 true）。 */
    val applyFontToSettings: Boolean = true,
    /** 上游 1.2.4（DB v25）：免无障碍服务优先（launcher_settings.preferNonAccessibility；默认 false）。 */
    val preferNonAccessibility: Boolean = false,
) {
    /** 对齐原版 LauncherSettings.enabledIconPackPackages：空列表 = 系统图标。 */
    val enabledIconPackPackages: List<String>
        get() = normalizeIconPackOrder(iconPackPackages)

    /** 上游同步 v1.1.9：共享图标显示设置内嵌 bulk design JSON（对齐 LauncherSettings.iconDisplay）。 */
    val iconDisplay: IconDisplaySettings
        get() = iconDesign?.display ?: IconDisplaySettings()

    companion object {
        fun decode(clockStyleJson: String?, clockEnabled: Boolean, hideFavoriteNames: Boolean,
                   searchSettingsJson: String? = null, homeLayoutJson: String? = null,
                   calendarAgenda: Boolean = true, calendarAboveClock: Boolean = false,
                   showBatteryPercentage: Boolean = true, mediaPlayer: Boolean = true,
                   calendarPreferencesJson: String? = null,
                   appCategoriesJson: String? = null,
                   digitalWellbeingJson: String? = null,
                   mediaAlwaysVisible: Boolean = false, mediaAppKey: String? = null,
                   mediaKeepWhilePlaying: Boolean = true,
                   dismissResistance: Int = 75,
                   dismissThresholdDp: Int = 72,
                   mediaStyleJson: String? = null,
                   clockAppKey: String? = null, allowHapticFeedback: Boolean = true,
                   weatherEnabled: Boolean = false,
                   weatherForecastDays: Int = 7, iconPackPackagesJson: String? = null,
                   privateSpaceJson: String? = null,
                   hideStatusBar: Boolean = true,
                   hideAlphabet: Boolean = false, dimWallpaper: Boolean = false,
                   blurWallpaper: Boolean = true, wallpaperDimAmount: Int = 20,
                   wallpaperBlurRadius: Int = 16,
                   listAppearanceJson: String? = null,
                   shortcutsFoldersJson: String? = null,
                   homeGesturesJson: String? = null,
                   graceButtonJson: String? = null,
                   fontLibraryJson: String? = null,
                   fontColorsJson: String? = null,
                   fontShadowJson: String? = null,
                   workProfileJson: String? = null,
                   appFontId: String? = null,
                   iconDesignJson: String? = null,
                   useDynamicColors: Boolean = true,
                   themeColor: Int = LauncherSettings.DEFAULT_THEME_COLOR,
                   paletteStyleName: String? = null,
                   darkModeName: String? = null,
                   amoledMode: Boolean = false,
                   rememberScreenPosition: Boolean = false,
                   // ---- 遗留 5 落点补齐（第 ④ 落点：decode 入参）----
                   allowScreenRotation: Boolean = true,
                   weatherLocationId: String? = null,
                   weatherConnectionJson: String? = null,
                   agendaAppearanceJson: String? = null,
                   applyFontToSettings: Boolean = true,
                   preferNonAccessibility: Boolean = false) = GraceHomeSettings(
            clockEnabled = clockEnabled,
            clockStyle = ClockStyle.decode(clockStyleJson),
            hideFavoriteNames = hideFavoriteNames,
            searchSettings = SearchSettings.decode(searchSettingsJson),
            homeLayout = HomeLayout.decode(homeLayoutJson),
            calendarAgenda = calendarAgenda,
            calendarAboveClock = calendarAboveClock,
            showBatteryPercentage = showBatteryPercentage,
            calendar = CalendarPreferences.decode(calendarPreferencesJson),
            appCategories = AppCategory.decode(appCategoriesJson),
            digitalWellbeing = DigitalWellbeingSettings.decode(digitalWellbeingJson),
            mediaPlayer = mediaPlayer,
            mediaAlwaysVisible = mediaAlwaysVisible,
            mediaAppKey = mediaAppKey,
            mediaKeepWhilePlaying = mediaKeepWhilePlaying,
            dismissResistance = dismissResistance.coerceIn(0, 90),
            dismissThresholdDp = dismissThresholdDp.coerceIn(24, 160),
            mediaStyle = MediaPlayerStyle.decode(mediaStyleJson),
            clockAppKey = clockAppKey,
            allowHapticFeedback = allowHapticFeedback,
            weatherEnabled = weatherEnabled,
            weatherForecastDays = weatherForecastDays.coerceIn(1, 14),
            iconPackPackages = decodeStringList(iconPackPackagesJson),
            privateSpace = ProfileSettings.decode(privateSpaceJson),
            hideStatusBar = hideStatusBar,
            hideAlphabet = hideAlphabet,
            dimWallpaper = dimWallpaper,
            blurWallpaper = blurWallpaper,
            wallpaperDimAmount = wallpaperDimAmount.coerceIn(0, 100),
            wallpaperBlurRadius = wallpaperBlurRadius.coerceIn(0, 64),
            listAppearance = ListAppearance.decode(listAppearanceJson, hideFavoriteNames),
            shortcutsFolders = ShortcutsFoldersSettings.decode(shortcutsFoldersJson),
            homeGestures = GraceButtonSettings.decode(homeGesturesJson, GraceButtonSettings.homeDefaults()),
            graceButton = GraceButtonSettings.decode(graceButtonJson),
            fontLibrary = FontLibrary.decode(fontLibraryJson),
            fontColors = FontColors.decode(fontColorsJson),
            fontShadow = FontShadow.decode(fontShadowJson),
            workProfile = ProfileSettings.decode(workProfileJson, ProfileSettings.workDefaults()),
            appFontId = appFontId,
            iconDesign = iconDesignJson?.let(ItemIcon::decode),
            useDynamicColors = useDynamicColors,
            themeColor = themeColor,
            paletteStyle = decodePaletteStyle(paletteStyleName.orEmpty()),
            darkMode = ThemeMode.entries.firstOrNull { it.name == darkModeName } ?: ThemeMode.System,
            amoledMode = amoledMode,
            rememberScreenPosition = rememberScreenPosition,
            // ---- 遗留 5 落点补齐（第 ④ 落点：decode 构造）----
            allowScreenRotation = allowScreenRotation,
            weatherLocationId = weatherLocationId,
            weatherConnection = WeatherConnectionPreferences.decode(weatherConnectionJson),
            agendaAppearance = AgendaAppearance.decode(agendaAppearanceJson),
            applyFontToSettings = applyFontToSettings,
            preferNonAccessibility = preferNonAccessibility,
        )

        /** 原版 LauncherSettingsRepository.settingsJson 同构：字符串列表 JSON。 */
        fun decodeStringList(json: String?): List<String> = runCatching {
            val array = org.json.JSONArray(json ?: return emptyList())
            (0 until array.length()).mapNotNull { (array.opt(it) as? String)?.takeIf(String::isNotBlank) }
        }.getOrDefault(emptyList())

        fun encodeStringList(values: List<String>): String =
            org.json.JSONArray().apply { values.filter(String::isNotBlank).forEach { put(it) } }.toString()
    }
}

/** SP 同步读写。数据量极小（十几个 key），主线程直写与原版 SharedPreferences 语义一致。 */
class GraceHomeSettingsStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun load(): GraceHomeSettings = GraceHomeSettings.decode(
        clockStyleJson = preferences.getString(KEY_CLOCK_STYLE, null),
        clockEnabled = preferences.getBoolean(KEY_CLOCK_ENABLED, true),
        hideFavoriteNames = preferences.getBoolean(KEY_HIDE_FAVORITE_NAMES, false),
        searchSettingsJson = preferences.getString(KEY_SEARCH_SETTINGS, null),
        homeLayoutJson = preferences.getString(KEY_HOME_LAYOUT, null),
        calendarAgenda = preferences.getBoolean(KEY_CALENDAR_AGENDA, true),
        calendarAboveClock = preferences.getBoolean(KEY_CALENDAR_ABOVE_CLOCK, false),
        showBatteryPercentage = preferences.getBoolean(KEY_SHOW_BATTERY, true),
        calendarPreferencesJson = preferences.getString(KEY_CALENDAR_PREFERENCES, null),
        appCategoriesJson = preferences.getString(KEY_APP_CATEGORIES, null),
        digitalWellbeingJson = preferences.getString(KEY_DIGITAL_WELLBEING, null),
        mediaPlayer = preferences.getBoolean(KEY_MEDIA_PLAYER, true),
        mediaAlwaysVisible = preferences.getBoolean(KEY_MEDIA_ALWAYS, false),
        mediaAppKey = preferences.getString(KEY_MEDIA_APP, null),
        mediaKeepWhilePlaying = preferences.getBoolean(KEY_MEDIA_KEEP_WHILE_PLAYING, true),
        dismissResistance = preferences.getInt(KEY_DISMISS_RESISTANCE, 75),
        dismissThresholdDp = preferences.getInt(KEY_DISMISS_THRESHOLD_DP, 72),
        mediaStyleJson = preferences.getString(KEY_MEDIA_STYLE, null),
        clockAppKey = preferences.getString(KEY_CLOCK_APP, null),
        allowHapticFeedback = preferences.getBoolean(KEY_ALLOW_HAPTIC, true),
        weatherEnabled = preferences.getBoolean(KEY_WEATHER_ENABLED, false),
        weatherForecastDays = preferences.getInt(KEY_WEATHER_DAYS, 7),
        iconPackPackagesJson = preferences.getString(KEY_ICON_PACKS, null),
        privateSpaceJson = preferences.getString(KEY_PRIVATE_SPACE, null),
        hideStatusBar = preferences.getBoolean(KEY_HIDE_STATUS_BAR, true),
        hideAlphabet = preferences.getBoolean(KEY_HIDE_ALPHABET, false),
        dimWallpaper = preferences.getBoolean(KEY_DIM_WALLPAPER, false),
        blurWallpaper = preferences.getBoolean(KEY_BLUR_WALLPAPER, true),
        wallpaperDimAmount = preferences.getInt(KEY_WALLPAPER_DIM, 20),
        wallpaperBlurRadius = preferences.getInt(KEY_WALLPAPER_BLUR_RADIUS, 16),
        listAppearanceJson = preferences.getString(KEY_LIST_APPEARANCE, null),
        shortcutsFoldersJson = preferences.getString(KEY_SHORTCUTS_FOLDERS, null),
        homeGesturesJson = preferences.getString(KEY_HOME_GESTURES, null),
        graceButtonJson = preferences.getString(KEY_GRACE_BUTTON, null),
        fontLibraryJson = preferences.getString(KEY_FONT_LIBRARY, null),
        fontColorsJson = preferences.getString(KEY_FONT_COLORS, null),
        fontShadowJson = preferences.getString(KEY_FONT_SHADOW, null),
        workProfileJson = preferences.getString(KEY_WORK_PROFILE, null),
        // 审计修缮（2026-10-16）：补齐 SP 降级路径缺失的 6 个外观字段 —— 此前 DB
        // 初始化失败降级 SP 时这 6 项静默回默认值。
        appFontId = preferences.getString(KEY_APP_FONT_ID, null),
        iconDesignJson = preferences.getString(KEY_ICON_DESIGN, null),
        useDynamicColors = preferences.getBoolean(KEY_DYNAMIC_COLORS, true),
        themeColor = preferences.getInt(KEY_THEME_COLOR, LauncherSettings.DEFAULT_THEME_COLOR),
        darkModeName = preferences.getString(KEY_DARK_MODE, null),
        amoledMode = preferences.getBoolean(KEY_AMOLED, false),
        rememberScreenPosition = preferences.getBoolean(KEY_REMEMBER_SCREEN_POSITION, false),
        // ---- 遗留 5 落点补齐（第 ④ 落点：SP load）----
        allowScreenRotation = preferences.getBoolean(KEY_ALLOW_SCREEN_ROTATION, true),
        weatherLocationId = preferences.getString(KEY_WEATHER_LOCATION_ID, null),
        weatherConnectionJson = preferences.getString(KEY_WEATHER_CONNECTION, null),
        agendaAppearanceJson = preferences.getString(KEY_AGENDA_APPEARANCE, null),
        applyFontToSettings = preferences.getBoolean(KEY_APPLY_FONT_TO_SETTINGS, true),
        preferNonAccessibility = preferences.getBoolean(KEY_PREFER_NON_ACCESSIBILITY, false),
    )

    fun save(settings: GraceHomeSettings) = preferences.edit {
        putBoolean(KEY_CLOCK_ENABLED, settings.clockEnabled)
        putString(KEY_CLOCK_STYLE, settings.clockStyle.encode())
        putBoolean(KEY_HIDE_FAVORITE_NAMES, settings.hideFavoriteNames)
        putString(KEY_SEARCH_SETTINGS, settings.searchSettings.encode())
        putString(KEY_HOME_LAYOUT, settings.homeLayout.encode())
        putBoolean(KEY_CALENDAR_AGENDA, settings.calendarAgenda)
        putBoolean(KEY_CALENDAR_ABOVE_CLOCK, settings.calendarAboveClock)
        putBoolean(KEY_SHOW_BATTERY, settings.showBatteryPercentage)
        putString(KEY_CALENDAR_PREFERENCES, settings.calendar.encode())
        putString(KEY_APP_CATEGORIES, settings.appCategories?.let(AppCategory::encode))
        putString(KEY_DIGITAL_WELLBEING, settings.digitalWellbeing.encode())
        putBoolean(KEY_MEDIA_PLAYER, settings.mediaPlayer)
        putBoolean(KEY_MEDIA_ALWAYS, settings.mediaAlwaysVisible)
        // putString(key, null) = 移除语义（读侧 getString 回 null = 默认行为）
        putString(KEY_MEDIA_APP, settings.mediaAppKey)
        putBoolean(KEY_MEDIA_KEEP_WHILE_PLAYING, settings.mediaKeepWhilePlaying)
        putInt(KEY_DISMISS_RESISTANCE, settings.dismissResistance)
        putInt(KEY_DISMISS_THRESHOLD_DP, settings.dismissThresholdDp)
        putString(KEY_MEDIA_STYLE, settings.mediaStyle.encode())
        putString(KEY_CLOCK_APP, settings.clockAppKey)
        putBoolean(KEY_ALLOW_HAPTIC, settings.allowHapticFeedback)
        putBoolean(KEY_WEATHER_ENABLED, settings.weatherEnabled)
        putInt(KEY_WEATHER_DAYS, settings.weatherForecastDays)
        putString(KEY_ICON_PACKS, GraceHomeSettings.encodeStringList(settings.iconPackPackages))
        putString(KEY_PRIVATE_SPACE, settings.privateSpace.encode())
        putBoolean(KEY_HIDE_STATUS_BAR, settings.hideStatusBar)
        putBoolean(KEY_HIDE_ALPHABET, settings.hideAlphabet)
        putBoolean(KEY_DIM_WALLPAPER, settings.dimWallpaper)
        putBoolean(KEY_BLUR_WALLPAPER, settings.blurWallpaper)
        putInt(KEY_WALLPAPER_DIM, settings.wallpaperDimAmount)
        putInt(KEY_WALLPAPER_BLUR_RADIUS, settings.wallpaperBlurRadius)
        putString(KEY_LIST_APPEARANCE, settings.listAppearance.encode())
        putString(KEY_SHORTCUTS_FOLDERS, settings.shortcutsFolders.encode())
        putString(KEY_HOME_GESTURES, settings.homeGestures.encode())
        putString(KEY_GRACE_BUTTON, settings.graceButton.encode())
        putString(KEY_FONT_LIBRARY, settings.fontLibrary.encode())
        putString(KEY_FONT_COLORS, settings.fontColors.encode())
        putString(KEY_FONT_SHADOW, settings.fontShadow.encode())
        putString(KEY_WORK_PROFILE, settings.workProfile.encode())
        // 审计修缮（2026-10-16）：SP 降级路径补齐 6 个外观字段（与 load 对称）
        putString(KEY_APP_FONT_ID, settings.appFontId)
        putString(KEY_ICON_DESIGN, settings.iconDesign?.encode())
        putBoolean(KEY_DYNAMIC_COLORS, settings.useDynamicColors)
        putInt(KEY_THEME_COLOR, settings.themeColor)
        putString(KEY_DARK_MODE, settings.darkMode.name)
        putBoolean(KEY_AMOLED, settings.amoledMode)
        putBoolean(KEY_REMEMBER_SCREEN_POSITION, settings.rememberScreenPosition)
        // ---- 遗留 5 落点补齐（第 ④ 落点：SP save）----
        putBoolean(KEY_ALLOW_SCREEN_ROTATION, settings.allowScreenRotation)
        // putString(key, null) = 移除语义（读侧 getString 回 null = 默认行为）
        putString(KEY_WEATHER_LOCATION_ID, settings.weatherLocationId)
        putString(KEY_WEATHER_CONNECTION, settings.weatherConnection.encode())
        putString(KEY_AGENDA_APPEARANCE, settings.agendaAppearance.encode())
        putBoolean(KEY_APPLY_FONT_TO_SETTINGS, settings.applyFontToSettings)
        putBoolean(KEY_PREFER_NON_ACCESSIBILITY, settings.preferNonAccessibility)
    }

    private companion object {
        const val FILE_NAME = "grace_launcher_settings"
        const val KEY_CLOCK_ENABLED = "clock_enabled"
        const val KEY_CLOCK_STYLE = "clock_style"
        const val KEY_HIDE_FAVORITE_NAMES = "hide_favorite_names"
        const val KEY_SEARCH_SETTINGS = "search_settings"
        const val KEY_HOME_LAYOUT = "home_layout"
        const val KEY_CALENDAR_AGENDA = "calendar_agenda"
        const val KEY_CALENDAR_ABOVE_CLOCK = "calendar_above_clock"
        const val KEY_SHOW_BATTERY = "show_battery_percentage"
        const val KEY_MEDIA_PLAYER = "media_player"
        const val KEY_MEDIA_ALWAYS = "media_always_visible"
        const val KEY_MEDIA_APP = "media_app_key"
        const val KEY_MEDIA_KEEP_WHILE_PLAYING = "media_keep_while_playing"
        const val KEY_DISMISS_RESISTANCE = "dismiss_resistance"
        const val KEY_DISMISS_THRESHOLD_DP = "dismiss_threshold_dp"
        const val KEY_MEDIA_STYLE = "media_style_json"
        const val KEY_CLOCK_APP = "clock_app_key"
        const val KEY_ALLOW_HAPTIC = "allow_haptic_feedback"
        const val KEY_WEATHER_ENABLED = "weather_enabled"
        const val KEY_WEATHER_DAYS = "weather_forecast_days"
        const val KEY_ICON_PACKS = "icon_pack_packages"
        const val KEY_PRIVATE_SPACE = "private_space"
        const val KEY_HIDE_STATUS_BAR = "hide_status_bar"
        const val KEY_HIDE_ALPHABET = "hide_alphabet"
        const val KEY_DIM_WALLPAPER = "dim_wallpaper"
        const val KEY_BLUR_WALLPAPER = "blur_wallpaper"
        const val KEY_WALLPAPER_DIM = "wallpaper_dim_amount"
        const val KEY_WALLPAPER_BLUR_RADIUS = "wallpaper_blur_radius"
        const val KEY_LIST_APPEARANCE = "list_appearance"
        const val KEY_SHORTCUTS_FOLDERS = "shortcuts_folders"
        const val KEY_HOME_GESTURES = "home_gestures"
        const val KEY_GRACE_BUTTON = "grace_button"
        const val KEY_FONT_LIBRARY = "font_library"
        const val KEY_FONT_COLORS = "font_colors"
        const val KEY_FONT_SHADOW = "font_shadow"
        const val KEY_CALENDAR_PREFERENCES = "calendar_preferences"
        const val KEY_APP_CATEGORIES = "app_categories"
        const val KEY_DIGITAL_WELLBEING = "digital_wellbeing"
        const val KEY_WORK_PROFILE = "work_profile"
        const val KEY_APP_FONT_ID = "app_font_id"
        const val KEY_ICON_DESIGN = "icon_design_json"
        const val KEY_DYNAMIC_COLORS = "use_dynamic_colors"
        const val KEY_THEME_COLOR = "theme_color"
        const val KEY_DARK_MODE = "dark_mode"
        const val KEY_AMOLED = "amoled_mode"
        const val KEY_REMEMBER_SCREEN_POSITION = "remember_screen_position"
        // ---- 遗留 5 落点补齐（第 ④ 落点：SP KEY，键名对齐 entity 列名）----
        const val KEY_ALLOW_SCREEN_ROTATION = "allow_screen_rotation"
        const val KEY_WEATHER_LOCATION_ID = "weather_location_id"
        const val KEY_WEATHER_CONNECTION = "weather_connection_json"
        const val KEY_AGENDA_APPEARANCE = "agenda_appearance_json"
        const val KEY_APPLY_FONT_TO_SETTINGS = "apply_font_to_settings"
        const val KEY_PREFER_NON_ACCESSIBILITY = "prefer_non_accessibility"
    }
}
