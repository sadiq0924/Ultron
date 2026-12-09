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
    }

    @Test fun ordinaryWordsNeverWakeIt() {
        listOf(
            "Ultra HD video chalao", "button dabao", "Alton road pe hoon", "patron saint", "neutron star",
            "alternative dekho", "electron", "Aaj mausam bahut accha hai", "ultras aa gaye", "all on kar do",
            "Mummy khana bana rahi hai", ".", "So", "you", "", "Instagram kholo", "Hi Ron", "UL tra"
        ).forEach { assertNull("'$it' must not wake Ultron", WakeWord.find(it)) }
    }
}
