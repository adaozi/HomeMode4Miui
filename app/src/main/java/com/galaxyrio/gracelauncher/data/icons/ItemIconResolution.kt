package com.galaxyrio.gracelauncher.data.icons

import com.galaxyrio.gracelauncher.data.IconDisplaySettings
import com.galaxyrio.gracelauncher.data.IconDesign
import com.galaxyrio.gracelauncher.data.ItemIcon

/*
 * 上游同步 v1.2.1/v1.2.4（ItemIcon.resolve / ItemIcon.overridesFrom，逐字语义）。
 *
 * 上游把这两个方法写成 data/LauncherItems.kt 里 ItemIcon 的成员。模块侧
 * LauncherItems.kt 不属本批可改范围（且已被其它批次改动），因此按契约 M1 的
 * "适配逻辑外置" 落成 data/icons 下的扩展函数 —— 语义与上游完全一致，调用点
 * 只需 import 本包。若后续批次允许改 LauncherItems.kt，可直接搬回成员并删本文件。
 */

/**
 * Used by launcher rendering and editor previews alike; never mutate the saved patch.
 *
 * 逐字对应上游 ItemIcon.resolve：单项设计先按 overriddenFields 继承全局（All），
 * 未显式定制的字段跟随全局；显示设置同理。快捷方式在全局未勾选
 * "also apply to shortcuts" 时拿到的是空默认（不继承全局）。
 */
internal fun ItemIcon.resolveItemIcon(shared: IconDesign, sharedDisplay: IconDisplaySettings,
    isShortcut: Boolean = false): ItemIcon {
    val defaults = shared.itemDefaults(isShortcut)
    val displayDefaults = if (shared.appliesTo(isShortcut)) sharedDisplay else IconDisplaySettings()
    return copy(
        design = (design?.withThemeDefaults(defaults) ?: defaults).copy(iconSize = shared.iconSize),
        display = display?.resolve(displayDefaults) ?: displayDefaults.takeUnless { shared.appliesTo(isShortcut) },
    )
}

/**
 * Called on Save, not on slider ticks. Properties equal to All resume following All.
 *
 * 逐字对应上游 ItemIcon.overridesFrom：只持久化与全局不同的字段（overriddenFields），
 * 这正是 v1.2.1 "全局改动对未单独定制的选项生效" 的存储侧实现。
 */
internal fun ItemIcon.itemIconOverridesFrom(shared: IconDesign, sharedDisplay: IconDisplaySettings,
    isShortcut: Boolean = false): ItemIcon = copy(
    design = design?.overridesFrom(shared.itemDefaults(isShortcut)),
    display = display?.overridesFrom(if (shared.appliesTo(isShortcut)) sharedDisplay else IconDisplaySettings()),
)
