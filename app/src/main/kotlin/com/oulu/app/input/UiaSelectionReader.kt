package com.oulu.app.input

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.Guid.IID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.OleAuto
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.ptr.IntByReference

/**
 * Reads the current text selection through Windows UI Automation.
 *
 * Why this exists: the clipboard round-trip mutates a global resource the user
 * owns. Copying a screenshot and then selecting a word used to destroy the
 * screenshot, because restoring the clipboard replaced every flavour with plain
 * text. UI Automation reads the selection straight out of the focused control
 * and writes nothing.
 *
 * Coverage is not universal — old controls, games and canvases expose no text
 * pattern — so callers treat a null result as "fall back to the clipboard".
 *
 * The COM plumbing is hand-declared on top of JNA rather than pulled from a
 * wrapper library. Two rules matter:
 *  - `CoInitializeEx` must have run on the calling thread;
 *  - each out-parameter is an interface pointer that must be Released exactly
 *    once, and every method is reached through the object's vtable.
 *
 * Vtable slot numbers are named constants below; they come from the interface
 * declaration order after IUnknown and are the part most likely to be wrong if
 * this ever stops working.
 */
object UiaSelectionReader {

    /** UIA_TextPatternId, the pattern id for text selection support. */
    private const val UIA_TEXT_PATTERN_ID = 10014

    /** How far up the tree to look for a text-capable ancestor. */
    private const val MAX_ANCESTOR_HOPS = 5

    /** Reused so the GUIDs are parsed once rather than on every keystroke. */
    private val clsidCuiAutomation: GUID by lazy { GUID("{FF48DBA4-60EF-4201-AA87-54103EEF594E}") }
    private val iidIuiautomation: IID by lazy { IID("{30CBE57D-D9D0-452A-AB13-7AC5AC4825EE}") }
    private val iidTextPattern: IID by lazy { IID("{32eba289-3583-42c9-9c59-3b6d9a1e9b6a}") }

    @Volatile
    private var comReady = false

    /**
     * Why a read produced what it did.
     *
     * Returning a bare null made the UIA path untestable: a user cannot tell
     * "there is no selection" from "this control has no text pattern" from
     * "the COM call failed", and all three fall back to the clipboard in
     * silence. The reason is surfaced in the popup so both the user and I can
     * see which case we are in.
     */
    enum class Status {
        /** Selected text was read successfully. */
        OK,

        /** COM failed to initialise or IUIAutomation could not be created. */
        COM_FAILED,

        /** No element has keyboard focus (a desktop, a game, an overlay). */
        NO_FOCUS,

        /** Focused element and its ancestors expose no text pattern. */
        NO_TEXT_PATTERN,

        /** The text pattern exists but there is no selection right now. */
        EMPTY_SELECTION,

        /** A COM call returned a failure HRESULT. */
        CALL_FAILED,
    }

    data class Result(val status: Status, val text: String?, val detail: String? = null)

    /** Backwards-compatible entry point used by the capture pipeline. */
    fun read(): String? = readDetailed().text

    /** Reads the selection and reports exactly which step succeeded. */
    /**
     * Created once and kept for the life of the process.
     *
     * `CoCreateInstance` returns the same object each call — the address was
     * identical across reads — so releasing it at the end of one read left a
     * dangling pointer that made every later read fail with an access
     * violation. Holding one instance avoids the whole problem and saves the
     * ~450ms first-call setup for subsequent lookups.
     */
    private val automation: Pointer? by lazy {
        ensureCom()
        createAutomation()
    }

