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

    @Test
    fun strictModeNeedsTwoFlagsWithinAMinute() {
        assertEquals(Action.FLAGGED, t.onResult(1, 0, StrictRules.FLAGS_IN_WINDOW))
        assertEquals(Action.CLEAR, t.onResult(-1, 5_000, StrictRules.FLAGS_IN_WINDOW))
        assertEquals(Action.EJECT, t.onResult(1, 10_000, StrictRules.FLAGS_IN_WINDOW))
    }

    @Test
    fun strictModeFlagsEachSignOnItsOwn() {
        fun flagged(score: Float = 0f, picture: Float = 0f, revealing: Float = 0f, sexy: Float = 0f, hentai: Float = 0f, small: Float = 0f) =
            StrictRules.isFlagged(score, picture, revealing, sexy, hentai, small)
        assertFalse(flagged(score = 0.05f, picture = 0.15f, revealing = 0.2f, sexy = 0.1f, hentai = 0.3f, small = 0.55f))
        assertTrue(flagged(score = 0.10f))
        assertTrue(flagged(picture = 0.30f))
        assertTrue(flagged(revealing = 0.45f))
        assertTrue(flagged(sexy = 0.30f))
        assertTrue(flagged(hentai = 0.50f))
        assertTrue(flagged(small = 0.60f))
    }
}
