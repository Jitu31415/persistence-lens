package com.persistencelens.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/**
 * The scan loop. It runs inside the accessibility service, which also takes the screenshots, so the
 * only permission it depends on is the accessibility switch and it resumes by itself after a restart.
 */
class ScanEngine(private val service: WindowStateTrackerService) {

    companion object {
        /** True while protection is running. */
        @Volatile
        var isActive = false
            private set

        private const val TAG = "ScanEngine"
        private const val CHANNEL_ID = "protection_status"
        private const val NOTIFICATION_ID = 101

        private const val SCAN_INTERVAL_MS = 30_000L
        private const val VIDEO_SCAN_INTERVAL_MS = 15_000L
        private const val NEW_APP_GAP_MS = 8_000L
        private const val SCREEN_RECHECK_MS = 30_000L
        private const val LOCK_MS = 600_000L
        private const val EXPLICIT_WORD_LIMIT = 5
        private const val MAX_FAILED_CAPTURES = 6
        private val CHAT_HINTS = listOf(
            "messag", "messenger", "mms", "whatsapp", "facebook", "instagram", "telegram", "twitter", "discord", "snapchat", "viber", "com.imo.", "signal", "android.gm", "mail"
        )
        private const val MOVIE_RECHECK_MS = 2_000L
        private const val MOVIE_CONFIRM_WINDOW_MS = 20_000L
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Default + job)
    private val keywords by lazy { KeywordScorer.fromAssets(service) }

    @Volatile
    private var classifier: NsfwClassifier? = null

    @Volatile
    private var lastExplicitAlertAt = 0L

    fun start() {
        isActive = true
        DnsWatchdog.start(service)
        updateNotification("Checking your screen.")
        GuardEvents.add(EventKind.SYSTEM, "Protection started")
        scope.launch {
            try {
                if (prepare()) scanLoop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("scan loop stopped: ${e.message}", e)
            }
        }
    }

    fun stop() {
        isActive = false
        job.cancel()
        DnsWatchdog.stop(service)
        notificationManager()?.cancel(NOTIFICATION_ID)
        // A scan may still be running; closing the models under it would crash native code.
        CoroutineScope(Dispatchers.Default).launch {
            job.join()
            classifier?.close()
            classifier = null
        }
    }

    private fun fail(reason: String, e: Exception? = null) {
        Log.e(TAG, reason, e)
        Diag.log("ERR", reason)
        isActive = false
        notificationManager()?.cancel(NOTIFICATION_ID)
        GuardEvents.add(EventKind.SYSTEM, "Protection stopped", "The scanner couldn't run. Open Persistence Lens to start it again.")
        Feedback.toast(service, "Persistence Lens stopped: $reason")
    }

    /** Loads the models and calibrates if this version hasn't been calibrated yet. */
    private suspend fun prepare(): Boolean {
        val loaded = try {
            NsfwClassifier(service)
        } catch (e: Exception) {
            fail("engine init failed: ${e.message}", e)
            return false
        }
        classifier = loaded
        coroutineContext.ensureActive()
        Diag.log("INIT", "classifier ready")
        GuardAdminReceiver.enforcePrivateDns(service)

        if (!CalibrationStore.isCalibrated(service)) {
            Diag.log("CAL", "no calibration for this version; scanning starts when it is done")
            LogisticCalibrator.logger = { Diag.log("CAL", it) }
            try {
                loaded.runAssetCalibration(shouldStop = { !job.isActive })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Calibration failed.", e)
                Diag.log("ERR", "calibration failed: ${e::class.simpleName}: ${e.message}")
            }
        }
        return true
    }

