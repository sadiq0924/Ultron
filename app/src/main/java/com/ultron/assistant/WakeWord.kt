package com.ultron.assistant

/**
 * Decides whether "Ultron" was really said: the name, the spellings speech recognisers produce for it ("Altron",
 * "Alton", "उल्ट्रान", Urdu letters) or one letter off. Ordinary words ("ultra", "button", "patron") don't count.
 * Pure Kotlin so it can be unit tested.
 */
object WakeWord {
    // Spellings seen from Whisper/Vosk/Google, and the Devanagari forms after transliteration ("ultrona").
    private val exact = setOf(
        "ultron", "altron", "ultran", "altran", "ultaron", "altaron", "ultroon", "ultrone", "ultrona", "altrona",
        "ultraun", "ulltron", "alltron", "alton", "altrun", "ultrun", "ultraan", "altraan", "oltron", "ultronn",
        "ultrons", "altrone", "aultron", "alturon", "ulturon"
    )
    private val devanagari = Regex("^[उअऑ]?[पब]?[ुू]?ल्?[टतठ]्?र(?:ाउ|ाऊ|ॉ|ो|ौ|ा|ॅ)?न[ाे]?$")
    private val urdu = Regex("^ال[ٹت]ر[وا]?ن$")

    /** Lowercase Latin letters only (Devanagari is handled separately, so no Android API is needed). */
    private fun latin(s: String) = s.lowercase().filter { it in 'a'..'z' }

    private fun isName(token: String): Boolean {
        val t = latin(token)
        if (t in exact) return true
        // One wrong letter ("ultrin", "altron", "ultrone") is still the name. "ultra" (2 letters off) is not.
        if (t.length in 5..8 && t[0] in "uao" && t.contains('l') && t.contains('r') &&
            (lev(t, "ultron") <= 1 || lev(t, "altron") <= 1)) return true
        return false
    }

    /**
     * Returns the command said with "Ultron" (text after the name, or before it if the name came last),
     * "" if only the name was said, or null if "Ultron" wasn't said at all.
     */
    fun find(raw: String): String? {
        val tokens = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (i in tokens.indices) {
            val clean = tokens[i].trim { !it.isLetterOrDigit() }
            var len = 0
            if (isName(clean) || devanagari.matches(clean) || urdu.matches(clean)) len = 1
            // "Ul tron" / "Al-tron": two pieces that together spell exactly the name
            else if (i + 1 < tokens.size && latin(clean + tokens[i + 1]) in exact) len = 2
            if (len == 0) continue
            val after = tokens.drop(i + len).joinToString(" ").trim().trimStart(',', '.', '!', '?', '।', '-').trim()
            val before = tokens.take(i).joinToString(" ").trim().trimEnd(',', '.', '!', '?', '।', '-').trim()
            return after.trimEnd('.', '!', '?', '।').trim().ifEmpty { before }
        }
        return null
    }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }
}
