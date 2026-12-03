package com.oulu.core.selection

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

/**
 * Grab the currently selected text of the focused application.
 *
 * Strategy: snapshot the clipboard, synthesize Copy, poll for a clipboard
 * change, read it, then restore the original content. This is the same
 * approach the maintained QTranslate rewrite uses; see
 * https://github.com/ahatem/QTranslate (MPL-2.0) for the reference behaviour.
 *
 * Trade-off: the clipboard is touched for a short window. Restoration is
 * best-effort — if the previous owner published a non-text format we can
 * still put the text back, but a non-text original is lost. Callers that
 * cannot tolerate that should keep [restoreClipboard] enabled and warn users.
 */
class ClipboardSelectionCapture(
    private val copyKeystroke: suspend () -> Unit,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val captureTimeoutMs: Long = DEFAULT_CAPTURE_TIMEOUT_MS,
    private val restoreClipboard: Boolean = true,
) {

    private val mutex = Mutex()
    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val state: StateFlow<CaptureState> = _state.asStateFlow()

    /**
     * Captures the selection. Returns the selected text, or null when nothing
     * usable was on the clipboard after the synthesized copy.
     */
    suspend fun capture(): String? = mutex.withLock {
        _state.value = CaptureState.Capturing
        // Snapshot every flavour, not just text: copying an image and then
        // triggering a capture used to lose the image, because restoring wrote
        // back a StringSelection.
        val snapshot = readClipboardContents()
        val before = snapshot?.text

        try {
            copyKeystroke()
            val text = awaitClipboardText(exclude = before)
            if (text.isNullOrBlank()) {
                _state.value = CaptureState.Empty
                return@withLock null
            }
            _state.value = CaptureState.Captured(text.length)
            text
        } finally {
            if (restoreClipboard && snapshot != null) {
                runCatching { snapshot.restore() }
            }
        }
    }

    /**
     * Waits for the clipboard to change away from [exclude].
     *
     * Waiting for a *change* rather than for any non-empty text is what makes
     * a failed copy detectable: previously the pre-existing clipboard content
     * was returned as if it were the selection, so copying an unrelated string
     * earlier made every later capture look successful.
     */
    private suspend fun awaitClipboardText(exclude: String?): String? {
        val deadline = System.currentTimeMillis() + captureTimeoutMs
        var last: String? = null
        while (System.currentTimeMillis() < deadline) {
            delay(pollIntervalMs)
            val current = readClipboard()
            if (current.isNullOrBlank()) continue
            if (current == exclude) continue
            last = current
            // Two consecutive identical reads: the write settled.
            delay(pollIntervalMs)
            if (readClipboard() == last) return last
        }
        return last
    }

    private fun readClipboard(): String? = runCatching {
        val board = Toolkit.getDefaultToolkit().systemClipboard
        if (board.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            board.getData(DataFlavor.stringFlavor) as? String
        } else {
            null
        }
    }.getOrNull()

    private fun writeClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    /** Everything the clipboard held, so it can be put back verbatim. */
    private class ClipboardSnapshot(
        private val contents: java.awt.datatransfer.Transferable?,
        val text: String?,
    ) {
        fun restore() {
            if (contents == null) return
            Toolkit.getDefaultToolkit().systemClipboard.setContents(contents, null)
        }
    }

    private fun readClipboardContents(): ClipboardSnapshot? = runCatching {
        val board = Toolkit.getDefaultToolkit().systemClipboard
        val contents = board.getContents(null)
        val text = if (board.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            board.getData(DataFlavor.stringFlavor) as? String
        } else {
            null
        }
        ClipboardSnapshot(contents, text)
    }.getOrNull()

    /** Overwrites the clipboard with [text] (used by "copy translation"). */
    fun setClipboard(text: String) = writeClipboard(text)

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 30L
        const val DEFAULT_CAPTURE_TIMEOUT_MS = 600L
    }
}

sealed interface CaptureState {
    data object Idle : CaptureState
    data object Capturing : CaptureState
    data object Empty : CaptureState
    data class Captured(val chars: Int) : CaptureState
}
