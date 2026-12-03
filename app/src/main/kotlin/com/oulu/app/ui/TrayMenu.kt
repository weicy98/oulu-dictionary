package com.oulu.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.nucleusframework.tray.Tray
import dev.nucleusframework.tray.utils.IconRenderProperties

/**
 * Tray icon + menu.
 *
 * Compose Multiplatform has no built-in tray. `nucleus.tray` drives the native
 * notification area (`Shell_NotifyIcon` on Windows) and builds the menu from a
 * `TrayMenuBuilder`, so it follows the app theme instead of the AWT popup look.
 */
@Composable
fun AppTray(
    captureEnabled: Boolean,
    onShowWindow: () -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onQuit: () -> Unit,
) {
    Tray(
        iconContent = { TrayMark() },
        iconRenderProperties = rememberIconProperties(),
        tooltip = "欧路生词本",
    ) {
        Item("显示主窗口") { onShowWindow() }
        Divider()
        CheckableItem(
            label = "划词取词",
            checked = captureEnabled,
            onToggle = { onToggleCapture(it) },
        )
        Divider()
        Item("退出") { onQuit() }
    }
}

/**
 * Rasterisation settings for the drawn icon.
 *
 * The tray samples a fixed pixel size, so the scene is rendered at 32px and
 * scaled by the current density; without an explicit size the icon comes out
 * blurry or clipped on high-DPI displays.
 */
@Composable
private fun rememberIconProperties(): IconRenderProperties {
    val density = androidx.compose.ui.platform.LocalDensity.current
    return androidx.compose.runtime.remember(density) {
        IconRenderProperties(
            sceneWidth = 32,
            sceneHeight = 32,
            sceneDensity = density,
            targetWidth = 32,
            targetHeight = 32,
        )
    }
}

/**
 * Drawn icon: a rounded green tile with a white bar. No binary asset needed.
 * `fillMaxSize()` is required — the library rasterises this composable.
 */
@Composable
private fun TrayMark() {
    Canvas(Modifier.fillMaxSize()) {
        val inset = size.minDimension * 0.06f
        drawRoundRect(
            color = Color(0xFF3D6B5B),
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            cornerRadius = CornerRadius(size.minDimension * 0.22f),
        )
        val barW = size.width * 0.34f
        val barH = size.height * 0.34f
        drawRoundRect(
            color = Color.White,
            topLeft = Offset((size.width - barW) / 2f, (size.height - barH) / 2f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(size.minDimension * 0.06f),
        )
    }
}
