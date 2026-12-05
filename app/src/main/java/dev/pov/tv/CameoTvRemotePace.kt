package dev.pov.tv

/** Accept real remote repeats at an increasing cadence; never generate future focus moves. */
internal class CameoTvRemotePace {
    private var heldCode: Int? = null
    private var started = 0L
    private var acceptedAt = 0L
    var repeating = false
        private set

    fun down(code: Int, repeat: Int, downTime: Long, eventTime: Long): Boolean {
        if (heldCode != code || repeat == 0) {
            heldCode = code
            started = downTime.coerceAtMost(eventTime)
            acceptedAt = eventTime
            repeating = false
            return false
        }
        repeating = true
        val heldFor = (eventTime - started).coerceAtLeast(0)
        val interval = when { heldFor < 800L -> 170L; heldFor < 1600L -> 105L; else -> 65L }
        if (eventTime - acceptedAt < interval) return true
        acceptedAt = eventTime
        return false
    }

    /** Returns whether a held sequence needs its final viewport settled. */
    fun release(code: Int): Boolean {
        if (heldCode != code) return false
        val settle = repeating
        reset()
        return settle
    }

    fun reset() { heldCode = null; started = 0L; acceptedAt = 0L; repeating = false }
}
