package com.oulu.app.input

import java.awt.Robot
import java.awt.event.KeyEvent

/**
 * Synthesizes the platform copy chord so the focused application publishes its
 * selection to the clipboard.
 *
 * A single lazily-created [Robot] is reused: constructing one per capture adds
 * ~50ms of X11/Win32 setup and can race with the clipboard read.
 */
object KeyInjector {

    private val robot: Robot by lazy { Robot() }

    private val isMac = System.getProperty("os.name").lowercase().contains("mac")

    private val copyModifier: Int
        get() = if (isMac) KeyEvent.VK_META else KeyEvent.VK_CONTROL

    fun copy() = chord(KeyEvent.VK_C, copyModifier)

    fun paste() = chord(KeyEvent.VK_V, copyModifier)

    private fun chord(keyCode: Int, modifier: Int) {
        synchronized(robot) {
            robot.keyPress(modifier)
            robot.keyPress(keyCode)
            robot.keyRelease(keyCode)
            robot.keyRelease(modifier)
        }
        // Give the target app a moment to service the WM_KEYDOWN pair.
        robot.waitForIdle()
    }
}
