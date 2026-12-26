package com.persistencelens.app

import com.persistencelens.app.MonitorLogic.Next
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorLogicTest {
    private fun next(armed: Boolean = true, connected: Boolean = false, switchedOn: Boolean = false, secondLook: Boolean = false) =
        MonitorLogic.next(armed, connected, switchedOn, secondLook)

    @Test
    fun staysQuietWhenProtectionWasNeverStartedOrIsTurnedOff() {
        assertEquals(Next.NOTHING, next(armed = false))
        assertEquals(Next.NOTHING, next(armed = false, connected = true, switchedOn = true, secondLook = true))
    }

    @Test
    fun keepsTheAlarmGoingWhileMonitoring() {
        assertEquals(Next.BEAT, next(connected = true, switchedOn = true))
        assertEquals(Next.BEAT, next(connected = true, switchedOn = true, secondLook = true))
    }

    @Test
    fun givesAndroidOneChanceToReconnect() {
        assertEquals(Next.WAIT, next(switchedOn = true))
        assertEquals(Next.ASK, next(switchedOn = true, secondLook = true))
    }

    @Test
    fun asksAtOnceWhenAccessibilityIsOff() {
        assertEquals(Next.ASK, next())
        assertEquals(Next.ASK, next(secondLook = true))
    }
}
