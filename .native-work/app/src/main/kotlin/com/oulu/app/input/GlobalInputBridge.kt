package com.oulu.app.input

import com.oulu.core.selection.SelectionGestureTracker
import dev.nucleusframework.globalhotkey.GlobalHotKeyManager
import dev.nucleusframework.globalhotkey.HotKeyModifier
import io.github.ahatem.qinput.QInput
import io.github.ahatem.qinput.QInputEvent
import java.awt.Point
import java.awt.event.KeyEvent

/**
 * Bridges OS-level input to the app: a global hotkey (via Nucleus) and a mouse
 * drag hook (via QInput) so selections can be detected in any application.
 *
 * QInput is used for the *detection* half only — it reports that a drag
 * happened and where. Reading the text still needs [ClipboardSelectionCapture]
 * because a JVM process cannot read another process's accessibility tree.
 */
object GlobalInputBridge {

    /** QInput dispatches on this; a daemon thread keeps the app exit clean. */
    private val EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "oulu-qinput").apply { isDaemon = true }
    }

    private var qinput: QInput? = null
    private var hotkeyId: Long = -1L
    private val gesture = SelectionGestureTracker()

    @Volatile
    private var onGesture: (() -> Unit)? = null

    @Volatile
    private var onHotkey: (() -> Unit)? = null

    /** Fires on every physical press, used to dismiss transient popups. */
    @Volatile
    private var onPress: ((Point) -> Unit)? = null

    fun install(
        enabled: Boolean,
        onGestureEnd: () -> Unit,
        onHotkey: () -> Unit,
        onAnyPress: (Point) -> Unit = {},
    ) {
        this.onGesture = onGestureEnd
        this.onHotkey = onHotkey
        this.onPress = onAnyPress
        if (enabled) start() else stop()
    }

    private fun start() {
        startMouseHook()
        startHotkey()
    }

    private fun startMouseHook() {
        if (qinput != null) return
        val mask = QInput.RAW_MOUSE_BUTTONS or QInput.RAW_MOUSE_MOTION
        qinput = runCatching {
            QInput(
                QInput.Listener { event -> handleEvent(event) },
                EXECUTOR,
                QInput.Config().rawMask(mask),
            ).also { it.setRawMask(mask) }
        }.getOrNull()
    }

    private fun startHotkey() {
        runCatching {
            GlobalHotKeyManager.initialize()
            if (hotkeyId < 0) {
                hotkeyId = GlobalHotKeyManager.register(
                    keyCode = KeyEvent.VK_D,
                    modifiers = HotKeyModifier.CONTROL + HotKeyModifier.ALT,
                ) { _, _ -> onHotkey?.invoke() }
                GlobalHotKeyManager.commitRegistrations()
            }
        }
    }

    private fun handleEvent(event: QInputEvent) {
        val point = Point(event.x().toInt(), event.y().toInt())

        if (event.kind() == QInputEvent.Kind.MOUSE_MOVE) {
            gesture.onMoved(point)
            return
        }
        if (event.kind() != QInputEvent.Kind.MOUSE_BUTTON) return
        if (event.button() != QInputEvent.MouseButton.LEFT) return

        // Never react to our own synthetic input. The capture path presses
        // Ctrl+C through java.awt.Robot, and those events come back through
        // this same hook; without the filter a capture could re-trigger itself.
        if (event.isInjected() || event.isSelfInjected()) return

        when (event.state()) {
            QInputEvent.State.PRESSED -> {
                // Notify the app before the gesture bookkeeping: a press
                // anywhere is the signal that dismisses an open popup.
                onPress?.invoke(point)
                gesture.onPressed(point)
                gesture.registerClick(point, event.timestampMicros() / 1000)
            }
            QInputEvent.State.RELEASED -> {
                // A capture is only worth attempting when something can have
                // been selected: an actual drag, or a multi-click. A plain
                // single click cannot select text, and firing on it made every
                // click on the desktop disturb the clipboard.
                val wasDrag = gesture.onReleased(point)
                if (wasDrag || gesture.wasMultiClick()) {
                    onGesture?.invoke()
                }
            }
            else -> Unit
        }
    }

    fun stop() {
        runCatching { qinput?.close() }
        qinput = null
        if (hotkeyId >= 0) {
            runCatching { GlobalHotKeyManager.unregister(hotkeyId) }
            hotkeyId = -1L
        }
    }
}
