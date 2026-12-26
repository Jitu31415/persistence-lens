package com.persistencelens.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Updates the app from its GitHub releases. Once a day, on Wi-Fi, it looks for a newer release,
 * downloads the APK, checks it and installs it while the screen is off. Android 12 and later can do
 * that without asking, once the user has allowed this app to install updates; otherwise Android asks.
 */
object Updater {
    /** "owner/name" of the GitHub repository. Updates are off while this is empty. */
    const val REPO = "Jitu31415/persistence-lens"

    private const val PREFS = "Updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_READY_VERSION = "ready_version"
    private const val CHECK_EVERY_MS = 24L * 60L * 60L * 1000L
    private const val RETRY_MS = 60L * 60L * 1000L
    private const val CHANNEL_ID = "updates"
    private const val NOTIFICATION_ID = 104

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Downloading(val version: String, val progress: String) : State
        data class Ready(val version: String) : State
        data class Installing(val version: String) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    val isConfigured: Boolean get() = REPO.isNotBlank()

    fun currentVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun apkFile(context: Context) = File(context.filesDir, "update.apk")

    /** Called every minute by the service: the daily check, and the install once the screen is off. */
    fun tick(context: Context) {
        if (!isConfigured || busy.get()) return
        val app = context.applicationContext
        if (readyVersion(app) != null) {
            val screenOff = app.getSystemService(PowerManager::class.java)?.isInteractive == false
            if (screenOff && canInstall(app) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) install(app)
            return
        }
        val now = System.currentTimeMillis()
        val last = prefs(app).getLong(KEY_LAST_CHECK, 0L)
        val metered = app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        if (!metered && (now - last >= CHECK_EVERY_MS || now < last)) check(app)
    }

