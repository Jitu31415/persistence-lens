package com.persistencelens.app

import android.content.Context
import android.util.Log
import java.io.IOException
import java.text.Normalizer
import kotlin.math.exp

data class KeywordEvaluation(
    val weightedScore: Float,
    val explicitCount: Int,
    val ambiguousCount: Int,
    val matchedExplicitWords: List<String>
)

class KeywordScorer private constructor(
    private val explicit: Regex?,
    private val ambiguous: Regex?
) {
    fun evaluate(raw: String): KeywordEvaluation {
        if (raw.isBlank()) {
            return KeywordEvaluation(
                weightedScore = 0f,
                explicitCount = 0,
                ambiguousCount = 0,
                matchedExplicitWords = emptyList()
            )
        }
        val text = normalize(raw)
        val explicitMatches = explicit?.findAll(text)?.map { it.value }?.toList().orEmpty()
        val ambiguousCount = ambiguous?.findAll(text)?.count() ?: 0
        val explicitCount = explicitMatches.size
        val weightedScore = explicitCount * W_EXPLICIT + ambiguousCount * W_AMBIGUOUS
        return KeywordEvaluation(
            weightedScore = weightedScore,
            explicitCount = explicitCount,
            ambiguousCount = ambiguousCount,
            matchedExplicitWords = explicitMatches.distinct()
        )
    }

    /** Raw weighted match count; 0 for blank input. */
    fun score(raw: String): Float = evaluate(raw).weightedScore

    companion object {
        private const val TAG = "KeywordMatrix"

        const val W_EXPLICIT = 1.0f
        const val W_AMBIGUOUS = 0.1f

        /** Saturation scale for [toFeature]: 3 explicit hits -> 0.63, 5 -> 0.81, 10 -> 0.96. */
        private const val TEXT_K = 3.0f

        // Explicit character class instead of \w: in java.util.regex \w is ASCII-only by default,
        // and Indic vowel signs and viramas are \p{M}, so they must count as word characters.
        private const val WORD = """[\p{L}\p{M}\p{N}_]"""
        private val ZERO_WIDTH = Regex("[\u200B-\u200D\u2060\uFEFF]")

        /** Applied to both OCR text and keyword lists so they compare equal. */
        fun normalize(s: String): String =
            ZERO_WIDTH.replace(Normalizer.normalize(s, Normalizer.Form.NFKC), "")

        /** Monotone map of the raw score onto [0, 1), so the text term sits on the scale of the other features. */
        fun toFeature(score: Float): Float = 1f - exp(-score / TEXT_K)

        fun fromAssets(context: Context): KeywordScorer {
            val explicit = compile(readTerms(context, "keywords_explicit.txt"))
            val ambiguous = compile(readTerms(context, "keywords_ambiguous.txt"))
            if (explicit == null && ambiguous == null) {
                Log.w(TAG, "No keywords loaded; the text feature will always be 0.")
            }
            return KeywordScorer(explicit, ambiguous)
        }

        private fun readTerms(context: Context, name: String): List<String> = try {
            context.assets.open(name).bufferedReader(Charsets.UTF_8).useLines { lines ->
                parse(lines)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Missing asset $name: ${e.message}")
            emptyList()
        }

        private fun parse(lines: Sequence<String>): List<String> =
            lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

        /** The same scorer from the text of the two lists, for tests. */
        internal fun fromText(explicit: String, ambiguous: String): KeywordScorer =
            KeywordScorer(compile(parse(explicit.lineSequence())), compile(parse(ambiguous.lineSequence())))

        private fun compile(terms: List<String>): Regex? {
            val alternation = terms.map(::normalize).filter { it.isNotBlank() }.distinct()
                .sortedByDescending { it.length }
                .joinToString("|") { Regex.escape(it) }
            if (alternation.isEmpty()) return null
            return Regex("(?<!$WORD)(?:$alternation)(?!$WORD)", RegexOption.IGNORE_CASE)
        }
    }
}