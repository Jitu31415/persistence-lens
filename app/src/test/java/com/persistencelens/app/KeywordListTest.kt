package com.persistencelens.app

import java.io.File
import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs the shipped word lists through the real matcher. */
class KeywordListTest {
    private val explicitText = File("src/main/assets/keywords_explicit.txt").readText()
    private val ambiguousText = File("src/main/assets/keywords_ambiguous.txt").readText()
    private val scorer = KeywordScorer.fromText(explicitText, ambiguousText)

    private fun terms(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    @Test
    fun everyListedWordIsFound() {
        assertEquals(emptyList<String>(), terms(explicitText).filter { scorer.evaluate(it).explicitCount == 0 })
        assertEquals(emptyList<String>(), terms(ambiguousText).filter { scorer.evaluate(it).ambiguousCount == 0 })
    }

    @Test
    fun banglaIsFoundInBothUnicodeForms() {
        for (form in listOf(Normalizer.Form.NFC, Normalizer.Form.NFD)) {
            assertEquals(emptyList<String>(), terms(explicitText)
                .filter { scorer.evaluate(Normalizer.normalize(it, form)).explicitCount == 0 })
        }
    }

    @Test
    fun ordinaryWordsThatLookSimilarAreLeftAlone() {
        val ordinary = listOf(
            "গুদাম", "গুদামের", "দাম বাড়া", "ধোনি", "চোদ্দ", "পর্ণমোচী", "চটি জুতা", "নুডলস", "ধন", "মাল", "দুধ",
            "নদীর সঙ্গম", "যৌন শিক্ষা", "সহবাস", "স্তন ক্যান্সার", "হস্তমৈথুন", "বীর্য",
            "Sussex", "analysis", "cockpit", "glory hole spillway", "The Gift of the Magi", "chudi", "dhon", "choti"
        )
        val wrong = ordinary.filter { val e = scorer.evaluate(it); e.explicitCount + e.ambiguousCount > 0 }
        assertEquals(emptyList<String>(), wrong)
    }
}
