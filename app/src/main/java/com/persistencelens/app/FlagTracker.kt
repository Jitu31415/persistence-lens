package com.persistencelens.app

/**
 * Turns the results for one app into actions. A single flag never blocks. It takes two flags in a row,
 * or three within a minute: a movie cuts between shots, so a recheck often lands on a harmless one.
 * (Any two flags within a minute would be faster, but gives about ten times more false blocks.)
 */
class FlagTracker {

    enum class Action { CLEAR, BORDERLINE, FLAGGED, EJECT, LOCK }

    companion object {
        const val RECHECK_MS = 5_000L
        const val MIN_GAP_MS = 3_000L
        const val WINDOW_MS = 60_000L
        const val FLAGS_IN_WINDOW = 3
        const val BORDERLINE_RECHECKS = 3
        const val EJECTS_TO_LOCK = 2
        const val EJECT_WINDOW_MS = 600_000L
        const val WATCH_MS = 600_000L
    }

    private val flags = ArrayDeque<Long>()
    private var lastWasFlag = false
    private var lastWasCritical = false
    private val ejects = ArrayDeque<Long>()

    /** Borderline rechecks done in a row. */
    var borderlineRechecks = 0
        private set

    /** Until then this app is scanned at once when the user comes back to it. */
    var watchUntil = 0L
        private set

    /** True when the next scan should come after [RECHECK_MS]. */
    var recheckSoon = false
        private set

    val ejectCount: Int get() = ejects.size

    /**
     * [level]: 2 critical, 1 flagged, 0 borderline, -1 clear. [now] is time since boot. [flagsNeeded] is how
     * many flags within a minute block when they aren't in a row.
     */
    fun onResult(level: Int, now: Long, flagsNeeded: Int = FLAGS_IN_WINDOW): Action {
        while (ejects.isNotEmpty() && now - ejects.first() > EJECT_WINDOW_MS) ejects.removeFirst()
        while (flags.isNotEmpty() && now - flags.first() > WINDOW_MS) flags.removeFirst()
        if (level >= 0) watchUntil = now + WATCH_MS

        if (level >= 1) {
            borderlineRechecks = 0
            recheckSoon = true
            if (flags.isNotEmpty() && now - flags.last() < MIN_GAP_MS) return Action.FLAGGED
            val inARow = lastWasFlag && flags.isNotEmpty()
            val critical = inARow && lastWasCritical && level == 2
            flags.addLast(now)
            lastWasFlag = true
            lastWasCritical = level == 2
            if (!inARow && flags.size < flagsNeeded) return Action.FLAGGED

            flags.clear()
            lastWasFlag = false
            recheckSoon = false
            ejects.addLast(now)
            if (critical || ejects.size >= EJECTS_TO_LOCK) {
                ejects.clear()
                return Action.LOCK
            }
            return Action.EJECT
        }

        // An open flag keeps the quick rechecks going until it expires, whatever this frame shows.
        lastWasFlag = false
        recheckSoon = flags.isNotEmpty()
        if (level == 0) {
            if (borderlineRechecks < BORDERLINE_RECHECKS) {
                borderlineRechecks++
                recheckSoon = true
            }
            return Action.BORDERLINE
        }
        borderlineRechecks = 0
        return Action.CLEAR
    }
}
