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
}
