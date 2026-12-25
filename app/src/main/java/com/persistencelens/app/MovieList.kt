package com.persistencelens.app

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The films to block, kept on the phone and refreshed from TMDB once a month on Wi-Fi. Off until the user
 * enters a TMDB key. TMDB allows keeping its data for six months at most, so an older list is dropped.
 */
object MovieList {
    private const val PREFS = "Movies"
    private const val KEY_TOKEN = "tmdb_key"
    private const val KEY_BUILT_AT = "built_at"
    private const val KEY_TRIED_AT = "tried_at"
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val REFRESH_MS = 30L * DAY_MS
    private const val MAX_AGE_MS = 180L * DAY_MS
    private const val RETRY_MS = 60L * 60L * 1000L
    private const val RETRY_NETWORK_MS = 5L * 60L * 1000L

    data class State(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    @Volatile
    private var matcher: MovieMatcher? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun listFile(context: Context) = File(context.filesDir, "movies.tsv")
    private fun progressFile(context: Context) = File(context.filesDir, "movies.part")

    private fun clearProgress(context: Context) {
        progressFile(context).delete()
        MovieListBuilder.idsFile(progressFile(context)).delete()
    }

    fun hasKey(context: Context): Boolean = !prefs(context).getString(KEY_TOKEN, null).isNullOrBlank()

    /** Number of films on the list; 0 until the first download is complete. */
    val size: Int get() = matcher?.size ?: 0

    fun builtAt(context: Context): Long = prefs(context).getLong(KEY_BUILT_AT, 0L)

    /** Accepts TMDB's short API key as well as its long read access token. */
    fun looksLikeKey(text: String): Boolean = Regex("[0-9a-fA-F]{32}|[\\w-]{20,}\\.[\\w-]{20,}\\.[\\w-]{20,}").matches(text.trim())

    fun saveKey(context: Context, key: String) {
        prefs(context).edit { putString(KEY_TOKEN, key.trim()).remove(KEY_TRIED_AT) }
        refresh(context)
    }

    /** Switches the film list off. Not possible while protection is armed, or it would be an easy way around it. */
    fun remove(context: Context) {
        if (TurnOffGuard.isArmed(context)) return
        prefs(context).edit { clear() }
        listFile(context).delete()
        clearProgress(context)
        matcher = null
        _state.value = State()
    }

    /** Loads the stored list. Called when the service or the app starts. */
    fun load(context: Context) {
        if (matcher != null) return
        val app = context.applicationContext
        scope.launch {
            val file = listFile(app)
            if (!file.exists()) return@launch
            if (System.currentTimeMillis() - builtAt(app) > MAX_AGE_MS) {
                file.delete()
                return@launch
            }
            matcher = MovieMatcher(file.readLines().mapNotNull { MovieListBuilder.decode(it)?.second })
        }
    }

    /** Called every minute by the service. */
    fun tick(context: Context) {
        if (busy.get()) return
        val now = System.currentTimeMillis()
        val p = prefs(context)
        val built = p.getLong(KEY_BUILT_AT, 0L)
        if (built != 0L && now - built > MAX_AGE_MS && matcher != null) {
            listFile(context).delete()
            matcher = null
        }
        if (!hasKey(context)) return
        val tried = p.getLong(KEY_TRIED_AT, 0L)
        if (now - built in 0 until REFRESH_MS || now - tried in 0 until RETRY_MS) return
        if (context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false) return
        refresh(context)
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        val key = prefs(app).getString(KEY_TOKEN, null) ?: return
        if (!busy.compareAndSet(false, true)) return
        prefs(app).edit { putLong(KEY_TRIED_AT, System.currentTimeMillis()) }
        _state.value = State(running = true)
        scope.launch {
            try {
                // Answers kept from a build that was cut off long ago may be out of date.
                val started = MovieListBuilder.idsFile(progressFile(app)).lastModified()
                if (System.currentTimeMillis() - started > 7 * DAY_MS) clearProgress(app)
                val movies = MovieListBuilder(
                    key, progressFile(app),
                    shouldStop = { !hasKey(app) },
                    onProgress = { done, total -> _state.value = State(true, done, total) }
                ).build()
                if (movies.isEmpty()) throw java.io.IOException("TMDB returned no films")
                val part = File(app.filesDir, "movies.new")
                part.writeText(movies.withIndex().joinToString("\n") { MovieListBuilder.encode(it.index, it.value) })
                if (!part.renameTo(listFile(app))) throw java.io.IOException("The list couldn't be saved")
                clearProgress(app)
                prefs(app).edit { putLong(KEY_BUILT_AT, System.currentTimeMillis()) }
                matcher = MovieMatcher(movies)
                _state.value = State()
                GuardEvents.add(EventKind.SYSTEM, "Movie list updated", "${movies.size} films rated for adults because of nudity.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("MOV", "list failed: ${e::class.simpleName}: ${e.message} (${e.cause})")
                // A bad connection is often over soon, and the next try continues where this one stopped.
                if (e !is MovieListBuilder.BadKeyException) {
                    prefs(app).edit { putLong(KEY_TRIED_AT, System.currentTimeMillis() - RETRY_MS + RETRY_NETWORK_MS) }
                }
                _state.value = State(error = e.message ?: "The download failed")
            } finally {
                busy.set(false)
            }
        }
    }

    /** The film on this screen that is on the list, if any. */
    fun find(screen: ScreenText): String? = matcher?.find(screen.pageTitle, screen.lines)
}
