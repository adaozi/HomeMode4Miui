package com.galaxyrio.gracelauncher.ui.widgets

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp

/** Editing chrome is outside the content; it never changes the provider's measured size. */
internal val WidgetEditOutlineGap = 6.dp

/** Overlay avoidance is a visual translation, never part of the persisted page geometry. */
@Composable
internal fun rememberWidgetEditorOffset(
    active: Boolean, widgetTop: Float?, toolbarBottom: Float, gap: Float, interacting: Boolean,
): State<Float> {
    val desired = if (active && widgetTop != null && toolbarBottom > 0f)
        (toolbarBottom + gap - widgetTop).coerceAtLeast(0f) else 0f
    val offset = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(desired, interacting, spec) {
        // Cancelling the previous effect also freezes an in-flight transition at
        // the moment a drag/resize starts; the held widget stays under the finger.
        if (!interacting) offset.animateTo(desired, spec)
    }
    return offset.asState()
}

// 上游 v1.3.1 `WidgetAppearance.kt:32-39` 的 `HomeLayout.widgetBackgroundColor()` 暂未移植：
// 它依赖 `HomeLayout.popupBackgroundColor: IconColor?` / `popupBackgroundAlpha: Float`，
// 模块 `data/HomeLayout.kt` 目前无这两个字段（仅 popupBackground）。其消费点为
// WidgetScreen（范围排除）/ PopupWidgetEditor（D6/D7）/ WidgetStack（D10），均非 D2 依赖，
// 待补齐 HomeLayout 字段的批次接入。
