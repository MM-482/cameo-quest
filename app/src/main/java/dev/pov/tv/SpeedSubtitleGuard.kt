package dev.pov.tv

/**
 * Notices when the picture is starved at a raised speed. VLC draws styled (ASS) subtitles on one CPU
 * thread before each picture; on a TV a dense sign track can cost more than a frame's time, and at
 * 1.5x-2x VLC then drops nearly every picture while audio and the clock run on: the picture freezes.
 */
internal class SpeedSubtitleGuard(
    private val starvedShare: Double = 0.45,
    private val samplesToAct: Int = 2,
) {
    private var lastFrames: Long? = null
    private var lastAt = 0L
    private var starved = 0
    private var healthy = 0

    val healthySamples: Int get() = healthy

    fun reset() {
        lastFrames = null
        starved = 0
        healthy = 0
    }

    /** Feeds one reading of the displayed-picture counter; true once the picture has been starved long enough to act. */
    fun sample(now: Long, frames: Long, expectedPicturesPerSecond: Float): Boolean {
        val previous = lastFrames
        val previousAt = lastAt
        lastFrames = frames
        lastAt = now
        // A restarted output resets VLC's counter; that reading says nothing about speed.
        if (previous == null || now <= previousAt || frames < previous || expectedPicturesPerSecond <= 0f) {
            starved = 0
            healthy = 0
            return false
        }
        val shown = (frames - previous) * 1000.0 / (now - previousAt)
        if (shown < expectedPicturesPerSecond * starvedShare) {
            starved++
            healthy = 0
        } else {
            starved = 0
            healthy++
        }
        return starved >= samplesToAct
    }
}
