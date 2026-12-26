package com.persistencelens.app

import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the app's own Settings pages closed while protection is armed.
 *
 * Speed matters: the page must not be usable even for a moment. So the tap that leads there and the title of
 * the new page are enough to act on, and a cover that swallows every touch goes up before Android has closed
 * the page. Everything else is found by reading the page, on a thread of its own: while a page opens, Settings
 * sends more events than can be handled one by one, so they only ask for one more look.
 */
class SettingsGuard(private val service: WindowStateTrackerService) {
    @Volatile
    private var worker = newWorker()
    private val main = Handler(Looper.getMainLooper())
    private val lookQueued = AtomicBoolean(false)

    private val appName = service.getString(R.string.app_name)
    private val serviceLabel = service.getString(R.string.window_state_label)
    private val serviceDescription = service.getString(R.string.window_state_description)

    /** The window of the last page about one app, such as device admin. Its buttons have different names on every phone. */
    @Volatile
    private var appPageWindowId = -1

    /** The window of the last Autostart list. */
    @Volatile
    private var autostartWindowId = -1

    /** Keep looking until then, even when Android's list of windows doesn't show the page yet. */
    @Volatile
    private var lookUntil = 0L

    // Main thread only.
    private var cover: TextView? = null
    private var coveredAt = 0L

    /** Main thread. [event] comes from Settings or from one of Android's own dialogs. */
    fun onEvent(event: AccessibilityEvent) {
        val opened = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        lookUntil = DeviceClock.elapsedMs() + KEEP_LOOKING_MS
        val texts = (event.text + event.contentDescription).mapNotNull { it?.toString() }
        val page = if (opened) event.className?.toString().orEmpty() else ""
        if (SettingsPages.isAutostartPage(page)) {
            autostartWindowId = event.windowId
            if (isAutostartOn()) {
                block()
                return
            }
        }
        if (SettingsPages.isAppPage(page)) {
            // This page doesn't say whose it is until it has been read. No touch gets through before that.
            appPageWindowId = event.windowId
            shield()
        }
        // An event about a new page can carry every text on it, lists included. Only a single text is a title.
        val isTitle = opened && texts.size == 1
        if ((isTitle || event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) &&
            SettingsPages.leadsToOwnService(texts, serviceLabel)
        ) {
            block()
            return
        }
        if (lookQueued.compareAndSet(false, true)) worker.post(look)
    }

