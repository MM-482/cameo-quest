package dev.pov.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDeliveryMonitorTest {
    /** Plays [play] seconds, waits [wait] seconds, and so on, one reading a second, until [seconds] have gone by. */
    private fun run(monitor: PlaybackDeliveryMonitor, seconds: Int, play: Int, wait: Int, bytesPerSecond: Long? = 1_000_000L,
        from: Int = 0, position: Long = 0L): Pair<Int, PlaybackDeliveryMonitor.Starved>? {
        var at = position
        for (second in from..from + seconds) {
            if (second > from && (second - from - 1) % (play + wait) < play) at += 1_000L
            val starved = monitor.sample(PlaybackDeliverySample(second * 1_000L, true, at, bytesPerSecond?.times(second)))
            if (starved != null) return second to starved
        }
        return null
    }

    @Test fun `a version that arrives at about half the speed it plays is noticed within three quarters of a minute`() {
        val found = run(PlaybackDeliveryMonitor(), seconds = 180, play = 4, wait = 3, bytesPerSecond = 4_660_000L)
        assertNotNull(found)
        val (second, starved) = found!!
        assertTrue("noticed after $second s", second <= 45)
        assertEquals(37_280, starved.deliveredKbit)
        assertTrue(starved.playedPerMille in 500..650)
        assertTrue(starved.pauses >= 3)
    }

    @Test fun `a version that arrives a little too slowly is noticed too`() {
        val found = run(PlaybackDeliveryMonitor(), seconds = 240, play = 17, wait = 2)
        assertNotNull(found)
        assertTrue(found!!.second.playedPerMille in 850..950)
        assertTrue("noticed after ${found.first} s", found.first <= 120)
    }

    @Test fun `steady playback is never called slow`() {
        assertNull(run(PlaybackDeliveryMonitor(), seconds = 900, play = 900, wait = 0))
    }

    @Test fun `one long pause is a hiccup`() {
        val monitor = PlaybackDeliveryMonitor()
        assertNull(run(monitor, seconds = 60, play = 60, wait = 0))
        // Twenty seconds without a picture, then steady again.
        var starved: PlaybackDeliveryMonitor.Starved? = null
        for (second in 61..80) starved = starved ?: monitor.sample(PlaybackDeliverySample(second * 1_000L, true, 60_000L, null))
        for (second in 81..300) starved = starved ?: monitor.sample(PlaybackDeliverySample(second * 1_000L, true, 60_000L + (second - 80) * 1_000L, null))
        assertNull(starved)
    }

    @Test fun `the wait at the start and after a seek is not counted`() {
        val monitor = PlaybackDeliveryMonitor()
        var starved: PlaybackDeliveryMonitor.Starved? = null
        var position = 0L
        var second = 0
        // Five skips forward, each followed by a few seconds of waiting and then steady playback.
        repeat(5) {
            position += 60_000L
            repeat(4) { starved = starved ?: monitor.sample(PlaybackDeliverySample(second++ * 1_000L, true, position, null)) }
            repeat(8) { position += 1_000L; starved = starved ?: monitor.sample(PlaybackDeliverySample(second++ * 1_000L, true, position, null)) }
        }
        assertNull(starved)
    }

    @Test fun `a video the viewer paused is not waiting for anything`() {
        val monitor = PlaybackDeliveryMonitor()
        var starved: PlaybackDeliveryMonitor.Starved? = null
        for (second in 0..600) {
            val playing = second % 7 < 4
            starved = starved ?: monitor.sample(PlaybackDeliverySample(second * 1_000L, playing, second / 7 * 4_000L, null))
        }
        assertNull(starved)
    }

    @Test fun `without a byte count the pauses are still noticed`() {
        val found = run(PlaybackDeliveryMonitor(), seconds = 180, play = 4, wait = 3, bytesPerSecond = null)
        assertNotNull(found)
        assertNull(found!!.second.deliveredKbit)
    }

    @Test fun `what played steadily for five minutes says how much the connection carries`() {
        val monitor = PlaybackDeliveryMonitor()
        assertNull(run(monitor, seconds = 200, play = 200, wait = 0, bytesPerSecond = 2_500_000L))
        assertNull(monitor.steadyKbit)
        assertNull(run(monitor, seconds = 200, play = 200, wait = 0, bytesPerSecond = 2_500_000L, from = 201, position = 201_000L))
        assertEquals(20_000, monitor.steadyKbit)
    }

    @Test fun `a byte counter that wraps round keeps counting and one that starts again adds nothing`() {
        val counter = WrappingByteCounter()
        assertEquals(0L, counter.add(Int.MAX_VALUE - 10))
        assertEquals(21L, counter.add(Int.MIN_VALUE + 10))
        assertEquals(1_021L, counter.add(Int.MIN_VALUE + 1_010))
        assertEquals(1_021L, counter.add(500))
        assertEquals(1_521L, counter.add(1_000))
        assertEquals(1_521L, counter.add(0))
    }
}
