package com.oulu.app.util

import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.oulu.app.util.Win32ShellLibrary.Companion.CF_UNICODETEXT
import com.oulu.app.util.Win32ShellLibrary.Companion.GMEM_MOVEABLE
import com.oulu.app.util.Win32ShellLibrary.Companion.SW_SHOWNORMAL
import java.net.URI

/**
 * Shell integration without AWT.
 *
 * `java.awt.Desktop` and `Toolkit.getSystemClipboard()` both need AWT's native
 * layer, which GraalVM native-image cannot build. The Windows paths call
 * `ShellExecuteW` and the clipboard API directly; other platforms keep the AWT
 * route so the JVM build behaves identically there.
 */
fun openUrl(url: String): Boolean {
    runCatching { URI(url) }.getOrNull() ?: return false

    if (Platform.isWindows()) {
        val result = runCatching {
            Win32ShellLibrary.INSTANCE.ShellExecuteW(
                null, WString("open"), WString(url), null, null, SW_SHOWNORMAL,
            )
        }.getOrNull()
        // ShellExecute returns an HINSTANCE whose numeric value exceeds 32 on
        // success; lower values are error codes.
        if (result != null && Pointer.nativeValue(result) > 32) return true
    } else {
        if (runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) }.isSuccess) return true
    }

    val os = System.getProperty("os.name").lowercase()
    val command = when {
        os.contains("mac") -> listOf("open", url)
        os.contains("win") -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        else -> listOf("xdg-open", url)
    }
    return runCatching {
        ProcessBuilder(command).redirectErrorStream(true).start()
        true
    }.getOrDefault(false)
}

/** Puts [text] on the system clipboard. */
fun copyToClipboard(text: String): Boolean =
    if (Platform.isWindows()) copyWithWin32(text) else copyWithAwt(text)

private fun copyWithAwt(text: String): Boolean = runCatching {
    java.awt.Toolkit.getDefaultToolkit().systemClipboard
        .setContents(java.awt.datatransfer.StringSelection(text), null)
    true
}.getOrDefault(false)

/**
 * Writes UTF-16 text to the clipboard through the Win32 API.
 *
 * CF_UNICODETEXT expects a NUL-terminated wide string whose buffer ownership
 * transfers to the system on success, so the allocation is not freed here. On
 * failure it is freed explicitly to avoid a leak.
 */
private fun copyWithWin32(text: String): Boolean = runCatching {
    val api = Win32ShellLibrary.INSTANCE
    if (!api.OpenClipboard(null)) return@runCatching false
    try {
        if (!api.EmptyClipboard()) return@runCatching false
        val wide = (text + "\u0000").toCharArray()
        val memory = api.GlobalAlloc(GMEM_MOVEABLE, wide.size * 2L)
            ?: return@runCatching false
        val target = api.GlobalLock(memory)
        if (target == null) {
            api.GlobalFree(memory)
            return@runCatching false
        }
        try {
            target.write(0, wide, 0, wide.size)
        } finally {
            api.GlobalUnlock(memory)
        }
        if (api.SetClipboardData(CF_UNICODETEXT, memory) == null) {
            api.GlobalFree(memory)
            false
        } else {
            true
        }
    } finally {
        runCatching { api.CloseClipboard() }
    }
}.getOrDefault(false)
