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
        val scan = PageScan(appName, serviceLabel, serviceDescription, dangerLabels, isAdminDialog)
        return texts.any(scan::add)
    }

    /** The same check one text at a time, so reading a page can stop as soon as the answer is known. */
    class PageScan(
        private val appName: String,
        private val serviceLabel: String,
        private val serviceDescription: String,
        private val dangerLabels: List<String>,
        private val isAdminDialog: Boolean
    ) {
        private var namesApp = false
        private var hasDanger = isAdminDialog

        /** True once the texts so far belong to a guarded page. */
        fun add(text: String): Boolean {
            fun shows(s: String) = s.isNotBlank() && text.contains(s, ignoreCase = true)
            if (isOwnServicePage(listOf(text), serviceLabel, shows(serviceDescription))) return true
            namesApp = namesApp || shows(appName)
            hasDanger = hasDanger || dangerLabels.any(::shows)
            return namesApp && hasDanger
        }
    }

    /** The list with the Autostart switches on Xiaomi phones. [className] is the page's own name in the phone maker's app. */
    fun isAutostartPage(className: String): Boolean = className.contains("AutoStart", ignoreCase = true)

    /**
     * Pages about one app that can weaken it, on any phone and in any language: naming this app there is enough.
     * Xiaomi's pages for app info, which also has an Autostart switch, and for the app's permissions.
     */
    fun isAppPage(className: String): Boolean =
        APP_PAGES.any { className.contains(it, ignoreCase = true) }

    private val APP_PAGES = listOf("DeviceAdminAdd", "ApplicationsDetailsActivity", "PermissionsEditorActivity")

    /** [texts] are those of a tapped row or the title of a page: naming the service there means its page opens. */
    fun leadsToOwnService(texts: List<String>, serviceLabel: String): Boolean =
        serviceLabel.isNotBlank() && texts.any { it.contains(serviceLabel, ignoreCase = true) }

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
