package com.persistencelens.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings

/**
 * Stored state of the turn-off process.
 *
 * armed    : protection has started at least once; the accessibility service guards its own settings
 *            until the wait and the promise are both completed.
 * released : both steps are done; the accessibility service has switched itself off and the user may
 *            deactivate device admin and uninstall.
 */
object TurnOffGuard {
    private const val PREFS = "TurnOff"
    private const val KEY_PROMISE = "promise"
    private const val KEY_ARMED = "armed"
    private const val KEY_RELEASED = "released"
    private const val KEY_DISABLE_PENDING = "disable_pending"
    private const val KEY_COUNTED = "counted_ms"
    private const val KEY_ELAPSED = "elapsed_ms"
    private const val KEY_BOOT = "boot_count"
    private const val KEY_NOTIFIED = "ready_notified"

    private const val CHANNEL_ID = "turn_off_requests"
    private const val NOTIFICATION_ID = 102

    data class Status(val phase: TurnOffLogic.Phase, val remainingMs: Long)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isArmed(context: Context): Boolean = prefs(context).getBoolean(KEY_ARMED, false)

    fun isReleased(context: Context): Boolean = prefs(context).getBoolean(KEY_RELEASED, false)

    fun promise(context: Context): String = prefs(context).getString(KEY_PROMISE, "").orEmpty()

    fun hasPromise(context: Context): Boolean = TurnOffLogic.isPromiseLongEnough(promise(context))

    /** The promise is fixed once protection has started, so it can't be swapped for a short one. */
    @Synchronized
    fun savePromise(context: Context, text: String): Boolean {
        if (isArmed(context) || !TurnOffLogic.isPromiseLongEnough(text)) return false
        prefs(context).edit().putString(KEY_PROMISE, TurnOffLogic.normalize(text)).apply()
        return true
    }

