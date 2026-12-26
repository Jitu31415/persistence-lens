package com.persistencelens.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal fun open(context: Context, vararg intents: Intent) {
    for (intent in intents) {
        try {
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
    Toast.makeText(context, "Couldn't open that screen. Open Settings manually.", Toast.LENGTH_LONG).show()
}

/** Asks Android to activate this app as device admin. */
fun openAdminPrompt(context: Context) {
    DnsChecker.isConfiguringDns = true // same setup grant the other steps use to leave the app
    open(
        context,
        Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, TurnOffGuard.adminComponent(context))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Stops the app from being uninstalled until you finish the 24-hour wait and retype your promise."
            )
    )
}

/** Setup step: the promise that has to be retyped later. */
@Composable
fun PromiseEditor(onSaved: () -> Unit) {
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf(TurnOffGuard.promise(ctx)) }
    val length = TurnOffLogic.normalize(text).length
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Why I want this protection") },
            supportingText = { Text("$length of at least ${TurnOffLogic.MIN_PROMISE_CHARS} characters") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { if (TurnOffGuard.savePromise(ctx, text)) onSaved() },
            enabled = length >= TurnOffLogic.MIN_PROMISE_CHARS
        ) { Text("Save promise") }
    }
}

/** Request, countdown and promise task. [now] ticks once per second. */
@Composable
fun TurnOffCard(now: Long) {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val status = remember(now, version) { TurnOffGuard.status(ctx) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Turn off protection", style = MaterialTheme.typography.titleMedium)
            when (status.phase) {
                TurnOffLogic.Phase.IDLE, TurnOffLogic.Phase.EXPIRED -> {
                    Text(
                        "This takes a 24-hour wait. After that you have 1 hour to retype your promise. " +
                                "Then the app switches its accessibility service off, and you can deactivate " +
                                "device admin and uninstall.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(onClick = { TurnOffGuard.request(ctx); version++ }) { Text("Start the 24-hour wait") }
                }

                TurnOffLogic.Phase.WAITING -> {
                    val minutes = (status.remainingMs + 59_999L) / 60_000L
                    Text("${minutes / 60} h ${minutes % 60} min left", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Opens about ${DateFormat.format("EEE h:mm a", System.currentTimeMillis() + status.remainingMs)}. " +
                                "Time while the phone is switched off isn't counted, and changing the clock has no effect.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = { TurnOffGuard.cancel(ctx); version++ }) { Text("Cancel and stay protected") }
                }

                TurnOffLogic.Phase.READY -> PromiseTask(status.remainingMs) { version++ }
            }
        }
    }
}

@Composable
private fun PromiseTask(remainingMs: Long, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val promise = remember { TurnOffGuard.promise(ctx) }
    var typed by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    Text("Retype your promise. ${(remainingMs + 59_999L) / 60_000L} min left.", style = MaterialTheme.typography.bodyMedium)
    Text(promise, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    OutlinedTextField(
        value = typed,
        onValueChange = { next ->
            if (TurnOffLogic.looksPasted(typed, next)) {
                message = "Pasting is off. Type it yourself."
            } else {
                typed = next
                message = null
            }
        },
        label = { Text("Type it here") },
        supportingText = message?.let { { Text(it) } },
        isError = message != null,
        minLines = 3,
        modifier = Modifier.fillMaxWidth()
    )
    Button(onClick = { TurnOffGuard.cancel(ctx); onChanged() }) { Text("Cancel and stay protected") }
    OutlinedButton(
        onClick = {
            if (!TurnOffGuard.complete(ctx, typed)) message = "That doesn't match your promise exactly."
            onChanged()
        },
        enabled = typed.isNotBlank()
    ) { Text("Turn off protection") }
}

/** Shown after both steps are done. */
@Composable
fun ReleasedCard(now: Long) {
    val ctx = LocalContext.current
    val dpm = remember { ctx.getSystemService(DevicePolicyManager::class.java) }
    val isOwner = remember(now) { OwnerLock.isOwner(ctx) }
    val isAdmin = remember(now) { TurnOffGuard.isAdminActive(ctx) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Protection is turned off", style = MaterialTheme.typography.titleMedium)
            Text(
                "Accessibility is off, so nothing is blocked. To remove the app, deactivate device admin first, " +
                        "then uninstall it. To protect yourself again, complete the steps below.",
                style = MaterialTheme.typography.bodyMedium
            )
            when {
                isOwner -> Button(onClick = {
                    OwnerLock.lift(ctx)
                    @Suppress("DEPRECATION")
                    try {
                        dpm?.clearDeviceOwnerApp(ctx.packageName)
                    } catch (e: SecurityException) {
                        Diag.log("DPM", "clearDeviceOwnerApp failed: ${e.message}")
                    }
                }) { Text("Release device owner") }

                isAdmin -> Button(onClick = {
                    open(
                        ctx,
                        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.DeviceAdminSettings")),
                        Intent(Settings.ACTION_SECURITY_SETTINGS)
                    )
                }) { Text("Open device admin settings") }

                else -> Button(onClick = {
                    open(
                        ctx,
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                    )
                }) { Text("Open app info to uninstall") }
            }
        }
    }
}
