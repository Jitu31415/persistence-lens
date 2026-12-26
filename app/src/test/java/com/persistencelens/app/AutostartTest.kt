package com.persistencelens.app

import com.persistencelens.app.Autostart.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutostartTest {
    @Test
    fun otherPhonesDontNeedIt() {
        assertEquals(State.NOT_NEEDED, Autostart.state(hasSwitch = false, mode = null, confirmed = false))
        assertEquals(State.NOT_NEEDED, Autostart.state(hasSwitch = false, mode = 1, confirmed = false))
    }

    @Test
    fun believesThePhoneOverTheUser() {
        assertEquals(State.ON, Autostart.state(hasSwitch = true, mode = 0, confirmed = false))
        assertEquals(State.OFF, Autostart.state(hasSwitch = true, mode = 1, confirmed = true))
    }

    @Test
    fun asksTheUserWhenThePhoneSaysNothing() {
        assertEquals(State.UNKNOWN, Autostart.state(hasSwitch = true, mode = null, confirmed = false))
        assertEquals(State.ON, Autostart.state(hasSwitch = true, mode = null, confirmed = true))
    }

    @Test
    fun onlyAKnownAnswerIsReady() {
        assertTrue(Autostart.isReady(State.ON))
        assertTrue(Autostart.isReady(State.NOT_NEEDED))
        assertFalse(Autostart.isReady(State.OFF))
        assertFalse(Autostart.isReady(State.UNKNOWN))
    }
}