    /** Called when protection starts. */
    @Synchronized
    fun arm(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_ARMED, true)
            .putBoolean(KEY_RELEASED, false)
            .putBoolean(KEY_DISABLE_PENDING, false)
            .apply()
        OwnerLock.sync(context)
        MonitorWatch.beat(context)
    }

    /** The request brought up to date, without storing it. */
    private fun current(context: Context): TurnOffLogic.Request? {
        val p = prefs(context)
        if (!p.contains(KEY_COUNTED)) return null
        val stored = TurnOffLogic.Request(p.getLong(KEY_COUNTED, 0L), p.getLong(KEY_ELAPSED, 0L), p.getInt(KEY_BOOT, -1))
        return TurnOffLogic.advance(stored, DeviceClock.elapsedMs(), DeviceClock.bootCount(context))
    }

    private fun SharedPreferences.Editor.putRequest(r: TurnOffLogic.Request) =
        putLong(KEY_COUNTED, r.countedMs).putLong(KEY_ELAPSED, r.elapsedMs).putInt(KEY_BOOT, r.bootCount)

    private fun SharedPreferences.Editor.removeRequest() =
        remove(KEY_COUNTED).remove(KEY_ELAPSED).remove(KEY_BOOT).remove(KEY_NOTIFIED)

    @Synchronized
    fun status(context: Context): Status {
        val r = current(context)
        return Status(TurnOffLogic.phase(r), TurnOffLogic.remainingMs(r))
    }

    /** Starts the 24-hour wait. */
    @Synchronized
    fun request(context: Context) {
        val phase = TurnOffLogic.phase(current(context))
        if (!isArmed(context) || phase == TurnOffLogic.Phase.WAITING || phase == TurnOffLogic.Phase.READY) return
        prefs(context).edit()
            .removeRequest()
            .putRequest(TurnOffLogic.Request(0L, DeviceClock.elapsedMs(), DeviceClock.bootCount(context)))
            .commit()
        GuardEvents.add(EventKind.SYSTEM, "Turn-off requested", "The 24-hour wait has started.")
        schedule(context)
    }

    @Synchronized
    fun cancel(context: Context) {
        if (current(context) == null) return
        clearRequest(context)
        GuardEvents.add(EventKind.SYSTEM, "Turn-off cancelled", "Protection stays on.")
    }

    private fun clearRequest(context: Context) {
        prefs(context).edit().removeRequest().commit()
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context))
        cancelNotification(context, NOTIFICATION_ID)
    }

    /** Stores progress, announces the window and drops a missed one. Run every minute and by alarm. */
    @Synchronized
    fun tick(context: Context) {
        val r = current(context) ?: return
        prefs(context).edit().putRequest(r).commit()
        when (TurnOffLogic.phase(r)) {
            TurnOffLogic.Phase.READY -> if (!prefs(context).getBoolean(KEY_NOTIFIED, false)) {
                prefs(context).edit().putBoolean(KEY_NOTIFIED, true).apply()
                GuardEvents.add(EventKind.SYSTEM, "The 24-hour wait is over", "Retype your promise within 1 hour to turn protection off.")
                notify(context, NOTIFICATION_ID, "The 24-hour wait is over", "Open the app and retype your promise within 1 hour.")
            }
            TurnOffLogic.Phase.EXPIRED -> {
                clearRequest(context)
                GuardEvents.add(EventKind.SYSTEM, "Turn-off window missed", "Protection stays on. A new request starts a new 24-hour wait.")
            }
            else -> schedule(context)
        }
    }

    /** Step 2. Only succeeds inside the one-hour window with the exact promise. */
    @Synchronized
    fun complete(context: Context, typed: String): Boolean {
        if (TurnOffLogic.phase(current(context)) != TurnOffLogic.Phase.READY) return false
        if (!TurnOffLogic.matches(promise(context), typed)) return false
        clearRequest(context)
        prefs(context).edit()
            .putBoolean(KEY_ARMED, false)
            .putBoolean(KEY_RELEASED, true)
            .putBoolean(KEY_DISABLE_PENDING, isAccessibilityEnabled(context))
            .commit()
        OwnerLock.sync(context)
        WindowStateTrackerService.turnOff()
        GuardEvents.add(EventKind.SYSTEM, "Protection turned off", "Both steps were completed. Accessibility was switched off.")
        return true
    }

    /**
     * Returns true if the service must switch itself off now: the process died between completing the
     * steps and disabling the service. Otherwise the user turned the service on again themselves.
     */
    @Synchronized
    fun onAccessibilityConnected(context: Context): Boolean {
        val pending = prefs(context).getBoolean(KEY_DISABLE_PENDING, false)
        if (!pending && isReleased(context)) prefs(context).edit().putBoolean(KEY_RELEASED, false).apply()
        return pending
    }

    fun onAccessibilityDestroyed(context: Context) {
        if (prefs(context).getBoolean(KEY_DISABLE_PENDING, false)) {
            prefs(context).edit().putBoolean(KEY_DISABLE_PENDING, false).commit()
        }
    }

    /** In Android's list of services that are switched on, whether or not it runs at the moment. */
    fun isAccessibilityEnabled(context: Context): Boolean {
        val own = ComponentName(context, com.example.phase1.WindowStateTrackerService::class.java)
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == own }
    }

    /** Also false when only Android's main switch is off, which is how Xiaomi leaves it after killing the app. */
    fun isAccessibilityOn(context: Context): Boolean =
        Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 && isAccessibilityEnabled(context)

    fun adminComponent(context: Context) = ComponentName(context, com.example.phase1.GuardAdminReceiver::class.java)

    fun isAdminActive(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.isAdminActive(adminComponent(context)) == true

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, TurnOffAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Inexact, so it needs no permission; wakes a sleeping phone soon after the window opens. */
    private fun schedule(context: Context) {
        val s = status(context)
        if (s.phase != TurnOffLogic.Phase.WAITING) return
        context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, DeviceClock.elapsedMs() + s.remainingMs + 1_000L, alarmIntent(context)
        )
    }

    fun cancelNotification(context: Context, id: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    fun notify(context: Context, id: Int, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Turn-off requests", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        try {
            manager.notify(
                id,
                Notification.Builder(context, CHANNEL_ID)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_lens)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}

class TurnOffAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        GuardEvents.init(context)
        TurnOffGuard.tick(context)
        StrictMode.tick(context)
    }
}
