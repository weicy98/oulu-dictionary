package com.oulu.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.oulu.app.input.GlobalInputBridge
import com.oulu.app.input.KeyInjector
import com.oulu.app.ui.AppTray
import com.oulu.app.ui.MainScreen
import com.oulu.app.ui.LookupPopupWindow
import com.oulu.app.ui.OuluTheme
import com.oulu.app.ui.rememberSystemDark
import com.oulu.app.ui.SettingsScreen
import com.oulu.app.ui.SignInScreen
import com.oulu.core.selection.ClipboardSelectionCapture
import com.oulu.core.selection.LookupThrottle
import com.oulu.core.storage.SettingsStore
import dev.nucleusframework.application.nucleusApplication
import dev.nucleusframework.window.material.MaterialDecoratedWindow
import dev.nucleusframework.window.TitleBarLayoutPolicy
import dev.nucleusframework.window.material.MaterialTitleBar
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import java.nio.file.Paths

private fun appDataDir(): Path {
    val os = System.getProperty("os.name").lowercase()
    val home = Paths.get(System.getProperty("user.home"))
    val base = when {
        os.contains("win") -> Paths.get(System.getenv("APPDATA") ?: home.toString())
        os.contains("mac") -> home.resolve("Library/Application Support")
        else -> Paths.get(System.getenv("XDG_CONFIG_HOME") ?: home.resolve(".config").toString())
    }
    return base.resolve("oulu-client")
}

