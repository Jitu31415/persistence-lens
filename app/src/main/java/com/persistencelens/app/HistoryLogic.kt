package com.persistencelens.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One line of the History tab: an event, or several equal ones in a row. */
data class HistoryRow(val event: GuardEvent, val times: Int)

data class HistoryDay(val date: LocalDate, val blocks: Int, val rows: List<HistoryRow>, val restarts: GuardEvent?)

/** Keeps the history readable. Has no Android code, so it can be tested on its own. */
object HistoryLogic {
    const val STARTED = "Protection started"
    const val RUNNING_AGAIN = "Protection is running again"
    const val STOPPED = "Protection stopped"
    const val MONITORING_STOPPED = "Monitoring stopped"
    const val TURNED_OFF = "Protection turned off"

    /**
     * Phones often close the app in the background and it comes back within seconds. Every return is a start, and
     * hundreds of them would push the blocks out of the history. So only a start after protection was off keeps its
     * own entry. The others become one [EventKind.RESTART] entry a day, with their number as its title.
     */
    fun compact(events: List<GuardEvent>, zone: ZoneId): List<GuardEvent> {
        val out = mutableListOf<GuardEvent>()
        var before: String? = null
        for (e in events) {
            val restart = when {
                e.kind == EventKind.RESTART -> true
                e.kind != EventKind.SYSTEM || e.title != STARTED -> false
                else -> before == STARTED || before == RUNNING_AGAIN
            }
            if (restart) {
                val i = out.indexOfLast { it.kind == EventKind.RESTART && day(it, zone) == day(e, zone) }
                val earlier = if (i >= 0) count(out.removeAt(i)) else 0
                out += GuardEvent(e.time, EventKind.RESTART, (earlier + count(e)).toString())
                before = STARTED
                continue
            }
            val back = e.kind == EventKind.SYSTEM && e.title == STARTED && (before == STOPPED || before == MONITORING_STOPPED)
            val kept = if (back) e.copy(title = RUNNING_AGAIN) else e
            out += kept
            if (kept.title in setOf(STARTED, RUNNING_AGAIN, STOPPED, MONITORING_STOPPED, TURNED_OFF)) before = kept.title
        }
        return out
    }

    /** Newest first. Equal entries that follow each other on the same day are shown once. */
    fun days(events: List<GuardEvent>, onlyBlocks: Boolean, zone: ZoneId): List<HistoryDay> =
        events.asReversed().groupBy { day(it, zone) }.map { (date, all) ->
            val rows = mutableListOf<HistoryRow>()
            for (e in all) {
                if (e.kind == EventKind.RESTART || onlyBlocks && !isBlock(e)) continue
                val last = rows.lastOrNull()
                if (last != null && last.event.kind == e.kind && last.event.title == e.title) {
                    rows[rows.lastIndex] = last.copy(times = last.times + 1)
                } else {
                    rows += HistoryRow(e, 1)
                }
            }
            HistoryDay(date, all.count(::isBlock), rows, all.firstOrNull { it.kind == EventKind.RESTART && !onlyBlocks })
        }.filter { it.rows.isNotEmpty() || it.restarts != null }

    fun isBlock(e: GuardEvent) = e.kind == EventKind.EJECTED || e.kind == EventKind.LOCKDOWN || e.kind == EventKind.TEXT_BLOCKED

    /** How many restarts an entry stands for. */
    fun count(e: GuardEvent): Int = if (e.kind == EventKind.RESTART) e.title.toIntOrNull() ?: 1 else 1

    private fun day(e: GuardEvent, zone: ZoneId): LocalDate = Instant.ofEpochMilli(e.time).atZone(zone).toLocalDate()
}
