package com.persistencelens.app

import com.persistencelens.app.FlagTracker.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlagTrackerTest {
    private val t = FlagTracker()

    @Test
    fun oneFlagNeverBlocks() {
        assertEquals(Action.FLAGGED, t.onResult(1, 0))
        assertTrue(t.recheckSoon)
        for (s in 1..20) assertEquals(Action.CLEAR, t.onResult(-1, s * 5_000L))
        assertEquals(0, t.ejectCount)
    }

    @Test
    fun twoFlagsInARowBlock() {
        t.onResult(1, 0)
        assertEquals(Action.EJECT, t.onResult(1, 5_000))
    }

    @Test
    fun sceneCutsNeedThreeFlagsWithinAMinute() {
        t.onResult(1, 0)
        assertEquals(Action.CLEAR, t.onResult(-1, 5_000))
        assertTrue(t.recheckSoon)
        assertEquals(Action.FLAGGED, t.onResult(1, 10_000))
        t.onResult(-1, 15_000)
        assertEquals(Action.EJECT, t.onResult(1, 20_000))
    }

    @Test
    fun oldFlagsDoNotCount() {
        t.onResult(1, 0)
        t.onResult(-1, 5_000)
        t.onResult(1, 50_000)
        t.onResult(-1, 55_000)
        assertEquals(Action.FLAGGED, t.onResult(1, 61_000))
        assertEquals(Action.CLEAR, t.onResult(-1, 122_000))
        assertFalse(t.recheckSoon)
    }

    @Test
    fun flagsTooCloseTogetherDoNotConfirm() {
        t.onResult(1, 0)
        assertEquals(Action.FLAGGED, t.onResult(1, 2_000))
        assertEquals(Action.EJECT, t.onResult(1, 7_000))
    }

    @Test
    fun secondConfirmedBlockOrTwoCriticalFlagsLock() {
        t.onResult(1, 0)
        assertEquals(Action.EJECT, t.onResult(1, 5_000))
        t.onResult(1, 100_000)
        assertEquals(Action.LOCK, t.onResult(1, 105_000))

        val c = FlagTracker()
        c.onResult(2, 0)
        assertEquals(Action.LOCK, c.onResult(2, 5_000))
    }

    @Test
    fun oldBlocksExpire() {
        t.onResult(1, 0)
        t.onResult(1, 5_000)
        t.onResult(1, 700_000)
        assertEquals(Action.EJECT, t.onResult(1, 705_000))
    }
}
