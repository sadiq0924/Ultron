package com.ultron.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class EmotionTest {
    @Test fun keepsSoundsForTheVoice() {
        assertEquals(Emotion.EXCITED to "Arre wah! [laughs] Kamaal kar diya!", Emotion.split("[excited] Arre wah! [Laughs] Kamaal kar diya!"))
        assertEquals(Emotion.CARING to "Oh... [sighs] koi baat nahi.", Emotion.split("[caring] Oh... [sighs] [calm] koi baat nahi."))
    }

    @Test fun dropsUnknownTags() {
        assertEquals(Emotion.CALM to "Ho gaya.", Emotion.split("[robot] Ho gaya."))
        assertEquals(Emotion.CALM to "[chuckles] Ho gaya.", Emotion.split("[chuckles] Ho gaya."))
    }

    @Test fun plainTextHasNoTags() {
        assertEquals("Arre wah! Kamaal!", Emotion.plain("Arre wah! [laughs] Kamaal!"))
    }
}
