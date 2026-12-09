package com.ultron.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class VadTest {
    private val rnd = Random(7)
    private fun noise(ms: Int, amp: Int = 120) = ShortArray(16 * ms) { (rnd.nextInt(-amp, amp)).toShort() }
    private fun voice(ms: Int, amp: Double = 6000.0) = ShortArray(16 * ms) { i ->
        (amp * sin(2 * PI * 180 * i / 16000.0) * (0.6 + 0.4 * sin(2 * PI * 4 * i / 16000.0)) + rnd.nextInt(-120, 120)).toInt().toShort()
    }

    private fun run(audio: ShortArray): List<ShortArray> {
        val vad = Vad(); val out = ArrayList<ShortArray>()
        var i = 0
        while (i + 320 <= audio.size) { vad.push(audio.copyOfRange(i, i + 320))?.let { out.add(it) }; i += 320 }
        return out
    }

    @Test fun findsEachSentence() {
        // quiet room, "Ultron" + short pause + command, long gap, second sentence
        val audio = Vad.concat(listOf(noise(1500), voice(500), noise(400), voice(1200), noise(2000), voice(900), noise(1500)))
        val utts = run(audio)
        assertEquals("pause under 0.9 s stays in one sentence", 2, utts.size)
        val firstMs = utts[0].size / 16
        assertTrue("first sentence keeps 'Ultron' and the command ($firstMs ms)", firstMs in 2000..3300)
    }

    @Test fun ignoresClicksAndSilence() {
        val audio = Vad.concat(listOf(noise(2000), voice(120), noise(2000)))
        assertEquals(0, run(audio).size)
    }

    @Test fun adaptsToNoisyRoom() {
        // loud fan noise, then speech clearly above it
        val audio = Vad.concat(listOf(noise(3000, 900), voice(1000, 9000.0), noise(2000, 900)))
        assertEquals(1, run(audio).size)
    }

    /** Real recordings, when present: ULTRON_CLIPS=dir with pos_*.wav / v*.wav commands (must be found). */
    @Test fun realClips() {
        val dir = System.getenv("ULTRON_CLIPS")?.let { java.io.File(it) } ?: return
        dir.listFiles { f -> f.name.endsWith(".wav") }!!.sortedBy { it.name }.forEach { f ->
            val b = f.readBytes()
            val pcm = ShortArray((b.size - 44) / 2) { ((b[44 + 2 * it].toInt() and 0xff) or (b[45 + 2 * it].toInt() shl 8)).toShort() }
            val got = run(Vad.concat(listOf(noise(1000), pcm, noise(1500)))).size
            println("${f.name}: $got")
            if (f.name.startsWith("pos_") || f.name.startsWith("v")) assertEquals(f.name, 1, got)
        }
    }

    @Test fun highPassRemovesRumbleKeepsVoice() {
        fun tone(hz: Double) = ShortArray(16000) { (8000 * sin(2 * PI * hz * it / 16000.0)).toInt().toShort() }
        fun rmsAfter(hz: Double): Double { val t = tone(hz); val hp = HighPass(); hp.apply(t); return Vad.rms(t.copyOfRange(4000, 16000)) }
        val before = Vad.rms(tone(300.0))
        assertTrue("fan hum (40 Hz) mostly removed", rmsAfter(40.0) < before * 0.45)
        assertTrue("voice (300 Hz) kept", rmsAfter(300.0) > before * 0.9)
    }

    @Test fun wavHeader() {
        val w = Vad.wav(ShortArray(1600))
        assertEquals(44 + 3200, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals("data", String(w, 36, 4))
    }
}
