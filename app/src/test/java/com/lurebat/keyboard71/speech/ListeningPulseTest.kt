package com.lurebat.keyboard71.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningPulseTest {

    @Test
    fun theRingsSwellWithTheVoice() {
        assertTrue(ListeningPulse.outer(1f, 0f) > ListeningPulse.outer(0f, 0f))
        assertTrue(ListeningPulse.inner(1f) > ListeningPulse.inner(0f))
        assertTrue(ListeningPulse.outer(0f, 0f) > ListeningPulse.inner(0f))
        assertEquals(ListeningPulse.OUTER_REST + ListeningPulse.BREATH, ListeningPulse.outer(0f, 1f), 1e-6f)
    }

    @Test
    fun theShownLevelFollowsWithoutJumping() {
        val next = ListeningPulse.follow(0f, 1f)
        assertTrue(next > 0f && next < 1f)
        assertEquals(0.5f, ListeningPulse.follow(0.5f, 0.5f), 0f)
    }

    @Test
    fun theBreathStaysInItsRange() {
        for (ms in 0L..3200L step 100) {
            val b = ListeningPulse.breath(ms)
            assertTrue(b in 0f..1f)
        }
    }

    @Test
    fun theLeftThirdSwitches() {
        assertTrue(ListeningPulse.switchSide(10f, 300f))
        assertFalse(ListeningPulse.switchSide(150f, 300f))
        assertFalse(ListeningPulse.switchSide(10f, 0f))
    }
}
