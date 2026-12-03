package com.oulu.app.input

import com.oulu.core.selection.SelectionGestureTracker
import dev.nucleusframework.globalhotkey.GlobalHotKeyManager
import dev.nucleusframework.globalhotkey.HotKeyModifier
import com.oulu.core.util.Log
import io.github.ahatem.qinput.QInput
import io.github.ahatem.qinput.QInputEvent
import java.awt.Point
import java.awt.event.KeyEvent

/**
 * Bridges OS-level input to the app: a global hotkey (via Nucleus) and a mouse
 * drag hook (via QInput) so selections can be detected in any application.
 *
 * The two inputs are independent features and are installed independently. They
 * used to share a single `enabled` flag, so turning off the global shortcut also
 * silently killed drag detection — the setting said "快捷键" but disabled
 * capture. [setCaptureEnabled] and [setHotkeyEnabled] now control their own
 * piece of state, and each install/uninstall path is idempotent.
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

    @Volatile
    private var captureEnabled = false

    @Volatile
    private var hotkeyEnabled = false

    fun configure(
        onGestureEnd: () -> Unit,
        onHotkeyDetected: () -> Unit,
        onAnyPress: (Point) -> Unit = {},
    ) {
        onGesture = onGestureEnd
        onHotkey = onHotkeyDetected
        onPress = onAnyPress
        // Re-apply whatever state the callers have already asked for.
        if (captureEnabled) startMouseHook() else stopMouseHook()
        if (hotkeyEnabled) startHotkey() else stopHotkey()
    }

    fun setCaptureEnabled(enabled: Boolean) {
        captureEnabled = enabled
        if (enabled) startMouseHook() else stopMouseHook()
    }

    fun setHotkeyEnabled(enabled: Boolean) {
        hotkeyEnabled = enabled
        if (enabled) startHotkey() else stopHotkey()
    }

    private fun startMouseHook() {
        if (qinput != null) return
        val mask = QInput.RAW_MOUSE_BUTTONS or QInput.RAW_MOUSE_MOTION
        // Swallowing this exception silently hid a total loss of the mouse hook:
        // the app looked healthy while never reporting a single gesture.
        qinput = try {
            QInput(
                QInput.Listener { event -> handleEvent(event) },
                EXECUTOR,
                QInput.Config().rawMask(mask),
            ).also { it.setRawMask(mask) }
                .also { Log.info("Input", "mouse hook installed, mask=$mask") }
        } catch (t: Throwable) {
            Log.error("Input", "mouse hook FAILED to install", t)
            null
        }
    }

    private fun stopMouseHook() {
        val current = qinput ?: return
        qinput = null
        runCatching { current.close() }
        // The native hook needs a moment to unhook. Re-installing immediately
        // after closing used to fail and leave capture dead until restart, so
        // give the OS time to release it before the next start.
        runCatching { Thread.sleep(120) }
    }

    private fun startHotkey() {
        if (hotkeyId >= 0) return
        runCatching {
            GlobalHotKeyManager.initialize()
            hotkeyId = GlobalHotKeyManager.register(
                keyCode = KeyEvent.VK_D,
                modifiers = HotKeyModifier.CONTROL + HotKeyModifier.ALT,
            ) { _, _ -> onHotkey?.invoke() }
            GlobalHotKeyManager.commitRegistrations()
        }.onFailure { hotkeyId = -1L }
    }

    private fun stopHotkey() {
        if (hotkeyId < 0) return
        val id = hotkeyId
        hotkeyId = -1L
        runCatching { GlobalHotKeyManager.unregister(id) }
        runCatching { GlobalHotKeyManager.commitRegistrations() }
    }

    private fun handleEvent(event: QInputEvent) {
        // Log before the filter: an event that is silently dropped here looks
        // identical to a hook that never fired at all.
        Log.debug(
            "Input",
            "event kind=${event.kind()} state=${event.state()} button=${event.button()} " +
                "injected=${event.isInjected()} self=${event.isSelfInjected()} " +
                "x=${event.x().toInt()} y=${event.y().toInt()}",
        )
        val point = Point(event.x().toInt(), event.y().toInt())

        // Any physical press dismisses a popup, even if capture is off.
        if (event.isInjected() || event.isSelfInjected()) return

        if (event.kind() == QInputEvent.Kind.MOUSE_MOVE) {
            gesture.onMoved(point)
            return
        }
        if (event.kind() != QInputEvent.Kind.MOUSE_BUTTON) return
        if (event.button() != QInputEvent.MouseButton.LEFT) return

        when (event.state()) {
            QInputEvent.State.PRESSED -> {
                onPress?.invoke(point)
                gesture.onPressed(point)
                gesture.registerClick(point, event.timestampMicros() / 1000)
            }
            QInputEvent.State.RELEASED -> {
                // A capture is worth attempting only when something can have
                // been selected: a drag, or a double/triple click.
                val wasDrag = gesture.onReleased(point)
                val multi = gesture.wasMultiClick()
                Log.debug(
                    "Input",
                    "release at $point drag=$wasDrag multiClick=$multi captureEnabled=$captureEnabled",
                )
                if (captureEnabled && (wasDrag || multi)) {
                    onGesture?.invoke()
                }
            }
            else -> Unit
        }
    }

    /** Releases every hook; used when the app shuts down. */
    fun stop() {
        captureEnabled = false
        hotkeyEnabled = false
        stopMouseHook()
        stopHotkey()
    }
}
