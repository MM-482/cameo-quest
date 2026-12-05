package dev.pov.tv

/**
 * One reading a second while a video is meant to be playing at normal speed.
 * [deliveredBytes] counts every byte received from the network so far, where the player reports it.
 */
internal data class PlaybackDeliverySample(
    val nowMillis: Long,
    val wantsPlayback: Boolean,
    val positionMillis: Long,
    val deliveredBytes: Long?,
)

/**
 * Tells a version that arrives slower than it plays from one that merely hiccuped.
 *
 * A starved version plays in bursts: the player waits for data, plays what it gathered, and waits again. So
 * the sign is several separate pauses in a short stretch during which less of the video went by than time
 * did. One long pause, a seek, or the wait at the start are something else and are not counted.
 */
internal class PlaybackDeliveryMonitor(
    private val windowMillis: Long = 90_000L,
    private val quickMillis: Long = 30_000L,
    private val settleMillis: Long = 10_000L,
    private val steadyMillis: Long = 300_000L,
) {
    /** [deliveredKbit] is how fast the version arrived while it kept pausing; [playedPerMille] how much of the time it played. */
    data class Starved(val deliveredKbit: Int?, val playedPerMille: Int, val pauses: Int)

    private class Reading(val now: Long, val position: Long, val bytes: Long?, val paused: Boolean)

    private val readings = ArrayDeque<Reading>()
    private var settledAt = Long.MAX_VALUE
    private var last: PlaybackDeliverySample? = null
    private var steadyFrom: Reading? = null
    private var steady: Int? = null

    /** The weight in kbit/s of what has played without a pause for long enough to trust, once there is such a stretch. */
    val steadyKbit: Int? get() = steady

    fun reset() { readings.clear(); last = null; steadyFrom = null; settledAt = Long.MAX_VALUE }

    fun sample(current: PlaybackDeliverySample): Starved? {
        val previous = last
        val elapsed = if (previous == null) 0L else current.nowMillis - previous.nowMillis
        val moved = if (previous == null) 0L else current.positionMillis - previous.positionMillis
        // A seek, a pause by the viewer, or a clock that went backwards starts the count again.
        if (!current.wantsPlayback || previous == null || elapsed <= 0L || elapsed > 5_000L || moved < -500L ||
            moved > elapsed * 3 + 1_500L) {
            reset()
            if (current.wantsPlayback) { last = current; settledAt = current.nowMillis + settleMillis }
            return null
        }
        last = current
        // The wait while a video opens or lands after a seek is not the source running dry.
        if (current.nowMillis < settledAt) return null
        val reading = Reading(current.nowMillis, current.positionMillis, current.deliveredBytes, moved * 10 < elapsed * 3)
        readings.addLast(reading)
        while (readings.size > 2 && reading.now - readings[1].now >= windowMillis) readings.removeFirst()
        measureSteady(reading)
        val first = readings.first()
        val wall = reading.now - first.now
        if (wall < quickMillis) return null
        val played = (reading.position - first.position).coerceAtLeast(0L)
        val perMille = (played * 1000 / wall).toInt()
        var pauses = 0
        var inPause = false
        for (index in 1 until readings.size) {
            val paused = readings[index].paused
            if (paused && !inPause) pauses++
            inPause = paused
        }
        // Badly starved (a fifth of the time or more spent waiting) shows within half a minute; a version that
        // is only a little too heavy pauses less often and needs the whole stretch to tell.
        val starved = pauses >= 3 && (perMille <= 800 || (wall >= windowMillis - 1_500L && perMille <= 950))
        if (!starved) return null
        val bytes = if (first.bytes != null && reading.bytes != null && reading.bytes >= first.bytes) reading.bytes - first.bytes else null
        val result = Starved(bytes?.let { (it * 8 / wall).toInt() }, perMille, pauses)
        reset()
        return result
    }

    private fun measureSteady(reading: Reading) {
        val from = steadyFrom
        if (reading.paused || from == null) { steadyFrom = reading; return }
        val wall = reading.now - from.now
        if (wall < steadyMillis || from.bytes == null || reading.bytes == null || reading.bytes < from.bytes) return
        steady = ((reading.bytes - from.bytes) * 8 / wall).toInt()
    }
}

/**
 * Turns a 32-bit byte counter that wraps round (VLC's) into a running total.
 * A counter that starts again from zero, as it does when a video is reopened, adds nothing.
 */
internal class WrappingByteCounter {
    private var previous: Int? = null
    var total = 0L
        private set

    fun add(counter: Int): Long {
        val before = previous
        previous = counter
        if (before != null) {
            val step = counter - before
            if (step in 1..MAX_STEP) total += step
        }
        return total
    }

    fun reset() { previous = null; total = 0L }

    private companion object { const val MAX_STEP = 1 shl 30 }
}
