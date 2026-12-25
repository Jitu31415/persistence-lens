package com.persistencelens.app

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log

class GuardAdminReceiver : DeviceAdminReceiver() {

    companion object {
        /**
         * Opt-in. When true AND this app is Device Owner, pins Private DNS to the allowed host and
         * blocks the user from changing it. Left false by default: if the host does not actually serve
         * DNS-over-TLS the pin is rejected (no restriction is applied), but once applied the setting
         * cannot be changed from the UI.
         */
        const val ENFORCE_PRIVATE_DNS = false

        /** Blocking (network lookup); call off the main thread. */
        fun enforcePrivateDns(context: Context) {
            if (!ENFORCE_PRIVATE_DNS) return
            val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                Diag.log("DPM", "not Device Owner; DNS pin skipped")
                return
            }
            val admin = ComponentName(context, GuardAdminReceiver::class.java)
            try {
                val host = DnsChecker.allowedHosts.first()
                val rc = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host)
                Diag.log("DPM", "setGlobalPrivateDnsModeSpecifiedHost($host) -> $rc")
                if (rc == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                    Diag.log("DPM", "DISALLOW_CONFIG_PRIVATE_DNS applied")
                }
            } catch (e: Exception) {
                Diag.log("DPM", "DNS pin failed: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i("AdminMatrix", "Device Owner privileges successfully anchored.")
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return if (TurnOffGuard.isArmed(context)) {
            "Protection is still on. Finish the 24-hour wait and retype your promise in the app first."
        } else {
            "Protection is off. After this you can uninstall the app."
        }
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Log.w("AdminMatrix", "Device Owner privileges revoked via ADB.")
    }
}