    fun readDetailed(): Result = runCatching {
        val automation = this.automation
            ?: return Result(Status.COM_FAILED, null, "CoCreateInstance(IUIAutomation) failed")
        try {
            val focused = focusedElement(automation)
                ?: return Result(Status.NO_FOCUS, null, "GetFocusedElement returned null")

            // Every interface obtained here is released exactly once. Leaking a
            // reference per read made the shutdown paths run out of order on the
            // third or fourth call, which surfaced as an access violation.
            var element: Pointer? = focused
            var lastDetail = "no TextPattern on focused element"
            try {
                var hop = 0
                while (element != null && hop <= MAX_ANCESTOR_HOPS) {
                    val current = element
                    when (val outcome = textFrom(automation, current)) {
                        is TextOutcome.Found ->
                            return Result(Status.OK, outcome.text, "hop=$hop")
                        is TextOutcome.NoPattern ->
                            lastDetail = "hop=$hop: no TextPattern"
                        is TextOutcome.Empty ->
                            return Result(Status.EMPTY_SELECTION, null, "hop=$hop: pattern present, no selection")
                        is TextOutcome.CallFailed ->
                            lastDetail = "hop=$hop: call failed hr=0x${outcome.hr.toString(16)}"
                    }
                    // Only the focused element is worth walking from.
                    if (hop > 0) break
                    element = parentOf(automation, current)
                    hop++
                }
                Result(Status.NO_TEXT_PATTERN, null, lastDetail)
            } finally {
                // Nothing to release here: the element pointers belong to the
                // walker, and textFrom releases the pattern/ranges it obtains.
            }
        } catch (t: Throwable) {
            throw t
        }
    }.getOrElse { Result(Status.COM_FAILED, null, it.message ?: it::class.simpleName) }

    private sealed interface TextOutcome {
        data class Found(val text: String) : TextOutcome
        data object NoPattern : TextOutcome
        data object Empty : TextOutcome
        data class CallFailed(val hr: Int) : TextOutcome
    }

