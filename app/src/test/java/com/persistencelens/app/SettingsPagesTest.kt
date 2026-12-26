package com.persistencelens.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPagesTest {
    private val label = "Persistence Lens Guard"

    @Test
    fun theListOfServicesIsNotTheOwnPage() {
        assertFalse(SettingsPages.isOwnServicePage(listOf(label), label, descriptionShown = false))
        assertFalse(SettingsPages.isOwnServicePage(emptyList(), label, descriptionShown = false))
    }

    @Test
    fun theOwnPageAndItsDialogAreRecognised() {
        assertTrue(SettingsPages.isOwnServicePage(listOf(label, "Use $label"), label, descriptionShown = false))
        assertTrue(SettingsPages.isOwnServicePage(listOf("Turn off $label?"), label, descriptionShown = false))
        assertTrue(SettingsPages.isOwnServicePage(listOf("$label বন্ধ করবেন?"), label, descriptionShown = false))
        assertTrue(SettingsPages.isOwnServicePage(listOf(label), label, descriptionShown = true))
    }

    private fun guarded(vararg texts: String, admin: Boolean = false) = SettingsPages.isGuarded(
        texts.toList(), "Persistence Lens", label, "It reads the screen.",
        listOf("Force stop", "Uninstall", "Deactivate", "আনইনস্টল করুন"), admin
    )

    @Test
    fun onlyThisAppsInfoPageIsGuarded() {
        assertTrue(guarded("App info", "Persistence Lens", "Force stop"))
        assertTrue(guarded("Persistence Lens", "আনইনস্টল করুন"))
        assertFalse(guarded("App info", "Chrome", "Force stop", "Uninstall"))
    }

    @Test
    fun adminPageIsGuardedButListsAreNot() {
        assertTrue(guarded("Persistence Lens", "Deactivate this device admin app"))
        assertTrue(guarded("Persistence Lens", admin = true))
        assertFalse(guarded("Device admin apps", "Persistence Lens", "Find Hub"))
        assertFalse(guarded("Accessibility", label, "TalkBack"))
        assertFalse(guarded("All apps", "Persistence Lens", "Chrome"))
    }

    @Test
    fun aTapOrTitleThatNamesTheServiceIsEnough() {
        assertTrue(SettingsPages.leadsToOwnService(listOf(label, "On"), label))
        assertTrue(SettingsPages.leadsToOwnService(listOf("$label shortcut"), label))
        assertFalse(SettingsPages.leadsToOwnService(listOf("Accessibility"), label))
        assertFalse(SettingsPages.leadsToOwnService(listOf("Persistence Lens", "Autostart"), label))
    }

    @Test
    fun findsTheServiceInAnAccessibilityShortcut() {
        val pkg = "com.example.phase1"; val cls = "$pkg.WindowStateTrackerService"
        assertTrue(AccessibilityShortcut.names("a.b/a.b.C:$pkg/$cls", pkg, cls))
        assertTrue(AccessibilityShortcut.names("$pkg/.WindowStateTrackerService", pkg, cls))
        assertFalse(AccessibilityShortcut.names("com.google.android.marvin.talkback/.TalkBackService", pkg, cls))
        assertFalse(AccessibilityShortcut.names(null, pkg, cls))
        assertFalse(AccessibilityShortcut.names("", pkg, cls))
    }

    @Test
    fun knowsXiaomisPages() {
        assertTrue(SettingsPages.isAutostartPage("com.miui.permcenter.autostart.AutoStartManagementActivity"))
        assertFalse(SettingsPages.isAutostartPage("com.miui.securityscan.MainActivity"))
        assertFalse(SettingsPages.isAutostartPage(""))
        assertTrue(SettingsPages.isAppPage("com.miui.appmanager.ApplicationsDetailsActivity"))
        assertTrue(SettingsPages.isAppPage("com.miui.permcenter.permissions.PermissionsEditorActivity"))
        assertTrue(SettingsPages.isAppPage("com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd"))
        assertFalse(SettingsPages.isAppPage("com.miui.appmanager.AppManagerMainActivity"))
        assertFalse(SettingsPages.isAppPage("com.miui.permcenter.autostart.AutoStartManagementActivity"))
        assertFalse(SettingsPages.isAppPage(""))
    }
}
