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

    private fun loudNoise(ms: Int, amp: Int = 6000) = ShortArray(16 * ms) { (rnd.nextInt(-amp, amp)).toShort() }

    @Test fun ignoresLoudNoiseWithoutVoice() {
        // hiss / a fan switched on / a bag rustling: loud, but no voice in it
        val audio = Vad.concat(listOf(noise(1500), loudNoise(1500), noise(1500)))
        assertEquals(0, run(audio).size)
    }

    @Test fun ignoresKnocksAndClaps() {
        val knock = ShortArray(16 * 90) { i -> (rnd.nextInt(-14000, 14000) * kotlin.math.exp(-i / 200.0)).toInt().toShort() }
        val parts = ArrayList<ShortArray>(); parts.add(noise(1000))
        repeat(6) { parts.add(knock); parts.add(noise(250)) }
        parts.add(noise(1500))
        assertEquals(0, run(Vad.concat(parts)).size)
    }

    @Test fun keepsVoiceInNoise() {
        val v = voice(1500, 7000.0); val n = loudNoise(1500, 2500)
        val mixed = ShortArray(v.size) { (v[it] + n[it]).coerceIn(-32000, 32000).toShort() }
        assertEquals(1, run(Vad.concat(listOf(noise(1500), mixed, noise(1500)))).size)
    }

    /** Real recordings, when present: ULTRON_CLIPS=dir with pos_*.wav (must pass) and n_*.wav noise (must not). */
    @Test fun realClips() {
        val dir = System.getenv("ULTRON_CLIPS")?.let { java.io.File(it) } ?: return
        dir.listFiles { f -> f.name.endsWith(".wav") }!!.sortedBy { it.name }.forEach { f ->
            val b = f.readBytes()
            val pcm = ShortArray((b.size - 44) / 2) { ((b[44 + 2 * it].toInt() and 0xff) or (b[45 + 2 * it].toInt() shl 8)).toShort() }
            val got = run(Vad.concat(listOf(noise(1000), pcm, noise(1500)))).size
            println("${f.name}: $got")
            if (f.name.startsWith("pos_")) assertEquals(f.name, 1, got)
            if (f.name.startsWith("n_white") || f.name.startsWith("n_hiss") || f.name.startsWith("n_knocks") || f.name.startsWith("n_fan"))
                assertEquals(f.name, 0, got)
        }
    }

    @Test fun wavHeader() {
        val w = Vad.wav(ShortArray(1600))
        assertEquals(44 + 3200, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals("data", String(w, 36, 4))
    }
}
