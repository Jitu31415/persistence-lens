package com.persistencelens.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Covers the one case the accessibility service can't: being switched off itself. While protection
 * should be on, it opens the app if Android allows it and otherwise keeps asking by notification.
 */
object MonitorWatch {
    private const val CHANNEL_ID = "monitoring_off"
    private const val NOTIFICATION_ID = 103
    private const val REPEAT_MS = 15L * 60L * 1000L
    private const val FIRST_CHECK_MS = 60_000L

    /** True when protection was started and not properly turned off, but nothing is watching the screen. */
    fun isMonitoringLost(context: Context): Boolean =
        TurnOffGuard.isArmed(context) && !WindowStateTrackerService.isConnected

    /** The service is running again. */
    fun onMonitoring(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** Asks for the accessibility permission now, and again every 15 minutes until it is back. */
    fun ask(context: Context) {
        if (!isMonitoringLost(context)) return
        notify(context)
        schedule(context, REPEAT_MS)
    }

    fun checkSoon(context: Context) {
        if (TurnOffGuard.isArmed(context)) schedule(context, FIRST_CHECK_MS)
    }

    private fun schedule(context: Context, delayMs: Long) {
        context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, DeviceClock.elapsedMs() + delayMs, alarm(context)
        )
    }

    /** Called as the service goes down. */
    fun onServiceLost(context: Context) {
        if (!isMonitoringLost(context)) return
        GuardEvents.add(EventKind.SYSTEM, "Monitoring stopped", "Accessibility was switched off. Turn it on again to continue.")
        ask(context)
        try {
            context.startActivity(openApp(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w("MonitorWatch", "Couldn't open the app: ${e.message}")
        }
    }

    private fun openApp(context: Context) =
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2, Intent(context, MonitorReceiver::class.java),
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
                    .setContentText("Accessibility is off. Tap to turn it on again.")
                    .setSmallIcon(R.drawable.ic_stat_lens)
                    .setContentIntent(open)
                    .setOngoing(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}

/** Runs every 15 minutes while monitoring is lost, and after a restart or an app update. */
class MonitorReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updater.onUpdated(context)
        // After a restart Android needs a moment to reconnect the service, so only plan the first check.
        val justStarted = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (justStarted) MonitorWatch.checkSoon(context) else MonitorWatch.ask(context)
    }
}
