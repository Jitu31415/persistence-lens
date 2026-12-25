package com.persistencelens.app

import java.text.Normalizer

/**
 * Pure rules for turning protection off: a 24-hour wait, then a promise retyped within one hour. Leaving strict
 * mode uses the same timer with 12 hours.
 */
object TurnOffLogic {
    const val WAIT_MS = 24L * 60L * 60L * 1000L
    const val STRICT_WAIT_MS = 12L * 60L * 60L * 1000L
    const val WINDOW_MS = 60L * 60L * 1000L
    const val MIN_PROMISE_CHARS = 60

    private const val MAX_INSERT_CHARS = 30
    private const val MAX_INSERT_WORDS = 2
    private val WHITESPACE = Regex("\\s+")

    enum class Phase { IDLE, WAITING, READY, EXPIRED }

    /**
     * A turn-off request. [countedMs] is the waiting time already credited when the device had been
     * up for [elapsedMs] in boot number [bootCount]. The wall clock is never used, so changing the
     * date or time cannot shorten the wait.
     */
    data class Request(val countedMs: Long, val elapsedMs: Long, val bootCount: Int)

    /** Credits the time since the last checkpoint. Time spent powered off is not counted. */
    fun advance(r: Request, nowElapsedMs: Long, bootCount: Int): Request {
        val sameBoot = r.bootCount == bootCount && nowElapsedMs >= r.elapsedMs
        val passed = if (sameBoot) nowElapsedMs - r.elapsedMs else nowElapsedMs
        return Request(r.countedMs + passed, nowElapsedMs, bootCount)
    }

    fun phase(r: Request?, waitMs: Long = WAIT_MS): Phase = when {
        r == null -> Phase.IDLE
        r.countedMs < waitMs -> Phase.WAITING
        r.countedMs < waitMs + WINDOW_MS -> Phase.READY
        else -> Phase.EXPIRED
    }

    /** Time until the current phase ends; 0 when there is nothing to wait for. */
    fun remainingMs(r: Request?, waitMs: Long = WAIT_MS): Long = when (phase(r, waitMs)) {
        Phase.WAITING -> waitMs - r!!.countedMs
        Phase.READY -> waitMs + WINDOW_MS - r!!.countedMs
        else -> 0L
    }

    /** Extra spaces and line breaks don't matter; everything else must match. */
    fun normalize(s: String): String =
        WHITESPACE.replace(Normalizer.normalize(s, Normalizer.Form.NFC), " ").trim()

    fun isPromiseLongEnough(s: String): Boolean = normalize(s).length >= MIN_PROMISE_CHARS

    fun matches(promise: String, typed: String): Boolean =
        promise.isNotBlank() && normalize(promise) == normalize(typed)

    /** True when one edit inserts more than a keyboard suggestion would, i.e. it was pasted. */
    fun looksPasted(old: String, new: String): Boolean {
        val prefix = old.commonPrefixWith(new).length
        val maxSuffix = minOf(old.length, new.length) - prefix
        val suffix = old.commonSuffixWith(new).length.coerceAtMost(maxSuffix)
        val inserted = new.substring(prefix, new.length - suffix).trim()
        if (inserted.isEmpty()) return false
        return inserted.length > MAX_INSERT_CHARS || inserted.split(WHITESPACE).size > MAX_INSERT_WORDS
    }
}
