package com.persistencelens.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.persistencelens.app.ui.theme.PersistenceLensTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {

    companion object {
        const val ACTION_EXPLICIT_WORDS_BLOCKED = "com.persistencelens.app.ACTION_EXPLICIT_WORDS_BLOCKED"
        const val EXTRA_EXPLICIT_WORDS = "com.persistencelens.app.EXTRA_EXPLICIT_WORDS"
        private const val CANARY_DOMAIN = "pornhub.com"
    }

    private var blockedWordsState by mutableStateOf<List<String>?>(null)
    private var dnsResult by mutableStateOf(DnsCheckResult(DnsStatus.MISCONFIGURED, "Checking DNS status..."))
    private var checkingDns by mutableStateOf(true)
    private var dnsJob: Job? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { proceedAfterNotificationPrompt() }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeExplicitWordsIntent(intent)
    }

    private fun consumeExplicitWordsIntent(intent: Intent?) {
        if (intent?.action == ACTION_EXPLICIT_WORDS_BLOCKED) {
            val words = intent.getStringArrayListExtra(EXTRA_EXPLICIT_WORDS).orEmpty()
            blockedWordsState = if (words.isNotEmpty()) words else listOf("(explicit match > 5)")
        }
    }

    private fun verifyDnsNow() {
        dnsJob?.cancel()
        checkingDns = true
        dnsJob = lifecycleScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val res = withTimeoutOrNull(10_000L) {
                DnsChecker.checkSafeDns(context = this@MainActivity, canaryDomain = CANARY_DOMAIN)
            } ?: DnsCheckResult(DnsStatus.OFFLINE, "DNS check timed out.")
            DnsChecker.isDnsVerifiedSafe = res.isSafe
            if (res.isSafe) {
                DnsChecker.isConfiguringDns = false
            }
            dnsResult = res
            checkingDns = false
            Diag.log("DNS", "check -> ${res.status} in ${SystemClock.elapsedRealtime() - t0} ms: ${res.detail}")
        }
    }

    private fun openNetworkSettings() {
        DnsChecker.isConfiguringDns = true
        Diag.log("DNS", "network settings opened; setup grant active=${DnsChecker.isConfiguringDns}")
        val primaryIntent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(primaryIntent)
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(Settings.ACTION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } catch (e: Exception) {
                DnsChecker.isConfiguringDns = false
                Log.e("ActivityMatrix", "Unable to open network settings.", e)
                Toast.makeText(this, "Couldn't open Settings. Open it manually.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openAccessibilitySettings() {
        DnsChecker.isConfiguringDns = true
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            DnsChecker.isConfiguringDns = false
            Log.e("ActivityMatrix", "Unable to open accessibility settings.", e)
            Toast.makeText(this, "Couldn't open Accessibility settings. Open it manually.", Toast.LENGTH_LONG).show()
        }
    }

    private fun runCalibration(after: (() -> Unit)? = null) {
        if (CalibrationProgress.state.value.running || ScanEngine.isActive) return
        CalibrationProgress.update(CalProgress(running = true, phase = "Loading models…"))
        lifecycleScope.launch(Dispatchers.Default) {
            var classifier: NsfwClassifier? = null
            var ok = false
            try {
                classifier = NsfwClassifier(this@MainActivity)
                classifier.runAssetCalibration()
                ok = true
            } catch (e: Exception) {
                Log.e("CalibrationMatrix", "Calibration failed.", e)
                Diag.log("ERR", "calibration failed: ${e::class.simpleName}: ${e.message}")
                CalibrationProgress.update(
                    CalProgress(
                        running = false,
                        phase = "Calibration failed",
                        summary = e.message ?: (e::class.simpleName ?: "unknown error")
                    )
                )
            } finally {
                classifier?.close()
            }
            if (ok && after != null) {
                withContext(Dispatchers.Main) { after() }
            }
        }
    }

    private fun startProtection() {
        val dnsOk = dnsResult.isSafe || dnsResult.status == DnsStatus.OFFLINE
        if (!dnsOk || !WindowStateTrackerService.isConnected ||
            !TurnOffGuard.hasPromise(this) || !TurnOffGuard.isAdminActive(this) ||
            !Autostart.isReady(Autostart.state(this))
        ) {
            Toast.makeText(this, "Finish the setup steps first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (AccessibilityShortcut.isAssigned(this)) {
            Toast.makeText(this, "Remove the accessibility shortcut first.", Toast.LENGTH_LONG).show()
            return
        }
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            proceedAfterNotificationPrompt()
        }
    }

    private fun proceedAfterNotificationPrompt() {
        if (CalibrationStore.isCalibrated(this)) {
            beginProtection()
        } else {
            runCalibration { beginProtection() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(this)
        GuardEvents.init(this)
        DnsWatchdog.start(this)
        OwnerLock.sync(this)
        LogisticCalibrator.logger = { Diag.log("CAL", it) }
        enableEdgeToEdge()
        consumeExplicitWordsIntent(intent)

        setContent {
            PersistenceLensTheme {
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            verifyDnsNow()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val wordsToShow = blockedWordsState
                if (wordsToShow != null) {
                    AlertDialog(
                        onDismissRequest = { blockedWordsState = null },
                        title = { Text("Explicit text blocked") },
                        text = {
                            Text(
                                "Persistence Lens found explicit text on screen and sent you to the home screen.\n\n" +
                                        "Matched: ${wordsToShow.joinToString(", ")}"
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { blockedWordsState = null }) { Text("OK") }
                        }
                    )
                }

                GuardApp(
                    dns = dnsResult,
                    checkingDns = checkingDns,
                    onVerifyDns = { verifyDnsNow() },
                    onOpenNetworkSettings = { openNetworkSettings() },
                    onOpenAccessibility = { openAccessibilitySettings() },
                    onStart = { startProtection() },
                    onRecalibrate = { runCalibration() },
                    onMinimize = { moveTaskToBack(true) }
                )
            }
        }
    }

    /** From here on the settings guard is up and turning it off takes both turn-off steps. */
    private fun beginProtection() {
        if (!WindowStateTrackerService.startProtection()) {
            Toast.makeText(this, "Accessibility is off. Turn it on again, then start.", Toast.LENGTH_LONG).show()
            return
        }
        TurnOffGuard.arm(this)
        Toast.makeText(this, "Protection started.", Toast.LENGTH_SHORT).show()
        moveTaskToBack(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        DnsChecker.isConfiguringDns = false
    }
}