    /**
     * When the service has just started. A page that was opened while nobody was watching doesn't announce itself
     * any more, so whatever is open in Settings has to go. For the first seconds Android may list a window without
     * saying whose it is; then the home screen is the safe answer.
     */
    fun closeOpenPages(triesLeft: Int = 16) {
        worker.postDelayed({
            try {
                val apps = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                when {
                    !service.isSettingsGuarded() -> Unit
                    openPages().isNotEmpty() -> main.postAtFrontOfQueue { block() }
                    apps.any { it.root == null } -> service.goHome()
                    apps.isEmpty() && triesLeft > 0 -> closeOpenPages(triesLeft - 1)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Looking for open pages failed: ${e.message}")
            }
        }, if (triesLeft == 16) 0L else LOOK_AGAIN_MS)
    }

    /** Switching it on has to stay possible, so the list is only closed once it is on. */
    private fun isAutostartOn(): Boolean = Autostart.state(service) == Autostart.State.ON

    /** Main thread. A window opened, closed or got another title. */
    fun onWindowsChanged() {
        if (lookQueued.compareAndSet(false, true)) worker.post(look)
    }

    fun close() {
        main.removeCallbacks(replaceStuckWorker)
        worker.removeCallbacksAndMessages(null)
        worker.looper.quitSafely()
        main.removeCallbacks(uncover)
        main.removeCallbacks(unshield)
        removeCover()
    }

    private val look = Runnable { lookQueued.set(false); lookNow() }

    /** Looks again as long as Settings is on screen, so a page that opens without telling isn't missed. */
    private fun lookNow() {
        worker.removeCallbacks(lookAgain)
        main.postDelayed(replaceStuckWorker, STUCK_MS)
        try {
            val pages = openPages()
            if (pages.any(::isGuarded)) main.postAtFrontOfQueue { block() }
            if (pages.isNotEmpty() || DeviceClock.elapsedMs() < lookUntil) worker.postDelayed(lookAgain, LOOK_AGAIN_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Reading the page failed: ${e.message}")
            worker.postDelayed(lookAgain, LOOK_AGAIN_MS)
        } finally {
            main.removeCallbacks(replaceStuckWorker)
        }
    }

    private fun newWorker(): Handler =
        Handler(HandlerThread("settings-guard", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)

    /** Reading a page that was just closed can hang for five seconds. The next page must not wait for that. */
    private val replaceStuckWorker = Runnable {
        worker.looper.quitSafely()
        worker = newWorker()
        lookQueued.set(false)
        worker.post(lookAgain)
    }

    private val lookAgain = Runnable { lookNow() }

    private class Page(val windowId: Int, val title: String, val root: AccessibilityNodeInfo) {
        val pkg = root.packageName?.toString().orEmpty()
    }

    /**
     * Every visible Settings page, also in split screen or behind the notification shade. Android lists a new
     * window only after its opening animation, so the page in use is asked for directly as well, and comes first.
     */
    private fun openPages(): List<Page> {
        if (!service.isSettingsGuarded()) return emptyList()
        val inUse = service.rootInActiveWindow?.let { Page(it.windowId, "", it) }
        val listed = service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .mapNotNull { w -> w.root?.let { Page(w.id, w.title?.toString().orEmpty(), it) } }
        // The listed one knows its title, which is all it takes to recognise the service's own page.
        return (listOfNotNull(inUse).filter { p -> listed.none { it.windowId == p.windowId } } + listed)
            .filter { service.isGuardedPackage(it.pkg) }
    }

    private fun isGuarded(page: Page): Boolean {
        if (SettingsPages.leadsToOwnService(listOf(page.title), serviceLabel)) return true
        if (page.windowId == autostartWindowId && isAutostartOn()) return true
        val scan = SettingsPages.PageScan(appName, serviceLabel, serviceDescription, dangerLabels, page.windowId == appPageWindowId)
        // Android's own shortcut dialogs name the service in a plain list; choosing it there is a way to switch it off.
        val isSystemDialog = page.pkg == WindowStateTrackerService.ANDROID
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { addLast(page.root) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val node = queue.removeFirst()
            for (text in listOfNotNull(node.text, node.contentDescription)) {
                val t = text.toString()
                if (scan.add(t) || isSystemDialog && SettingsPages.leadsToOwnService(listOf(t), serviceLabel)) return true
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.addLast(it) }
        }
        return false
    }

    /** Buttons that only the dangerous pages have, in English and in the phone's own language. */
    private val dangerLabels: List<String> by lazy {
        val english = listOf("Force stop", "Uninstall", "Clear data", "Clear storage", "Deactivate")
        val local = try {
            val pm = service.packageManager
            val res = pm.getResourcesForApplication(WindowStateTrackerService.SETTINGS)
            listOf("force_stop", "uninstall_text", "clear_user_data_text", "remove_device_admin").mapNotNull { name ->
                res.getIdentifier(name, "string", WindowStateTrackerService.SETTINGS).takeIf { it != 0 }?.let(res::getString)
            }
        } catch (_: Exception) {
            emptyList()
        }
        (english + local).filter { it.isNotBlank() }.distinct()
    }

    // ------------------------------------------------------------------------------ main thread only

    private fun block() {
        if (!service.isSettingsGuarded()) return
        main.removeCallbacks(unshield)
        putCover()
        cover?.let(::makeOpaque)
        service.goHome()
        if (coveredAt == 0L) Log.w(TAG, "Guarded settings page. Going home.")
        coveredAt = DeviceClock.elapsedMs()
        main.removeCallbacks(uncover)
        main.postDelayed(uncover, COVER_MIN_MS)
        worker.removeCallbacks(lookAgain)
        worker.postDelayed(lookAgain, LOOK_AGAIN_MS)
    }

    private fun shield() {
        if (cover != null) return
        putCover()
        main.postDelayed(unshield, SHIELD_MS)
    }

    private val unshield = Runnable { removeCover() }

    private fun makeOpaque(view: TextView) {
        view.text = "That setting is protected until you finish the turn-off steps."
        view.setBackgroundColor(Color.rgb(16, 24, 32))
    }

    /** Swallows every touch. Invisible until [makeOpaque]. */
    private fun putCover() {
        if (cover != null) return
        val view = TextView(service).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            setTextColor(Color.WHITE)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            windowAnimations = 0
        }
        try {
            service.getSystemService(WindowManager::class.java).addView(view, params)
            cover = view
        } catch (e: Exception) {
            Log.w(TAG, "The cover couldn't be shown: ${e.message}")
            Feedback.toast(service, "That setting is protected until you finish the turn-off steps.")
        }
    }

    /** The cover stays until Settings is gone, but never so long that it could lock up the phone. */
    private val uncover: Runnable = object : Runnable {
        private var tries = 0

        override fun run() {
            val stillOpen = try {
                openPages().isNotEmpty()
            } catch (_: Exception) {
                false
            }
            if (stillOpen && tries++ < MAX_TRIES) {
                service.goHome()
                main.postDelayed(this, COVER_MIN_MS)
                return
            }
            tries = 0
            coveredAt = 0L
            removeCover()
        }
    }

    private fun removeCover() {
        val view = cover ?: return
        cover = null
        try {
            service.getSystemService(WindowManager::class.java).removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val TAG = "SettingsGuard"
        const val MAX_NODES = 1500
        const val STUCK_MS = 1_500L
        const val LOOK_AGAIN_MS = 300L
        const val KEEP_LOOKING_MS = 10_000L
        const val COVER_MIN_MS = 700L
        const val SHIELD_MS = 2_500L
        const val MAX_TRIES = 6
    }
}
