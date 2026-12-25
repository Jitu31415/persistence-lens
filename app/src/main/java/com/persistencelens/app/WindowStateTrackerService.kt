package com.persistencelens.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** A screenshot, or the reason Android gave for refusing one. */
class Capture(val bitmap: Bitmap?, val errorCode: Int = 0) {
    /** The window is protected (banking, private browsing). That is not a failure to monitor. */
    val isSecureWindow: Boolean get() = errorCode == SECURE_WINDOW

    private companion object {
        const val SECURE_WINDOW = 6 // AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW, API 34
    }
}

/** Text visible in the active window and the app it belongs to. */
/** [lines] are the separate texts on screen, [pageTitle] is the title of the web page if one is open. */
data class ScreenText(val pkg: String, val lines: List<String> = emptyList(), val pageTitle: String = "") {
    val text: String = lines.joinToString("\n")
}

/** Watches which app is open, takes the screenshots, and guards the app's own settings pages. */
open class WindowStateTrackerService : AccessibilityService() {

    companion object {
        private const val TAG = "WindowStateTracker"
        private const val SYSTEM_UI = "com.android.systemui"
        private const val SETTINGS = "com.android.settings"
        private const val LOOKUP_TTL_MS = 30_000L
        private const val MAX_NODES = 1500
        private const val MAX_LABEL = 40
        private val PRIVATE_LABELS = listOf("incognito", "private browsing", "private tab", "inprivate", "secret mode")

        private val BROWSER_HINTS = listOf(
            "chrome", "firefox", "mozilla", "browser", "brave", "opera", "duckduckgo", "emmx", "vivaldi", "yandex", "ucmobile"
        )

        @Volatile
        private var instance: WindowStateTrackerService? = null

        /** Last app seen in front; for diagnostics only. Decisions ask [foregroundPackage] instead. */
        @Volatile
        var lastForeground: String = ""
            private set

        val isConnected: Boolean get() = instance != null

        fun isBrowserPackage(pkg: String): Boolean = BROWSER_HINTS.any { pkg.contains(it, ignoreCase = true) }

        /** Starts scanning. Returns false when the accessibility service isn't running. */
        fun startProtection(): Boolean {
            val service = instance ?: return false
            service.startEngine()
            return true
        }

        /** Switches the accessibility service off in Settings. Used once the turn-off steps are completed. */
        fun turnOff() {
            instance?.disableSelf()
        }
    }

    /** Re-reads a system setting at most every 30 seconds. */
    private class Cached(private val load: () -> String?) {
        private var value = ""
        private var loadedAt = -1L

        @Synchronized
        fun get(): String {
            val now = DeviceClock.elapsedMs()
            if (loadedAt < 0L || now - loadedAt > LOOKUP_TTL_MS) {
                loadedAt = now
                value = try { load().orEmpty() } catch (_: Exception) { value }
            }
            return value
        }
    }

    private val defaultIme = Cached {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
    }
    private val defaultDialer = Cached { getSystemService(TelecomManager::class.java)?.defaultDialerPackage }
    private val defaultHome = Cached {
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
    }

    private var engine: ScanEngine? = null
    private var lastSnapAt = 0L
    private var lastTextScanAt = 0L

    private val scanExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val scanInFlight = AtomicBoolean(false)

    private val handler = Handler(Looper.getMainLooper())
    private val turnOffTick = object : Runnable {
        override fun run() {
            TurnOffGuard.tick(this@WindowStateTrackerService)
            Updater.tick(this@WindowStateTrackerService)
            MovieList.tick(this@WindowStateTrackerService)
            handler.postDelayed(this, 60_000L)
        }
    }