    /** Looks for a newer release and downloads it. */
    fun check(context: Context) {
        if (!isConfigured || !busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try {
                _state.value = State.Checking
                // A failed check is repeated after an hour, a successful one after a day.
                prefs(app).edit { putLong(KEY_LAST_CHECK, System.currentTimeMillis() - CHECK_EVERY_MS + RETRY_MS) }
                val release = fetchLatest()
                prefs(app).edit { putLong(KEY_LAST_CHECK, System.currentTimeMillis()) }
                if (release == null || !ReleaseInfo.isNewer(release.version, currentVersion(app))) {
                    _state.value = State.UpToDate
                } else {
                    download(app, release)
                    verify(app)?.let { apkFile(app).delete(); throw IOException(it) }
                    prefs(app).edit { putString(KEY_READY_VERSION, release.version) }
                    _state.value = State.Ready(release.version)
                    GuardEvents.add(EventKind.SYSTEM, "Update ${release.version} downloaded", "It is installed when the screen is off, or from the Details tab.")
                    if (!canInstall(app) || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) notifyUser(app, "Update ${release.version} is ready", "Open the Details tab to install it.", null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "the update check failed")
            } finally {
                busy.set(false)
            }
        }
    }

    /** Installs the downloaded update. Android shows its own prompt when it needs one. */
    fun install(context: Context) {
        if (!busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        val version = readyVersion(app)
        if (version == null) {
            busy.set(false)
            return
        }
        _state.value = State.Installing(version)
        scope.launch {
            try {
                verify(app)?.let { throw IOException(it) }
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
                val file = apkFile(app)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("update", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out, 1 shl 16) }
                        session.fsync(out)
                    }
                    // Mutable, because Android adds the result to it. It is explicit, so only this app gets it.
                    val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                    val result = PendingIntent.getBroadcast(
                        app, id, Intent(app, UpdateResultReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable
                    )
                    session.commit(result.intentSender)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                discard(app)
                fail(e.message ?: "the update couldn't be installed")
            } finally {
                busy.set(false)
            }
        }
    }

    /** After an update the app starts again as the new version; the downloaded file isn't needed any more. */
    fun onUpdated(context: Context) {
        discard(context)
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        GuardEvents.add(EventKind.SYSTEM, "Updated to version ${currentVersion(context)}")
    }

    fun onInstallResult(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                readyVersion(context)?.let { _state.value = State.Ready(it) }
                notifyUser(context, "Finish the update", "Tap to let Android install it.", confirm)
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                }
            }
            else -> {
                val aborted = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) == PackageInstaller.STATUS_FAILURE_ABORTED
                if (!aborted) discard(context)
                fail(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android refused the update")
            }
        }
    }

    /** The downloaded version that is waiting to be installed, if any. */
    fun readyVersion(context: Context): String? = prefs(context).getString(KEY_READY_VERSION, null)
        ?.takeIf { apkFile(context).exists() && ReleaseInfo.isNewer(it, currentVersion(context)) }

    private fun discard(context: Context) {
        apkFile(context).delete()
        prefs(context).edit { remove(KEY_READY_VERSION) }
    }

    private fun fail(reason: String) {
        Diag.log("UPD", reason)
        _state.value = State.Failed(reason)
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "PersistenceLens")
    }

    private fun fetchLatest(): ReleaseInfo? {
        val c = open("https://api.github.com/repos/$REPO/releases/latest")
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json")
            return when (c.responseCode) {
                200 -> ReleaseInfo.parse(c.inputStream.bufferedReader().use { it.readText() })
                404 -> null // no release yet
                // The API allows 60 requests an hour per address, which phones on one network share.
                403, 429 -> fetchLatestFromSite()
                else -> throw IOException("GitHub answered with code ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    private fun fetchLatestFromSite(): ReleaseInfo? {
        val c = open("https://github.com/$REPO/releases/latest")
        try {
            c.instanceFollowRedirects = false
            if (c.responseCode !in 300..399) throw IOException("GitHub answered with code ${c.responseCode}")
            return ReleaseInfo.fromTagUrl(c.getHeaderField("Location").orEmpty(), REPO)
        } finally {
            c.disconnect()
        }
    }

    /** Percent, or megabytes when the size isn't known ([total] is 0). */
    internal fun progress(done: Long, total: Long): String =
        if (total > 0L) "${(done * 100L / total).coerceIn(0L, 100L)}%" else "${done / 1_000_000L} MB"

    private fun download(context: Context, release: ReleaseInfo) {
        val part = File(context.filesDir, "update.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val c = open(release.apkUrl)
        try {
            c.setRequestProperty("Accept-Encoding", "identity")
            if (c.responseCode != 200) throw IOException("The download failed with code ${c.responseCode}")
            // A release found without the API has no size, but the download itself tells it.
            val total = if (release.sizeBytes > 0L) release.sizeBytes else c.contentLengthLong.coerceAtLeast(0L)
            var done = 0L
            _state.value = State.Downloading(release.version, progress(0L, total))
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        _state.value = State.Downloading(release.version, progress(done, total))
                    }
                }
            }
            if (total > 0L && done != total) throw IOException("The download is incomplete")
            val sum = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && !release.sha256.equals(sum, ignoreCase = true)) throw IOException("The download is damaged")
            val target = apkFile(context)
            target.delete()
            if (!part.renameTo(target)) throw IOException("The download couldn't be saved")
        } finally {
            c.disconnect()
            part.delete()
        }
    }

    /** What is wrong with the downloaded APK, or null. Android checks the signature again when installing. */
    private fun verify(context: Context): String? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val update = pm.getPackageArchiveInfo(apkFile(context).path, flags) ?: return "The downloaded file isn't a valid app"
        val current = pm.getPackageInfo(context.packageName, flags)
        return when {
            update.packageName != context.packageName -> "The downloaded file is a different app"
            update.longVersionCode <= current.longVersionCode -> "The release has no higher versionCode than this app"
            signers(update).isEmpty() || signers(update) != signers(current) -> "The release is signed with a different key"
            else -> null
        }
    }

    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()

    private fun notifyUser(context: Context, title: String, text: String, confirm: Intent?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val target = confirm ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(context, 4, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            manager.notify(
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL_ID).setContentTitle(title).setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_lens).setContentIntent(open).setAutoCancel(true).build()
            )
        } catch (_: SecurityException) {
        }
    }
}

class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onInstallResult(context, intent)
}
