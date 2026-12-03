package com.oulu.core.selection

import java.awt.Point
import kotlin.math.abs

/**
 * Pure press/drag/release bookkeeping for "select text with the mouse".
 *
 * A gesture only counts once the pointer travelled [minDistancePx] while the
 * primary button was held, so a plain click never triggers a lookup. Mirrors
 * the behaviour of the reference QTranslate implementation.
 */
class SelectionGestureTracker(
    private val minDistancePx: Double = DEFAULT_MIN_DISTANCE_PX,
    /** Window in which two clicks at the same spot count as a double click. */
    private val multiClickWindowMs: Long = 500L,
    /** Two clicks within this distance are treated as the same spot. */
    private val multiClickSlopPx: Double = 4.0,
) {
    private var start: Point? = null
    private var dragged = false

    private var lastClickAt = 0L
    private var lastClickPoint: Point? = null
    private var clickCount = 0

    fun onPressed(point: Point) {
        start = point
        dragged = false
    }

    /**
     * Counts consecutive clicks at roughly the same place.
     *
     * A double click selects a word and a triple click a paragraph, and neither
     * produces any mouse motion. Without this, the most common way of selecting
     * a single word looks identical to an ordinary click.
     */
    fun registerClick(point: Point, now: Long = System.currentTimeMillis()) {
        val previous = lastClickPoint
        val sameSpot = previous != null && previous.distance(point) <= multiClickSlopPx
        val inTime = now - lastClickAt <= multiClickWindowMs
        clickCount = if (sameSpot && inTime) clickCount + 1 else 1
        lastClickAt = now
        lastClickPoint = point
    }

    /** True once the current click sequence has reached a double click. */
    fun wasMultiClick(): Boolean = clickCount >= 2

    fun onMoved(point: Point) {
        val origin = start ?: return
        if (origin.distance(point) >= minDistancePx) dragged = true
    }

    /** Ends the gesture. True when the press had turned into a drag. */
    fun onReleased(point: Point? = null): Boolean {
        if (point != null && start != null) onMoved(point)
        val wasDrag = start != null && dragged
        start = null
        dragged = false
        // A drag is not part of a click sequence.
        if (wasDrag) {
            clickCount = 0
            lastClickPoint = null
        }
        return wasDrag
    }

    val isTracking: Boolean get() = start != null

    companion object {
        const val DEFAULT_MIN_DISTANCE_PX = 5.0
    }
}

/**
 * Debounces lookups: while the user drags the mouse across text the raw
 * event stream would fire many times, so only the last release wins.
 */
class LookupThrottle(private val minIntervalMs: Long = 250L) {
    private var lastAt = 0L

    fun tryAcquire(now: Long = System.currentTimeMillis()): Boolean {
        if (now - lastAt < minIntervalMs) return false
        lastAt = now
        return true
    }

    fun reset() {
        lastAt = 0L
    }
}

/** Trims a raw selection into a single lookup term, or null when unusable. */
fun normalizeSelection(raw: String, maxLength: Int = 200): String? {
    val single = raw
        .replace('\u00A0', ' ')
        .trim()
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .trim()

    if (single.isEmpty()) return null
    if (single.length > maxLength) return null
    // Pure punctuation / whitespace carries no lookup value.
    if (single.none { it.isLetterOrDigit() }) return null
    return single
}

/** Heuristic: a single word (no spaces) is worth a dictionary lookup. */
fun isSingleWord(term: String): Boolean = term.none { it.isWhitespace() } && term.length <= 45

/** Bounding box width check used to reject accidental huge drags. */
fun isReasonableSelectionSpan(startX: Int, endX: Int, maxPx: Int = 4000): Boolean =
    abs(endX - startX) <= maxPx
