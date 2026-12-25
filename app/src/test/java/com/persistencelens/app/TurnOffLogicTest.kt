package com.persistencelens.app

import com.persistencelens.app.TurnOffLogic.Phase
import com.persistencelens.app.TurnOffLogic.Request
import com.persistencelens.app.TurnOffLogic.WAIT_MS
import com.persistencelens.app.TurnOffLogic.WINDOW_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnOffLogicTest {
    private val hour = 3_600_000L
    private val promise = "I want to protect my time, my mind and my family, so I will not give in to this moment."

    @Test
    fun phasesFollowTheWaitAndTheWindow() {
        assertEquals(Phase.IDLE, TurnOffLogic.phase(null))
        assertEquals(Phase.WAITING, TurnOffLogic.phase(Request(WAIT_MS - 1, 0, 1)))
        assertEquals(Phase.READY, TurnOffLogic.phase(Request(WAIT_MS, 0, 1)))
        assertEquals(Phase.READY, TurnOffLogic.phase(Request(WAIT_MS + WINDOW_MS - 1, 0, 1)))
        assertEquals(Phase.EXPIRED, TurnOffLogic.phase(Request(WAIT_MS + WINDOW_MS, 0, 1)))
    }

    @Test
    fun timeInTheSameBootIsCountedFromTheCheckpoint() {
        val r = TurnOffLogic.advance(Request(2 * hour, 10 * hour, 5), 13 * hour, 5)
        assertEquals(Request(5 * hour, 13 * hour, 5), r)
    }

    @Test
    fun rebootKeepsProgressAndCountsOnlyTimeSinceBoot() {
        val r = TurnOffLogic.advance(Request(20 * hour, 100 * hour, 5), hour, 6)
        assertEquals(21 * hour, r.countedMs)
        assertEquals(Phase.WAITING, TurnOffLogic.phase(r))
    }

    @Test
    fun rebootIsNoticedEvenWhenUptimeIsAlreadyLonger() {
        val r = TurnOffLogic.advance(Request(hour, hour, 5), 3 * hour, 6)
        assertEquals(4 * hour, r.countedMs)
    }

    @Test
    fun repeatedChecksDoNotCountTimeTwice() {
        var r = Request(0, 0, 1)
        for (t in 1..100) r = TurnOffLogic.advance(r, t * 60_000L, 1)
        assertEquals(100 * 60_000L, r.countedMs)
    }

    @Test
    fun remainingTimeMatchesThePhase() {
        assertEquals(hour, TurnOffLogic.remainingMs(Request(23 * hour, 0, 1)))
        assertEquals(hour / 2, TurnOffLogic.remainingMs(Request(24 * hour + hour / 2, 0, 1)))
        assertEquals(0L, TurnOffLogic.remainingMs(Request(30 * hour, 0, 1)))
    }

    @Test
    fun promiseMustMatchApartFromSpacing() {
        assertTrue(TurnOffLogic.matches(promise, "  " + promise.replace(", ", ",\n") + " "))
        assertFalse(TurnOffLogic.matches(promise, promise.dropLast(1)))
        assertFalse(TurnOffLogic.matches(promise, promise.lowercase()))
        assertFalse(TurnOffLogic.matches("", ""))
    }

    @Test
    fun shortPromisesAreRefused() {
        assertTrue(TurnOffLogic.isPromiseLongEnough(promise))
        assertFalse(TurnOffLogic.isPromiseLongEnough("quit" + " ".repeat(100)))
    }

    @Test
    fun typingAndSuggestionsAreAllowedButPastingIsNot() {
        assertFalse(TurnOffLogic.looksPasted("I wan", "I want"))
        assertFalse(TurnOffLogic.looksPasted("I want to pro", "I want to protect "))
        assertFalse(TurnOffLogic.looksPasted("I want to", "I want"))
        assertFalse(TurnOffLogic.looksPasted("aa", "aaa"))
        assertTrue(TurnOffLogic.looksPasted("", promise))
        assertTrue(TurnOffLogic.looksPasted("I want ", "I want to protect my time"))
        assertTrue(TurnOffLogic.looksPasted("x", promise))
    }

    @Test
    fun leavingStrictModeTakesTwelveHours() {
        val wait = TurnOffLogic.STRICT_WAIT_MS
        fun phase(counted: Long) = TurnOffLogic.phase(TurnOffLogic.Request(counted, 0, 1), wait)
        assertEquals(12L * 3_600_000L, wait)
        assertEquals(TurnOffLogic.Phase.WAITING, phase(wait - 1))
        assertEquals(TurnOffLogic.Phase.READY, phase(wait))
        assertEquals(TurnOffLogic.Phase.EXPIRED, phase(wait + TurnOffLogic.WINDOW_MS))
        assertEquals(1L, TurnOffLogic.remainingMs(TurnOffLogic.Request(wait - 1, 0, 1), wait))
        assertEquals("the 24-hour wait is unchanged", TurnOffLogic.Phase.WAITING, TurnOffLogic.phase(TurnOffLogic.Request(wait, 0, 1)))
    }
}
