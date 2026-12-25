package com.persistencelens.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Apps that are locked for a while. Timed with [DeviceClock], so changing the phone's clock doesn't
 * end a lock. After a restart the full duration is counted again from boot.
 */
object LockoutStore {
    private const val PREFS = "Lockouts"

    data class Lock(val durationMs: Long, val startedElapsedMs: Long, val bootCount: Int) {
        fun remainingMs(nowElapsedMs: Long, bootNow: Int): Long {
            val sameBoot = bootNow == bootCount && nowElapsedMs >= startedElapsedMs
            val passed = if (sameBoot) nowElapsedMs - startedElapsedMs else nowElapsedMs
            return (durationMs - passed).coerceAtLeast(0L)
        }

        fun encode() = "$durationMs:$startedElapsedMs:$bootCount"

        companion object {
            fun decode(s: String?): Lock? {
                val p = s?.split(':')?.takeIf { it.size == 3 } ?: return null
                return Lock(p[0].toLongOrNull() ?: return null, p[1].toLongOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
            }
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lock(context: Context, pkg: String, durationMs: Long) =
        prefs(context).edit { putString(pkg, Lock(durationMs, DeviceClock.elapsedMs(), DeviceClock.bootCount(context)).encode()) }

    /** 0 when [pkg] isn't locked. */
    fun remainingMs(context: Context, pkg: String): Long =
        Lock.decode(prefs(context).getString(pkg, null))?.remainingMs(DeviceClock.elapsedMs(), DeviceClock.bootCount(context)) ?: 0L

    /** Locked packages with the time left, longest first. */
    fun active(context: Context): List<Pair<String, Long>> =
        prefs(context).all.keys.map { it to remainingMs(context, it) }.filter { it.second > 0L }.sortedByDescending { it.second }
}
