package com.ultron.assistant

import android.os.Build

/**
 * Normalises speech text so Hindi (Devanagari) and Hinglish (Roman) can be matched
 * against contact names and app labels: "राहुल" -> "rahula", "Rahul" -> "rahul".
 */
object TextNorm {
    private val translit: Any? by lazy {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.icu.text.Transliterator.getInstance("Devanagari-Latin; Latin-ASCII; Lower")
            } catch (e: Exception) {
                null
            }
        } else null
    }

    fun hasDevanagari(s: String) = s.any { it in 'ऀ'..'ॿ' }

    fun norm(s: String): String {
        var t = s
        if (hasDevanagari(t) && Build.VERSION.SDK_INT >= 29) {
            val tr = translit as? android.icu.text.Transliterator
            if (tr != null) t = tr.transliterate(t)
        }
        return t.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** Consonant skeleton – makes "rahula"/"rahul", "imstagrama"/"instagram" look alike. */
    private fun squash(s: String): String {
        val n = s.replace(" ", "").replace('m', 'n').replace('w', 'v')
        if (n.isEmpty()) return n
        return n.first() + n.drop(1).filter { it !in "aeiouyh" }
            .fold(StringBuilder()) { sb, c -> if (sb.isEmpty() || sb.last() != c) sb.append(c) else sb }
            .toString()
    }

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun ratio(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return 1.0 - lev(a, b).toDouble() / maxOf(a.length, b.length)
    }

    /** 0..1 similarity between a spoken query and a candidate name. Both should be normalised. */
    fun similarity(query: String, candidate: String): Double {
        if (query.isEmpty() || candidate.isEmpty()) return 0.0
        if (query == candidate) return 1.0
        val qNoA = query.split(" ").joinToString(" ") { it.removeSuffix("a") }
        val cNoA = candidate.split(" ").joinToString(" ") { it.removeSuffix("a") }
        var best = maxOf(ratio(query, candidate), ratio(qNoA, cNoA), ratio(squash(query), squash(candidate)) * 0.95)
        // Whole-word / prefix matches ("mummy" vs "mummy ji", "insta" vs "instagram")
        val words = candidate.split(" ")
        if (words.any { it == query || it.removeSuffix("a") == qNoA }) best = maxOf(best, 0.9)
        if (candidate.startsWith(query) && query.length >= 3) best = maxOf(best, 0.85)
        if (candidate.contains(query) && query.length >= 4) best = maxOf(best, 0.8)
        for (w in words) best = maxOf(best, ratio(qNoA, w.removeSuffix("a")) * 0.92)
        return best
    }
}
