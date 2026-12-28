package com.persistencelens.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log

/** Pure rule for what to do each time the alarm of [MonitorWatch] goes off. */
object MonitorLogic {
    enum class Next { NOTHING, BEAT, WAIT, ASK }

    /**
     * Android normally reconnects a service that is still in its list ([switchedOn]), so that gets one short
     * wait ([secondLook] is false) before the user is asked.
     */
    fun next(armed: Boolean, connected: Boolean, switchedOn: Boolean, secondLook: Boolean): Next = when {
        !armed -> Next.NOTHING
        connected -> Next.BEAT
        switchedOn && !secondLook -> Next.WAIT
        else -> Next.ASK
    }
}

/**
 * Covers the one case the accessibility service can't: being switched off itself. While protection
 * should be on, it opens the app if Android allows it and otherwise keeps asking by notification.
 *
 * A cleaner, such as the clear-all button on Xiaomi phones, kills the process without any callback. So there
 * is always an alarm a few seconds ahead, which the running service keeps pushing back. Alarms outlive the
 * process: once nothing pushes it back, it goes off and starts the app again. That also makes Android reconnect
 * the service at once. By itself, Android waits longer after every kill, more than two minutes after the second,
 * and all that time the app could be removed.
 */
object MonitorWatch {
    const val EXTRA_SECOND_LOOK = "second_look"
    private const val PREFS = "MonitorWatch"
    private const val KEY_REPORTED = "loss_reported"
    private const val CHANNEL_ID = "monitoring_off"
    private const val NOTIFICATION_ID = 103
    private const val REPEAT_MS = 15L * 60L * 1000L
    private const val FIRST_CHECK_MS = 60_000L
    private const val RECONNECT_MS = 8_000L

    /** Below ten seconds Android doesn't delay an inexact alarm. */
    private const val BEAT_MS = 7_000L
    private const val BEAT_SCREEN_OFF_MS = 3L * 60L * 1000L
    private const val SCREEN_OFF_GAP_MS = 60_000L

    @Volatile
    private var screenOffBeatAt = 0L

    /** True when protection was started and not properly turned off, but nothing is watching the screen. */
    fun isMonitoringLost(context: Context): Boolean =
        TurnOffGuard.isArmed(context) && !WindowStateTrackerService.isConnected

    /** The service is running again. */
    fun onMonitoring(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        prefs(context).edit().putBoolean(KEY_REPORTED, false).apply()
        beat(context)
    }

    /** Pushes the alarm back. Called every few seconds; it never wakes a sleeping phone, where there is nothing to see. */
    fun beat(context: Context) {
        if (!TurnOffGuard.isArmed(context)) return
        val now = DeviceClock.elapsedMs()
        val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        if (!screenOn && screenOffBeatAt != 0L && now - screenOffBeatAt < SCREEN_OFF_GAP_MS) return
        screenOffBeatAt = if (screenOn) 0L else now
        context.getSystemService(AlarmManager::class.java)?.set(
            AlarmManager.ELAPSED_REALTIME, now + (if (screenOn) BEAT_MS else BEAT_SCREEN_OFF_MS), alarm(context)
        )
    }

    /** The alarm went off, or the phone or the app was [justStarted], when reconnecting takes Android longer. */
    fun check(context: Context, secondLook: Boolean, justStarted: Boolean) {
        val next = MonitorLogic.next(
            TurnOffGuard.isArmed(context), WindowStateTrackerService.isConnected,
            TurnOffGuard.isAccessibilityEnabled(context), secondLook
        )
        when (next) {
            MonitorLogic.Next.NOTHING -> Unit
            MonitorLogic.Next.BEAT -> beat(context)
            MonitorLogic.Next.WAIT -> schedule(context, if (justStarted) FIRST_CHECK_MS else RECONNECT_MS)
            MonitorLogic.Next.ASK -> {
                val firstTime = report(context, "The app was closed by the phone or a cleaner app. Turn accessibility on again to continue.")
                ask(context)
                if (firstTime) openNow(context)
            }
        }
    }

    /** Asks for the accessibility permission now, and again every 15 minutes until it is back. */
    private fun ask(context: Context) {
        if (!isMonitoringLost(context)) return
        notify(context)
        schedule(context, REPEAT_MS)
    }

    private fun schedule(context: Context, delayMs: Long) {
        context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, DeviceClock.elapsedMs() + delayMs, alarm(context, secondLook = true)
        )
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** One history entry per loss, however often the user is asked. Returns false when it is already there. */
    private fun report(context: Context, detail: String): Boolean {
        if (prefs(context).getBoolean(KEY_REPORTED, false)) return false
        prefs(context).edit().putBoolean(KEY_REPORTED, true).commit()
        GuardEvents.add(EventKind.SYSTEM, HistoryLogic.MONITORING_STOPPED, detail)
        return true
    }

    /** Called as the service goes down. */
    fun onServiceLost(context: Context) {
        if (!isMonitoringLost(context)) return
        report(context, "Accessibility was switched off. Turn it on again to continue.")
        ask(context)
        openNow(context)
    }

    /** Android allows this from the background only in some cases, such as for a Device Owner. */
    private fun openNow(context: Context) {
        try {
            context.startActivity(openApp(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w("MonitorWatch", "Couldn't open the app: ${e.message}")
        }
    }

    private fun openApp(context: Context) =
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Always the same alarm, so setting it replaces the last one. */
    private fun alarm(context: Context, secondLook: Boolean = false): PendingIntent = PendingIntent.getBroadcast(
        context, 2, Intent(context, MonitorReceiver::class.java).putExtra(EXTRA_SECOND_LOOK, secondLook),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notify(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Monitoring is off", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 3, openApp(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        try {
            manager.notify(
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL_ID)
                    .setContentTitle("Persistence Lens can't monitor")
                    .setContentText(
                        if (TurnOffGuard.isAccessibilityOn(context)) "It was closed. Tap, then switch accessibility off and on again."
                        else "Accessibility is off. Tap to turn it on again."
                    )
                    .setSmallIcon(R.drawable.ic_stat_lens)
                    .setContentIntent(open)
                    .setOngoing(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}

/** Runs when the service has stopped pushing the alarm back, and after a restart or an app update. */
class MonitorReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updater.onUpdated(context)
        GuardEvents.init(context)
        OwnerLock.sync(context)
        val justStarted = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        MonitorWatch.check(context, intent.getBooleanExtra(MonitorWatch.EXTRA_SECOND_LOOK, false), justStarted)
    }
}
