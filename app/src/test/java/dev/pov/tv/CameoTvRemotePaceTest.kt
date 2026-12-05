package dev.pov.tv

import org.junit.Assert.*
import org.junit.Test

class CameoTvRemotePaceTest {
    @Test fun `held arrows ramp from careful repeats to a faster cadence`() {
        val pace = CameoTvRemotePace()
        assertFalse(pace.down(20, 0, 0, 0))
        assertFalse(pace.down(20, 1, 0, 500))
        assertTrue(pace.down(20, 2, 0, 600))
        assertFalse(pace.down(20, 3, 0, 700))
        assertTrue(pace.down(20, 4, 0, 800))
        assertFalse(pace.down(20, 5, 0, 900))
        assertFalse(pace.down(20, 6, 0, 1010))
        assertFalse(pace.down(20, 7, 0, 1600))
        assertTrue(pace.down(20, 8, 0, 1664))
        assertFalse(pace.down(20, 9, 0, 1665))
        assertTrue(pace.repeating)
        assertTrue(pace.release(20))
        assertFalse(pace.repeating)
        assertFalse(pace.release(20))
    }

    @Test fun `new taps and direction changes respond immediately and cannot inherit a queued step`() {
        val pace = CameoTvRemotePace()
        assertFalse(pace.down(20, 0, 0, 0))
        assertFalse(pace.down(20, 1, 0, 500))
        assertFalse(pace.down(19, 0, 510, 510))
        assertFalse(pace.release(20))
        assertTrue(pace.down(19, 1, 510, 610))
        assertTrue(pace.release(19))
        assertFalse(pace.down(19, 0, 620, 620))
        assertFalse(pace.repeating)
        pace.reset()
        assertFalse(pace.release(19))
    }
}
