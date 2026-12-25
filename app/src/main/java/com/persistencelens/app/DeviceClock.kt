package com.persistencelens.app

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Time since boot plus the boot number. Unlike the date and time, the user can't change either. */
object DeviceClock {
    @Volatile
    private var cachedBootCount: Int? = null

    fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    fun bootCount(context: Context): Int = cachedBootCount
        ?: Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).also { cachedBootCount = it }
}
