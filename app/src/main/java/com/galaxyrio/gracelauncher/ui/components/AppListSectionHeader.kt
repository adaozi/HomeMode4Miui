/*
 * G-9（2026-12-20）：抽屉分区标题 —— 逐字移植自 GraceLauncher v1.3.1
 * （GPL-3.0，https://github.com/Galaxy-rio/GraceLauncher）
 * 原路径：app/src/main/java/com/galaxyrio/gracelauncher/ui/components/AppListSectionHeader.kt
 *
 * 真实抽屉（AppDrawerScreen）与列表外观预览（ListAppearancePreview）共用同一实现：
 *   - 读 LocalListAppearance.symbolText（符号字号/字体/颜色 → listLabelStyle(text = ...)）
 *   - symbolHorizontalOffset（整体水平偏移）、hideSymbol（整段标题移除高度）
 *   - 类别标题用 CategoryIndicator 替换字母（保留字母列宽，模块已有组件，M6）
 *   - 模块适配：文字用 Material3 Text 吃 listLabelStyle 的 wallpaper.textShadow
 *     （主路由未 provide LocalFontShadowEnabled，不能直接走 FontShadowText）
 */
package com.galaxyrio.gracelauncher.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galaxyrio.gracelauncher.data.CategoryIcon
// 模块适配：主路由未 provide LocalFontShadowEnabled（默认 false 会把 style.shadow 清成 None），
// 这里用 Material3 Text 直接吃 listLabelStyle 的 wallpaper.textShadow —— 与旧抽屉标题阴影一致。

/** The real drawer and appearance preview share one offset for every section heading. */
@Composable
internal fun AppListSectionHeader(label: String, modifier: Modifier = Modifier, icon: CategoryIcon? = null) {
    val list = LocalListAppearance.current
    // Keep the drawer's section anchor, but remove the heading's entire height in both surfaces.
    if (list.hideSymbol) return
    val lineHeight = (list.symbolText.size * 4f / 3f).sp
    val style = listLabelStyle(text = list.symbolText).copy(lineHeight = lineHeight, letterSpacing = 0.sp)
    val headerModifier = modifier.heightIn(min = 44.dp)
        .absoluteOffset(x = list.symbolHorizontalOffset.dp)
        .padding(start = LauncherLayout.ContentInset, end = LauncherLayout.ContentInset, top = 12.dp)
        .semantics { heading() }
    if (icon == null) Text(label, headerModifier, style = style)
    else {
        val letterSize = rememberTextMeasurer().measure("C", style = style, maxLines = 1).size
        val iconSize = with(LocalDensity.current) { lineHeight.toDp() }
        Box(headerModifier) {
            // Preserve the letter column when a wider symbol replaces its glyph.
            CategoryIndicator(icon, Modifier.layout { measurable, constraints ->
                val indicator = measurable.measure(constraints)
                val width = constraints.constrainWidth(letterSize.width)
                val height = constraints.constrainHeight(maxOf(letterSize.height, indicator.height))
                layout(width, height) {
                    indicator.placeRelative((width - indicator.width) / 2, (height - indicator.height) / 2)
                }
            }.size(iconSize), tint = style.color, contentDescription = label)
        }
    }
}
