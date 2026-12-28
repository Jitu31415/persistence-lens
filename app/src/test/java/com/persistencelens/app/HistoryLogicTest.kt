package com.persistencelens.app

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryLogicTest {
    private val zone = ZoneOffset.UTC
    private val day = 86_400_000L

    private fun system(time: Long, title: String) = GuardEvent(time, EventKind.SYSTEM, title)
    private fun start(time: Long) = system(time, HistoryLogic.STARTED)
    private fun compact(vararg e: GuardEvent) = HistoryLogic.compact(e.toList(), zone)

    @Test
    fun restartsOfADayBecomeOneEntry() {
        val r = compact(start(1), start(2), start(3), start(4), start(day + 1), start(day + 2))
        assertEquals(listOf(HistoryLogic.STARTED, "3", "2"), r.map { it.title })
        assertEquals(listOf(1L, 4L, day + 2), r.map { it.time })
    }

    @Test
    fun compactingAgainChangesNothing() {
        val once = compact(start(1), start(2), GuardEvent(3, EventKind.EJECTED, "x"), start(4), start(day))
        assertEquals(once, HistoryLogic.compact(once, zone))
        assertEquals("3", HistoryLogic.compact(once + start(day + 5) + start(day + 6), zone).last().title)
    }

    @Test
    fun aStartAfterAStopStaysVisible() {
        val r = compact(
            start(1), system(2, HistoryLogic.MONITORING_STOPPED), start(3), start(4),
            system(5, HistoryLogic.TURNED_OFF), start(6)
        )
        assertEquals(
            listOf(
                HistoryLogic.STARTED, HistoryLogic.MONITORING_STOPPED, HistoryLogic.RUNNING_AGAIN, "1",
                HistoryLogic.TURNED_OFF, HistoryLogic.STARTED
            ), r.map { it.title }
        )
    }

    @Test
    fun nothingElseIsLostOrReordered() {
        val blocks = (0L until 50L).map { GuardEvent(it * 10, EventKind.EJECTED, "Block $it") }
        val mixed = blocks.flatMap { listOf(it, start(it.time + 1)) }
        assertEquals(blocks, HistoryLogic.compact(mixed, zone).filter { it.kind == EventKind.EJECTED })
    }

    @Test
    fun daysAreNewestFirstAndRepeatsAreMerged() {
        val e = listOf(
            GuardEvent(1, EventKind.EJECTED, "A"), GuardEvent(day + 1, EventKind.WARNING, "W"), GuardEvent(day + 2, EventKind.WARNING, "W"),
            GuardEvent(day + 3, EventKind.TEXT_BLOCKED, "T"), GuardEvent(day + 4, EventKind.WARNING, "W"), GuardEvent(day + 5, EventKind.RESTART, "7")
        )
        val all = HistoryLogic.days(e, onlyBlocks = false, zone)
        assertEquals(listOf("W" to 1, "T" to 1, "W" to 2), all[0].rows.map { it.event.title to it.times })
        assertEquals(listOf(1, 1), all.map { it.blocks })
        assertEquals("7", all[0].restarts?.title)
        val blocks = HistoryLogic.days(e, onlyBlocks = true, zone)
        assertEquals(listOf("T", "A"), blocks.flatMap { d -> d.rows.map { it.event.title } })
        assertEquals(null, blocks[0].restarts)
    }
}
