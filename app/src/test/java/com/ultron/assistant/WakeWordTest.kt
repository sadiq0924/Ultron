package com.ultron.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakeWordTest {
    @Test fun findsTheName() {
        assertEquals("Instagram kholo", WakeWord.find("Ultron, Instagram kholo."))
        assertEquals("Torch on karo", WakeWord.find("Torch on karo, Ultron."))
        assertEquals("", WakeWord.find("Ultron."))
        assertEquals("", WakeWord.find("Ultron?"))
        assertEquals("agli reel", WakeWord.find("Altron agli reel"))
        assertEquals("call lagao", WakeWord.find("Ul tron call lagao"))
        assertEquals("टॉर्च ऑन करो", WakeWord.find("उल्ट्रॉन टॉर्च ऑन करो"))
        assertEquals("बैटरी कितनी है", WakeWord.find("अल्ट्रोन, बैटरी कितनी है।"))
        assertEquals("गाना चलाओ", WakeWord.find("उल्ट्रान गाना चलाओ"))
        assertEquals("Instagram kholo", WakeWord.find("Alton, Instagram kholo"))
        assertEquals("mummy ko call karo", WakeWord.find("Ultrone mummy ko call karo"))
        assertEquals("torch on", WakeWord.find("الٹرون torch on"))
        assertEquals("आज मौसम कैसा है", WakeWord.find("उल्ट्राउन, आज मौसम कैसा है?"))
        assertEquals("आज मौसम कैसा है", WakeWord.find("पुल्ट्रान आज मौसम कैसा है?"))
    }

    @Test fun ordinaryWordsNeverWakeIt() {
        listOf(
            "Ultra HD video chalao", "button dabao", "patron saint", "neutron star",
            "alternative dekho", "electron", "Aaj mausam bahut accha hai", "ultras aa gaye", "all on kar do",
            "Mummy khana bana rahi hai", ".", "So", "you", "", "Instagram kholo", "Hi Ron", "UL tra",
            "पलटन आ गई", "अल्ट्रा एचडी", "उलटा करो", "बटन दबाओ"
        ).forEach { assertNull("'$it' must not wake Ultron", WakeWord.find(it)) }
    }

    /** Real transcripts, when present: ULTRON_TRANSCRIPTS=file.tsv (name<TAB>text); v* lines must wake, n_/neg_ must not. */
    @Test fun realTranscripts() {
        val f = System.getenv("ULTRON_TRANSCRIPTS")?.let { java.io.File(it) } ?: return
        f.readLines().filter { '\t' in it }.forEach { line ->
            val (name, text) = line.split('\t', limit = 2)
            val got = WakeWord.find(text)
            println("$name -> ${got?.let { "WAKE: '$it'" } ?: "ignored"}")
            if (name.startsWith("v")) org.junit.Assert.assertNotNull(name, got)
            else assertNull(name, got)
        }
    }
}
