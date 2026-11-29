package com.fgogotran.storylibrary

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryFastPathGateTest {

    private val gate = StoryFastPathGate(missLimit = 3)

    @Test
    fun `three probe misses suppress the fast path`() {
        assertFalse(gate.isSuppressed)
        assertFalse(gate.onProbeMiss())
        assertFalse(gate.onProbeMiss())
        assertTrue(gate.onProbeMiss())
        assertTrue(gate.isSuppressed)
        // Further misses are already accounted for.
        assertFalse(gate.onProbeMiss())
        assertTrue(gate.isSuppressed)
    }

    @Test
    fun `a probe hit keeps the fast path active`() {
        gate.onProbeMiss()
        gate.onProbeMiss()
        gate.onProbeHit()
        gate.onProbeMiss()
        gate.onProbeMiss()
        assertFalse(gate.isSuppressed)
        assertTrue(gate.onProbeMiss())
    }

    @Test
    fun `a pack line restores the fast path`() {
        gate.onProbeMiss()
        gate.onProbeMiss()
        gate.onProbeMiss()
        assertTrue(gate.isSuppressed)
        gate.onPackHit()
        assertFalse(gate.isSuppressed)
        assertFalse(gate.onProbeMiss())
    }

    @Test
    fun `a scene change restores the fast path`() {
        gate.onProbeMiss()
        gate.onProbeMiss()
        gate.onProbeMiss()
        gate.onSceneChanged()
        assertFalse(gate.isSuppressed)
        assertFalse(gate.onProbeMiss())
        assertFalse(gate.onProbeMiss())
        assertTrue(gate.onProbeMiss())
    }
}
