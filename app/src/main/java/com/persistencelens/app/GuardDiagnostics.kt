package com.persistencelens.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-process event bus. Every line goes to: (1) logcat, (2) a StateFlow the UI renders,
 * (3) filesDir/diag.log (size-capped; `adb exec-out run-as com.persistencelens.app cat files/diag.log`).
 */
object Diag {
    private const val MAX_LINES = 400
    private const val MAX_FILE_BYTES = 512_000L

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lastByKey = HashMap<String, String>()

    @Volatile private var logFile: File? = null
    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        if (logFile == null) logFile = File(context.applicationContext.filesDir, "diag.log")
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${fmt.format(Date())} $tag $msg"
        Log.i("Diag", line)
        _lines.value = (_lines.value + line).takeLast(MAX_LINES)
        logFile?.let { f ->
            try {
                if (f.length() > MAX_FILE_BYTES) f.writeText("")
                f.appendText(line + "\n")
            } catch (_: Exception) {
            }
        }
    }

    /** Logs only when [msg] differs from the previous message under [key]; use inside polling loops. */
    @Synchronized
    fun state(key: String, msg: String) {
        if (lastByKey[key] == msg) return
        lastByKey[key] = msg
        log(key.uppercase(Locale.US), msg)
    }

    fun statusLine(): String {
        val cal = appContext?.let { CalibrationStore.isCalibrated(it) }
        return "active=${ScanEngine.isActive} " +
                "tracker=${WindowStateTrackerService.isConnected} " +
                "fg='${WindowStateTrackerService.lastForeground}' cal=$cal " +
                "dnsSafe=${DnsChecker.isDnsVerifiedSafe} dnsViolated=${DnsWatchdog.violated} " +
                "ocr=${OcrStats.executed}run/${OcrStats.reused}reuse avg=${OcrStats.avgMs()}ms"
    }
}

/**
 * Event-driven Private DNS enforcement. Reads LinkProperties only (no network I/O), so it is
 * cheap enough to run permanently. Any change away from the allowed strict host flips [violated]
 * and invalidates [DnsChecker.isDnsVerifiedSafe] immediately.
 */
object DnsWatchdog {
    @Volatile
    var violated: Boolean = false
        private set

    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start(context: Context) {
        if (callback != null) return
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                evaluate(linkProperties)
            }

            override fun onLost(network: Network) {
                // No default network: nothing to enforce until one returns (and re-fires the callback).
                violated = false
            }
        }
        callback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
            Diag.log("DNS", "watchdog registered")
        } catch (e: Exception) {
            callback = null
            Diag.log("DNS", "watchdog registration failed: ${e.message}")
        }
    }

    fun stop(context: Context) {
        val cb = callback ?: return
        callback = null
        try {
            context.applicationContext.getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun evaluate(lp: LinkProperties) {
        val host = lp.privateDnsServerName?.trim()?.lowercase(Locale.US)
        val ok = lp.isPrivateDnsActive && host != null && host in DnsChecker.allowedHosts
        if (!ok) DnsChecker.isDnsVerifiedSafe = false
        if (ok == violated) { // state flip
            violated = !ok
            Diag.log("DNS", "private DNS ${if (ok) "OK" else "VIOLATED"} active=${lp.isPrivateDnsActive} host=$host")
            if (ScanEngine.isActive) {
                GuardEvents.add(
                    EventKind.DNS,
                    if (ok) "Safe DNS restored" else "Safe DNS turned off",
                    if (ok) "Normal use resumed." else "Apps are blocked until Private DNS is set back to the Persistence Lens host."
                )
            }
        }
    }
}

/** OCR counters: how often OCR actually ran vs. reused the cached result, and mean OCR time. */
object OcrStats {
    @Volatile var executed = 0
    @Volatile var reused = 0
    @Volatile var totalMs = 0L

    fun avgMs(): Long = if (executed == 0) 0L else totalMs / executed
}

@Composable
fun DiagnosticsPanel(modifier: Modifier = Modifier) {
    val lines by Diag.lines.collectAsState()
    var status by remember { mutableStateOf(Diag.statusLine()) }
    LaunchedEffect(Unit) {
        while (true) {
            status = Diag.statusLine()
            delay(1000L)
        }
    }
    Column(modifier.fillMaxWidth().heightIn(max = 280.dp)) {
        Text(status, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        // Newest-first list with reverseLayout keeps the newest line pinned at the bottom.
        LazyColumn(reverseLayout = true) {
            items(lines.asReversed()) { Text(it, fontSize = 9.sp, fontFamily = FontFamily.Monospace) }
        }
    }
}