fun main(args: Array<String>) = nucleusApplication(args) {
    val store = remember { SettingsStore(appDataDir().resolve("settings.json")) }
    val scope = rememberCoroutineScope()
    val state = remember { AppState(store, scope) }
    var showSettings by remember { mutableStateOf(false) }
    // Launch visibility is a user preference, not a hard-coded behaviour.
    var windowVisible by remember { mutableStateOf(state.settings.showWindowOnStartup) }

    val capture = remember {
        ClipboardSelectionCapture(
            copyKeystroke = { KeyInjector.copy() },
            restoreClipboard = true,
        )
    }
    val throttle = remember { LookupThrottle() }

    LaunchedEffect(state.settings.hotkeyEnabled) {
        GlobalInputBridge.install(
            enabled = state.settings.hotkeyEnabled,
            onGestureEnd = {
                if (state.settings.autoLookupOnSelect && throttle.tryAcquire()) {
                    scope.launch {
                        val text = capture.capture()
                        state.onSelectionCaptured(text, java.awt.MouseInfo.getPointerInfo()?.location)
                    }
                }
            },
            onHotkey = {
                scope.launch {
                    val text = capture.capture()
                    state.onSelectionCaptured(text, java.awt.MouseInfo.getPointerInfo()?.location)
                }
            },
            // Any physical press elsewhere closes the popup. The window is
            // deliberately unfocused, so it cannot observe outside clicks
            // itself.
            onAnyPress = { point -> state.dismissPopupUnlessPressInside(point) },
        )
    }

    // Resume the saved session on launch. Without this every start drops the
    // user back on the sign-in form even though the authorization is stored.
    LaunchedEffect(Unit) {
        if (state.settings.hasAuthorization && !state.isSignedIn) {
            state.connect()
        }
    }

    // Keep OS autostart in sync with the stored preference.
    LaunchedEffect(state.settings.launchAtStartup) {
        val status = com.oulu.app.input.StartupRegistrar.status()
        if (status.supported && status.enabled != state.settings.launchAtStartup) {
            com.oulu.app.input.StartupRegistrar.setEnabled(state.settings.launchAtStartup)
        }
    }

    // The theme has to wrap the window, not sit inside it.
    // MaterialDecoratedWindow derives windowStyle/titleBarStyle from the
    // *enclosing* MaterialTheme, so a theme nested in its content is ignored
    // there and the default M3 baseline palette (pink/purple) leaks into the
    // window background and the title bar.
    // "跟随系统" resolves through the polled OS flag; the other two pin a
    // palette regardless of the OS setting.
    val systemDark by rememberSystemDark()
    val dark = when (state.settings.themeMode) {
        com.oulu.core.storage.ThemeMode.DARK -> true
        com.oulu.core.storage.ThemeMode.LIGHT -> false
        com.oulu.core.storage.ThemeMode.SYSTEM -> systemDark
    }
    OuluTheme(dark = dark, palette = com.oulu.app.ui.AccentPalette.fromId(state.settings.accent)) {
        // MaterialDecoratedWindow only wraps the backend in the Material theme.
        // The chrome itself — and with it the drag region — comes from
        // MaterialTitleBar, which window content has to place explicitly.
        // Without it the window has a resize frame but no way to be moved.
        MaterialDecoratedWindow(
            onCloseRequest = {
                // Hide instead of exit so the hooks survive.
                windowVisible = false
            },
            visible = windowVisible,
            title = "欧路生词本",
            minimumSize = androidx.compose.ui.unit.DpSize(720.dp, 480.dp),
        ) {
            // Tray lives inside the composition: closing the window parks the
            // app here so the selection hooks keep running. Quit is explicit.
            AppTray(
                captureEnabled = state.settings.autoLookupOnSelect,
                onShowWindow = { windowVisible = true },
                onToggleCapture = { enabled ->
                    state.update { it.copy(autoLookupOnSelect = enabled) }
                },
                onQuit = { exitApplication() },
            )

            Column(Modifier.fillMaxSize()) {
                // The title bar doubles as the app's header row: a separate
                // TopBar underneath it wasted a whole band of vertical space
                // and duplicated the title already shown by the window.
                // Title bar used as the app header: title on the left, actions
                // on the right. `align` places children in the title bar's
                // start/end slots; a Row with fillMaxWidth/weight breaks the
                // title bar's intrinsic measurement and collapses the window.
                MaterialTitleBar(
                    // FillCenter lets the title bar hand the leftover width to
                    // the content instead of measuring it for intrinsic width,
                    // which is what a weighted Spacer inside needs.
                    layoutPolicy = TitleBarLayoutPolicy.FillCenter,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // On the settings page the title bar also carries the
                        // back action, so the page itself needs no header row.
                        if (showSettings) {
                            TextButton(
                                onClick = { showSettings = false },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("← 返回", style = MaterialTheme.typography.labelMedium) }
                            Spacer(Modifier.width(4.dp))
                            Text("设置", style = MaterialTheme.typography.titleSmall)
                        } else {
                            Text("欧路生词本", style = MaterialTheme.typography.titleSmall)
                        }
                        if (!showSettings && state.isSignedIn) {
                            Spacer(Modifier.width(10.dp))
                            Text(
                                state.settings.categoryName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        state.toast?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 260.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            TextButton(
                                onClick = state::dismissToast,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("知道了", style = MaterialTheme.typography.labelSmall) }
                        }
                        if (!showSettings) {
                            TextButton(
                                onClick = { showSettings = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            ) { Text("设置", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }
                // Surface does two things here: paints the themed background
                // and, more importantly, provides LocalContentColor. Without
                // it bare `Text` resolves to Color.Unspecified and falls back
                // to opaque black — unreadable on the dark palette.
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    OuluContent(state, showSettings, onShowSettings = { showSettings = it })
                }
            }
        }

        state.popup?.let { popup ->
            LookupPopupWindow(
                popup = popup,
                lists = state.availableLists,
                selectedListName = state.settings.categoryName,
                onSave = { state.confirmSavePopup() },
                onDismiss = { state.dismissPopup() },
                onPickList = { state.selectCategory(it) },
            )
        }
    }
}

@Composable
private fun OuluContent(
    state: AppState,
    showSettings: Boolean,
    onShowSettings: (Boolean) -> Unit,
) {
            when {
                showSettings -> SettingsScreen(
                    state = state,
                    onSignOut = {
                        state.signOut()
                        onShowSettings(false)
                    },
                )

                state.isSignedIn -> MainScreen(state)

                else -> SignInScreen(
                    session = state.session,
                    initialAuthorization = state.settings.authorization,
                    initialProxy = state.settings.proxyUrl,
                    initialBypass = state.settings.proxyBypass,
                    proxySpec = state.settings.proxy,
                    onProxyChange = { text -> state.update { it.copy(proxyUrl = text.trim()) } },
                    onBypassChange = { text -> state.update { it.copy(proxyBypass = text.trim()) } },
                    onConnect = { auth ->
                        state.update { it.copy(authorization = auth.trim()) }
                        state.connect()
                    },
                )
            }
}
