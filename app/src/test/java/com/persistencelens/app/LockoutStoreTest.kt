package com.persistencelens.app

import com.persistencelens.app.LockoutStore.Lock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockoutStoreTest {
    private val lock = Lock(durationMs = 600_000L, startedElapsedMs = 1_000_000L, bootCount = 3)

    @Test
    fun countsDownWithTimeSinceBoot() {
        assertEquals(600_000L, lock.remainingMs(1_000_000L, 3))
        assertEquals(200_000L, lock.remainingMs(1_400_000L, 3))
        assertEquals(0L, lock.remainingMs(9_000_000L, 3))
    }

    @Test
    fun restartingThePhoneDoesNotShortenTheLock() {
        assertEquals(570_000L, lock.remainingMs(30_000L, 4))
        assertEquals(0L, lock.remainingMs(600_000L, 4))
    }

    @Test
    fun survivesStorageAndIgnoresDamagedValues() {
        assertEquals(lock, Lock.decode(lock.encode()))
        assertNull(Lock.decode(null))
        assertNull(Lock.decode("12:x:1"))
    }
}
