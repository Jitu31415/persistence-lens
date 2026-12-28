package com.persistencelens.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** Re-reads process-wide state (services, scan status, lockouts) once per second. */
@Composable
private fun rememberTick(periodMs: Long = 1_000L): Long {
    val state = produceState(System.currentTimeMillis()) {
        while (true) {
            delay(periodMs)
            value = System.currentTimeMillis()
        }
    }
    return state.value
}

@Composable
fun GuardApp(
    dns: DnsCheckResult,
    checkingDns: Boolean,
    onVerifyDns: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onStart: () -> Unit,
    onRecalibrate: () -> Unit,
    onMinimize: () -> Unit
) {
    val now = rememberTick()
    val active = ScanEngine.isActive
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            if (active) {
                ActiveShell(now, dns, onMinimize)
            } else {
                SetupScreen(now, dns, checkingDns, onVerifyDns, onOpenNetworkSettings, onOpenAccessibility, onStart, onRecalibrate)
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Setup
// ------------------------------------------------------------------------------------------------

private const val START_NOTE =
    "After you start, turning protection off takes a 24-hour wait and your promise. It restarts by itself after a reboot."

private fun dnsHint(r: DnsCheckResult): String = when (r.status) {
    DnsStatus.SAFE -> "Verified."
    DnsStatus.OFFLINE ->
        "Can't verify Safe DNS right now (offline, or the DNS server isn't reachable on this network). " +
                "You can still start protection; Safe DNS is enforced automatically once a connection is available."
    DnsStatus.NOT_FILTERING ->
        "Private DNS is on, but adult sites still resolve. Check that the hostname is exactly familyshield.opendns.com."
    DnsStatus.MISCONFIGURED ->
        "Open Settings → Network → Private DNS → “Private DNS provider hostname” and enter familyshield.opendns.com."
}

@Composable
private fun SetupScreen(
    now: Long,
    dns: DnsCheckResult,
    checkingDns: Boolean,
    onVerifyDns: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onStart: () -> Unit,
    onRecalibrate: () -> Unit
) {
    val ctx = LocalContext.current
    val cal by CalibrationProgress.state.collectAsState()
    var promiseVersion by remember { mutableStateOf(0) }
    // Services report their state through plain fields, so re-read them on every tick.
    val trackerOn = remember(now) { WindowStateTrackerService.isConnected }
    val adminOn = remember(now) { TurnOffGuard.isAdminActive(ctx) }
    val armed = remember(now) { TurnOffGuard.isArmed(ctx) }
    val released = remember(now) { TurnOffGuard.isReleased(ctx) }
    val promiseSaved = remember(now, promiseVersion) { TurnOffGuard.hasPromise(ctx) }
    val calibrated = CalibrationStore.isCalibrated(ctx)
    val dnsOk = dns.isSafe || dns.status == DnsStatus.OFFLINE
    val autostart = remember(now) { Autostart.state(ctx) }
    val hasAutostartStep = autostart != Autostart.State.NOT_NEEDED
    val ready = dnsOk && promiseSaved && adminOn && trackerOn && Autostart.isReady(autostart)
    var showDiag by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Persistence Lens", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Protection is off. Complete the steps below, then start it. " +
                    "Screenshots are analysed on this device and are not saved.",
            style = MaterialTheme.typography.bodyMedium
        )

        if (released) ReleasedCard(now)

        if (armed && !trackerOn) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Monitoring is off", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Accessibility was switched off, or the phone closed the app. Turn on Persistence Lens Guard and " +
                                "protection continues by itself. If it is already on, switch it off and on again."
                    )
                    Button(onClick = onOpenAccessibility) { Text("Turn on accessibility") }
                }
            }
        }

        StepCard(
            number = 1,
            title = "Safe DNS",
            done = dns.isSafe,
            detail = if (dns.isSafe) "Verified." else if (checkingDns) "Checking…" else dnsHint(dns),
            technical = if (!dns.isSafe && !checkingDns) dns.detail else null
        ) {
            Button(onClick = onOpenNetworkSettings) { Text("Open settings") }
            OutlinedButton(onClick = onVerifyDns, enabled = !checkingDns) {
                Text(if (checkingDns) "Checking…" else "Re-check")
            }
        }

        StepCard(
            number = 2,
            title = "Your promise",
            done = promiseSaved,
            detail = if (promiseSaved) "Saved. You'll retype it to turn protection off." else
                "Write to yourself why you want this protection. To turn it off later, you wait 24 hours and " +
                        "then retype these exact words. You can't change them while protection is on."
        ) {
            PromiseEditor { promiseVersion++ }
        }

        StepCard(
            number = 3,
            title = "Device admin",
            done = adminOn,
            detail = if (adminOn) "Active." else "Stops the app from being uninstalled until you finish both turn-off steps."
        ) {
            Button(onClick = { openAdminPrompt(ctx) }) { Text("Activate device admin") }
        }

        StepCard(
            number = 4,
            title = "Accessibility service",
            done = trackerOn,
            detail = if (trackerOn) "Enabled." else
                "In Accessibility, turn on Persistence Lens Guard (it may be listed under Installed apps). " +
                        "It watches which app is open, reads the text on screen and takes the screenshots, so this is " +
                        "the only permission the scanner needs. Once it is on, " +
                        "other apps send you back here until protection is running.",
            technical = if (trackerOn) null else
                "Switch greyed out? Open this app's App info, tap ⋮, choose “Allow restricted settings”, then try again."
        ) {
            Button(onClick = onOpenAccessibility) { Text("Open accessibility settings") }
        }

        if (hasAutostartStep) {
            StepCard(
                number = 5,
                title = "Autostart",
                done = Autostart.isReady(autostart),
                detail = if (Autostart.isReady(autostart)) "On." else AUTOSTART_NOTE,
                technical = if (Autostart.isReady(autostart)) null else
                    "Also set the battery saver to No restrictions. The Battery button opens it."
            ) { AutostartButtons(autostart) }
        }

        StepCard(
            number = if (hasAutostartStep) 6 else 5,
            title = "Calibration",
            done = calibrated,
            detail = if (!CalibrationStore.hasImages(ctx)) "Built in." else if (calibrated) "Done." else "Runs automatically when you start protection (about a minute)."
        ) {}

        if (cal.running) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(cal.phase.ifEmpty { "Working…" }, style = MaterialTheme.typography.titleSmall)
                    LinearProgressIndicator(
                        progress = if (cal.total > 0) cal.done.toFloat() / cal.total else 0f,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (cal.total > 0) Text("${cal.done} of ${cal.total} images", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else if (cal.summary.isNotEmpty()) {
            Text(
                "${cal.phase}: ${cal.summary}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        StrictCard(now)

        SectionCard("Adult movies (optional)") { MovieSection(now) }

        Button(
            onClick = onStart,
            enabled = ready && !cal.running,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                when {
                    cal.running -> "Calibrating…"
                    !calibrated -> "Calibrate and start protection"
                    else -> "Start protection"
                }
            )
        }
        if (!ready) {
            Text(
                if (hasAutostartStep) "Finish steps 1–5 to continue." else "Finish steps 1–4 to continue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                if (dns.status == DnsStatus.OFFLINE)
                    "Safe DNS can't be verified right now and will be enforced once you're online. " + START_NOTE
                else
                    START_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (armed) TurnOffCard(now)

        if (calibrated && !cal.running && CalibrationStore.hasImages(ctx)) {
            TextButton(onClick = onRecalibrate) { Text("Re-run calibration") }
        }

        TextButton(onClick = { showDiag = !showDiag }) {
            Text(if (showDiag) "Hide diagnostics" else "Show diagnostics")
        }
        if (showDiag) DiagnosticsPanel()
    }
}

private const val AUTOSTART_NOTE =
    "This phone closes apps that may not start by themselves, for example when you clear recent apps. " +
            "Turn on Persistence Lens in the Autostart list, or that switches protection off."

@Composable
private fun AutostartButtons(state: Autostart.State) {
    val ctx = LocalContext.current
    Button(onClick = {
        DnsChecker.isConfiguringDns = true // the setup grant to leave the app, as in the other steps
        open(ctx, *Autostart.pageIntents())
    }) { Text("Autostart") }
    OutlinedButton(onClick = {
        DnsChecker.isConfiguringDns = true
        open(ctx, *Autostart.batteryIntents(ctx))
    }) { Text("Battery") }
    if (state == Autostart.State.UNKNOWN) TextButton(onClick = { Autostart.confirm(ctx) }) { Text("It's on") }
}

@Composable
private fun StepCard(
    number: Int,
    title: String,
    done: Boolean,
    detail: String,
    technical: String? = null,
    actions: @Composable RowScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (done) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (done) "✓" else "$number", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (technical != null) {
                Text(
                    technical,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!done) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Active shell: Status / History / Details
// ------------------------------------------------------------------------------------------------

@Composable
private fun ActiveShell(now: Long, dns: DnsCheckResult, onMinimize: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var showDiag by remember { mutableStateOf(false) }
    val titles = listOf("Status", "History", "Details")

    TabRow(selectedTabIndex = tab) {
        titles.forEachIndexed { i, t ->
            Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
        }
    }
    when (tab) {
        0 -> StatusTab(now, onMinimize)
        1 -> HistoryTab()
        else -> DetailsTab(now, dns, showDiag) { showDiag = it }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun StatusTab(now: Long, onMinimize: () -> Unit) {
    val ctx = LocalContext.current
    val soft = CalibrationStore.getSoftThreshold(ctx)
    val strict = remember(now) { StrictMode.isOn(ctx) }
    val hard = if (strict) StrictRules.SCORE else CalibrationStore.getHardThreshold(ctx)
    val lockouts = LockoutStore.active(ctx)
    val dnsBad = DnsWatchdog.violated
    val lastAt = GuardStatus.lastScanAtMs
    val nextAt = GuardStatus.nextScanAtMs
    val lastLabel = remember(GuardStatus.lastPkg) { GuardEvents.appLabel(ctx, GuardStatus.lastPkg) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (dnsBad) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.primaryContainer
            )
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (dnsBad) "Safe DNS is off" else if (strict) "Strict protection is active" else "Protection is active",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    if (dnsBad) "Most apps are blocked until Private DNS is restored (Settings → Network → Private DNS)."
                    else if (strict) "The screen is checked about every 15 seconds, and every 8 seconds while a video plays."
                    else "The screen is checked about every 30 seconds, and every 15 seconds while a video plays.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        val turnOffPhase = remember(now) { TurnOffGuard.status(ctx).phase }
        if (turnOffPhase == TurnOffLogic.Phase.WAITING || turnOffPhase == TurnOffLogic.Phase.READY) TurnOffCard(now)
        val strictPhase = remember(now) { StrictMode.status(ctx).phase }
        if (strictPhase == TurnOffLogic.Phase.WAITING || strictPhase == TurnOffLogic.Phase.READY) StrictCard(now)

        if (remember(now) { AccessibilityShortcut.isAssigned(ctx) }) {
            SectionCard("Accessibility shortcut") {
                Text(
                    "A shortcut, such as holding both volume keys, can switch protection off without the 24-hour wait. " +
                            "To remove it, finish the turn-off steps, take the shortcut away, then start protection again.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        val autostart = remember(now) { Autostart.state(ctx) }
        if (!Autostart.isReady(autostart)) {
            SectionCard("Autostart is off") {
                Text(AUTOSTART_NOTE, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { AutostartButtons(autostart) }
            }
        }

        SectionCard("Last check") {
            if (lastAt == 0L) {
                Text("No check yet. The first one runs after you open an app.")
            } else {
                val ago = ((now - lastAt) / 1000L).coerceAtLeast(0L)
                Text("$lastLabel · ${GuardStatus.lastVerdict.replaceFirstChar { it.uppercase() }} · $ago s ago")
                Text(
                    "Risk score %.2f (borderline from %.2f, flagged from %.2f)".format(GuardStatus.lastScore, soft, hard),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (nextAt > now) Text("Next check in ${(nextAt - now) / 1000L + 1L} s")
        }

        SectionCard("Confirmed blocks (last app checked)") {
            Text("Confirmed: ${GuardStatus.hardStrikes} of 2   ·   Borderline re-checks: ${GuardStatus.softStrikes}")
            Text(
                "A flag counts only if the next check agrees, or if there are ${if (strict) "two" else "three"} within a minute. Two confirmed blocks within " +
                        "10 minutes lock the app for 10 minutes. Borderline results only make checks more frequent.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard("Locked apps") {
            if (lockouts.isEmpty()) {
                Text("None.")
            } else {
                lockouts.forEach { (pkg, leftMs) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(GuardEvents.appLabel(ctx, pkg))
                        Text(GuardEvents.formatRemaining(leftMs) + " left", fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        Button(onClick = onMinimize, modifier = Modifier.fillMaxWidth()) { Text("Minimize") }
    }
}

@Composable
private fun HistoryTab() {
    val events by GuardEvents.events.collectAsState()
    var onlyBlocks by remember { mutableStateOf(false) }
    val days = remember(events, onlyBlocks) { HistoryLogic.days(events, onlyBlocks, ZoneId.systemDefault()) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !onlyBlocks, onClick = { onlyBlocks = false }, label = { Text("Everything") })
                FilterChip(selected = onlyBlocks, onClick = { onlyBlocks = true }, label = { Text("Blocks only") })
            }
        }
        if (days.isEmpty()) item {
            Text(
                if (onlyBlocks) "Nothing has been blocked yet." else "Nothing yet. Warnings, blocks and changes will appear here.",
                Modifier.fillMaxWidth().padding(24.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        items(days) { DayCard(it) }
    }
}

@Composable
private fun DayCard(day: HistoryDay) {
    val today = LocalDate.now()
    val name = when (day.date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.date.format(DateTimeFormatter.ofPattern("EEEE, MMM d"))
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (day.blocks > 0) Text(
                    "${day.blocks} blocked",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error
                )
            }
            day.rows.forEach { EventRow(it) }
            day.restarts?.let { e ->
                val n = HistoryLogic.count(e)
                Text(
                    "Restarted by itself ${if (n == 1) "once" else "$n times"}, last at ${clock(e.time)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun clock(time: Long): String = android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(time)

@Composable
private fun EventRow(row: HistoryRow) {
    val e = row.event
    val color = when {
        HistoryLogic.isBlock(e) -> MaterialTheme.colorScheme.error
        e.kind == EventKind.WARNING -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.outline
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.padding(top = 7.dp).size(10.dp).background(color, CircleShape))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(e.title, style = MaterialTheme.typography.bodyLarge)
            if (e.detail.isNotEmpty()) Text(
                e.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(clock(e.time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (row.times > 1) Text("${row.times} times", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun DetailsTab(now: Long, dns: DnsCheckResult, showDiag: Boolean, onShowDiag: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val soft = CalibrationStore.getSoftThreshold(ctx)
    val strict = remember(now) { StrictMode.isOn(ctx) }
    val hard = if (strict) StrictRules.SCORE else CalibrationStore.getHardThreshold(ctx)
    val crit = CalibrationStore.getCriticalThreshold(ctx)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("Checks") {
            DetailRow(
                "Safe DNS",
                when {
                    DnsWatchdog.violated -> "OFF"
                    DnsChecker.isDnsVerifiedSafe -> "Verified"
                    dns.isSafe -> "Verified"
                    else -> "Not verified"
                }
            )
            DetailRow("Accessibility service", if (WindowStateTrackerService.isConnected) "On" else "OFF")
            DetailRow("Calibration", if (CalibrationStore.isCalibrated(ctx)) "Done" else "Pending")
            if (remember(now) { OwnerLock.isOwner(ctx) }) {
                DetailRow("Device Owner lock", if (remember(now) { OwnerLock.isOn(ctx) }) "On" else "OFF")
            }
        }

        SectionCard("Limits") {
            DetailRow("Borderline from", "%.2f".format(soft))
            DetailRow("Flagged from", "%.2f".format(hard))
            DetailRow("Immediate lock from", "%.2f".format(crit))
            Text(
                "Derived from calibration images. The borderline limit only affects how soon the next " +
                        "check happens; it never blocks anything. Calibration can only be re-run while protection is off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        StrictCard(now)

        SectionCard("Adult movies") { MovieSection(now) }

        SectionCard("Updates") { UpdateSection(now) }

        SectionCard("How it works") {
            Text(
                "About every 30 seconds (15 while a video plays) Persistence Lens analyses a screenshot with two on-device image models and, " +
                        "when needed, reads text from the screen. The results are combined into one risk score. " +
                        "Borderline scores only trigger quicker re-checks. A flagged score must be seen twice in a row, " +
                        "or three times within a minute, before the app is sent home; two such confirmations within " +
                        "10 minutes lock it for 10 minutes. Strict mode has lower limits, also flags revealing clothes, " +
                        "checks about twice as often and needs only two flags within a minute.",
                style = MaterialTheme.typography.bodyMedium
            )
        }

        TurnOffCard(now)

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Show diagnostics")
            Switch(checked = showDiag, onCheckedChange = onShowDiag)
        }
        if (showDiag) DiagnosticsPanel()
    }
}

@Composable
private fun UpdateSection(now: Long) {
    val ctx = LocalContext.current
    val state by Updater.state.collectAsState()
    val canInstall = remember(now) { Updater.canInstall(ctx) }
    val ready = remember(now, state) { Updater.readyVersion(ctx) }
    DetailRow("Installed version", remember { Updater.currentVersion(ctx) })
    if (!Updater.isConfigured) {
        Text("Automatic updates are not set up in this build.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val s = state
    Text(
        when {
            s is Updater.State.Checking -> "Checking…"
            s is Updater.State.Downloading -> "Downloading version ${s.version}: ${s.progress}"
            s is Updater.State.Installing -> "Installing version ${s.version}…"
            s is Updater.State.Failed -> "Update failed: ${s.reason}"
            ready != null -> "Version $ready is ready to install."
            s is Updater.State.UpToDate -> "You have the newest version."
            else -> "New versions are looked for once a day on Wi-Fi."
        }
    )
    if (!canInstall) {
        Text("Allow this app to install updates, so they can install by themselves.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { ctx.startActivity(Updater.installPermissionIntent(ctx)) }) { Text("Allow updates") }
    }
    if (ready != null) Button(onClick = { Updater.install(ctx) }, enabled = s !is Updater.State.Installing) { Text("Install now") }
    else OutlinedButton(
        onClick = { Updater.check(ctx) },
        enabled = s !is Updater.State.Checking && s !is Updater.State.Downloading
    ) { Text("Check now") }
}
