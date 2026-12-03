package com.oulu.app.util

import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI

/**
 * Opens [url] in the system browser.
 *
 * `Desktop.browse` is unavailable on some headless/Linux setups and throws
 * `UnsupportedOperationException`; fall back to the platform opener so the
 * button never fails silently. Returns false when every route failed.
 */
fun openUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false

    if (runCatching { Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE) }
            .getOrDefault(false)
    ) {
        if (runCatching { Desktop.getDesktop().browse(uri) }.isSuccess) return true
    }

    val os = System.getProperty("os.name").lowercase()
    val command = when {
        os.contains("win") -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        os.contains("mac") -> listOf("open", url)
        else -> listOf("xdg-open", url)
    }
    return runCatching {
        ProcessBuilder(command).redirectErrorStream(true).start()
        true
    }.getOrDefault(false)
}

/** Puts [text] on the system clipboard. */
fun copyToClipboard(text: String): Boolean = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    true
}.getOrDefault(false)
