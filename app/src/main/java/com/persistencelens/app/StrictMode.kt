package com.persistencelens.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The stricter version, for people who would rather have a harmless screen closed now and then than miss
 * something. It can be switched on at any time. Once protection has started, switching it off takes a 12-hour
 * wait, counted like the 24-hour one: by time the phone is on, not by the clock.
 */
object StrictMode {
    private const val PREFS = "Strict"
    private const val KEY_ON = "on"
    private const val KEY_COUNTED = "counted_ms"
    private const val KEY_ELAPSED = "elapsed_ms"
    private const val KEY_BOOT = "boot_count"
    private const val KEY_NOTIFIED = "ready_notified"
    private const val NOTIFICATION_ID = 103

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    @Synchronized
    fun switchOn(context: Context) {
        if (isOn(context)) return
        prefs(context).edit(commit = true) { clear().putBoolean(KEY_ON, true) }
        GuardEvents.add(EventKind.SYSTEM, "Strict mode on", "More is blocked, including revealing clothes.")
    }

    /** Works at once while protection isn't armed, otherwise only in the hour after the wait. */
    @Synchronized
    fun switchOff(context: Context): Boolean {
        if (!isOn(context)) return true
        if (TurnOffGuard.isArmed(context) && status(context).phase != TurnOffLogic.Phase.READY) return false
        clearRequest(context)
        prefs(context).edit(commit = true) { putBoolean(KEY_ON, false) }
        GuardEvents.add(EventKind.SYSTEM, "Strict mode off", "Protection continues in normal mode.")
        return true
    }

    private fun current(context: Context): TurnOffLogic.Request? {
        val p = prefs(context)
        if (!p.contains(KEY_COUNTED)) return null
        val stored = TurnOffLogic.Request(p.getLong(KEY_COUNTED, 0L), p.getLong(KEY_ELAPSED, 0L), p.getInt(KEY_BOOT, -1))
        return TurnOffLogic.advance(stored, DeviceClock.elapsedMs(), DeviceClock.bootCount(context))
    }

    private fun SharedPreferences.Editor.putRequest(r: TurnOffLogic.Request) {
        putLong(KEY_COUNTED, r.countedMs).putLong(KEY_ELAPSED, r.elapsedMs).putInt(KEY_BOOT, r.bootCount)
    }

    private fun clearRequest(context: Context) {
        prefs(context).edit(commit = true) { remove(KEY_COUNTED).remove(KEY_ELAPSED).remove(KEY_BOOT).remove(KEY_NOTIFIED) }
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context))
        TurnOffGuard.cancelNotification(context, NOTIFICATION_ID)
    }

    @Synchronized
    fun status(context: Context): TurnOffGuard.Status {
        val r = current(context)
        return TurnOffGuard.Status(
            TurnOffLogic.phase(r, TurnOffLogic.STRICT_WAIT_MS), TurnOffLogic.remainingMs(r, TurnOffLogic.STRICT_WAIT_MS)
        )
    }

    /** Starts the 12-hour wait. */
    @Synchronized
    fun request(context: Context) {
        val phase = status(context).phase
        if (!isOn(context) || phase == TurnOffLogic.Phase.WAITING || phase == TurnOffLogic.Phase.READY) return
        clearRequest(context)
        prefs(context).edit(commit = true) {
            putRequest(TurnOffLogic.Request(0L, DeviceClock.elapsedMs(), DeviceClock.bootCount(context)))
        }
        GuardEvents.add(EventKind.SYSTEM, "Leaving strict mode requested", "The 12-hour wait has started.")
        schedule(context)
    }

    @Synchronized
    fun cancel(context: Context) {
        if (current(context) == null) return
        clearRequest(context)
        GuardEvents.add(EventKind.SYSTEM, "Strict mode stays on", "The request to leave it was cancelled.")
    }

    /** Stores progress, announces the hour after the wait and drops a missed one. Run every minute and by alarm. */
    @Synchronized
    fun tick(context: Context) {
        val r = current(context) ?: return
        prefs(context).edit(commit = true) { putRequest(r) }
        when (status(context).phase) {
            TurnOffLogic.Phase.READY -> if (!prefs(context).getBoolean(KEY_NOTIFIED, false)) {
                prefs(context).edit { putBoolean(KEY_NOTIFIED, true) }
                GuardEvents.add(EventKind.SYSTEM, "The 12-hour wait is over", "You can leave strict mode within 1 hour.")
                TurnOffGuard.notify(context, NOTIFICATION_ID, "The 12-hour wait is over", "Open the app within 1 hour to leave strict mode.")
            }
            TurnOffLogic.Phase.EXPIRED -> {
                clearRequest(context)
                GuardEvents.add(EventKind.SYSTEM, "Strict mode stays on", "The hour to leave it has passed. A new request starts a new 12-hour wait.")
            }
            else -> schedule(context)
        }
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2, Intent(context, TurnOffAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedule(context: Context) {
        val s = status(context)
        if (s.phase != TurnOffLogic.Phase.WAITING) return
        context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, DeviceClock.elapsedMs() + s.remainingMs + 1_000L, alarmIntent(context)
        )
    }
}
