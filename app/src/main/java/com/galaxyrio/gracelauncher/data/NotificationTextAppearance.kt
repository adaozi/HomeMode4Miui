package com.galaxyrio.gracelauncher.data

import org.json.JSONObject

/*
 * 移植自 GraceLauncher v1.3.1（GPL-3.0）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/data/NotificationTextAppearance.kt
 * D11（2026-12-07）：逐字拷贝，未改动。ListAppearance 的 notificationTitle/notificationBody
 *   依赖本类；UI 消费方（NotificationAppearanceSettings / LauncherLayout）属 D3 / D8 批次。
 */

enum class NotificationTextLocation {
    AppList, AppsInPopups, Popup;

    val defaultOpacity: Int get() = if (this == Popup) 100 else 88

    fun defaultColor(body: Boolean): IconColor = when (this) {
        AppList -> IconColor(0, fontColorId = FontColors.WallpaperId)
        AppsInPopups -> IconColor(0, materialRole = MaterialColorRole.OnSurface)
        Popup -> IconColor(0, materialRole = if (body) MaterialColorRole.OnSurfaceVariant else MaterialColorRole.OnSurface)
    }
}

/** One notification line. App rows on either surface share a font and size. */
data class NotificationTextAppearance(
    val list: ListTextAppearance,
    val popup: ListTextAppearance,
    val popupAppColor: IconColor? = null,
    val listOpacity: Int = NotificationTextLocation.AppList.defaultOpacity,
    val popupAppOpacity: Int = NotificationTextLocation.AppsInPopups.defaultOpacity,
    val popupOpacity: Int = NotificationTextLocation.Popup.defaultOpacity,
) {
    fun typographyAt(location: NotificationTextLocation): ListTextAppearance =
        if (location == NotificationTextLocation.Popup) popup else list

    fun colorAt(location: NotificationTextLocation): IconColor? =
        if (location == NotificationTextLocation.AppsInPopups) popupAppColor else typographyAt(location).color

    fun withTypography(location: NotificationTextLocation, change: (ListTextAppearance) -> ListTextAppearance) =
        if (location == NotificationTextLocation.Popup) copy(popup = change(popup)) else copy(list = change(list))

    fun withColor(location: NotificationTextLocation, color: IconColor?): NotificationTextAppearance = when (location) {
        NotificationTextLocation.AppList -> copy(list = list.copy(color = color))
        NotificationTextLocation.AppsInPopups -> copy(popupAppColor = color)
        NotificationTextLocation.Popup -> copy(popup = popup.copy(color = color))
    }

    fun opacityAt(location: NotificationTextLocation): Int = when (location) {
        NotificationTextLocation.AppList -> listOpacity
        NotificationTextLocation.AppsInPopups -> popupAppOpacity
        NotificationTextLocation.Popup -> popupOpacity
    }

    fun withOpacity(location: NotificationTextLocation, opacity: Int): NotificationTextAppearance = when (location) {
        NotificationTextLocation.AppList -> copy(listOpacity = opacity)
        NotificationTextLocation.AppsInPopups -> copy(popupAppOpacity = opacity)
        NotificationTextLocation.Popup -> copy(popupOpacity = opacity)
    }

    internal fun withoutFonts(ids: Set<String>) = copy(list = list.withoutFonts(ids), popup = popup.withoutFonts(ids))

    internal fun normalized() = copy(list = list.normalized(minSize = 8), popup = popup.normalized(minSize = 8),
        listOpacity = listOpacity.coerceIn(0, 100), popupAppOpacity = popupAppOpacity.coerceIn(0, 100),
        popupOpacity = popupOpacity.coerceIn(0, 100))

    internal fun json() = JSONObject().apply {
        put("list", list.json())
        put("popup", popup.json())
        put("popupAppColor", popupAppColor?.json())
        put("listOpacity", listOpacity)
        put("popupAppOpacity", popupAppOpacity)
        put("popupOpacity", popupOpacity)
    }

    companion object {
        // Earlier versions displayed both summary lines two sp below the metadata size.
        internal fun fromList(metadata: ListTextAppearance, popupSize: Int) = NotificationTextAppearance(
            list = metadata.copy(size = metadata.size - 2), popup = ListTextAppearance(size = popupSize))

        internal fun decode(value: JSONObject?, metadata: ListTextAppearance, popupSize: Int): NotificationTextAppearance {
            val defaults = fromList(metadata, popupSize)
            if (value == null) return defaults
            return defaults.copy(
                list = value.optJSONObject("list")?.let { ListTextAppearance.decode(it, defaults.list.size, 8) } ?: defaults.list,
                popup = value.optJSONObject("popup")?.let { ListTextAppearance.decode(it, popupSize, 8) } ?: defaults.popup,
                popupAppColor = IconColor.decode(value.optJSONObject("popupAppColor")),
                listOpacity = value.optInt("listOpacity", defaults.listOpacity),
                popupAppOpacity = value.optInt("popupAppOpacity", defaults.popupAppOpacity),
                popupOpacity = value.optInt("popupOpacity", defaults.popupOpacity),
            ).normalized()
        }
    }
}
