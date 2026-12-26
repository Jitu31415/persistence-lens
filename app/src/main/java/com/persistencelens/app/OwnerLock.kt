package com.persistencelens.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.UserManager

/**
 * The extra lock for phones where this app is Device Owner: Android itself then refuses to force stop the app,
 * to clear its data and to start in safe mode. It holds from the first start of protection until the turn-off
 * steps are completed. A factory reset stays possible, as the way out of a phone that no longer starts.
 */
object OwnerLock {
    fun isOwner(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(context.packageName) == true

    /** Makes the lock match the stored state. Safe to call at any time; does nothing without Device Owner. */
    fun sync(context: Context) {
        if (isOwner(context)) set(context, TurnOffGuard.isArmed(context))
    }

    /** Must come before Device Owner is given up, because afterwards nobody can undo it. */
    fun lift(context: Context) {
        if (isOwner(context)) set(context, false)
    }

    fun isOn(context: Context): Boolean =
        isOwner(context) && context.getSystemService(UserManager::class.java)?.hasUserRestriction(UserManager.DISALLOW_SAFE_BOOT) == true

    private fun set(context: Context, on: Boolean) {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
        val admin = TurnOffGuard.adminComponent(context)
        step("user control") { dpm.setUserControlDisabledPackages(admin, if (on) listOf(context.packageName) else emptyList()) }
        step("safe mode") {
            if (on) dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
            else dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
        }
    }

    /** One phone refusing one of them must not cost the other. */
    private fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Diag.log("DPM", "$name lock failed: ${e::class.simpleName}: ${e.message}")
        }
    }
}
