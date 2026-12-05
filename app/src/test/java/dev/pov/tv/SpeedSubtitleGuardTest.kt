package dev.pov.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedSubtitleGuardTest {
    @Test fun aPictureThatKeepsUpIsLeftAlone() {
        val guard = SpeedSubtitleGuard()
        var frames = 0L
        for (second in 0..5) {
            assertFalse(guard.sample(second * 1_000L, frames, 42f))
            frames += 40
        }
        assertEquals(5, guard.healthySamples)
    }

    @Test fun twoStarvedSecondsInARowAct() {
        val guard = SpeedSubtitleGuard()
        assertFalse(guard.sample(0, 100, 42f))
        assertFalse(guard.sample(1_000, 108, 42f))
        assertTrue(guard.sample(2_000, 116, 42f))
    }

    @Test fun oneSlowSecondIsForgiven() {
        val guard = SpeedSubtitleGuard()
        guard.sample(0, 100, 42f)
        assertFalse(guard.sample(1_000, 108, 42f))
        assertFalse(guard.sample(2_000, 150, 42f))
        assertFalse(guard.sample(3_000, 158, 42f))
    }

    @Test fun aRestartedCounterIsNotStarvation() {
        val guard = SpeedSubtitleGuard()
        guard.sample(0, 500, 42f)
        assertFalse(guard.sample(1_000, 3, 42f))
        assertFalse(guard.sample(2_000, 10, 42f))
    }

    @Test fun resetForgetsEarlierSlowSeconds() {
        val guard = SpeedSubtitleGuard()
        guard.sample(0, 100, 42f)
        guard.sample(1_000, 104, 42f)
        guard.reset()
        assertFalse(guard.sample(2_000, 108, 42f))
        assertFalse(guard.sample(3_000, 112, 42f))
        assertTrue(guard.sample(4_000, 116, 42f))
    }
}
