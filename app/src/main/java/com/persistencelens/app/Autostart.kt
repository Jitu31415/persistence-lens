package com.persistencelens.app

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings

/**
 * Xiaomi, Redmi and POCO phones don't let an app start by itself unless its Autostart switch is on. Without it,
 * neither Android nor the alarm of [MonitorWatch] can bring the app back after the clear-all button.
 */
object Autostart {
    /** UNKNOWN: the phone has the switch but doesn't tell its position, so the user has to say it. */
    enum class State { NOT_NEEDED, ON, OFF, UNKNOWN }

    private const val ACTION_PAGE = "miui.intent.action.OP_AUTO_START"
    private const val ACTION_BATTERY = "miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY"
    private const val OP_AUTO_START = 10008
    private const val PREFS = "Autostart"
    private const val KEY_CONFIRMED = "confirmed"

    fun state(context: Context): State = state(hasSwitch(context), mode(context), isConfirmed(context))

    /** [mode] is what the phone says about the switch, or null when it says nothing. */
    fun state(hasSwitch: Boolean, mode: Int?, confirmed: Boolean): State = when {
        !hasSwitch -> State.NOT_NEEDED
        mode == AppOpsManager.MODE_ALLOWED -> State.ON
        mode != null -> State.OFF
        confirmed -> State.ON
        else -> State.UNKNOWN
    }

    fun isReady(state: State): Boolean = state == State.NOT_NEEDED || state == State.ON

    private fun hasSwitch(context: Context): Boolean = context.packageManager.resolveActivity(Intent(ACTION_PAGE), 0) != null

    /** Xiaomi keeps the switch as an app operation of its own, which has no public name. */
    private fun mode(context: Context): Int? = try {
        AppOpsManager::class.java
            .getMethod("checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
            .invoke(context.getSystemService(AppOpsManager::class.java), OP_AUTO_START, Process.myUid(), context.packageName) as? Int
    } catch (_: Exception) {
        null
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isConfirmed(context: Context): Boolean = prefs(context).getBoolean(KEY_CONFIRMED, false)

    fun confirm(context: Context) = prefs(context).edit().putBoolean(KEY_CONFIRMED, true).apply()

    fun pageIntents(): Array<Intent> = arrayOf(Intent(ACTION_PAGE), Intent(Settings.ACTION_SETTINGS))

    fun batteryIntents(context: Context): Array<Intent> = arrayOf(
        Intent(ACTION_BATTERY)
            .putExtra("package_name", context.packageName)
            .putExtra("package_label", context.getString(R.string.app_name)),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    )
}
