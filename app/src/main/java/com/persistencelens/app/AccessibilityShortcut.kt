package com.persistencelens.app

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/**
 * Android can tie an accessibility service to the volume keys, a floating button or a quick settings tile.
 * That shortcut switches the service off without opening any page, so it would skip the 24-hour wait.
 */
object AccessibilityShortcut {
    private val KEYS = listOf(
        "accessibility_shortcut_target_service", "accessibility_button_targets",
        "accessibility_gesture_targets", "accessibility_qs_targets"
    )

    fun isAssigned(context: Context): Boolean {
        val own = ComponentName(context, com.example.phase1.WindowStateTrackerService::class.java)
        return KEYS.any { key ->
            val value = try {
                Settings.Secure.getString(context.contentResolver, key)
            } catch (_: SecurityException) { // not every Android version lets apps read all of these
                null
            }
            names(value, own.packageName, own.className)
        }
    }

    /** [value] is a list of services separated by colons, each written as package/class or package/.Class. */
    fun names(value: String?, pkg: String, cls: String): Boolean = value.orEmpty().split(':').any { entry ->
        val name = entry.substringAfter('/', "")
        entry.substringBefore('/') == pkg && (if (name.startsWith('.')) pkg + name else name) == cls
    }
}
