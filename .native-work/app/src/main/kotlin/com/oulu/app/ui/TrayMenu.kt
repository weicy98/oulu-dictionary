package com.oulu.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import dev.nucleusframework.composenativetray.tray.api.Tray

/**
 * Tray icon + menu.
 *
 * Compose Multiplatform has no built-in system tray. This uses
 * `composenativetray`, which drives the native notification area
 * (`Shell_NotifyIcon` on Windows) and renders the menu with Compose, so it
 * follows the app theme instead of the AWT popup look.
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
        tooltip = "欧路生词本",
    ) {
        Item(label = "显示主窗口") { onShowWindow() }
        Divider()
        CheckableItem(
            label = "划词取词",
            checked = captureEnabled,
            onToggle = { onToggleCapture(it) },
        )
        Divider()
        Item(label = "退出") { onQuit() }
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
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.minDimension * 0.22f),
        )
        val barW = size.width * 0.34f
        val barH = size.height * 0.34f
        drawRoundRect(
            color = Color.White,
            topLeft = Offset((size.width - barW) / 2f, (size.height - barH) / 2f),
            size = Size(barW, barH),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.minDimension * 0.06f),
        )
    }
}