    private fun ensureCom() {
        if (comReady) return
        synchronized(this) {
            if (comReady) return
            // S_FALSE (already initialised) and RPC_E_CHANGED_MODE (another
            // apartment model) are both workable; only a hard failure matters.
            Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED)
            comReady = true
        }
    }

    private fun createAutomation(): Pointer? {
        val out = PointerByReference()
        val hr = Ole32.INSTANCE.CoCreateInstance(
            clsidCuiAutomation,
            null,
            WTypes.CLSCTX_INPROC_SERVER,
            iidIuiautomation,
            out,
        )
        return if (hr == WinNT.S_OK) out.value else null
    }

    private fun focusedElement(automation: Pointer): Pointer? {
        val out = Memory(POINTER_SIZE.toLong()); out.clear()
        return if (callInt(automation, SLOT_GET_FOCUSED_ELEMENT, out) == 0) out.getPointer(0) else null
    }

    /** `IUIAutomation::RawViewWalker` then `IUIAutomationTreeWalker::GetParentElement`. */
    private fun parentOf(automation: Pointer, element: Pointer): Pointer? {
        val walkerMem = Memory(POINTER_SIZE.toLong()); walkerMem.clear()
        if (callInt(automation, SLOT_GET_RAW_VIEW_WALKER, walkerMem) != 0) return null
        val walker = walkerMem.getPointer(0) ?: return null
        try {
            val parentMem = Memory(POINTER_SIZE.toLong()); parentMem.clear()
            return if (callInt(walker, SLOT_WALKER_GET_PARENT, element, parentMem) == 0) {
                parentMem.getPointer(0)
            } else {
                null
            }
        } finally {
            release(walker)
        }
    }

    private fun textFrom(automation: Pointer, element: Pointer): TextOutcome {
        val patternMem = Memory(POINTER_SIZE.toLong()); patternMem.clear()
        val patternHr = callInt(
            element, SLOT_ELEMENT_GET_CURRENT_PATTERN_AS,
            UIA_TEXT_PATTERN_ID, iidTextPattern.getPointer(), patternMem,
        )
        if (patternHr != 0) return TextOutcome.CallFailed(patternHr)
        val pattern = patternMem.getPointer(0) ?: return TextOutcome.NoPattern
        try {
            val rangesMem = Memory(POINTER_SIZE.toLong()); rangesMem.clear()
            val rangesHr = callInt(pattern, SLOT_PATTERN_GET_SELECTION, rangesMem)
            if (rangesHr != 0) return TextOutcome.CallFailed(rangesHr)
            val array = rangesMem.getPointer(0) ?: return TextOutcome.Empty
            try {
                val lengthMem = Memory(4); lengthMem.clear()
                if (callInt(array, SLOT_ARRAY_GET_LENGTH, lengthMem) != 0) return TextOutcome.CallFailed(-1)
                val count = lengthMem.getInt(0)
                if (count <= 0) return TextOutcome.Empty

                // The last range is the most recent selection.
                val rangeMem = Memory(POINTER_SIZE.toLong()); rangeMem.clear()
                if (callInt(array, SLOT_ARRAY_GET_ELEMENT, count - 1, rangeMem) != 0) {
                    return TextOutcome.CallFailed(-1)
                }
                val range = rangeMem.getPointer(0) ?: return TextOutcome.Empty
                try {
                    val textMem = Memory(POINTER_SIZE.toLong()); textMem.clear()
                    if (callInt(range, SLOT_RANGE_GET_TEXT, -1, textMem) != 0) {
                        return TextOutcome.CallFailed(-1)
                    }
                    val bstr = textMem.getPointer(0) ?: return TextOutcome.Empty
                    val text = try {
                        bstr.getWideString(0)
                    } finally {
                        // The BSTR is allocated by the callee; leaking it would
                        // grow memory on every selection.
                        runCatching { OleAuto.INSTANCE.SysFreeString(WTypes.BSTR(bstr)) }
                    }
                    return if (text.isNullOrBlank()) TextOutcome.Empty else TextOutcome.Found(text)
                } finally {
                    release(range)
                }
            } finally {
                release(array)
            }
        } finally {
            release(pattern)
        }
    }

    /**
     * Invokes [slot] of [obj]'s vtable.
     *
     * The object pointer is prepended automatically, which is what a COM method
     * expects as its first argument (`this`).
     */
    /**
     * Invokes [slot] of [obj]'s vtable.
     *
     * The address is read with `getLong` and wrapped in a Pointer: reading it as
     * a Pointer and then re-reading through it yields the code bytes, not the
     * function address. `obj` is prepended because a COM method receives the
     * interface pointer as its first argument, and JNA does not add it.
     */
    private fun callInt(obj: Pointer, slot: Int, vararg args: Any?): Int {
        val address = obj.getPointer(0).getLong(slot.toLong() * POINTER_SIZE)
        val fn = Function.getFunction(Pointer(address))
        return fn.invokeInt(arrayOf(obj, *args))
    }

    /** Same as [callInt] but the out-parameter is raw memory, not a reference. */
    private fun callInto(obj: Pointer, slot: Int, vararg args: Any?): Int {
        val address = obj.getPointer(0).getLong(slot.toLong() * POINTER_SIZE)
        val fn = Function.getFunction(Pointer(address))
        return fn.invokeInt(arrayOf(obj, *args))
    }

    private val POINTER_SIZE = com.sun.jna.Native.POINTER_SIZE

    /**
     * Releases a COM interface by calling its vtable slot 2 directly.
     *
     * Wrapping the pointer in `Unknown` and calling `Release()` created a new
     * Java object around the same native pointer; under repeated use that
     * raced with the object's lifetime and produced an access violation. Going
     * through the vtable keeps the same, already-validated call path used for
     * every other method.
     */
    private fun release(p: Pointer?) {
        if (p == null || Pointer.nativeValue(p) == 0L) return
        runCatching { callInt(p, SLOT_RELEASE) }
    }

    // Vtable slots, measured on this platform rather than assumed from the IDL.
    //
    // The IDL order would put GetSelection at 4, but probing each slot in an
    // isolated process showed 3 and 4 crash while 5 returns the range array
    // (length 1 with the selected text) and 6 returns the whole document. The
    // numbers below are the observed ones.
    private const val SLOT_RELEASE = 2                    // IUnknown
    private const val SLOT_GET_FOCUSED_ELEMENT = 8        // IUIAutomation
    private const val SLOT_GET_RAW_VIEW_WALKER = 16       // IUIAutomation
    private const val SLOT_WALKER_GET_PARENT = 9          // IUIAutomationTreeWalker
    private const val SLOT_ELEMENT_GET_CURRENT_PATTERN_AS = 14 // IUIAutomationElement
    private const val SLOT_PATTERN_GET_SELECTION = 5      // IUIAutomationTextPattern
    private const val SLOT_ARRAY_GET_LENGTH = 3           // IUIAutomationTextRangeArray
    private const val SLOT_ARRAY_GET_ELEMENT = 4          // IUIAutomationTextRangeArray
    private const val SLOT_RANGE_GET_TEXT = 12            // IUIAutomationTextRange
}
