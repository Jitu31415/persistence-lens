package com.persistencelens.app

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Builds the film list from TMDB with the user's own key. It asks only for whole categories of films;
 * nothing about the user or the screen is sent. Progress is kept in [progress], so a build that was cut
 * off continues where it stopped.
 */
class MovieListBuilder(
    private val key: String,
    private val progress: File,
    private val base: String = "https://api.themoviedb.org/3",
    private val shouldStop: () -> Boolean = { false },
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
) {
    class BadKeyException : IOException("TMDB doesn't accept this key")
    class StoppedException : IOException("Stopped")

    fun build(): List<Movie> {
        val ids = candidates()
        val done = LinkedHashMap<Int, Movie?>()
        if (progress.exists()) progress.forEachLine { line -> decode(line)?.let { done[it.first] = it.second } }
        val todo = ids.filter { it !in done }
        onProgress(ids.size - todo.size, ids.size)

        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            for (batch in todo.chunked(BATCH)) {
                if (shouldStop()) throw StoppedException()
                val results = pool.invokeAll(batch.map { id -> Callable { id to load(id) } }).map {
                    try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                }
                progress.appendText(results.joinToString("") { encode(it.first, it.second) + "\n" })
                done.putAll(results)
                onProgress(ids.count { it in done }, ids.size)
            }
        } finally {
            pool.shutdownNow()
        }
        return ids.mapNotNull { done[it] }
    }

    private fun candidates(): List<Int> {
        val tags = (MovieRules.STRONG_TAGS + MovieRules.WEAK_TAGS).mapNotNull(::tagId)
        val ids = LinkedHashSet<Int>()
        if (tags.isNotEmpty()) discover(ids, "with_keywords" to tags.joinToString("|"), "vote_count.gte" to "3", "include_adult" to "true")
        for ((country, ratings) in MovieRules.COUNTRIES_WITH_REASONS) {
            for (rating in ratings.split('|')) {
                discover(ids, "certification_country" to country, "certification" to rating, "vote_count.gte" to "50")
            }
        }
        return ids.take(MAX_FILMS)
    }

    private fun tagId(name: String): Int? {
        val results = get("/search/keyword", "query" to name)?.optJSONArray("results") ?: return null
        return (0 until results.length()).map { results.getJSONObject(it) }
            .firstOrNull { it.optString("name").equals(name, ignoreCase = true) }?.getInt("id")
    }

    private fun discover(into: MutableSet<Int>, vararg query: Pair<String, String>) {
        var page = 1
        while (page <= MAX_PAGES && into.size < MAX_FILMS) {
            if (shouldStop()) throw StoppedException()
            val answer = get("/discover/movie", *query, "sort_by" to "vote_count.desc", "page" to "$page") ?: return
            val results = answer.optJSONArray("results") ?: return
            for (i in 0 until results.length()) into.add(results.getJSONObject(i).getInt("id"))
            if (results.length() == 0 || page >= answer.optInt("total_pages")) return
            page++
        }
    }

    /** Null when the film isn't one to block. */
    private fun load(id: Int): Movie? {
        val details = get("/movie/$id", "append_to_response" to "release_dates,keywords,alternative_titles") ?: return null
        return if (MovieRules.isBlocked(details)) MovieRules.toMovie(details) else null
    }

    /** Null for "not found". Waits and tries again when TMDB is busy. */
    private fun get(path: String, vararg query: Pair<String, String>): JSONObject? {
        // TMDB hands out two kinds: a short key that goes into the address and a long token for the header.
        val isShortKey = key.length == 32
        val params = query.toList() + if (isShortKey) listOf("api_key" to key) else emptyList()
        val url = URL("$base$path?" + params.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" })
        var wait = 1_000L
        repeat(ATTEMPTS) { attempt ->
            val c = url.openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("Accept", "application/json")
                if (!isShortKey) c.setRequestProperty("Authorization", "Bearer $key")
                when (val code = c.responseCode) {
                    200 -> return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    401, 403 -> throw BadKeyException()
                    404 -> return null
                    429, 500, 502, 503, 504 -> {
                        if (attempt == ATTEMPTS - 1) throw IOException("TMDB answered with code $code")
                        Thread.sleep((c.getHeaderField("Retry-After")?.toLongOrNull()?.times(1_000L) ?: wait).coerceAtMost(30_000L))
                        wait *= 2
                    }
                    else -> throw IOException("TMDB answered with code $code")
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("TMDB is busy")
    }

    companion object {
        private const val THREADS = 4
        private const val BATCH = 40
        private const val ATTEMPTS = 4
        private const val MAX_PAGES = 500
        private const val MAX_FILMS = 15_000

        /** One line per film that was looked at: id, year and titles, or just the id when it isn't blocked. */
        fun encode(id: Int, m: Movie?): String = if (m == null) "$id" else "$id\t${m.year}\t${m.titles.joinToString("\t")}"

        fun decode(line: String): Pair<Int, Movie?>? {
            val p = line.split('\t')
            val id = p[0].toIntOrNull() ?: return null
            if (p.size == 1) return id to null
            val year = p[1].toIntOrNull() ?: return null
            return if (p.size < 3) null else id to Movie(year, p.drop(2))
        }
    }
}
