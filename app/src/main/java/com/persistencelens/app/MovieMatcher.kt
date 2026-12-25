package com.persistencelens.app

import java.text.Normalizer
import kotlin.math.abs

/**
 * Finds a film from the block list on the screen. A title alone is never enough, because many harmless
 * films and pages share it: the release year has to be there too, and lists of films are left alone.
 */
class MovieMatcher(movies: List<Movie>) {
    private class Entry(val year: Int, val display: String)

    private val byTitle = HashMap<String, MutableList<Entry>>()

    val size = movies.size

    init {
        for (m in movies) for (t in m.titles) byTitle.getOrPut(normalize(t)) { ArrayList(1) }.add(Entry(m.year, m.titles.first()))
    }

    /** [pageTitle] is the title of a web page, empty in other apps. [texts] are the separate texts on screen. */
    fun find(pageTitle: String, texts: List<String>): String? {
        if (byTitle.isEmpty()) return null
        if (pageTitle.isNotBlank()) {
            // A web page says in its title what it is about. Other films on it are only suggestions.
            titleWithYear(pageTitle)?.let { return it }
            val years = loneYears(texts)
            return if (years.size == 1) segments(pageTitle).firstNotNullOfOrNull { titleAlone(it, years.first()) } else null
        }
        if (texts.count { YEAR_AFTER_TITLE.containsMatchIn(it) } <= 1) {
            texts.firstNotNullOfOrNull { if (it.length <= MAX_TEXT) titleWithYear(it) else null }?.let { return it }
        }
        val years = loneYears(texts)
        if (years.size != 1) return null
        return texts.firstNotNullOfOrNull { if (it.length <= MAX_TEXT) titleAlone(normalize(it).split(' '), years.first()) else null }
    }

    /** "Watch Some Title (2013) online": the words before the year, minus filler, must be exactly a title. */
    private fun titleWithYear(text: String): String? {
        for (words in segments(text)) {
            for ((i, word) in words.withIndex()) {
                if (i == 0) continue
                val year = asYear(word) ?: continue
                var end = i
                while (end > 0) {
                    var start = 0
                    while (start < end) {
                        val title = words.subList(start, end).joinToString(" ")
                        // Sites are sometimes a year off; that is only safe for longer titles.
                        val slack = if (end - start >= 2) 1 else 0
                        byTitle[title]?.firstOrNull { abs(it.year - year) <= slack }?.let { return it.display }
                        if (words[start] !in FILLER) break
                        start++
                    }
                    if (words[end - 1] !in FILLER_BEFORE_YEAR) break
                    end--
                }
            }
        }
        return null
    }

    /** A title without a year next to it. Too common for short titles, so those are skipped. */
    private fun titleAlone(words: List<String>, year: Int): String? {
        val core = words.dropWhile { it in FILLER }.dropLastWhile { it in FILLER }
        for (w in listOf(words, core)) {
            val title = w.joinToString(" ")
            if (w.size < 2 || title.length < 8) continue
            byTitle[title]?.firstOrNull { it.year == year }?.let { return it.display }
        }
        return null
    }

    private fun segments(text: String): List<List<String>> =
        (listOf(text) + text.split(SEPARATOR)).map(::normalize).distinct().filter { it.isNotEmpty() }.map { it.split(' ') }

    /** Years that stand by themselves or in a short line of facts such as "2013 · 18+ · 2h 59m". */
    private fun loneYears(texts: List<String>): Set<Int> =
        texts.filter { it.length <= 40 }.flatMap { normalize(it).split(' ').take(4) }.mapNotNull(::asYear).toSet()

    companion object {
        private const val MAX_TEXT = 120
        private val SEPARATOR = Regex("\\s[|\\-–—•·»:]\\s|\\|")
        private val YEAR_AFTER_TITLE = Regex("\\p{L}.*\\b(19|20)\\d\\d\\b")
        private val MARKS = Regex("\\p{Mn}+")
        private val APOSTROPHES = Regex("['’`´]")
        private val OTHER = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val FILLER = setOf(
            "watch", "stream", "streaming", "download", "full", "movie", "movies", "film", "online", "free", "hd", "4k",
            "720p", "1080p", "official", "trailer", "play", "now", "in", "english", "hindi", "bangla", "dubbed", "subbed",
            "uncut", "unrated", "18", "a"
        )

        // Shorter on purpose: "love in 2015" is not the film Love.
        private val FILLER_BEFORE_YEAR = setOf("full", "movie", "film", "hd", "uncut", "unrated", "online")

        /** Same form for screen text and titles: lower case, no Latin accents, no punctuation. */
        fun normalize(s: String): String {
            val plain = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD).let { d ->
                // Vowel signs of Indic scripts are marks too and must stay; only accents on Latin letters go.
                if (d.any { it.code in 0x0900..0x0DFF }) Normalizer.normalize(s, Normalizer.Form.NFC).filterNot { it.code in 0x0300..0x036F } else d
            }) { m -> if (m.value.any { it.code in 0x0900..0x0DFF }) m.value else "" }
            return OTHER.replace(APOSTROPHES.replace(plain, "").replace("&", " and ").lowercase(), " ").trim()
        }

        private fun asYear(word: String): Int? = word.takeIf { it.length == 4 }?.toIntOrNull()?.takeIf { it in 1900..2099 }
    }
}
