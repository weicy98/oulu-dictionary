package com.oulu.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Tracks whether the OS is in light mode.
 *
 * Detection is platform specific because none of these settings live in AWT.
 * `java.util.prefs` cannot be used for this on Windows: its registry-backed
 * implementation only *owns* `HKCU\Software\JavaSoft\Prefs`, so reading
 * `...\Themes\Personalize` silently returns the default instead of the real
 * value. The registry therefore has to be queried through `reg.exe`.
 */
/**
 * Keeps a live view of the OS dark-mode flag.
 *
 * The previous version read the registry once inside `remember`, so flipping
 * the system setting while the app was open left it stuck on the old palette.
 * Polling is used rather than a platform listener: neither Windows nor Linux
 * exposes a stable per-process notification, and the check is a cheap registry
 * read every few seconds.
 */
@Composable
fun rememberSystemDark(): State<Boolean> {
    // Start from the dark default and fill in the real value from a background
    // thread. Reading during composition would spawn reg.exe (~40ms) on the
    // Compose dispatcher and delay the first frame.
    val state = remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        state.value = withContext(Dispatchers.IO) { readSystemDark() }
        while (true) {
            delay(POLL_INTERVAL_MS)
            val current = withContext(Dispatchers.IO) { readSystemDark() }
            if (current != state.value) state.value = current
        }
    }
    return state
}

/**
 * How often the OS theme is re-read.
 *
 * Flipping the system theme is a manual, infrequent action, so a slow poll is
 * enough and keeps the idle cost of the check negligible.
 */
private const val POLL_INTERVAL_MS = 5_000L

fun readSystemDark(): Boolean {
    val os = System.getProperty("os.name").lowercase()
    return runCatching {
        when {
            os.contains("win") -> readWindowsDark()
            os.contains("mac") -> readMacDark()
            else -> readLinuxDark()
        }
    }.getOrDefault(true)
}

private fun readWindowsDark(): Boolean {
    // AppsUseLightTheme: 0 = dark, 1 = light. Key is absent on older builds.
    val proc = ProcessBuilder(
        "reg", "query",
        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
        "/v", "AppsUseLightTheme",
    ).redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText()
    proc.waitFor()
    val value = Regex("AppsUseLightTheme\\s+REG_DWORD\\s+0x([0-9a-fA-F]+)")
        .find(out)?.groupValues?.get(1)?.toIntOrNull(16)
        ?: return true
    return value == 0
}

private fun readMacDark(): Boolean {
    val proc = ProcessBuilder("defaults", "read", "-g", "AppleInterfaceStyle")
        .redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText().trim()
    proc.waitFor()
    return out.equals("Dark", ignoreCase = true)
}

private fun readLinuxDark(): Boolean {
    // Desktop environments publish the preference inconsistently; this covers
    // the two that are queryable without a private API.
    val proc = ProcessBuilder("gsettings", "get", "org.gnome.desktop.interface", "color-scheme")
        .redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText().trim()
    proc.waitFor()
    if (out.contains("dark", ignoreCase = true)) return true
    if (out.contains("light", ignoreCase = true)) return false
    return true
}