    private suspend fun scanLoop() {
        val model = classifier ?: return
        val apps = HashMap<String, FlagTracker>()
        val powerManager = service.getSystemService(PowerManager::class.java)
        var lastScanPkg = ""
        var lastScanSig: ByteArray? = null
        var blackFrames = 0
        var failedCaptures = 0

        while (coroutineContext.isActive) {
            val strict = StrictMode.isOn(service)
            val scanInterval = if (strict) StrictRules.SCAN_INTERVAL_MS else SCAN_INTERVAL_MS
            val videoInterval = if (strict) StrictRules.VIDEO_SCAN_INTERVAL_MS else VIDEO_SCAN_INTERVAL_MS
            val newAppGap = if (strict) StrictRules.NEW_APP_GAP_MS else NEW_APP_GAP_MS
            val cycleStart = DeviceClock.elapsedMs()
            try {
                if (!powerManager.isInteractive) {
                    Diag.state("skip", "screen off")
                    lastScanSig = null
                    Updater.tick(service) // a downloaded update goes in while nobody is using the phone
                    awaitScreenOn(powerManager)
                    continue
                }

                val pkg = service.foregroundPackage()
                if (service.isNeverScanned(pkg)) {
                    Diag.state("skip", "ignored fg='$pkg'")
                    lastScanSig = null
                    blackFrames = 0
                    delay(3_000L)
                    continue
                }

                val screen = service.collectVisibleText()
                if (inspectText(screen)) {
                    Diag.log("INF", "pkg=${screen.pkg} blocked by the text on screen -> ejected")
                    delay(15_000L)
                    continue
                }

                val capture = service.captureScreen()
                val frame = capture.bitmap
                val hidden = capture.isSecureWindow
                if (frame == null && !hidden) {
                    // Without screenshots there is no monitoring, so stop; the service then keeps
                    // bringing the user back to the app until protection is started again.
                    if (++failedCaptures >= MAX_FAILED_CAPTURES) {
                        fail("Android refused screenshots (code ${capture.errorCode})")
                        return
                    }
                    delay(5_000L)
                    continue
                }
                failedCaptures = 0
                // The result belongs to the app on the screenshot. If the app changed meanwhile, start over.
                if (service.foregroundPackage() != pkg) {
                    frame?.recycle()
                    delay(1_000L)
                    continue
                }

                if (WindowStateTrackerService.isBrowserPackage(pkg) && (frame == null || isSecureBlackFrame(frame))) {
                    frame?.recycle()
                    blackFrames++
                    Diag.log("CAP", "black frame in $pkg ($blackFrames/2)")
                    if (blackFrames < 2) {
                        delay(3_000L)
                        continue
                    }
                    blackFrames = 0
                    lastScanSig = null
                    val name = GuardEvents.appLabel(service, pkg)
                    GuardEvents.add(EventKind.EJECTED, "Sent $name to the home screen", "Its screen is hidden from capture (likely private browsing).")
                    Feedback.toast(service, "Persistence Lens: hidden screen content isn't allowed in $name")
                    sendHome(pkg)
                    delay(15_000L)
                    continue
                }
                blackFrames = 0
                if (frame == null) { // a protected window of another app, such as a bank
                    delay(scanInterval)
                    continue
                }

                val soft = CalibrationStore.getSoftThreshold(service)
                val hard = CalibrationStore.getHardThreshold(service)
                val crit = CalibrationStore.getCriticalThreshold(service)

                val frameIsLandscape = frame.width > frame.height
                val inferStart = DeviceClock.elapsedMs()
                val (score, features) = try {
                    model.classifyScreen(frame, uiText = screen.text, strict = strict)
                } finally {
                    frame.recycle()
                }
                coroutineContext.ensureActive()
                val inferMs = DeviceClock.elapsedMs() - inferStart
                val now = DeviceClock.elapsedMs()
                val sameAsLast = lastScanPkg == pkg && model.sameFrame(features.sig, lastScanSig)

                if (features.matchedExplicitWords.size > wordLimit()) {
                    Diag.log("INF", "pkg=$pkg explicit words=${features.matchedExplicitWords.size} -> ejected")
                    ejectForExplicitWords(pkg, features.matchedExplicitWords)
                    lastScanSig = null
                    delay(15_000L)
                    continue
                }

                val st = apps.getOrPut(pkg) { FlagTracker() }
                val level = when {
                    score >= crit -> 2
                    score >= hard -> 1
                    strict && StrictRules.isFlagged(
                        score, features.cnnScore, features.yoloRevealing, features.styleSexy, features.styleHentai,
                        features.pictureScore
                    ) -> 1
                    score >= soft -> 0
                    else -> -1
                }
                val verdict = if (level >= 1) "flagged" else if (level == 0) "borderline" else "clear"
                val appName = GuardEvents.appLabel(service, pkg)
                val action = st.onResult(level, now, if (strict) StrictRules.FLAGS_IN_WINDOW else FlagTracker.FLAGS_IN_WINDOW)
                // Movies change from shot to shot, so look more often while one is playing.
                val normalDelay = if (!sameAsLast && isVideoPlaying(frameIsLandscape)) videoInterval else scanInterval
                val nextDelay = when {
                    action == FlagTracker.Action.EJECT -> 15_000L
                    st.recheckSoon -> FlagTracker.RECHECK_MS
                    else -> normalDelay
                }

                when (action) {
                    FlagTracker.Action.FLAGGED -> GuardEvents.add(
                        EventKind.WARNING, "Possible flagged content in $appName",
                        "Risk score %.2f. Checking again in 5 seconds.".format(score)
                    )

                    FlagTracker.Action.EJECT -> {
                        GuardEvents.add(
                            EventKind.EJECTED, "Sent $appName to the home screen",
                            "Seen on repeated checks (risk score %.2f). Confirmed blocks: %d of %d."
                                .format(score, st.ejectCount, FlagTracker.EJECTS_TO_LOCK)
                        )
                        Feedback.toast(service, "Persistence Lens: content flagged in $appName")
                        sendHome(pkg)
                    }

                    FlagTracker.Action.LOCK -> {
                        GuardEvents.add(
                            EventKind.LOCKDOWN, "$appName locked for 10 minutes",
                            "Confirmed on repeated checks (risk score %.2f).".format(score)
                        )
                        Feedback.toast(service, "Persistence Lens: $appName locked for 10 minutes")
                        LockoutStore.lock(service, pkg, LOCK_MS)
                        sendHome(pkg)
                    }

                    else -> Unit
                }

                Diag.log(
                    "INF",
                    "pkg=$pkg strict=$strict revealing=%.3f sexy=%.3f hentai=%.3f picture=%.3f fused=%.3f [S=%.3f H=%.3f C=%.3f] yolo=%.3f area=%.4f cnn=%.3f text=%.3f ocr=%s/%s ms=%d lvl=%d act=%s same=%s blocks=%d/%d"
                        .format(
                            features.yoloRevealing, features.styleSexy, features.styleHentai, features.pictureScore, score, soft, hard, crit, features.yoloConf, features.areaRatio, features.cnnScore, features.textFeature,
                            if (features.ocrRan) "run" else "-", if (features.ocrReused) "reuse" else "-",
                            inferMs, level, action.name.lowercase(), if (sameAsLast) "y" else "-", st.ejectCount, FlagTracker.EJECTS_TO_LOCK
                        )
                )
                GuardStatus.record(pkg, score, verdict, st.ejectCount, st.borderlineRechecks)
                DataLog.scan(pkg, score, features, verdict, sameAsLast, action.name.lowercase())
                lastScanPkg = pkg
                lastScanSig = if (action == FlagTracker.Action.LOCK || action == FlagTracker.Action.EJECT) null else features.sig
                updateNotification("Last check ${DateFormat.format("HH:mm:ss", System.currentTimeMillis())} · $verdict")

                val waitMs = (nextDelay - (DeviceClock.elapsedMs() - cycleStart)).coerceAtLeast(1_000L)
                GuardStatus.nextScanAtMs = System.currentTimeMillis() + waitMs
                val waitEnd = DeviceClock.elapsedMs() + waitMs
                while (DeviceClock.elapsedMs() < waitEnd) {
                    delay(1_000L)
                    if (!powerManager.isInteractive) break
                    val front = service.foregroundPackage()
                    if (front == pkg || service.isNeverScanned(front)) continue
                    // Another app was opened: don't let it wait for the rest of this app's interval.
                    val watched = (apps[front]?.watchUntil ?: 0L) > DeviceClock.elapsedMs()
                    if (watched || DeviceClock.elapsedMs() - cycleStart >= newAppGap) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Scan failed.", e)
                Diag.log("ERR", "loop: ${e::class.simpleName}: ${e.message}")
                delay(5_000L)
            }
        }
    }

    /**
     * Rests until the screen turns on, so nothing is scanned while it is off. The caller checks the screen
     * again after [SCREEN_RECHECK_MS] at the latest, in case Android's signal is ever missed. That timer
     * doesn't wake a sleeping phone.
     */
    private suspend fun awaitScreenOn(powerManager: PowerManager) {
        var receiver: BroadcastReceiver? = null
        try {
            withTimeoutOrNull(SCREEN_RECHECK_MS) {
                suspendCancellableCoroutine { cont ->
                    receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                    service.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON))
                    // The screen may have turned on just before the receiver was in place.
                    if (powerManager.isInteractive && cont.isActive) cont.resume(Unit)
                }
            }
        } finally {
            receiver?.let { service.unregisterReceiver(it) }
        }
    }

    /** Goes home only if [pkg] is still in front, so a different app is never closed by mistake. */
    private fun sendHome(pkg: String) {
        if (service.foregroundPackage() == pkg) service.goHome()
    }

    private data class MovieSighting(val pkg: String, val title: String, val at: Long)

    @Volatile
    private var movieSeen: MovieSighting? = null

    /** Sends the app home when a film from the list is still on screen at a second look. */
    private fun inspectMovie(screen: ScreenText): Boolean {
        if (isChatApp(screen.pkg)) return false
        val title = MovieList.find(screen) ?: return false
        val now = DeviceClock.elapsedMs()
        val before = movieSeen?.takeIf { it.pkg == screen.pkg && it.title == title && now - it.at <= MOVIE_CONFIRM_WINDOW_MS }
        if (before == null) {
            movieSeen = MovieSighting(screen.pkg, title, now)
            scope.launch {
                delay(MOVIE_RECHECK_MS)
                inspectText(service.collectVisibleText())
            }
            return false
        }
        if (now - before.at < MOVIE_RECHECK_MS - 200L || service.foregroundPackage() != screen.pkg) return false
        movieSeen = null
        val name = GuardEvents.appLabel(service, screen.pkg)
        GuardEvents.add(EventKind.EJECTED, "Adult movie blocked in $name", "“$title” is rated for adults because of nudity.")
        Feedback.toast(service, "Persistence Lens: adult movie blocked in $name")
        service.goHome()
        return true
    }

    /** People mention films in chats and posts; that isn't watching them. The picture check still runs there. */
    private fun isChatApp(pkg: String): Boolean = chatApps.getOrPut(pkg) {
        CHAT_HINTS.any { pkg.contains(it, ignoreCase = true) } || try {
            service.packageManager.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_SOCIAL
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private val chatApps = ConcurrentHashMap<String, Boolean>()

    private fun wordLimit(): Int = if (StrictMode.isOn(service)) StrictRules.WORD_LIMIT else EXPLICIT_WORD_LIMIT

    /** Returns true if [screen] holds a listed film or too many explicit words, and its app was sent home. */
    fun inspectText(screen: ScreenText): Boolean {
        if (screen.text.isBlank() || service.isNeverScanned(screen.pkg)) return false
        if (inspectMovie(screen)) return true
        val eval = keywords.evaluate(screen.text)
        if (eval.explicitCount <= wordLimit()) return false
        ejectForExplicitWords(screen.pkg, eval.matchedExplicitWords)
        return true
    }

    private fun ejectForExplicitWords(pkg: String, words: List<String>) {
        val now = DeviceClock.elapsedMs()
        if (lastExplicitAlertAt != 0L && now - lastExplicitAlertAt < 2_000L) return
        if (service.foregroundPackage() != pkg) return
        lastExplicitAlertAt = now

        val name = GuardEvents.appLabel(service, pkg)
        GuardEvents.add(EventKind.TEXT_BLOCKED, "Explicit text in $name", "${words.size} explicit terms on screen; sent to the home screen.")
        Feedback.toast(service, "Persistence Lens: explicit text blocked in $name")
        service.goHome()
        try {
            service.startActivity(
                Intent(service, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_EXPLICIT_WORDS_BLOCKED)
                    .putStringArrayListExtra(MainActivity.EXTRA_EXPLICIT_WORDS, ArrayList(words))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to show the explicit word alert: ${e.message}")
        }
    }

    /** Sound is playing or the phone is held sideways. Only used together with a changing picture. */
    private fun isVideoPlaying(landscape: Boolean): Boolean =
        landscape || service.getSystemService(AudioManager::class.java)?.isMusicActive == true

    /** Protected windows, such as private browsing, come out black. */
    private fun isSecureBlackFrame(bitmap: Bitmap): Boolean {
        for (row in 0..4) for (col in 0..4) {
            val x = (bitmap.width * (0.15f + 0.175f * col)).toInt().coerceIn(0, bitmap.width - 1)
            val y = (bitmap.height * (0.15f + 0.175f * row)).toInt().coerceIn(0, bitmap.height - 1)
            if (bitmap.getPixel(x, y) and 0x00FFFFFF != 0) return false
        }
        return true
    }

    private fun notificationManager() = service.getSystemService(NotificationManager::class.java)

    private fun updateNotification(text: String) {
        val manager = notificationManager() ?: return
        try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Protection status", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(
                service, 0, Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            manager.notify(
                NOTIFICATION_ID,
                Notification.Builder(service, CHANNEL_ID)
                    .setContentTitle("Persistence Lens is active")
                    .setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_lens)
                    .setContentIntent(open)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}
