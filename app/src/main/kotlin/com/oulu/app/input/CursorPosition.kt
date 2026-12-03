package com.oulu.app.input

import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32

/**
 * Cursor position without AWT.
 *
 * `java.awt.MouseInfo` pulls in the AWT native layer, which GraalVM
 * native-image does not support. `GetCursorPos` is a plain Win32 call, so it
 * costs one JNA hop and nothing at image build time.
 *
 * On other platforms the JVM build still uses AWT; the native image is a
 * Windows-only target for now.
 */
object CursorPosition {

    /** Point in physical screen pixels. */
    fun current(): java.awt.Point? = if (Platform.isWindows()) {
        win32Cursor()
    } else {
        // Non-Windows targets keep the AWT path; the native image is Windows only.
        runCatching { java.awt.MouseInfo.getPointerInfo()?.location }.getOrNull()
    }

    private fun win32Cursor(): java.awt.Point? = runCatching {
        // JNA's own POINT keeps the marshalling identical to other Win32 calls.
        val point = com.sun.jna.platform.win32.WinDef.POINT()
        if (User32.INSTANCE.GetCursorPos(point)) {
            java.awt.Point(point.x, point.y)
        } else {
            null
        }
    }.getOrNull()
}
