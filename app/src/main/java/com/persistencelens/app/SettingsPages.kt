package com.persistencelens.app

/** Tells this app's own Settings pages apart from lists and other apps' pages. */
object SettingsPages {
    /**
     * True for the service's own accessibility page, this app's info page (uninstall, force stop) and the
     * page that deactivates its device admin. [texts] is all text on the page, [dangerLabels] the names of
     * the buttons that only those last two have. Lists that merely name the app stay usable.
     */
    fun isGuarded(
        texts: List<String>,
        appName: String,
        serviceLabel: String,
        serviceDescription: String,
        dangerLabels: List<String>,
        isAdminDialog: Boolean
    ): Boolean {
        fun shows(s: String) = s.isNotBlank() && texts.any { it.contains(s, ignoreCase = true) }
        if (isOwnServicePage(texts, serviceLabel, shows(serviceDescription))) return true
        return shows(appName) && (isAdminDialog || dangerLabels.any(::shows))
    }

    /**
     * [texts] are the on-screen texts that mention the service label. A list row shows the bare label;
     * the service's own page and its "Turn off?" dialog put it inside a longer text ("Use <label>",
     * "<label> shortcut"), whatever the phone's language. [descriptionShown] is true when the service
     * description is on screen, which only happens on its own page.
     */
    fun isOwnServicePage(texts: List<String>, label: String, descriptionShown: Boolean): Boolean {
        if (label.isBlank()) return false
        if (descriptionShown) return true
        return texts.any { text ->
            val t = text.trim()
            t.contains(label, ignoreCase = true) && t.length > label.trim().length
        }
    }
}