    // ---------------------------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (TurnOffGuard.onAccessibilityConnected(this)) {
            disableSelf()
            return
        }
        instance = this
        Diag.init(this)
        GuardEvents.init(this)
        MonitorWatch.onMonitoring(this)
        handler.post(turnOffTick)
        // Once started, protection comes back by itself after a restart or an app update.
        MovieList.load(this)
        if (TurnOffGuard.isArmed(this)) startEngine()
    }

    private fun startEngine() {
        if (engine != null && ScanEngine.isActive) return
        engine?.stop()
        engine = ScanEngine(this).also { it.start() }
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        engine?.stop()
        engine = null
        handler.removeCallbacks(turnOffTick)
        handler.removeCallbacks(settingsRecheck)
        TurnOffGuard.onAccessibilityDestroyed(this)
        MonitorWatch.onServiceLost(this)
        scanExecutor.shutdownNow()
    }

    override fun onInterrupt() {}

    // --------------------------------------------------------------------------------- what is open

    /** The app the user is looking at. Asked from the window list, so background apps are never mistaken for it. */
    fun foregroundPackage(): String {
        val all = windows
        val focused = all.firstOrNull { it.isFocused }
        val window = when {
            focused?.type == AccessibilityWindowInfo.TYPE_SYSTEM -> focused
            focused?.type == AccessibilityWindowInfo.TYPE_APPLICATION -> focused
            else -> all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
                .maxByOrNull { it.layer }
        }
        val pkg = (window?.root ?: rootInActiveWindow)?.packageName?.toString().orEmpty()
        lastForeground = pkg
        return pkg
    }

    private fun isIme(pkg: String): Boolean = pkg.contains("inputmethod", ignoreCase = true) ||
            pkg.contains("keyboard", ignoreCase = true) || (pkg.isNotEmpty() && pkg == defaultIme.get())

    /** Home screens. Xiaomi's is called com.miui.home, so the name alone isn't enough to recognise one. */
    private fun isHome(pkg: String): Boolean = pkg.contains("launcher", ignoreCase = true) ||
            pkg == "com.miui.home" || (pkg.isNotEmpty() && pkg == defaultHome.get())

    /** Phone and in-call apps. They are never blocked, so calls and emergency calls always work. */
    private fun isCall(pkg: String): Boolean = pkg == "com.android.phone" || pkg == "com.android.server.telecom" ||
            pkg.contains("dialer", ignoreCase = true) || pkg.contains("incallui", ignoreCase = true) ||
            pkg.contains("emergency", ignoreCase = true) || (pkg.isNotEmpty() && pkg == defaultDialer.get())

    fun isNeverScanned(pkg: String): Boolean =
        pkg.isEmpty() || pkg == packageName || pkg == SYSTEM_UI || isHome(pkg) || isCall(pkg) || isIme(pkg)

    @Suppress("DEPRECATION")
    fun collectVisibleText(): ScreenText {
        val root = rootInActiveWindow ?: return ScreenText("")
        val pkg = root.packageName?.toString().orEmpty()
        if (isNeverScanned(pkg)) return ScreenText(pkg)
        val lines = ArrayList<String>()
        var pageTitle = ""
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        val recycle = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && !node.isPassword) {
                node.text?.let { lines.add(it.toString()) }
                node.contentDescription?.let { lines.add(it.toString()) }
                if (pageTitle.isEmpty() && node.className == "android.webkit.WebView") pageTitle = (node.text ?: node.contentDescription)?.toString().orEmpty()
                for (i in 0 until node.childCount) node.getChild(i)?.let { queue.addLast(it) }
            }
            if (recycle) node.recycle()
        }
        if (recycle) queue.forEach { it.recycle() }
        return ScreenText(pkg, lines, pageTitle)
    }

    // -------------------------------------------------------------------------------------- actions

    fun goHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /** One screenshot of the main display. */
    suspend fun captureScreen(): Capture = withTimeoutOrNull(5_000L) {
        suspendCancellableCoroutine { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, Dispatchers.Default.asExecutor(), object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val bitmap = try {
                        screenshot.hardwareBuffer.use { buffer ->
                            // The models read pixels, which a hardware bitmap doesn't allow.
                            Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        }
                    } catch (e: Exception) {
                        Diag.log("CAP", "screenshot copy failed: ${e.message}")
                        null
                    }
                    if (cont.isActive) cont.resume(Capture(bitmap)) else bitmap?.recycle()
                }

                override fun onFailure(errorCode: Int) {
                    Diag.log("CAP", "takeScreenshot failed, code $errorCode")
                    if (cont.isActive) cont.resume(Capture(null, errorCode))
                }
            })
        }
    } ?: Capture(null, -1)

    // --------------------------------------------------------------------------------------- events

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (TurnOffGuard.isReleased(this) || pkg == packageName || pkg == SYSTEM_UI || isCall(pkg) || isIme(pkg)) return
        val active = ScanEngine.isActive

        // 1. Safe DNS is off: only Settings and the home screen stay usable.
        if (active && DnsWatchdog.violated && pkg != SETTINGS && !isHome(pkg) && isInFront(event, pkg)) {
            Log.w(TAG, "Private DNS violated; ejecting $pkg")
            Feedback.toast(this, "Safe DNS is off. Turn Private DNS back on in Settings → Network.")
            goHome()
            return
        }

        // 2. Locked apps.
        val lockLeftMs = LockoutStore.remainingMs(this, pkg)
        if (lockLeftMs > 0L && isInFront(event, pkg)) {
            Feedback.toast(this, "${GuardEvents.appLabel(this, pkg)} is locked for about ${lockLeftMs / 60_000L + 1L} more min.")
            goHome()
            return
        }

        // 3. Protection isn't running: bring the user back to this app. Deliberate, and includes the home screen.
        if (!active && !DnsChecker.isConfiguringDns) {
            val isSetupPackage = pkg.contains("permission", ignoreCase = true) || pkg.contains("documentsui", ignoreCase = true)
            val now = DeviceClock.elapsedMs()
            if (!isSetupPackage && now - lastSnapAt > 1_000L && isInFront(event, pkg)) {
                lastSnapAt = now
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
                return
            }
        }

        // 4. The app's own settings pages. Guarded from the first start until the turn-off steps are completed,
        //    even while protection is down; otherwise the 24-hour wait could be skipped.
        if (isSettingsPackage(pkg) && TurnOffGuard.isArmed(this) && !isShadeOpen(event)) {
            if (isGuardedPage(event)) {
                leaveGuardedPage()
                return
            }
            handler.removeCallbacks(settingsRecheck)
            handler.postDelayed(settingsRecheck, 700L)
        }

        if (!active || isHome(pkg) || getSystemService(PowerManager::class.java)?.isInteractive == false) return

        // 5. Private browsing.
        if (isBrowserPackage(pkg) && mentionsPrivateMode(event) && isInFront(event, pkg)) {
            GuardEvents.add(EventKind.EJECTED, "Private browsing blocked", "Sent ${GuardEvents.appLabel(this, pkg)} to the home screen.")
            Feedback.toast(this, "Private browsing isn't allowed while Persistence Lens is active.")
            goHome()
            return
        }

        // 6. Quick text check between scans.
        val now = DeviceClock.elapsedMs()
        if (now - lastTextScanAt >= 800L && scanInFlight.compareAndSet(false, true)) {
            lastTextScanAt = now
            try {
                scanExecutor.execute {
                    try {
                        engine?.inspectText(collectVisibleText())
                    } catch (e: Exception) {
                        Log.w(TAG, "UI text scan failed: ${e.message}")
                    } finally {
                        scanInFlight.set(false)
                    }
                }
            } catch (_: Exception) {
                scanInFlight.set(false)
            }
        }
    }

    /**
     * Notifications, background apps and floating windows also send content events, under the name of the
     * app they belong to. Those must not count as opening the app, or a notification would close the shade.
     */
    private fun isInFront(event: AccessibilityEvent, pkg: String): Boolean =
        event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || foregroundPackage() == pkg

    /** A content event while the notification shade is open can come from a notification, not from a page. */
    private fun isShadeOpen(event: AccessibilityEvent): Boolean =
        event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && foregroundPackage() == SYSTEM_UI

    /** Only labels such as "New Incognito tab" count. Longer texts, like Chrome's own tips, just mention it. */
    private fun mentionsPrivateMode(event: AccessibilityEvent): Boolean =
        (event.text + event.contentDescription).any { label ->
            label != null && label.length <= MAX_LABEL && PRIVATE_LABELS.any { label.contains(it, ignoreCase = true) }
        }

    /** This app's accessibility page, its app info (uninstall, force stop) and its device admin page. */
    private fun isGuardedPage(event: AccessibilityEvent): Boolean {
        val page = event.source?.window?.root ?: rootInActiveWindow
        val texts = pageTexts(page) + event.text.filterNotNull().map { it.toString() } +
                listOfNotNull(event.contentDescription?.toString())
        return isGuardedPage(texts, event.className?.contains("DeviceAdminAdd", ignoreCase = true) == true)
    }

    private fun isGuardedPage(texts: List<String>, isAdminDialog: Boolean): Boolean = SettingsPages.isGuarded(
        texts = texts,
        appName = getString(R.string.app_name),
        serviceLabel = getString(R.string.window_state_label),
        serviceDescription = getString(R.string.window_state_description),
        dangerLabels = dangerLabels,
        isAdminDialog = isAdminDialog
    )

    /**
     * All text on a page. Reads every node, because the search Android offers for this finds nothing on
     * the newer Settings pages.
     */
    private fun pageTexts(root: AccessibilityNodeInfo?): List<String> {
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        root?.let { queue.addLast(it) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val node = queue.removeFirst()
            node.text?.let { out.add(it.toString()) }
            node.contentDescription?.let { out.add(it.toString()) }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.addLast(it) }
        }
        return out
    }

    /** Buttons that only the dangerous pages have, in English and in the phone's own language. */
    private val dangerLabels: List<String> by lazy {
        val english = listOf("Force stop", "Uninstall", "Clear data", "Deactivate")
        val local = try {
            val res = packageManager.getResourcesForApplication(SETTINGS)
            listOf("force_stop", "uninstall_text", "clear_user_data_text", "remove_device_admin")
                .mapNotNull { name -> res.getIdentifier(name, "string", SETTINGS).takeIf { it != 0 }?.let(res::getString) }
        } catch (_: Exception) {
            emptyList()
        }
        (english + local).filter { it.isNotBlank() }.distinct()
    }

    /** Some pages fill in their content without telling, so look once more after the last event. */
    private val settingsRecheck = Runnable {
        val root = rootInActiveWindow ?: return@Runnable
        if (isSettingsPackage(root.packageName?.toString().orEmpty()) && TurnOffGuard.isArmed(this) &&
            !TurnOffGuard.isReleased(this) && isGuardedPage(pageTexts(root), false)
        ) leaveGuardedPage()
    }

    private fun isSettingsPackage(pkg: String): Boolean =
        pkg.contains("settings", ignoreCase = true) || pkg.contains("security", ignoreCase = true)

    private fun leaveGuardedPage() {
        Log.w(TAG, "Guarded settings page. Going home.")
        Feedback.toast(this, "That setting is protected until you finish the turn-off steps.")
        goHome()
    }
}
