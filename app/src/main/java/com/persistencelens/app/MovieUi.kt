package com.persistencelens.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

private const val KEY_PAGE = "https://www.themoviedb.org/settings/api"

/** Setup and status of the film list. [now] makes it refresh every second. */
@Composable
fun MovieSection(now: Long) {
    val ctx = LocalContext.current
    val state by MovieList.state.collectAsState()
    val hasKey = remember(now, state) { MovieList.hasKey(ctx) }
    val builtAt = remember(now, state) { MovieList.builtAt(ctx) }
    val armed = remember(now) { TurnOffGuard.isArmed(ctx) }
    var editing by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { MovieList.load(ctx) }

    val small = MaterialTheme.typography.bodySmall
    val error = state.error
    Text(
        when {
            state.running && state.total > 0 -> "Building the list: ${state.done} of ${state.total} films checked."
            state.running -> "Looking for films…"
            error != null -> "The list couldn't be updated: $error. What was downloaded is kept; it goes on by itself on Wi-Fi."
            MovieList.size > 0 -> "${MovieList.size} films are blocked. List from ${DateFormat.getDateFormat(ctx).format(builtAt)}."
            hasKey -> "The list downloads on Wi-Fi."
            else -> "Blocks films that are rated for adults because of nudity, by title and year. It needs your own free TMDB key."
        },
        style = MaterialTheme.typography.bodyMedium
    )
    if (state.running) {
        if (state.total > 0) LinearProgressIndicator(progress = state.done.toFloat() / state.total, modifier = Modifier.fillMaxWidth())
        Text("The first list can take a while. You can leave the app; it continues where it stopped.", style = small)
    }

    if (!hasKey || editing) {
        val valid = MovieList.looksLikeKey(key)
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            label = { Text("TMDB API key") },
            isError = key.isNotBlank() && !valid,
            supportingText = { Text(if (key.isNotBlank() && !valid) "This doesn't look like a TMDB key." else "It stays on this phone.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { MovieList.saveKey(ctx, key); key = ""; editing = false }, enabled = valid && !state.running) { Text("Save key") }
            OutlinedButton(onClick = {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE)))
                } catch (_: ActivityNotFoundException) {
                }
            }) { Text("Get a key") }
        }
    } else if (!state.running) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { MovieList.refresh(ctx) }) { Text(if (MovieList.size > 0) "Update list" else "Download list") }
            TextButton(onClick = { editing = true }) { Text("Change key") }
            if (!armed) TextButton(onClick = { MovieList.remove(ctx) }) { Text("Remove") }
        }
    }

    Image(painterResource(R.drawable.tmdb_logo), contentDescription = "TMDB")
    Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", style = small)
}
