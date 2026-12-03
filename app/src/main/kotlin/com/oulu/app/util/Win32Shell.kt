package com.oulu.app.util

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions

/**
 * Minimal Win32 declarations for shell and clipboard access.
 *
 * JNA's bundled `User32`/`Kernel32` bindings omit `ShellExecute`, `OpenClipboard`
 * and the `Global*` memory calls, so they are declared here. Only what this app
 * needs is present; anything unused would just add native-image surface.
 */
internal interface Win32ShellLibrary : StdCallLibrary {

    /** `ShellExecuteW`: returns an HINSTANCE whose value > 32 signals success. */
    fun ShellExecuteW(
        hwnd: Pointer?,
        operation: WString?,
        file: WString?,
        parameters: WString?,
        directory: WString?,
        showCommand: Int,
    ): Pointer?

    fun OpenClipboard(owner: Pointer?): Boolean
    fun EmptyClipboard(): Boolean
    fun CloseClipboard(): Boolean

    /** Takes ownership of [handle]; returns null on failure. */
    fun SetClipboardData(format: Int, handle: Pointer?): Pointer?

    fun GlobalAlloc(flags: Int, bytes: Long): Pointer?
    fun GlobalLock(handle: Pointer?): Pointer?
    fun GlobalUnlock(handle: Pointer?): Boolean
    fun GlobalFree(handle: Pointer?): Pointer?

    companion object {
        const val GMEM_MOVEABLE = 0x0002
        const val CF_UNICODETEXT = 13
        const val SW_SHOWNORMAL = 1

        val INSTANCE: Win32ShellLibrary by lazy {
            Native.load("user32", Win32ShellLibrary::class.java, W32APIOptions.DEFAULT_OPTIONS)
        }
    }
}
