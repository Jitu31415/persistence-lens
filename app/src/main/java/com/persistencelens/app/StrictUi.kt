package com.persistencelens.app

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Switches strict mode on, and off again after the 12-hour wait. [now] ticks once per second. */
@Composable
fun StrictCard(now: Long) {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val on = remember(now, version) { StrictMode.isOn(ctx) }
    val armed = remember(now, version) { TurnOffGuard.isArmed(ctx) }
    val status = remember(now, version) { StrictMode.status(ctx) }
    val body = MaterialTheme.typography.bodyMedium

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (on) "Strict mode is on" else "Strict mode (optional)", style = MaterialTheme.typography.titleMedium)
            when {
                !on -> {
                    Text(
                        "For religious use, or if you'd rather have a harmless screen closed now and then than miss " +
                                "something. It also blocks underwear, swimwear, other revealing clothes and hentai, and checks more " +
                                "often. Expect a few wrong blocks a day, and more battery use.",
                        style = body
                    )
                    Text("Once protection has started, leaving strict mode takes a 12-hour wait.", style = body)
                    OutlinedButton(onClick = { StrictMode.switchOn(ctx); version++ }) { Text("Turn on strict mode") }
                }

                !armed -> {
                    Text("Once protection has started, leaving strict mode takes a 12-hour wait.", style = body)
                    OutlinedButton(onClick = { StrictMode.switchOff(ctx); version++ }) { Text("Turn off strict mode") }
                }

                status.phase == TurnOffLogic.Phase.WAITING -> {
                    val minutes = (status.remainingMs + 59_999L) / 60_000L
                    Text("${minutes / 60} h ${minutes % 60} min left", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "You can leave strict mode from about ${DateFormat.format("EEE h:mm a", System.currentTimeMillis() + status.remainingMs)}. " +
                                "Time while the phone is switched off isn't counted, and changing the clock has no effect.",
                        style = body
                    )
                    Button(onClick = { StrictMode.cancel(ctx); version++ }) { Text("Cancel and stay strict") }
                }

                status.phase == TurnOffLogic.Phase.READY -> {
                    Text("The wait is over. You have ${(status.remainingMs + 59_999L) / 60_000L} min to leave strict mode.", style = body)
                    Button(onClick = { StrictMode.cancel(ctx); version++ }) { Text("Stay strict") }
                    OutlinedButton(onClick = { StrictMode.switchOff(ctx); version++ }) { Text("Turn off strict mode") }
                }

                else -> {
                    Text("Leaving it takes a 12-hour wait. Normal protection stays on after that.", style = body)
                    OutlinedButton(onClick = { StrictMode.request(ctx); version++ }) { Text("Start the 12-hour wait") }
                }
            }
        }
    }
}
