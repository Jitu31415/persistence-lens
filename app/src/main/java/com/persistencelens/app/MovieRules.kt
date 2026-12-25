package com.persistencelens.app

import org.json.JSONObject

/** One film on the block list, under every name it is known by. */
data class Movie(val year: Int, val titles: List<String>)

/** Decides from TMDB's data whether a film is rated for adults because of nudity or sex. */
object MovieRules {
    /** TMDB tags that say the film itself is erotic. */
    val STRONG_TAGS = setOf(
        "softcore", "erotic movie", "erotica", "erotic", "erotic thriller", "sexploitation", "pink film",
        "unsimulated sex", "explicit sex", "hardcore", "pornographic video"
    )

    /** Tags that ordinary films can have too; they only count together with an 18 rating. */
    val WEAK_TAGS = setOf(
        "nudity", "female nudity", "male nudity", "full frontal nudity", "female frontal nudity",
        "male frontal nudity", "sex scene", "graphic sex", "pornography"
    )

    /** Countries whose film ratings come with official reasons in TMDB, and their adult ratings. */
    val COUNTRIES_WITH_REASONS = mapOf(
        "BR" to "18", "DE" to "18", "NL" to "18", "CA" to "18A|R", "FI" to "K-18|18", "TR" to "18+", "ZA" to "18"
    )

    // The reasons are in the country's own language; South Africa uses single letters.
    private val NUDITY = Regex("nud|sex|seks|nackt|alaston|cinsel|erot|^[ns]$", RegexOption.IGNORE_CASE)
    private val VIOLENCE = Regex("viol|gewalt|geweld|väkival|şiddet|horror|^v$", RegexOption.IGNORE_CASE)

    fun isAdultRating(country: String, rating: String): Boolean {
        val r = rating.trim().uppercase()
        return when (country) {
            "US" -> r == "NC-17" || r == "X"
            "IN" -> r == "A"
            "CA" -> r == "18A" || r == "R" || r == "18+"
            "KR" -> "18" in r || "19" in r
            else -> "18" in r
        }
    }

    /** [details] is `/movie/{id}` with release_dates, keywords and alternative_titles appended. */
    fun isBlocked(details: JSONObject): Boolean {
        if (details.optBoolean("adult")) return true
        val tags = details.optJSONObject("keywords")?.optJSONArray("keywords").objects().map { it.optString("name").lowercase() }.toSet()
        val strong = tags.any { it in STRONG_TAGS }
        val tagged = strong || tags.any { it in WEAK_TAGS }

        var restricted = false
        for (country in details.optJSONObject("release_dates")?.optJSONArray("results").objects()) {
            val code = country.optString("iso_3166_1")
            for (release in country.optJSONArray("release_dates").objects()) {
                val rating = release.optString("certification")
                if (code == "US" && rating == "R") restricted = true
                if (!isAdultRating(code, rating)) continue
                if (tagged) return true
                val reasons = release.optJSONArray("descriptors").let { a -> (0 until (a?.length() ?: 0)).map { a!!.optString(it).trim() } }
                if (reasons.any(NUDITY::containsMatchIn) && reasons.none(VIOLENCE::containsMatchIn)) return true
            }
        }
        return restricted && strong
    }

    /** Null when the film has no usable year: without one it can't be told apart from its namesakes. */
    fun toMovie(details: JSONObject): Movie? {
        val year = details.optString("release_date").take(4).toIntOrNull() ?: return null
        val alternatives = details.optJSONObject("alternative_titles")?.optJSONArray("titles").objects().map { it.optString("title") }
        val titles = (listOf(details.optString("title"), details.optString("original_title")) + alternatives)
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { MovieMatcher.normalize(it).length >= 2 }
            .distinctBy { MovieMatcher.normalize(it) }
        return if (titles.isEmpty()) null else Movie(year, titles)
    }

    private fun org.json.JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
