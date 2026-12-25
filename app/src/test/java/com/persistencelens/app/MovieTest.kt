package com.persistencelens.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class MovieTest {
    private val matcher = MovieMatcher(
        listOf(
            Movie(2013, listOf("Sample Night Story", "Ночная история", "রাতের গল্প")),
            Movie(2015, listOf("Love")),
            Movie(2010, listOf("A Quiet Film")),
            Movie(2004, listOf("Été à l'Ombre"))
        )
    )

    private fun page(title: String, vararg texts: String) = matcher.find(title, texts.toList())
    private fun app(vararg texts: String) = matcher.find("", texts.toList())

    @Test
    fun findsAFilmByTitleAndYear() {
        for (t in listOf(
            "Sample Night Story (2013) - IMDb", "Watch Sample Night Story 2013 Full Movie Online Free HD", "Sample Night Story Full Movie (2013)",
            "Sample.Night.Story.2013.1080p.BluRay.mkv", "SomeSite | Sample Night Story (2014)", "রাতের গল্প (2013)", "Love (2015) | Site"
        )) assertTrue(t, page(t) != null)
        assertEquals("Été à l'Ombre", page("Ete a l’ombre (2004)"))
        assertEquals("A Quiet Film", app("A Quiet Film (2010)"))
        assertEquals("Sample Night Story", app("Sample Night Story", "2013 · 18+ · 2h 59m", "Play"))
        assertEquals("Sample Night Story", page("Sample Night Story | Site", "2013"))
    }

    @Test
    fun leavesOtherScreensAlone() {
        for (t in listOf(
            "Endless Love (2015)", "Love (1998)", "What I love in 2015", "Love in 2015", "Best films of 2013", "Sample Night Story", "Sample Night Story (1987)",
            "The Making of Sample Night Story (2013)", ""
        )) assertNull(t, page(t))
        assertNull(app("Love", "2015", "Photos"))
        assertNull("a list of films", app("Sample Night Story (2013)", "Another Film (2012)", "Third Film (2011)"))
        assertNull("only a suggestion on the page", page("Another Film (2012) | Site", "Sample Night Story (2013)", "2013"))
        assertNull(app("Sample Night Story", "2013", "2019"))
    }

    private fun film(adult: Boolean = false, tags: List<String> = emptyList(), vararg ratings: Triple<String, String, String>) = JSONObject(
        """{"id":1,"adult":$adult,"title":"T One","original_title":"O One","release_date":"2013-05-01",
            "keywords":{"keywords":[${tags.joinToString { """{"id":1,"name":"$it"}""" }}]},
            "alternative_titles":{"titles":[{"iso_3166_1":"DE","title":"Alt One","type":""},{"title":"t one"}]},
            "release_dates":{"results":[${ratings.joinToString { (c, r, d) ->
            """{"iso_3166_1":"$c","release_dates":[{"certification":"$r","descriptors":[${if (d.isEmpty()) "" else d.split(',').joinToString { "\"$it\"" }}]}]}"""
        }}]}}"""
    )

    @Test
    fun blocksOnlyAdultRatingsWithNudity() {
        assertTrue(MovieRules.isBlocked(film(adult = true)))
        assertTrue(MovieRules.isBlocked(film(false, listOf("female nudity"), Triple("GB", "18", ""))))
        assertTrue(MovieRules.isBlocked(film(false, listOf("erotic thriller"), Triple("US", "R", ""))))
        assertTrue(MovieRules.isBlocked(film(false, emptyList(), Triple("BR", "18", "Nudez,Drogas"))))
        assertFalse("violence", MovieRules.isBlocked(film(false, emptyList(), Triple("BR", "18", "Violência Extrema,Nudez"))))
        assertFalse("no reason known", MovieRules.isBlocked(film(false, emptyList(), Triple("DE", "18", ""))))
        assertFalse("not rated adult", MovieRules.isBlocked(film(false, listOf("female nudity"), Triple("US", "R", ""), Triple("GB", "15", ""))))
        assertFalse(MovieRules.isBlocked(film(false, emptyList(), Triple("BR", "14", "Nudez"))))
        assertEquals(Movie(2013, listOf("T One", "O One", "Alt One")), MovieRules.toMovie(film()))
    }

    /** A small stand-in for TMDB, because the real one needs the user's key. */
    private fun withServer(answer: (path: String, query: Map<String, String>) -> Pair<Int, String>, block: (String) -> Unit) {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    s.use {
                        val input = it.getInputStream().bufferedReader()
                        val target = input.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val query = target.substringAfter('?', "").split('&').filter { p -> '=' in p }
                            .associate { p -> p.substringBefore('=') to URLDecoder.decode(p.substringAfter('='), "UTF-8") }
                        val (code, body) = answer(target.substringBefore('?'), query)
                        val bytes = body.toByteArray()
                        it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nRetry-After: 0\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
                    }
                }
            }
        }
        server.use { block("http://127.0.0.1:${it.localPort}/3") }
    }

    @Test
    fun buildsTheListAndContinuesAfterAStop() {
        val part = File.createTempFile("movies", ".part").apply { delete() }
        val loads = AtomicInteger()
        val busyOnce = AtomicInteger()
        var stop = false
        withServer({ path, q ->
            when {
                path.endsWith("/search/keyword") -> 200 to """{"results":[{"id":7,"name":"${q["query"]}"}]}"""
                path.endsWith("/discover/movie") && q.containsKey("with_keywords") -> {
                    val page = q["page"]!!.toInt()
                    200 to """{"page":$page,"total_pages":3,"results":[${(1..20).joinToString { """{"id":${(page - 1) * 20 + it}}""" }}]}"""
                }
                path.endsWith("/discover/movie") -> 200 to """{"page":1,"total_pages":1,"results":[]}"""
                busyOnce.getAndIncrement() == 0 -> 429 to "{}"
                else -> {
                    if (loads.incrementAndGet() == 40) stop = true
                    val id = path.substringAfterLast('/').toInt()
                    200 to film(adult = id % 2 == 0).put("title", "Film $id").toString()
                }
            }
        }) { base ->
            val key = "0".repeat(32)
            assertThrows(MovieListBuilder.StoppedException::class.java) { MovieListBuilder(key, part, listOf(base), { stop }).build() }
            stop = false
            val list = MovieListBuilder(key, part, listOf(base)).build()
            assertEquals(30, list.size)
            assertEquals("Film 2", list.first().titles.first())
            assertEquals("no film is asked for twice", 60, loads.get())
        }
        part.delete()
        MovieListBuilder.idsFile(part).delete()
        withServer({ _, _ -> 401 to "{}" }) { base ->
            assertThrows(MovieListBuilder.BadKeyException::class.java) { MovieListBuilder("x.y.z", part, listOf(base)).build() }
        }
    }

    @Test
    fun survivesTimeoutsAndAnAddressThatNeverAnswers() {
        val part = File.createTempFile("movies", ".part").apply { delete() }
        val searches = AtomicInteger()
        val slow = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        var broken = true
        val answer = { path: String, q: Map<String, String> ->
            when {
                path.endsWith("/search/keyword") -> 200 to """{"results":[{"id":7,"name":"${q["query"]}"}]}"""
                path.endsWith("/discover/movie") -> {
                    searches.incrementAndGet()
                    200 to """{"page":1,"total_pages":1,"results":[${(1..20).joinToString { """{"id":$it}""" }}]}"""
                }
                else -> {
                    // Every film times out once, and film 20 always does until the network is back.
                    if (slow.add(path) || broken && path.endsWith("/20")) Thread.sleep(1_200L)
                    200 to film(adult = true).put("title", "Film ${path.substringAfterLast('/')}").toString()
                }
            }
        }
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { silent -> // accepts, but never answers
            withServer(answer) { base ->
                val bases = listOf("http://127.0.0.1:${silent.localPort}/3", base)
                fun build() = MovieListBuilder("0".repeat(32), part, listOf(bases[1], bases[1]), timeoutMs = 400, firstWaitMs = 1L).build()
                assertEquals("a dead address is left for the other one", 20,
                    MovieListBuilder("0".repeat(32), File(part.path + "x"), bases, timeoutMs = 400, firstWaitMs = 1L).also { broken = false }.build().size)
                broken = true
                assertThrows(java.io.IOException::class.java) { build() }
                assertEquals("the films that did arrive are kept", 19, part.readLines().size)
                broken = false
                val before = searches.get()
                assertEquals(20, build().size)
                assertEquals("the search isn't repeated", before, searches.get())
            }
        }
        listOf(part, File(part.path + "x")).forEach { it.delete(); MovieListBuilder.idsFile(it).delete() }
    }
}
