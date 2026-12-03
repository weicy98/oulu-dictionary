package com.oulu.core

import com.oulu.core.selection.LookupThrottle
import com.oulu.core.selection.SelectionGestureTracker
import com.oulu.core.selection.isSingleWord
import com.oulu.core.selection.normalizeSelection
import java.awt.Point
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SelectionTest {

    @Test
    fun `click without drag is not a selection`() {
        val t = SelectionGestureTracker()
        t.onPressed(Point(100, 100))
        t.onMoved(Point(102, 101))
        assertFalse(t.onReleased())
    }

    @Test
    fun `drag beyond threshold counts as selection`() {
        val t = SelectionGestureTracker(minDistancePx = 5.0)
        t.onPressed(Point(100, 100))
        t.onMoved(Point(120, 100))
        assertTrue(t.onReleased())
    }

    @Test
    fun `release point can complete the gesture`() {
        val t = SelectionGestureTracker(minDistancePx = 5.0)
        t.onPressed(Point(0, 0))
        assertTrue(t.onReleased(Point(50, 0)))
    }

    @Test
    fun `state resets between gestures`() {
        val t = SelectionGestureTracker(minDistancePx = 5.0)
        t.onPressed(Point(0, 0))
        t.onMoved(Point(50, 0))
        assertTrue(t.onReleased())
        assertFalse(t.onReleased())
        assertFalse(t.isTracking)
    }

    @Test
    fun `multi line selection collapses to one line`() {
        assertEquals("hello world", normalizeSelection("  hello \n world  "))
    }

    @Test
    fun `non breaking space becomes normal space then collapses`() {
        assertEquals("a b", normalizeSelection("a\u00A0b"))
    }

    @Test
    fun `empty and whitespace selections are rejected`() {
        assertNull(normalizeSelection(""))
        assertNull(normalizeSelection("   \n\t  "))
    }

    @Test
    fun `punctuation only selection is rejected`() {
        assertNull(normalizeSelection("--- ... ?!"))
    }

    @Test
    fun `overlong selection is rejected`() {
        assertNull(normalizeSelection("x".repeat(500)))
    }

    @Test
    fun `word detection distinguishes phrases`() {
        assertTrue(isSingleWord("hello"))
        assertFalse(isSingleWord("hello world"))
    }

    @Test
    fun `throttle suppresses rapid repeats`() {
        val throttle = LookupThrottle(minIntervalMs = 250)
        assertTrue(throttle.tryAcquire(now = 1_000))
        assertFalse(throttle.tryAcquire(now = 1_100))
        assertTrue(throttle.tryAcquire(now = 1_300))
    }
}
